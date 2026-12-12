package com.bitzlink

import android.util.Base64
import android.util.Log
import java.io.InputStreamReader
import java.io.PrintWriter
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.Semaphore
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.SecretKey

class MeshServer(
    private val myName: String,
    private val keyHolder: GroupKeyHolder,
    private val listenPort: Int,
    private val listener: Listener?,
    private val replica: Replica
) {

    interface Listener {
        fun onMessage(m: PeerState.ChatMessage, msgId: String? = null)
        fun onStatus(status: String?)
        fun onTyping(who: String)
        fun onBackupsChanged(backups: List<String>?)
        fun onRoster(clients: Int, maxClients: Int, backups: Int, maxBackups: Int)
        fun onNames(names: List<String>?)
        fun onAck(msgId: String, acker: String)
        fun onRead(msgId: String, reader: String)
        fun onReaction(sender: String, targetSig: String, emoji: String)
        // City labels: "City, Country" only, host + backups only.
        fun onCity(name: String, city: String) {}
        // Photo posts (0.5.0): optional photo fields at the end.
        // Old builds ignore them; a photo post shows as text-only.
        fun onPost(postId: String, author: String, ts: Long, text: String,
                   photoMime: String? = null, photoB64: String? = null) {}
        fun onPostComment(postId: String, author: String, ts: Long, text: String,
                          commentId: String? = null) {}
        // Polls (0.5.3+): a poll post and a vote on one. Stored and
        // replayed like posts; one vote per ghost number.
        fun onPoll(postId: String, author: String, ts: Long,
                   question: String, opt1: String, opt2: String) {}
        fun onVote(postId: String, voter: String, optionIndex: Int) {}
        fun onReactionRemoved(sender: String, targetSig: String, emoji: String) {}
        fun onGroupKeyRotated(newKeyB64: String) {}
        // Private calls (0.5.3+): routed to the host when the
        // host is the target, else forwarded to that client.
        fun onCallRing(from: String) {}
        fun onCallAccept(from: String) {}
        fun onCallDecline(from: String) {}
        fun onCallEnd(from: String) {}
        fun onCallAudio(from: String, seq: Long, audioB64: String) {}
        // Sealed DMs/calls (Feature 2): a peer's identity key
        // has just been learned (new or changed) — the service
        // uses this to retry DMs it held for that peer.
        fun onIdentityKeyKnown(name: String) {}
    }

    // Bounded pool: a cached pool would spawn a thread per
    // connection with no limit, so a flood of unauthenticated
    // connections through Tor could exhaust memory/threads.
    // 99 clients x (reader + writer) + pre-HELLO headroom fits
    // well inside 320; submissions past that are rejected and
    // the socket is closed instead of queued forever.
    private val pool = ThreadPoolExecutor(
        0, 320, 60L, TimeUnit.SECONDS, SynchronousQueue(),
        { r -> Thread(r).apply { isDaemon = true } })
    private val scheduler: ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor()
    private val clients = ConcurrentHashMap<String, ClientConn>()
    // At most this many connections may sit in the pre-HELLO
    // state at once; the rest are closed on accept. Together
    // with the pre-HELLO socket timeout this bounds what an
    // unauthenticated peer can hold open.
    private val preHello = Semaphore(MAX_PRE_HELLO)
    // Legacy (old-build) DMs for offline targets, held per
    // target in memory — NEVER in the broadcast replica, where
    // every late joiner would receive (and could read the
    // routing of) DMs addressed to someone else.
    private val heldLegacyDms =
        ConcurrentHashMap<String, ArrayDeque<String>>()
    // Seen sealed-call nonces (hint:nonce), bounded, so a
    // captured CALL_SEAL cannot be replayed to re-ring or
    // kill a later call.
    private val seenCallSeals = LinkedHashSet<String>()

    /** One client connection with its own ordered write queue.
     *  Every line for this client — HELLO replies, replay,
     *  broadcasts, ACKs — goes through this one queue in
     *  submission order, so lines can never overtake each
     *  other, and one slow client cannot head-of-line block
     *  writes to everyone else. A full queue means the client
     *  is not reading: the connection is dropped. */
    private inner class ClientConn(
        val socket: Socket,
        private val writer: PrintWriter
    ) {
        @Volatile var name: String? = null
        @Volatile var drainRequested = false
        private val queue = LinkedBlockingQueue<String>(CLIENT_QUEUE_CAP)
        @Volatile private var closed = false

        fun startWriter() {
            try {
                pool.submit {
                    try {
                        while (!closed) {
                            val line = queue.take()
                            if (line === POISON) break
                            writer.println(line)
                            writer.flush()
                            if (writer.checkError()) break
                        }
                    } catch (_: Exception) {
                    } finally { forceClose() }
                }
            } catch (_: RejectedExecutionException) { forceClose() }
        }

        /** Queue one line. False when the connection is closed
         *  or the queue is full (slow client — dropped). */
        fun enqueue(line: String): Boolean {
            if (closed || drainRequested) return false
            if (!queue.offer(line)) { forceClose(); return false }
            return true
        }

        /** Queue one line, waiting for room. Used for replay:
         *  history can be far deeper than the queue, and the
         *  joiner must not be dropped just because the enqueue
         *  loop outruns the writer. A client that truly stops
         *  reading times out and is dropped. */
        fun enqueueBlocking(line: String): Boolean {
            if (closed || drainRequested) return false
            val ok = try {
                queue.offer(line, 30, TimeUnit.SECONDS)
            } catch (_: InterruptedException) { false }
            if (!ok) { forceClose(); return false }
            return true
        }

        /** Flush everything already queued, then close. Used
         *  for NAME_TAKEN / FULL replies that must reach the
         *  client before the socket goes away. */
        fun closeAfterDrain() {
            drainRequested = true
            if (!queue.offer(POISON)) forceClose()
        }

        fun forceClose() {
            if (closed) return
            closed = true
            try { socket.close() } catch (_: Exception) {}
        }
    }
    private val backups = ConcurrentHashMap<String, String>()
    // City labels: ghost number -> "City, Country". Host +
    // backups only; never lat/lon, never stored in the replica.
    private val cities = ConcurrentHashMap<String, String>()

    /** Announce a city (host's own, via the service): store it,
     *  broadcast it to every client, and tell the local UI. An
     *  empty city clears that number's label. */
    fun announceCity(name: String, city: String) {
        val clean = CityLabel.sanitize(city)
        if (clean == null) {
            if (city.isEmpty()) clearCity(name)
            return
        }
        // Main city only: drop a suburb label (e.g. Inala) even
        // if a client tried to send one.
        if (!CityLabel.isMajorCityLabel(clean)) return
        cities[name] = clean
        broadcastAll(Protocol.pack(Protocol.CITY, name, clean))
        listener?.onCity(name, clean)
    }

    fun clearCity(name: String) {
        if (cities.remove(name) == null) return
        broadcastAll(Protocol.pack(Protocol.CITY, name, ""))
        listener?.onCity(name, "")
    }

    fun getCities(): Map<String, String> = cities.toMap()
    private val msgSenders = ConcurrentHashMap<String, String>()
    // Insertion time per message id, so trimMsgSenders() can
    // evict the OLDEST entries instead of arbitrary map order.
    private val msgSenderTimes = ConcurrentHashMap<String, Long>()

    /** Record who sent `msgId`, with its insertion time. */
    private fun recordMsgSender(msgId: String, sender: String) {
        msgSenders[msgId] = sender
        msgSenderTimes[msgId] = System.currentTimeMillis()
    }
    private val lastTypingAt = ConcurrentHashMap<String, Long>()
    // Key rotation: the key rotated out most recently, kept as a
    // grace key so briefly-offline members can still prove
    // themselves and pick up the new key. It stops working when
    // its window (AppConfig.REKEY_GRACE_MS) passes.
    @Volatile private var previousKey: SecretKey? = null
    @Volatile private var previousKeyUntil: Long = 0L
    private val lastHeardFrom = ConcurrentHashMap<String, Long>()
    private val running = AtomicBoolean(true)
    private var serverSocket: ServerSocket? = null

    fun start() {
        // Per-sender keys: announce mine so clients can decrypt
        // my messages. (announceSenderKey is also called on
        // every host send, in case the epoch rotated mid-session.)
        announceSenderKey()
        running.set(true)
        pool.submit { acceptLoop() }
        scheduler.scheduleAtFixedRate({ rebroadcastCandidates() },
            CANDIDATE_REBROADCAST_MS, CANDIDATE_REBROADCAST_MS,
            TimeUnit.MILLISECONDS)
        scheduler.scheduleAtFixedRate({ sweepStaleClients() },
            CLIENT_SWEEP_MS, CLIENT_SWEEP_MS, TimeUnit.MILLISECONDS)
        scheduleCoverTraffic()
    }

    // Cover traffic (Feature 6): the host broadcasts a PAD
    // frame every ~10s with jitter, whether or not anyone is
    // talking, so real messages are indistinguishable in size
    // and timing from silence. Default ON; the drawer toggle
    // flips it. Self-rescheduling so the interval jitters;
    // the scheduler is shut down in stop(), which cancels
    // any pending run.
    @Volatile var coverTrafficEnabled = true

    private fun scheduleCoverTraffic() {
        scheduler.schedule({
            try {
                if (running.get() && coverTrafficEnabled)
                    broadcastAll(Protocol.padLine())
            } catch (_: Exception) {}
            if (running.get()) scheduleCoverTraffic()
        }, 8000L + (Math.random() * 4000L).toLong(),
            TimeUnit.MILLISECONDS)
    }

    fun stop() {
        running.set(false)
        try { serverSocket?.close() } catch (_: Exception) {}
        for (conn in clients.values) conn.forceClose()
        clients.clear(); backups.clear(); msgSenders.clear()
        msgSenderTimes.clear()
        cities.clear()
        heldLegacyDms.clear()
        synchronized(seenCallSeals) { seenCallSeals.clear() }
        lastTypingAt.clear(); lastHeardFrom.clear()
        pool.shutdownNow(); scheduler.shutdownNow()
    }

    private fun acceptLoop() {
        try {
            val ss = ServerSocket(listenPort)
            serverSocket = ss
            Log.i(TRACE, "MeshServer: bound successfully on $listenPort")
            listener?.onStatus("Host listening on $listenPort")
            while (running.get()) {
                val s = ss.accept()
                try {
                    pool.submit { handleClient(s) }
                } catch (_: RejectedExecutionException) {
                    // Pool full: refuse the connection rather
                    // than letting the accept loop die.
                    try { s.close() } catch (_: Exception) {}
                }
            }
        } catch (e: Exception) {
            Log.w(TRACE, "MeshServer acceptLoop stopped: ${e.message}")
        }
    }

    private fun handleClient(s: Socket) {
        var conn: ClientConn? = null
        var permitHeld = false
        try {
            s.tcpNoDelay = true
            // Pre-HELLO socket timeout: an unauthenticated
            // connection that never completes HELLO is dropped
            // instead of holding a thread and buffers forever.
            // Cleared once HELLO is accepted (the stale sweep
            // handles idle authenticated clients).
            s.soTimeout = PRE_HELLO_TIMEOUT_MS
            if (!preHello.tryAcquire()) {
                try { s.close() } catch (_: Exception) {}
                return
            }
            permitHeld = true
            val c = ClientConn(s, PrintWriter(s.getOutputStream(), true))
            conn = c
            c.startWriter()
            // Bounded line reader: a peer streaming an endless
            // line hits the cap and is dropped, not OOMed.
            val input = BoundedLineReader(
                InputStreamReader(s.getInputStream(), Charsets.UTF_8))

            // Challenge first: every connection gets a fresh random
            // nonce, and the HELLO proof must echo it. A proof
            // captured from an earlier session has a stale nonce
            // and is rejected, so it cannot be replayed to join
            // as someone else.
            val challengeNonce = CryptoUtils.randomToken()
            c.enqueue(Protocol.pack(Protocol.CHALLENGE, challengeNonce))

            var line = input.readLine()
            while (running.get() && line != null) {
                val clientName = c.name
                clientName?.let {
                    lastHeardFrom[it] = System.currentTimeMillis()
                }
                try {
                    val p = Protocol.unpack(line)
                    if (p.isNotEmpty()) {
                        if (clientName == null &&
                            p[0] != Protocol.HELLO) {
                            // Nothing before HELLO is acted on.
                        } else when (p[0]) {
                        Protocol.HELLO -> {
                            // A second HELLO on an accepted
                            // connection is ignored: re-registering
                            // would let one connection steal another
                            // number or duplicate itself.
                            if (clientName == null && p.size >= 2) {
                                val proposed = p[1]
                                if (!Ghost.isGhostNumber(proposed)) {
                                    Log.w(TRACE,
                                        "MeshServer: HELLO with " +
                                        "invalid number, rejecting")
                                    return
                                }
                                // Auth first: the client must prove
                                // it already knows the group key
                                // (HELLO-PROOF encrypted with it,
                                // echoing this connection's
                                // challenge). No proof / bad proof =
                                // no key, no roster, no history,
                                // connection closed.
                                if (!verifyHelloProof(p, challengeNonce)) {
                                    Log.w(TRACE,
                                        "MeshServer: HELLO without " +
                                        "valid proof, rejecting")
                                    listener?.onStatus(
                                        "Rejected unauthenticated client")
                                    return
                                }
                                // Check-and-register atomically:
                                // duplicate-name, host-number and
                                // full checks and the registration
                                // itself happen under one lock, so
                                // two simultaneous HELLOs for the
                                // same number cannot both pass.
                                var reject: String? = null
                                var oldConn: ClientConn? = null
                                synchronized(clients) {
                                    val lastHeard = lastHeardFrom[proposed]
                                    // No duplicates, ever: the host's
                                    // own number is taken too — the
                                    // host is not in the clients map,
                                    // so without this a client could
                                    // join as the host's number. A
                                    // number silent for over 30s is a
                                    // stale reconnect and may be
                                    // taken over.
                                    val liveTaken = proposed == myName ||
                                        (clients.containsKey(proposed) &&
                                        lastHeard != null &&
                                        System.currentTimeMillis() -
                                            lastHeard < NAME_TAKEN_LIVE_MS)
                                    when {
                                        liveTaken ->
                                            reject = Protocol.NAME_TAKEN
                                        clients.size >= MAX_CLIENTS &&
                                            !clients.containsKey(proposed) ->
                                            reject = Protocol.FULL
                                        else -> {
                                            oldConn = clients[proposed]
                                            clients[proposed] = c
                                            c.name = proposed
                                            lastHeardFrom[proposed] =
                                                System.currentTimeMillis()
                                        }
                                    }
                                }
                                when (reject) {
                                    Protocol.NAME_TAKEN -> {
                                        c.enqueue(Protocol.pack(
                                            Protocol.NAME_TAKEN, proposed))
                                        c.closeAfterDrain()
                                        Log.w(TRACE,
                                            "MeshServer: NAME_TAKEN")
                                        return
                                    }
                                    Protocol.FULL -> {
                                        c.enqueue(Protocol.pack(
                                            Protocol.FULL,
                                            "${clients.size}/$MAX_CLIENTS"))
                                        c.closeAfterDrain()
                                        return
                                    }
                                }
                                // Accepted. Release the pre-HELLO
                                // permit and timeout, and close any
                                // stale socket this reconnect
                                // replaced so two threads cannot
                                // both act as this name.
                                if (permitHeld) {
                                    preHello.release()
                                    permitHeld = false
                                }
                                try { s.soTimeout = 0 }
                                catch (_: Exception) {}
                                oldConn?.takeIf { it !== c }?.forceClose()
                                // The group key goes out only AFTER
                                // the NAME_TAKEN / FULL checks: a
                                // rejected joiner must not be handed
                                // the current key on its way out.
                                // Everything below is queued on this
                                // client's one ordered queue, so the
                                // keys always land before the replay.
                                keyHolder.toBase64()
                                    ?.takeIf { it.isNotEmpty() }?.let {
                                        c.enqueue(Protocol.pack(
                                            Protocol.GROUPKEY, it))
                                    }
                                c.enqueue(Protocol.pack(
                                    Protocol.ROSTER,
                                    clients.size.toString(),
                                    MAX_CLIENTS.toString(),
                                    backups.size.toString(),
                                    MAX_BACKUPS.toString()))
                                Log.i(TRACE,
                                    "MeshServer: client joined " +
                                    "(${clients.size}/$MAX_CLIENTS)")
                                listener?.onStatus(
                                    "$proposed joined " +
                                    "(${clients.size}/$MAX_CLIENTS)")
                                c.enqueue(Protocol.pack(
                                    Protocol.PONG, myName))
                                // Late joiner: every known host/
                                // backup city, then every known
                                // sender key (with identity keys),
                                // so the replayed history decrypts
                                // and DMs/calls to existing peers
                                // work straight away.
                                for ((cn, cc) in cities) {
                                    c.enqueue(Protocol.pack(
                                        Protocol.CITY, cn, cc))
                                }
                                keyHolder.get()?.let { gk ->
                                    for (l in SenderKeys
                                        .allAnnounceLines(gk)) {
                                        c.enqueue(l)
                                    }
                                }
                                replayTo(c)
                                deliverHeldLegacyDms(c, proposed)
                                broadcastRoster()
                            }
                        }
                        Protocol.BACKUP_JOIN -> {
                            // The backup's identity is the
                            // authenticated HELLO name, never the
                            // claimed field.
                            val backupName = clientName
                            if (backupName != null) {
                                var rank = -1
                                var joinedAt = System.currentTimeMillis()
                                var backupFull: Boolean
                                synchronized(backups) {
                                    backupFull =
                                        backups.size >= MAX_BACKUPS &&
                                        !backups.containsKey(backupName)
                                    if (!backupFull) {
                                        if (!backups.containsKey(backupName)) {
                                            rank = backups.size
                                            backups[backupName] =
                                                joinedAt.toString()
                                        } else {
                                            joinedAt = backups[backupName]
                                                ?.toLongOrNull()
                                                ?: System.currentTimeMillis()
                                            // Rank = how many backups
                                            // joined before this one.
                                            rank = backups.values.count {
                                                (it.toLongOrNull()
                                                    ?: Long.MAX_VALUE) < joinedAt
                                            }
                                        }
                                    }
                                }
                                if (backupFull) {
                                    c.enqueue(Protocol.pack(
                                        Protocol.BACKUP_FULL,
                                        "${backups.size}/$MAX_BACKUPS"))
                                } else {
                                    // Separate fields, like ROSTER:
                                    // the client parses p[1] and
                                    // p[2], not one pipe-joined
                                    // field.
                                    c.enqueue(Protocol.pack(
                                        Protocol.BACKUP_RANK,
                                        rank.toString(),
                                        joinedAt.toString()))
                                    for ((n, t) in backups) {
                                        c.enqueue(Protocol.pack(
                                            Protocol.CANDIDATE, n, t))
                                    }
                                    broadcastExcept(backupName,
                                        Protocol.pack(Protocol.CANDIDATE,
                                            backupName,
                                            joinedAt.toString()))
                                    listener?.onStatus(
                                        "$backupName is backup #$rank")
                                    listener?.onBackupsChanged(
                                        backups.keys.toList())
                                    broadcastRoster()
                                }
                            }
                        }
                        Protocol.CANDIDATE -> {
                            // Rebuilt with the authenticated name:
                            // a client cannot announce a candidate
                            // under someone else's number. (The
                            // server is the source of truth and
                            // rebroadcasts candidates itself.)
                            val from = clientName
                            val joinedAt = p.getOrNull(2)?.toLongOrNull()
                            if (from != null && joinedAt != null) {
                                broadcastExcept(from, Protocol.pack(
                                    Protocol.CANDIDATE, from,
                                    joinedAt.toString()))
                            }
                        }

                        Protocol.SENDER_KEY -> {
                            if (p.size >= 4 && clientName != null) {
                                val epoch = p[2].toIntOrNull() ?: 0
                                val from = clientName
                                val keys = listOfNotNull(
                                    keyHolder.get(), graceKey())
                                if (SenderKeys.recordPeer(from, epoch, p[3], keys)) {
                                    if (p.size >= 5 &&
                                        IdentityKeys.recordPeer(from, p[4])) {
                                        SenderKeys.recordIdentityPub(
                                            from, p[4])
                                        listener?.onIdentityKeyKnown(from)
                                    }
                                    // Forward it so every other client
                                    // learns this sender's key too.
                                    // Rebuild the line with the
                                    // authenticated name, so a client
                                    // cannot announce a key for
                                    // someone else's number.
                                    broadcastExcept(clientName,
                                        Protocol.pack(Protocol.SENDER_KEY,
                                            from, p[2], p[3],
                                            if (p.size >= 5) p[4] else ""))
                                }
                            }
                        }

                        Protocol.CITY -> {
                            // Host + backups only, enforced here:
                            // the sender is the authenticated HELLO
                            // name, never the claimed field. A regular
                            // member's CITY is dropped silently.
                            if (p.size >= 3 && clientName != null &&
                                backups.containsKey(clientName)) {
                                announceCity(clientName, p[2])
                            }
                        }

                        Protocol.MSG -> {
                            // Sealed group messages: the wire line
                            // is MSG<msgId><cipher> with no sender
                            // tag. The sender is inside the
                            // payload — and is only trusted when
                            // the key that opened the line belongs
                            // to that sender AND to this
                            // connection. A line that only opens
                            // with the shared group key is
                            // unauthenticated (anyone with the app
                            // could have written it as any ghost)
                            // and is dropped: not stored, not
                            // broadcast, not ACKed, and its msgId
                            // is NOT marked seen, so the real
                            // sender's resend is not blocked.
                            var msgId: String? = null
                            var cipher: String? = null
                            if (p.size >= 3) { msgId = p[1]; cipher = p[2] }
                            else if (p.size == 2) cipher = p[1]

                            if (msgId != null && replica.hasSeen(msgId)) {
                                c.enqueue(Protocol.pack(
                                    Protocol.ACK, msgId, "_host"))
                            } else if (cipher != null) {
                                val dec = decryptAuth(cipher, null)
                                val claimed = dec?.let {
                                    Protocol.claimedSender(it.plain)
                                }
                                if (dec == null || dec.sender == null ||
                                    claimed == null ||
                                    dec.sender != claimed ||
                                    claimed != clientName) {
                                    Log.w(TRACE,
                                        "MeshServer: dropping " +
                                        "unauthenticated MSG")
                                } else {
                                    replica.append(line)
                                    if (msgId != null) {
                                        replica.markSeen(msgId)
                                        recordMsgSender(
                                            msgId, clientName ?: "")
                                        trimMsgSenders()
                                        c.enqueue(Protocol.pack(
                                            Protocol.ACK, msgId, "_host"))
                                    }
                                    broadcastExcept(clientName, line)
                                    dispatchPlain(dec.plain, msgId)
                                }
                            }
                        }
                        Protocol.CALL_SEAL -> {
                            // Sealed call envelope: broadcast to
                            // the whole room — the host cannot tell
                            // the target, and only the target can
                            // open it. Never stored. A replayed
                            // blob (same hint+nonce seen before) is
                            // dropped entirely, so a captured ring
                            // cannot be re-sent later.
                            if (p.size >= 4 &&
                                markCallSealSeen(p[1] + ":" + p[2])) {
                                broadcastExcept(clientName, line)
                                tryOpenCallSeal(p[1], p[2], p[3])
                            }
                        }
                        Protocol.CALL_RING, Protocol.CALL_ACCEPT,
                        Protocol.CALL_DECLINE, Protocol.CALL_END -> {
                            // Legacy call signalling (old builds):
                            // route to the target only, never
                            // broadcast, never stored. The sender is
                            // the authenticated HELLO name, never the
                            // claimed field — rebuild the line with
                            // it, so a client cannot make a ring
                            // look like it came from another ghost.
                            if (p.size >= 3 && clientName != null) {
                                val from = clientName
                                val target = p[2]
                                val rebuilt = Protocol.pack(p[0], from,
                                    *p.drop(2).toTypedArray())
                                routeCallLine(from, target, rebuilt)
                            }
                        }
                        Protocol.CALL_AUDIO -> {
                            // Private call audio: route to the target
                            // only, sender rebuilt as above.
                            if (p.size >= 5 && clientName != null) {
                                val from = clientName
                                val target = p[2]
                                val rebuilt = Protocol.pack(p[0], from,
                                    *p.drop(2).toTypedArray())
                                routeCallLine(from, target, rebuilt)
                            }
                        }
                        Protocol.DM -> {
                            if (p.size >= 4 && clientName != null) {
                                val msgId = p[1]
                                val sender = clientName
                                // Sealed DM: DM<msgId><hint><cipher>.
                                // The host cannot tell the recipient
                                // — it broadcasts the opaque blob to
                                // the whole room, keeps it in the
                                // replay store so an offline
                                // recipient gets it on reconnect,
                                // acks the sender (receipt =
                                // broadcast, not delivery), and tries
                                // to open it for itself.
                                if (Protocol.isSealedHint(p[2])) {
                                    if (replica.hasSeen(msgId)) {
                                        c.enqueue(Protocol.pack(
                                            Protocol.ACK, msgId, "_host"))
                                    } else {
                                        recordMsgSender(msgId, sender)
                                        trimMsgSenders()
                                        replica.append(line)
                                        replica.markSeen(msgId)
                                        broadcastExcept(clientName, line)
                                        tryOpenSealedDm(msgId, p[2], p[3])
                                        c.enqueue(Protocol.pack(
                                            Protocol.ACK, msgId, "_host"))
                                    }
                                } else {
                                    // Legacy DM (old builds):
                                    // DM<msgId><target><cipher>[<tag>].
                                    val target = p[2]
                                    val cipher = p[3]
                                    val tag = if (p.size >= 5) p[4]
                                              else null
                                    if (replica.hasSeen(msgId)) {
                                        c.enqueue(Protocol.pack(
                                            Protocol.ACK, msgId, "_host"))
                                    } else if (target == myName) {
                                        val plain = decryptDm(
                                            cipher, tag, sender)
                                        val cm = plain?.let {
                                            parsePlainToMessage(it, sender)
                                        }
                                        if (cm != null) {
                                            replica.markSeen(msgId)
                                            recordMsgSender(msgId, sender)
                                            trimMsgSenders()
                                            listener?.onMessage(cm, msgId)
                                            c.enqueue(Protocol.pack(
                                                Protocol.ACK, msgId,
                                                "_host"))
                                        } else {
                                            // Not ACKed, not marked
                                            // seen: the sender's
                                            // resend can still land
                                            // once the key is known.
                                            Log.w(TRACE,
                                                "MeshServer: DM self " +
                                                "decrypt failed")
                                        }
                                    } else {
                                        // The forwarded line names the
                                        // sender (the client reads p[2]
                                        // as the sender).
                                        val fwd = if (tag.isNullOrEmpty())
                                            Protocol.pack(Protocol.DM,
                                                msgId, sender, cipher)
                                        else Protocol.pack(Protocol.DM,
                                            msgId, sender, cipher, tag)
                                        val targetConn = clients[target]
                                        if (targetConn != null) {
                                            targetConn.enqueue(fwd)
                                        } else {
                                            // Target offline: hold the
                                            // DM for that target only.
                                            // It must NOT go in the
                                            // broadcast replica, where
                                            // every late joiner would
                                            // receive a DM addressed
                                            // to someone else.
                                            holdLegacyDm(target, fwd)
                                        }
                                        replica.markSeen(msgId)
                                        recordMsgSender(msgId, sender)
                                        trimMsgSenders()
                                        c.enqueue(Protocol.pack(
                                            Protocol.ACK, msgId, "_host"))
                                    }
                                }
                            }
                        }
                        Protocol.ACK -> {
                            // The acker is the authenticated HELLO
                            // name, never the claimed field.
                            if (p.size >= 2 && clientName != null) {
                                val ackedMsgId = p[1]
                                val acker = clientName
                                val origSender = msgSenders[ackedMsgId]
                                when {
                                    origSender == SENDER_HOST ->
                                        listener?.onAck(ackedMsgId, acker)
                                    origSender != null &&
                                        origSender != clientName ->
                                        clients[origSender]?.enqueue(
                                            Protocol.pack(Protocol.ACK,
                                                ackedMsgId, acker))
                                }
                            }
                        }
                        Protocol.READ -> {
                            if (p.size >= 2 && clientName != null) {
                                val readMsgId = p[1]
                                val reader = clientName
                                val origSender = msgSenders[readMsgId]
                                when {
                                    origSender == SENDER_HOST ->
                                        listener?.onRead(readMsgId, reader)
                                    origSender != null ->
                                        clients[origSender]?.enqueue(
                                            Protocol.pack(Protocol.READ,
                                                readMsgId, reader))
                                }
                            }
                        }
                        Protocol.TYPING -> {
                            if (clientName != null) {
                                val nowT = System.currentTimeMillis()
                                val prev = lastTypingAt[clientName]
                                if (prev == null ||
                                    nowT - prev >=
                                        TYPING_MIN_INTERVAL_MS) {
                                    lastTypingAt[clientName] = nowT
                                    // Rebuilt with the authenticated
                                    // name; the claimed field is
                                    // never trusted.
                                    broadcastExcept(clientName,
                                        Protocol.pack(Protocol.TYPING,
                                            clientName))
                                    listener?.onTyping(clientName)
                                }
                            }
                        }
                        Protocol.PING -> c.enqueue(
                            Protocol.pack(Protocol.PONG, myName))
                        // CLAIM was an unauthenticated remote
                        // kill-switch (any client could shut the
                        // server down) with no sender anywhere in
                        // the app. It is deliberately not handled:
                        // backup takeover is decided locally by the
                        // backup's heartbeat/election, never by a
                        // network line.
                        Protocol.CLAIM -> { /* ignored */ }
                        // Cover traffic: dummy frames, dropped
                        // silently — never stored, replayed, acked
                        // or shown.
                        Protocol.PAD -> { /* ignored */ }
                        else -> {
                            // Unknown verb (e.g. a future verb):
                            // ignore it outright.
                        }
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TRACE,
                        "MeshServer line parse failed: ${e.message}")
                }
                line = input.readLine()
            }
        } catch (e: Exception) {
            Log.w(TRACE, "MeshServer client session ended")
        } finally {
            if (permitHeld) preHello.release()
            val name = conn?.name
            if (name != null && clients[name] === conn) {
                clients.remove(name)
                cleanupClientState(name,
                    "$name left (${clients.size}/$MAX_CLIENTS)")
            }
            val c = conn
            if (c != null && !c.drainRequested) c.forceClose()
            if (c == null) try { s.close() } catch (_: Exception) {}
        }
    }

    /** Shared disconnect cleanup, used by both the read-loop
     *  exit and the stale-client sweep, so a swept client gets
     *  exactly the same treatment as a clean disconnect: backup
     *  removal, city clear + broadcast, roster broadcast. The
     *  caller removes the client from [clients] first. */
    private fun cleanupClientState(name: String, status: String) {
        val wasBackup = backups.remove(name) != null
        lastTypingAt.remove(name)
        lastHeardFrom.remove(name)
        val it = msgSenders.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (e.value == name) {
                it.remove(); msgSenderTimes.remove(e.key)
            }
        }
        listener?.onStatus(status)
        if (wasBackup) listener?.onBackupsChanged(backups.keys.toList())
        // Their city leaves with them: no stale label on the
        // Relay Map for a phone that's gone.
        if (cities.remove(name) != null) {
            broadcastAll(Protocol.pack(Protocol.CITY, name, ""))
            listener?.onCity(name, "")
        }
        broadcastRoster()
    }

    /** Dispatch one authenticated group plaintext to the local
     *  listener (host UI). The caller has already verified the
     *  claimed sender matches the key that opened it. */
    private fun dispatchPlain(plain: String, msgId: String?) {
        val parts = plain.split("\u0001")
        if (parts.isEmpty()) return
        when {
            parts[0] == Protocol.T_REACT && parts.size >= 4 ->
                listener?.onReaction(parts[1], parts[2], parts[3])
            parts[0] == Protocol.T_POST && parts.size >= 5 -> {
                // Optional photo fields: parts[5] = mime,
                // parts[6] = base64 JPEG. Absurd payloads are
                // treated as "no photo".
                val mime = parts.getOrNull(5)?.takeIf { it.isNotEmpty() }
                val b64 = parts.getOrNull(6)?.takeIf {
                    it.isNotEmpty() && it.length <= 4_000_000 }
                listener?.onPost(parts[2], parts[1],
                    parts[3].toLongOrNull()
                        ?: System.currentTimeMillis(),
                    parts[4], mime, b64)
            }
            parts[0] == Protocol.T_COMMENT && parts.size >= 6 ->
                listener?.onPostComment(parts[4], parts[1],
                    parts[3].toLongOrNull()
                        ?: System.currentTimeMillis(),
                    parts[5], parts[2])
            parts[0] == Protocol.T_UNREACT && parts.size >= 4 ->
                listener?.onReactionRemoved(parts[1], parts[2], parts[3])
            parts[0] == Protocol.T_POLL && parts.size >= 2 -> {
                val f = parts[1].split("\u0002")
                if (f.size >= 6) {
                    listener?.onPoll(f[1], f[0],
                        f[2].toLongOrNull()
                            ?: System.currentTimeMillis(),
                        f[3], f[4], f[5])
                }
            }
            parts[0] == Protocol.T_VOTE && parts.size >= 2 -> {
                val f = parts[1].split("\u0002")
                if (f.size >= 3) {
                    listener?.onVote(f[0], f[1],
                        f[2].toIntOrNull() ?: 0)
                }
            }
            else -> {
                val cm = parsePlainToMessage(plain, null)
                if (cm != null) listener?.onMessage(cm, msgId)
            }
        }
    }

    /** Hold a legacy DM for an offline target, bounded per
     *  target and in total (oldest dropped first). */
    private fun holdLegacyDm(target: String, fwd: String) {
        synchronized(heldLegacyDms) {
            val total = heldLegacyDms.values.sumOf { it.size }
            if (total >= MAX_HELD_LEGACY_TOTAL) return
            val queue = heldLegacyDms.getOrPut(target) { ArrayDeque() }
            while (queue.size >= MAX_HELD_LEGACY_PER_TARGET)
                queue.removeFirst()
            queue.addLast(fwd)
        }
    }

    /** Deliver held legacy DMs to a client that just joined.
     *  Queued after the replay on the same ordered queue. */
    private fun deliverHeldLegacyDms(conn: ClientConn, name: String) {
        val held = synchronized(heldLegacyDms) {
            heldLegacyDms.remove(name)
        } ?: return
        for (fwd in held) if (!conn.enqueueBlocking(fwd)) return
    }

    /** True the first time a sealed-call hint+nonce is seen,
     *  false for a replay. Bounded: oldest entries fall out. */
    private fun markCallSealSeen(key: String): Boolean {
        synchronized(seenCallSeals) {
            if (!seenCallSeals.add(key)) return false
            while (seenCallSeals.size > CALL_SEAL_CACHE_CAP) {
                val it = seenCallSeals.iterator()
                if (!it.hasNext()) break
                it.next(); it.remove()
            }
            return true
        }
    }

    private fun verifyHelloProof(p: List<String>, challengeNonce: String): Boolean {
        if (p.size < 3 || p[2].isEmpty()) return false
        // The proof must echo this connection's challenge nonce.
        // A proof captured from an earlier session has a stale
        // nonce and is rejected, so it cannot be replayed.
        // Try the current key, then the grace key (a key rotated
        // out within the last day still proves a member who was
        // briefly offline — they are handed the new key next).
        val keys = listOfNotNull(keyHolder.get(), graceKey())
        for (key in keys) {
            try {
                val plain = CryptoUtils.decrypt(p[2], key)
                val parts = plain.split("\u0001")
                if (parts.size >= 3 && parts[0] == "HELLO-PROOF" &&
                    parts[1] == p[1] && parts[2] == challengeNonce) return true
            } catch (_: Exception) { }
        }
        return false
    }

    /** The key rotated out most recently, while it is still inside
     *  its grace window. Null once the window has passed. */
    private fun graceKey(): SecretKey? {
        val k = previousKey ?: return null
        return if (System.currentTimeMillis() < previousKeyUntil) k else null
    }

    /** Decrypt a ciphertext and report whose key opened it:
     *  the sender key named by the tag first, then every known
     *  sender key, then the group keys (current + grace) last.
     *  A null sender in the result means group-key-only —
     *  unauthenticated. Null result when nothing opens it. */
    private fun decryptAuth(cipher: String, tag: String? = null)
            : SenderKeys.Decrypted? {
        val keys = listOfNotNull(keyHolder.get(), graceKey())
        return SenderKeys.decryptAuth(cipher, tag, keys)
    }

    /** Decrypt a DM addressed to the host, verifying the
     *  sender: an "ID:..." tag means ECDH with the sender's
     *  identity key; otherwise the sender's epoch key must be
     *  the one that opened it. The plaintext must also claim
     *  that same sender. Anything else returns null. */
    private fun decryptDm(cipher: String, tag: String?,
                          sender: String): String? {
        if (tag != null && tag.startsWith("ID:")) {
            val plain = IdentityKeys.decryptDm(cipher, sender)
                ?: return null
            return if (Protocol.claimedSender(plain) == sender)
                plain else null
        }
        val dec = decryptAuth(cipher, tag) ?: return null
        if (dec.sender == null || dec.sender != sender) return null
        if (Protocol.claimedSender(dec.plain) != sender) return null
        return dec.plain
    }

    /** Announce my sender key to every client, once per epoch. */
    @Volatile private var lastAnnouncedSenderEpoch = -1
    fun announceSenderKey() {
        val gk = keyHolder.get() ?: return
        if (SenderKeys.myEpoch == lastAnnouncedSenderEpoch &&
            lastAnnouncedSenderEpoch > 0) return
        val line = SenderKeys.announceLine(gk) ?: return
        broadcastAll(line)
        // Only mark it announced after the broadcast was queued:
        // a failure above (e.g. a shut-down executor) must leave
        // the flag clear so the next announce retries.
        lastAnnouncedSenderEpoch = SenderKeys.myEpoch
    }

    /** Rotate the group key. Only the host calls this. A fresh
     *  random key is generated, the old key is kept as a grace
     *  key for AppConfig.REKEY_GRACE_MS, and the new key is
     *  broadcast to every connected client encrypted under the
     *  OLD key — so only current members can read it. Returns
     *  the new key (Base64) so the caller can persist it, or
     *  null if there is no key to rotate from. */
    fun rotateGroupKey(): String? {
        val oldKey = keyHolder.get() ?: return null
        val newKey = GroupKeyHolder.generate()
        previousKey = oldKey
        previousKeyUntil = System.currentTimeMillis() + AppConfig.REKEY_GRACE_MS
        keyHolder.set(newKey)
        val newB64 = Base64.encodeToString(newKey.encoded, Base64.NO_WRAP)
        val payload = try {
            CryptoUtils.encrypt(newB64, oldKey)
        } catch (_: Exception) {
            // The broadcast cannot go out: roll back and keep the old key.
            keyHolder.set(oldKey)
            previousKey = null
            previousKeyUntil = 0L
            return null
        }
        broadcastAll(Protocol.pack(Protocol.REKEY, payload))
        listener?.onStatus("Group key rotated — members offline now have a day to reconnect")
        listener?.onGroupKeyRotated(newB64)
        return newB64
    }

    private fun parsePlainToMessage(plain: String,
                                    conversation: String?)
            : PeerState.ChatMessage? {
        val parts = plain.split("\u0001")
        if (parts.isEmpty()) return null
        return when {
            parts[0] == Protocol.T_PHOTO && parts.size >= 6 -> {
                val ts  = parts[2].toLongOrNull() ?: System.currentTimeMillis()
                val ttl = parts[3].toLongOrNull() ?: 0L
                val exp = if (ttl > 0) ts + ttl else 0L
                PeerState.ChatMessage(parts[1], "[photo]", false, ts,
                    null, null, exp, parts[5], parts[4], conversation)
            }
            parts.size >= 7 -> {
                val ts  = parts[2].toLongOrNull() ?: System.currentTimeMillis()
                val ttl = parts[6].toLongOrNull() ?: 0L
                val exp = if (ttl > 0) ts + ttl else 0L
                val rs = parts[3].ifEmpty { null }
                val rb = parts[4].ifEmpty { null }
                PeerState.ChatMessage(parts[1], parts[5], false, ts,
                    rs, rb, exp, null, null, conversation)
            }
            parts.size == 6 -> {
                val ts = parts[2].toLongOrNull() ?: System.currentTimeMillis()
                val rs = parts[3].ifEmpty { null }
                val rb = parts[4].ifEmpty { null }
                PeerState.ChatMessage(parts[1], parts[5], false, ts,
                    rs, rb, 0L, null, null, conversation)
            }
            parts.size == 5 -> {
                val ts  = parts[2].toLongOrNull() ?: System.currentTimeMillis()
                val ttl = parts[4].toLongOrNull() ?: 0L
                val exp = if (ttl > 0) ts + ttl else 0L
                PeerState.ChatMessage(parts[1], parts[3], false, ts,
                    null, null, exp, null, null, conversation)
            }
            parts.size >= 4 -> {
                val ts = parts[2].toLongOrNull() ?: System.currentTimeMillis()
                PeerState.ChatMessage(parts[1], parts[3], false, ts,
                    null, null, 0L, null, null, conversation)
            }
            parts.size >= 3 ->
                PeerState.ChatMessage(parts[1], parts[2], false,
                    System.currentTimeMillis(),
                    null, null, 0L, null, null, conversation)
            else -> null
        }
    }

    private fun sweepStaleClients() {
        if (!running.get()) return
        val now = System.currentTimeMillis()
        val toDrop = ArrayList<String>()
        for (name in clients.keys) {
            val last = lastHeardFrom[name] ?: (now - CLIENT_IDLE_MS - 1)
            if (now - last > CLIENT_IDLE_MS) toDrop.add(name)
        }
        if (toDrop.isEmpty()) return
        for (name in toDrop) {
            val conn = clients.remove(name) ?: continue
            conn.forceClose()
            // Same cleanup as a clean disconnect — including
            // city clear/broadcast and onBackupsChanged, which
            // the sweep used to skip, leaving stale Relay Map
            // labels and backup lists behind.
            cleanupClientState(name, "$name timed out (no heartbeat)")
        }
        Log.i(TRACE, "MeshServer: dropped ${toDrop.size} stale " +
            "client(s), ${clients.size} remain")
    }

    private fun trimMsgSenders() {
        if (msgSenders.size <= MSGID_MAP_CAP) return
        // Evict the OLDEST entries by insertion time, so ACKs
        // and READ receipts keep routing for recent messages.
        // (The old code removed half the keys in map order,
        // which is arbitrary for a ConcurrentHashMap.)
        val oldest = msgSenderTimes.entries
            .sortedBy { it.value }
            .take(msgSenders.size / 2)
        for ((id, _) in oldest) {
            if (msgSenders.remove(id) != null) msgSenderTimes.remove(id)
        }
        // Drop any timestamps left over from entries removed
        // elsewhere, so the map cannot grow without bound.
        msgSenderTimes.keys.retainAll(msgSenders.keys)
    }

    private fun replayTo(conn: ClientConn) {
        // Queued on the client's one ordered queue, after the
        // sender keys and before any live broadcast enqueued
        // later — history can never overtake the keys, and a
        // live message can never overtake the replay.
        val hist = replica.snapshot()
        if (!conn.enqueueBlocking(Protocol.pack(
                Protocol.REPLAY_BEGIN, hist.size.toString()))) return
        for (h in hist) if (!conn.enqueueBlocking(h)) return
        conn.enqueueBlocking(Protocol.pack(Protocol.REPLAY_END,
            hist.size.toString()))
    }

    private fun rebroadcastCandidates() {
        if (!running.get()) return
        for ((n, t) in backups) {
            broadcastAll(Protocol.pack(Protocol.CANDIDATE, n, t))
        }
        broadcastAll(Protocol.pack(Protocol.PONG, myName))
    }

    private fun broadcastRoster() {
        val c = clients.size
        val b = backups.size
        broadcastAll(Protocol.pack(Protocol.ROSTER,
            c.toString(), MAX_CLIENTS.toString(),
            b.toString(), MAX_BACKUPS.toString()))
        listener?.onRoster(c, MAX_CLIENTS, b, MAX_BACKUPS)

        val names = ArrayList<String>()
        names.add(myName)
        for (n in clients.keys) if (n != myName) names.add(n)
        broadcastAll(Protocol.pack(Protocol.NAMES, names.joinToString(",")))
        listener?.onNames(names)
    }

    private fun broadcastExcept(skipName: String?, line: String) {
        for ((k, conn) in clients) {
            if (k == skipName) continue
            conn.enqueue(line)
        }
    }

    private fun broadcastAll(line: String) {
        for (conn in clients.values) conn.enqueue(line)
    }

    /** Host typing indicator, broadcast like a client's. The
     *  host previously never sent typing at all. */
    fun broadcastTyping() {
        broadcastAll(Protocol.pack(Protocol.TYPING, myName))
    }








    fun sendFromHost(wireLine: String) {
        val p = Protocol.unpack(wireLine)
        if (p.size >= 3 && p[0] == Protocol.MSG) {
            recordMsgSender(p[1], SENDER_HOST)
            trimMsgSenders()
        }
        replica.append(wireLine)
        broadcastAll(wireLine)
    }

    /** Try to open a sealed DM addressed to the host itself
     *  (Feature 2). The plaintext must name the peer whose
     *  key opened it. Returns true if it was for us. */
    private fun tryOpenSealedDm(msgId: String, hint: String,
                                cipher: String): Boolean {
        val peer = IdentityKeys.findSealedPeer(hint, msgId)
            ?: return false
        val plain = IdentityKeys.decryptSealed(peer, msgId, cipher, "DM")
            ?: return false
        val who = plain.split("\u0001").getOrNull(1)
        if (who != peer) return false
        val cm = parsePlainToMessage(plain, peer)
        if (cm != null) listener?.onMessage(cm, msgId)
        return true
    }

    /** Try to open a sealed call envelope addressed to the
     *  host itself (Feature 2). The inner caller must match
     *  the peer whose key opened the envelope. Returns true
     *  if it was for us and was dispatched. */
    private fun tryOpenCallSeal(hint: String, nonce: String,
                                cipher: String): Boolean {
        val peer = IdentityKeys.findSealedPeer(hint, nonce)
            ?: return false
        val inner = IdentityKeys.decryptSealed(peer, nonce, cipher, "CALL")
            ?: return false
        val parts = inner.split("\u0001")
        if (parts.size < 2 || parts[1] != peer) return false
        when (parts[0]) {
            Protocol.CALL_RING -> listener?.onCallRing(peer)
            Protocol.CALL_ACCEPT -> listener?.onCallAccept(peer)
            Protocol.CALL_DECLINE -> listener?.onCallDecline(peer)
            Protocol.CALL_END -> listener?.onCallEnd(peer)
            Protocol.CALL_AUDIO -> if (parts.size >= 4)
                listener?.onCallAudio(peer,
                    parts[2].toLongOrNull() ?: 0L, parts[3])
        }
        return true
    }

    /** Route one private-call line to its target: to the host's
     *  own listener when the host is the target, else to that
     *  client's writer. The line is forwarded verbatim (the
     *  sender field is already the authenticated HELLO name,
     *  rebuilt by the caller). Silent when the target is offline. */
    private fun routeCallLine(from: String, target: String, line: String) {
        val p = Protocol.unpack(line)
        if (p.isEmpty()) return
        if (target == myName) {
            when (p[0]) {
                Protocol.CALL_RING -> listener?.onCallRing(from)
                Protocol.CALL_ACCEPT -> listener?.onCallAccept(from)
                Protocol.CALL_DECLINE -> listener?.onCallDecline(from)
                Protocol.CALL_END -> listener?.onCallEnd(from)
                Protocol.CALL_AUDIO -> if (p.size >= 5)
                    listener?.onCallAudio(from,
                        p[3].toLongOrNull() ?: 0L, p[4])
            }
            return
        }
        clients[target]?.enqueue(line)
    }

    /** Host-side call signalling, sealed (Feature 2): the
     *  inner line names the host, encrypted with the shared
     *  key — broadcast to the whole room, only the target
     *  can open it. Nothing is sent when the peer's key is
     *  unknown (a reply always has it, because the ring
     *  arrived sealed). */
    /** Returns true only when the sealed signal was actually
     *  queued for a connected target. The caller must not
     *  commit call state (or show "Calling…") on false. */
    fun sendCallTo(target: String, verb: String): Boolean {
        if (target != myName && !clients.containsKey(target))
            return false
        val nonce = IdentityKeys.randomNonce()
        val sealed = IdentityKeys.encryptSealed(
            target, nonce, "$verb\u0001$myName", "CALL") ?: return false
        val (hint, cipher) = sealed
        broadcastAll(Protocol.pack(
            Protocol.CALL_SEAL, hint, nonce, cipher))
        return true
    }

    /** Host-side call audio, sealed the same way. When sealing
     *  fails the frame is dropped — there is no plaintext
     *  fallback, which would name the caller and the target. */
    fun sendCallAudioTo(target: String, seq: Long, audioB64: String) {
        val nonce = IdentityKeys.randomNonce()
        val sealed = IdentityKeys.encryptSealed(target, nonce,
            "CALL_AUDIO\u0001$myName\u0001$seq\u0001$audioB64", "CALL")
        if (sealed != null) {
            val (hint, cipher) = sealed
            broadcastAll(Protocol.pack(
                Protocol.CALL_SEAL, hint, nonce, cipher))
            return
        }
        // Sealing failed: drop the frame. There is no plaintext
        // fallback — a CALL_AUDIO line would name the caller and
        // the target and carry audio the host could decode.
    }

    /** Host-side DM (Feature 2): the plaintext is sealed
     *  with the recipient's identity key and broadcast as an
     *  opaque blob — no sender, no target on the wire, and
     *  nobody else can open it. The sealed line is kept in
     *  the replay store so an offline recipient gets it on
     *  reconnect. Returns false (and sends nothing) when the
     *  recipient's key is not known yet — the caller holds
     *  the DM and retries when the key arrives, instead of
     *  sending it in a form the room could read. */
    fun sendPrivateTo(target: String, msgId: String,
                      plain: String): Boolean {
        val sealed = IdentityKeys.encryptSealed(
            target, msgId, plain, "DM") ?: return false
        val (hint, cipher) = sealed
        recordMsgSender(msgId, SENDER_HOST)
        trimMsgSenders()
        val line = Protocol.pack(
            Protocol.DM, msgId, hint, cipher)
        replica.append(line)
        broadcastAll(line)
        return true
    }

    fun sendReadTo(clientName: String?, msgId: String?) {
        if (clientName.isNullOrEmpty() || msgId.isNullOrEmpty()) return
        clients[clientName]?.enqueue(
            Protocol.pack(Protocol.READ, msgId, myName))
    }

    fun announceLeaderGone(oldHost: String?) {
        broadcastAll(Protocol.pack(Protocol.LEADER_GONE, oldHost ?: ""))
    }

    fun getBackups(): List<String> = backups.keys.toList()
    fun getClientCount(): Int = clients.size
    fun getBackupCount(): Int = backups.size
    fun isFull(): Boolean = clients.size >= MAX_CLIENTS

    companion object {
        private const val TRACE = "MeshTrace"
        // 100 numbers only (00–99): the host is 1 number, plus
        // 99 clients = 100 people in the room. When the 100th
        // number is taken the room is full. Backups are a subset
        // of clients, so they cap at 99 too.
        const val MAX_CLIENTS = 99
        const val MAX_BACKUPS = 99
        // Total ghost numbers in the room, host included.
        const val MAX_NUMBERS = 100
        private const val SENDER_HOST = "_host"
        private const val CANDIDATE_REBROADCAST_MS = 15000L
        private const val CLIENT_SWEEP_MS = 30_000L
        // How long a client can be silent before the host drops it.
        // Was 90s; over Tor the client's 10s keepalive pings can
        // stall on a slow circuit, so a healthy client could be
        // dropped as "stale" and then had to rejoin from scratch.
        // 180s gives a slow circuit room to deliver a ping.
        private const val CLIENT_IDLE_MS = 180_000L
        private const val MSGID_MAP_CAP = 500
        private const val TYPING_MIN_INTERVAL_MS = 500L
        // Unauthenticated-connection bounds (see handleClient).
        private const val MAX_PRE_HELLO = 32
        private const val PRE_HELLO_TIMEOUT_MS = 60_000
        // Per-client write queue depth. 512 lines of headroom
        // means a client that stops reading is dropped instead
        // of buffering without bound; replay uses a blocking
        // enqueue so a deep history cannot overflow it.
        private const val CLIENT_QUEUE_CAP = 512
        private const val MAX_HELD_LEGACY_PER_TARGET = 100
        private const val MAX_HELD_LEGACY_TOTAL = 500
        private const val CALL_SEAL_CACHE_CAP = 512
        // Writer-thread poison pill for closeAfterDrain. An
        // identity-compared sentinel, never a real wire line.
        private val POISON = String(charArrayOf('\u0000'))
        // Ghost numbers (0.5.3): a number counts as live (and
        // therefore taken) if heard from within this window.
        private const val NAME_TAKEN_LIVE_MS = 30_000L
    }
}