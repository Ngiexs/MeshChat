package com.bitzlink

import android.content.Context
import android.util.Log
import java.io.InputStreamReader
import java.io.PrintWriter
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.SecretKey

class MeshNode(
    private val myName: String,
    private val keyHolder: GroupKeyHolder,
    private val ctx: Context,
    host: String?,
    private val port: Int,
    private val listener: Listener?,
    private val replica: Replica,
    private val heartbeat: Heartbeat?,
    private val election: ElectionCoordinator?,
    private val wantBackup: Boolean
) {

    interface Listener {
        fun onMessage(m: PeerState.ChatMessage, msgId: String? = null)
        fun onStatus(status: String?)
        fun onTyping(who: String)
        fun onRoster(clients: Int, maxClients: Int, backups: Int, maxBackups: Int)
        fun onNames(names: List<String>?)
        fun onAck(msgId: String, acker: String)
        fun onRead(msgId: String, reader: String)
        fun onReaction(sender: String, targetSig: String, emoji: String)
        fun onClearHistory()
        fun onSendFailed(msgId: String?, reason: String?)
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
        // Private calls (0.5.3+): a ring, an answer, a decline,
        // a hang-up, or an audio frame from `from`.
        fun onCallRing(from: String) {}
        fun onCallAccept(from: String) {}
        fun onCallDecline(from: String) {}
        fun onCallEnd(from: String) {}
        fun onCallAudio(from: String, seq: Long, audioB64: String) {}
        // Replay window: notifications are suppressed between
        // these, and legacy DMs are not rendered from replay.
        fun onReplayBegin() {}
        fun onReplayEnd() {}
    }

    private val host: String = host?.trim() ?: ""

    @Volatile private var socket: Socket? = null
    @Volatile private var out: PrintWriter? = null
    // Key rotation: the key rotated out most recently, kept so a
    // message encrypted just before the rotation still opens.
    @Volatile private var previousKey: SecretKey? = null
    @Volatile private var running = false
    @Volatile private var fatalError = false
    @Volatile private var leaderGone = false
    // Guards connectWithRetries so a delayed re-entry (after a
    // LEADER_GONE) can never run a second retry loop next to a
    // live one.
    @Volatile private var connectLoopRunning = false
    @Volatile private var backupRank = -1
    // True between REPLAY_BEGIN and REPLAY_END.
    @Volatile private var inReplay = false
    // GROUPKEY is accepted once per connection (see handle()).
    @Volatile private var groupKeyAccepted = false
    // Seen sealed-call nonces (hint:nonce), bounded, so a
    // captured CALL_SEAL cannot be replayed to re-ring or
    // kill a later call.
    private val seenCallSeals = LinkedHashSet<String>()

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
    private var keepaliveThread: Thread? = null
    private var keepaliveSocket: Socket? = null

    // Recreated in start(): stop() shuts them down, and execute() on
    // a shut-down executor throws RejectedExecutionException, which
    // used to crash the caller (including the UI thread).
    private var writeExecutor = newExecutor("mesh-node-write")
    private var sendExecutor = newExecutor("mesh-node-send")

    private val pending = OutboundQueue()
    private val pendingAcks = ConcurrentHashMap<String, String>()
    private val pendingAckTimes = ConcurrentHashMap<String, Long>()

    // Sealed DMs held because the recipient's identity key is
    // not known yet: msgId -> (target, resend action). Retried
    // when that peer's SENDER_KEY arrives; failed with a
    // "not sent" notice if the node stops first. In memory
    // only — a held DM never touches the wire in a form the
    // host could open.
    private val pendingDm =
        ConcurrentHashMap<String, Triple<String, () -> Unit, Long>>()

    /** Hold a sealed DM until the recipient's key arrives.
     *  Bounded and expiring: a DM held forever (key never
     *  arrives) fails honestly instead of leaking memory or
     *  sending hours later without the sender knowing. */
    private fun holdDm(msgId: String, target: String,
                       resend: () -> Unit) {
        val now = System.currentTimeMillis()
        val expired = pendingDm.filter {
            now - it.value.third > HELD_DM_MAX_AGE_MS }.keys
        for (id in expired) {
            pendingDm.remove(id)
            notifySendFailed(id, "Recipient's key not known")
        }
        if (pendingDm.size >= HELD_DM_CAP &&
            !pendingDm.containsKey(msgId)) {
            notifySendFailed(msgId, "Too many held messages")
            return
        }
        pendingDm[msgId] = Triple(target, resend, now)
    }

    /** Retry every DM held for this peer now that their
     *  identity key has arrived (called from the SENDER_KEY
     *  handler). Each resend re-checks the key; if it is
     *  somehow unknown again the DM is held once more. */
    fun retryPendingDmFor(target: String) {
        val due = ArrayList<() -> Unit>()
        val now = System.currentTimeMillis()
        for ((id, entry) in pendingDm) {
            if (now - entry.third > HELD_DM_MAX_AGE_MS) {
                if (pendingDm.remove(id) != null)
                    notifySendFailed(id, "Recipient's key not known")
            } else if (entry.first == target &&
                pendingDm.remove(id) != null) due.add(entry.second)
        }
        for (resend in due) {
            try { resend() } catch (_: Exception) {}
        }
    }

    // Cover traffic (Feature 6): PAD frames at a constant rate
    // so real messages are indistinguishable in size and timing
    // from silence. Default ON; the drawer toggle flips it.
    @Volatile var coverTrafficEnabled = true
    private var padThread: Thread? = null

    /** One PAD frame: same size as a real short message, random
     *  contents. Never queued, never stored, never acked. */
    fun sendPad() {
        safeExecute(writeExecutor) {
            out?.let { writeLine(it, Protocol.padLine()) }
        }
    }

    private fun startCoverTraffic() {
        if (padThread?.isAlive == true) return
        padThread = Thread({
            while (running) {
                try {
                    Thread.sleep(8000L +
                        (Math.random() * 4000L).toLong())
                } catch (_: InterruptedException) { return@Thread }
                if (!running) return@Thread
                if (coverTrafficEnabled) {
                    try { sendPad() } catch (_: Exception) {}
                }
            }
        }, "mesh-node-pad").also { it.isDaemon = true; it.start() }
    }

    private fun newExecutor(name: String) =
        Executors.newSingleThreadExecutor { r ->
            Thread(r, name).apply { isDaemon = true }
        }

    /** execute() that can never throw RejectedExecutionException. */
    private fun safeExecute(
        ex: java.util.concurrent.ExecutorService, block: () -> Unit) {
        if (!running) return
        try { ex.execute(block) }
        catch (_: java.util.concurrent.RejectedExecutionException) {}
        catch (_: Exception) {}
    }

    /** PrintWriter swallows IOExceptions — println/flush never
     *  throw, so every catch around them was dead code and sends
     *  were silently lost. checkError() is the only signal. */
    private fun writeLine(w: PrintWriter, line: String): Boolean {
        w.println(line)
        w.flush()
        return !w.checkError()
    }

    fun start() {
        if (running) return
        if (writeExecutor.isShutdown) writeExecutor = newExecutor("mesh-node-write")
        if (sendExecutor.isShutdown) sendExecutor = newExecutor("mesh-node-send")
        leaderGone = false
        if (host.isEmpty()) {
            Log.w(TRACE, "MeshNode: refusing to start, host is empty")
            listener?.onStatus("No host onion set — reopen the app " +
                "to reconnect")
            fatalError = true
            running = false
            return
        }
        if (keyHolder.get() == null) {
            // Without a group key we cannot prove membership to the
            // host, and the host must not hand us the group key.
            Log.w(TRACE, "MeshNode: refusing to start, no group key")
            listener?.onStatus("No group key — set a group passphrase first")
            fatalError = true
            running = false
            return
        }
        running = true
        listener?.onStatus("Connecting to ${shortHost(host)}…")
        Thread({ connectWithRetries() }, "mesh-node").also {
            it.isDaemon = true; it.start()
        }
    }

    private fun connectWithRetries() {
        if (connectLoopRunning) return
        connectLoopRunning = true
        try {
        var round = 0
        var backoff = BACKOFF_MIN_MS
        var handshakeFailures = 0

        while (running && !fatalError && !leaderGone) {
            round++
            listener?.onStatus("Connecting to ${shortHost(host)} (round $round)")
            Log.i(TRACE, "MeshNode: round $round target=$host:$port backoff=${backoff}ms")

            val winner = raceConnections()
            if (winner == null) {
                if (!running || fatalError) return
                listener?.onStatus("Retry in ${backoff / 1000}s…")
                try { Thread.sleep(backoff) }
                catch (_: InterruptedException) { return }
                backoff = (backoff * 2).coerceAtMost(BACKOFF_MAX_MS)
                continue
            }

            socket = winner
            try {
                winner.tcpNoDelay = true
                winner.keepAlive = true
                val w = PrintWriter(winner.getOutputStream(), true)
                out = w
                // One reader for the whole connection. The old code
                // created a new BufferedReader in awaitFirstLine()
                // AND another in continueReadLoop(): the first reader
                // could buffer (and then discard) replay / GROUPKEY /
                // ROSTER lines that arrived with the handshake reply,
                // so messages were silently lost on connect.
                // Bounded: a host (or impostor) streaming an
                // endless line hits the cap and is dropped,
                // not OOMed.
                val reader = BoundedLineReader(
                    InputStreamReader(winner.getInputStream(),
                        Charsets.UTF_8))
                // The server sends a fresh challenge nonce first.
                // Read it and echo it in the proof, so a captured
                // proof cannot be replayed. An older server sends
                // no challenge — then we fall back to the legacy
                // proof with no nonce.
                val challengeNonce = readChallenge(winner, reader)
                // Prove membership: encrypt a proof with the group key
                // so the host can verify us before sending the group
                // key / history. Without this, anyone who knew the
                // .onion address could HELLO and be handed the key.
                val proofKey = keyHolder.get()
                if (proofKey == null) {
                    fatalError = true
                    listener?.onStatus("No group key — cannot connect")
                    closeSocket()
                    return
                }
                val proofPlain = if (challengeNonce != null)
                    "HELLO-PROOF\u0001$myName\u0001$challengeNonce"
                else
                    "HELLO-PROOF\u0001$myName"
                val proof = try {
                    CryptoUtils.encrypt(proofPlain, proofKey)
                } catch (e: Exception) {
                    Log.w(TRACE, "MeshNode: proof encrypt failed: ${e.message}")
                    fatalError = true
                    listener?.onStatus("Could not prove membership")
                    closeSocket()
                    return
                }
                if (!writeLine(w, Protocol.pack(Protocol.HELLO, myName, proof))) {
                    closeSocket()
                    continue
                }
                // Announce my sender key synchronously, BEFORE
                // draining queued messages or resending un-ACKed
                // ones: receivers drop messages whose sender key
                // they do not know, so the key must land first.
                // Reset the announced flag every connection — a
                // new host (failover) has never seen my key even
                // if the old host had.
                lastAnnouncedSenderEpoch = -1
                groupKeyAccepted = false
                inReplay = false
                maybeAnnounceSenderKey(w)
                if (wantBackup) {
                    writeLine(w, Protocol.pack(Protocol.BACKUP_JOIN, myName))
                    election?.register(ElectionCoordinator.Candidate(
                        myName, System.currentTimeMillis()))
                }

                val drained = drainPending()
                resendPendingAcks(drained)

                listener?.onStatus("Handshaking with host…")
                val firstLine = awaitFirstLine(winner, reader)

                if (firstLine == null) {
                    handshakeFailures++
                    Log.w(TRACE,
                        "MeshNode: handshake timeout (#$handshakeFailures)")
                    if (handshakeFailures >= HANDSHAKE_FAILURE_LIMIT) {
                        listener?.onStatus(
                            "Can't reach host. Check that the host device " +
                            "is online and Tor has finished bootstrapping there.")
                    }
                    closeSocket()
                    if (!running || fatalError) return
                    backoff = (backoff * 2).coerceAtMost(BACKOFF_MAX_MS)
                    listener?.onStatus("Retry in ${backoff / 1000}s…")
                    try { Thread.sleep(backoff) }
                    catch (_: InterruptedException) { return }
                    continue
                }

                handshakeFailures = 0
                backoff = BACKOFF_MIN_MS
                heartbeat?.setCurrentHost(host)
                heartbeat?.recordSeen(host)

                listener?.onStatus(
                    "Connected${TorBridges.statusSuffix(ctx)}")
                Log.i(TRACE,
                    "MeshNode: handshake OK first=${firstLine.take(60)}")

                handle(firstLine)
                if (fatalError) return

                startKeepalive()
                startCoverTraffic()
                continueReadLoop(reader)
            } catch (e: Exception) {
                Log.w(TRACE, "MeshNode post-connect: ${e.message}")
            }
            closeSocket()
            if (!running || fatalError) return
            listener?.onStatus("Reconnecting…")
        }
        } finally {
            connectLoopRunning = false
        }
    }

    private fun drainPending(): Set<String> {
        val lines = pending.drain()
        if (lines.isEmpty()) return emptySet()
        val w = out
        if (w == null) {
            for (l in lines) pending.enqueue(l)
            return emptySet()
        }
        Log.i(TRACE, "MeshNode: draining ${lines.size} queued line(s)")
        val sent = HashSet<String>()
        for (l in lines) {
            if (writeLine(w, l)) sent.add(l)
            else pending.enqueue(l)
        }
        return sent
    }

    private fun awaitFirstLine(s: Socket, reader: BoundedLineReader): String? {
        try { s.soTimeout = HANDSHAKE_TIMEOUT_MS }
        catch (e: Exception) {
            Log.w(TRACE,
                "MeshNode: could not set handshake timeout: ${e.message}")
        }
        return try {
            reader.readLine()
        } catch (_: SocketTimeoutException) {
            null
        } finally {
            try { s.soTimeout = 0 } catch (_: Exception) {}
        }
    }

    private fun continueReadLoop(reader: BoundedLineReader) {
        try {
            var line = reader.readLine()
            while (running && line != null) {
                heartbeat?.recordSeen(host)
                handle(line)
                if (fatalError) return
                line = reader.readLine()
            }
        } catch (e: Exception) {
            Log.w(TRACE, "MeshNode readLoop ended: ${e.message}")
        }
    }

    private fun resendPendingAcks(alreadySent: Set<String> = emptySet()) {
        if (pendingAcks.isEmpty()) return
        val w = out ?: return
        // Drop ACKs older than 5 min: without expiry a dead host
        // makes this re-send the entire history on every reconnect.
        val now = System.currentTimeMillis()
        val stale = pendingAckTimes.filter { now - it.value > ACK_MAX_AGE_MS }.keys
        for (id in stale) { pendingAcks.remove(id); pendingAckTimes.remove(id) }
        val toSend = pendingAcks.values.filter { it !in alreadySent }
        if (toSend.isEmpty()) return
        Log.i(TRACE, "MeshNode: resending ${toSend.size} un-ACKed message" +
            (if (toSend.size == 1) "" else "s"))
        for (line in toSend) {
            if (!writeLine(w, line)) {
                Log.w(TRACE, "MeshNode: resend failed")
                return
            }
        }
    }

    private fun trackAck(msgId: String?, line: String) {
        if (msgId == null) return
        if (pendingAcks.size >= ACK_MAX_ENTRIES) {
            val oldest = pendingAckTimes.minByOrNull { it.value }?.key
            if (oldest != null) { pendingAcks.remove(oldest); pendingAckTimes.remove(oldest) }
        }
        pendingAcks[msgId] = line
        pendingAckTimes[msgId] = System.currentTimeMillis()
    }

    private fun clearAck(msgId: String) {
        pendingAcks.remove(msgId)
        pendingAckTimes.remove(msgId)
    }

    private fun raceConnections(): Socket? {
        var socksPort = TorManager.get(ctx).getSocksPort()
        if (socksPort <= 0) socksPort = TorManager.DEFAULT_SOCKS_PORT
        val fPort = socksPort

        val pool = Executors.newFixedThreadPool(ATTEMPTS_PER_ROUND)
        val futures = ArrayList<java.util.concurrent.Future<Socket>>()
        val claimed = AtomicBoolean(false)

        for (i in 0 until ATTEMPTS_PER_ROUND) {
            val idx = i
            futures.add(pool.submit(Callable {
                var s: Socket? = null
                try {
                    val proxy = Proxy(Proxy.Type.SOCKS,
                        InetSocketAddress("127.0.0.1", fPort))
                    s = Socket(proxy)
                    s.tcpNoDelay = true
                    s.keepAlive = true
                    s.connect(InetSocketAddress.createUnresolved(host, port),
                        ATTEMPT_TIMEOUT_MS)
                    if (!claimed.compareAndSet(false, true)) {
                        try { s.close() } catch (_: Exception) {}
                        return@Callable null
                    }
                    s
                } catch (e: Exception) {
                    try { s?.close() } catch (_: Exception) {}
                    if (idx == 0) {
                        Log.i(TRACE, "MeshNode: attempt failed: " +
                            "${e.javaClass.simpleName} ${e.message}")
                    }
                    null
                }
            }))
        }

        var winner: Socket? = null
        try {
            for (f in futures) {
                if (!running) { for (g in futures) g.cancel(true); return null }
                try {
                    val s = f.get((ATTEMPT_TIMEOUT_MS + 1500).toLong(),
                        TimeUnit.MILLISECONDS)
                    if (s != null && winner == null) winner = s
                } catch (_: Exception) {}
            }
        } finally {
            pool.shutdownNow()
        }
        return winner
    }

    private fun startKeepalive() {
        val s = socket ?: return
        if (keepaliveThread?.isAlive == true && keepaliveSocket === s) return
        keepaliveSocket = s
        keepaliveThread = Thread({
            while (running && socket === s && !s.isClosed) {
                try {
                    out?.let { if (!writeLine(it, Protocol.pack(Protocol.PING, myName))) return@Thread }
                } catch (_: Exception) {}
                try { Thread.sleep(10000) }
                catch (_: InterruptedException) { return@Thread }
            }
        }, "mesh-node-keepalive").also { it.isDaemon = true; it.start() }
    }

    private fun shortHost(h: String?): String {
        if (h == null) return "?"
        return if (h.length > 16) h.substring(0, 12) + "…" else h
    }

    fun sendPing() {
        safeExecute(writeExecutor) {
            out?.let { writeLine(it, Protocol.pack(Protocol.PING, myName)) }
        }
    }

    fun sendRead(msgId: String?) {
        if (msgId.isNullOrEmpty()) return
        safeExecute(writeExecutor) {
            out?.let { writeLine(it, Protocol.pack(Protocol.READ, msgId, myName)) }
        }
    }

    /** Decrypt a ciphertext and report whose key opened it:
     *  the sender key named by the tag first, then every known
     *  sender key, then the group keys last. A null sender in
     *  the result means group-key-only — unauthenticated, and
     *  the caller must drop the line. */
    private fun decryptAuth(cipher: String, tag: String? = null)
            : SenderKeys.Decrypted? {
        val keys = listOfNotNull(keyHolder.get(), previousKey)
        return SenderKeys.decryptAuth(cipher, tag, keys)
    }

    /** Decrypt a legacy DM, verifying the sender: an "ID:..."
     *  tag means ECDH with the sender's identity key; otherwise
     *  the sender's epoch key must be the one that opened it.
     *  The plaintext must also claim that same sender. */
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

    @Volatile private var lastAnnouncedSenderEpoch = -1

    /** Send my SENDER_KEY announcement on this writer, but only
     *  once per epoch. Called from the send thread, before the
     *  first message of a new epoch, so receivers have the key
     *  before they need it. */
    private fun maybeAnnounceSenderKey(w: PrintWriter) {
        if (SenderKeys.myEpoch == lastAnnouncedSenderEpoch &&
            lastAnnouncedSenderEpoch > 0) return
        val gk = keyHolder.get() ?: return
        val line = SenderKeys.announceLine(gk) ?: return
        // Only mark it announced after a successful write, so
        // a failed first write is retried instead of waiting
        // for the next epoch rotation.
        if (writeLine(w, line))
            lastAnnouncedSenderEpoch = SenderKeys.myEpoch
    }

    /** Announce my sender key on connect (after HELLO). */
    fun announceSenderKey() {
        safeExecute(writeExecutor) {
            out?.let { maybeAnnounceSenderKey(it) }
        }
    }

    /** Read the server's CHALLENGE line, if it sends one. Waits at
     *  most CHALLENGE_TIMEOUT_MS; returns the nonce, or null when
     *  the server is an older build that sends no challenge (the
     *  caller then sends a legacy proof). Uses the connection's
     *  single reader so no bytes are lost. */
    private fun readChallenge(s: Socket, reader: BoundedLineReader): String? {
        try { s.soTimeout = AppConfig.CHALLENGE_TIMEOUT_MS.toInt() }
        catch (_: Exception) { }
        return try {
            val line = reader.readLine() ?: return null
            val p = Protocol.unpack(line)
            if (p.isNotEmpty() && p[0] == Protocol.CHALLENGE && p.size >= 2) p[1] else null
        } catch (_: Exception) {
            null
        } finally {
            try { s.soTimeout = 0 } catch (_: Exception) { }
        }
    }

    private fun handle(line: String) {
        try {
            val p = Protocol.unpack(line)
            if (p.isEmpty()) return
            when (p[0]) {
                Protocol.GROUPKEY -> {
                    // Accepted once per connection, and only
                    // when it decodes to a real 32-byte key:
                    // a mid-session GROUPKEY must not replace
                    // (and persist) my group key, and a garbage
                    // value must never be stored. Rotation uses
                    // REKEY, encrypted under the old key.
                    if (!groupKeyAccepted && p.size >= 2 &&
                        p[1].isNotEmpty()) {
                        val tmp = GroupKeyHolder(null)
                        tmp.setFromBase64(p[1])
                        if (!tmp.hasKey()) {
                            Log.w(TRACE,
                                "MeshNode: ignoring invalid GROUPKEY")
                        } else {
                        groupKeyAccepted = true
                        keyHolder.set(tmp.get())
                        SessionStore(ctx).setGroupKey(p[1])
                        // A key handed to us by the host is a random
                        // key, not a PBKDF2 derivation — mark it
                        // current so the KDF migration never
                        // discards it and re-derives the old key.
                        SessionStore(ctx).setKdfVersion(AppConfig.KDF_VERSION)
                        listener?.onStatus("Group key received")
                        }
                    }
                }
                Protocol.REKEY -> {
                    // The host rotated the group key. The new key
                    // arrives encrypted under the OLD key, so only
                    // current members can read it. Keep the old key
                    // as a grace key for messages already in flight,
                    // then swap to the new one and persist it.
                    if (p.size >= 2 && p[1].isNotEmpty()) {
                        val oldKey = keyHolder.get()
                        if (oldKey != null) {
                            try {
                                val newB64 = CryptoUtils.decrypt(p[1], oldKey)
                                val tmp = GroupKeyHolder(null)
                                tmp.setFromBase64(newB64)
                                if (tmp.hasKey()) {
                                    previousKey = oldKey
                                    keyHolder.set(tmp.get())
                                    SessionStore(ctx).setGroupKey(newB64)
                                    SessionStore(ctx).setKdfVersion(AppConfig.KDF_VERSION)
                                    listener?.onStatus("Group key rotated")
                                    listener?.onGroupKeyRotated(newB64)
                                }
                            } catch (_: Exception) {
                                Log.w(TRACE, "MeshNode: REKEY decrypt failed")
                            }
                        }
                    }
                }
                Protocol.MSG -> {
                    if (p.size < 2) return
                    val msgId = if (p.size >= 3) p[1] else null
                    val cipher = if (p.size >= 3) p[2] else p[1]
                    // Sealed group messages (Feature 2): no sender
                    // tag on the wire any more — an old tagged line
                    // still in flight is decrypted by trial, and
                    // the tag is never trusted for anything. The
                    // sender comes from inside the payload.

                    if (msgId != null && replica.hasSeen(msgId)) {
                        sendAck(msgId)
                        return
                    }
                    // Authenticate before storing or rendering:
                    // the key that opened the line must belong
                    // to the sender the plaintext claims. A
                    // group-key-only line is unauthenticated
                    // (anyone with the app could write it as any
                    // ghost) and is dropped — not appended (so
                    // garbage cannot evict real history), not
                    // ACKed, and its msgId is NOT marked seen,
                    // so the real sender's resend still lands
                    // once their key is known here.
                    val dec = decryptAuth(cipher, null)
                    val claimed = dec?.let {
                        Protocol.claimedSender(it.plain) }
                    if (dec == null || dec.sender == null ||
                        claimed == null || dec.sender != claimed) {
                        Log.w(TRACE,
                            "MeshNode: dropping unauthenticated MSG")
                        return
                    }
                    if (!replica.contains(line)) replica.append(line)
                    parsePlainAndDispatch(dec.plain, null, msgId)
                    if (msgId != null) { replica.markSeen(msgId); sendAck(msgId) }
                }
                Protocol.DM -> {
                    if (p.size < 4) return
                    val msgId = p[1]
                    // Sealed DM (Feature 2): DM<msgId><hint>
                    // <cipher>. No sender, no target on the wire —
                    // the host broadcast it to the whole room and
                    // only the intended recipient can match the
                    // hint (HMAC over our shared key and the msg
                    // id) and open it. Everyone else drops it
                    // silently — but still acks it, so the host
                    // cannot tell who the recipient is. Not for
                    // me = no mark-seen.
                    if (Protocol.isSealedHint(p[2])) {
                        if (replica.hasSeen(msgId)) { sendSealedAck(msgId); return }
                        // Keep the blob in the local history, so a
                        // DM survives rotation/reload like a group
                        // message does (it is opened on demand).
                        if (!replica.contains(line)) replica.append(line)
                        // Every client acks every sealed blob — the
                        // host sees acks from the whole room and
                        // cannot tell which one is the recipient.
                        // (Only the recipient can open it; the ack
                        // is a broadcast receipt, not delivery.)
                        val peer = IdentityKeys.findSealedPeer(p[2], msgId)
                        if (peer == null) { sendSealedAck(msgId); return }
                        val plain = IdentityKeys.decryptSealed(
                            peer, msgId, p[3], "DM")
                        if (plain == null) { sendSealedAck(msgId); return }
                        // The envelope authenticates the sender:
                        // the plaintext must name the same ghost
                        // whose key opened it, or it is a spoof.
                        val who = plain.split("\u0001").getOrNull(1)
                        if (who != peer) { sendSealedAck(msgId); return }
                        parsePlainAndDispatch(plain, peer, msgId)
                        replica.markSeen(msgId)
                        sendSealedAck(msgId)
                        return
                    }
                    // Legacy DM (old builds): DM<msgId><target>
                    // <cipher>[<tag>]. Still understood, so an old
                    // phone can DM a new one — its sender/target
                    // are visible on the wire, as before.
                    val sender = p[2]
                    val cipher = p[3]
                    val tag = if (p.size >= 5) p[4] else null

                    // Legacy DMs are never rendered from replay:
                    // the forwarded form names the sender, not
                    // the addressee, so a replayed legacy DM
                    // cannot be verified as mine — rendering it
                    // would show other people's DMs to every
                    // late joiner. (The host now holds legacy
                    // DMs per-target and delivers them live,
                    // after REPLAY_END.)
                    if (inReplay) return
                    if (replica.hasSeen(msgId)) { sendAck(msgId); return }

                    val plain = decryptDm(cipher, tag, sender)
                    if (plain == null) {
                        Log.w(TRACE, "MeshNode: DM decrypt failed, dropping")
                        return
                    }
                    // Keep the DM in the local history, like a
                    // group message, so it survives rotation.
                    // Only after it authenticated, so garbage
                    // cannot evict real history.
                    if (!replica.contains(line)) replica.append(line)
                    parsePlainAndDispatch(plain, sender, msgId)
                    replica.markSeen(msgId)
                    sendAck(msgId)
                }
                Protocol.SENDER_KEY -> {
                    if (p.size >= 4) {
                        val epoch = p[2].toIntOrNull() ?: 0
                        val keys = listOfNotNull(
                            keyHolder.get(), previousKey)
                        SenderKeys.recordPeer(p[1], epoch, p[3], keys)
                        if (p.size >= 5 && IdentityKeys.recordPeer(p[1], p[4])) {
                            SenderKeys.recordIdentityPub(p[1], p[4])
                            // A peer's identity key just arrived:
                            // any sealed DM held for them can go
                            // out now.
                            retryPendingDmFor(p[1])
                        }
                    }
                }
                Protocol.CALL_SEAL -> {
                    // Sealed call envelope (Feature 2): the host
                    // broadcast it to the room; only the intended
                    // peer can match the hint and open it. The
                    // inner line names the caller — it must match
                    // the peer whose key opened the envelope, or
                    // it is a spoof. Never stored, never acked.
                    if (p.size >= 4) {
                        // Replay guard: a captured blob re-sent
                        // later must not re-ring or kill a call.
                        if (!markCallSealSeen(p[1] + ":" + p[2])) return
                        val peer = IdentityKeys.findSealedPeer(p[1], p[2])
                            ?: return
                        val inner = IdentityKeys.decryptSealed(
                            peer, p[2], p[3], "CALL") ?: return
                        val parts = inner.split("\u0001")
                        if (parts.size < 2 || parts[1] != peer) return
                        when (parts[0]) {
                            Protocol.CALL_RING -> listener?.onCallRing(peer)
                            Protocol.CALL_ACCEPT -> listener?.onCallAccept(peer)
                            Protocol.CALL_DECLINE -> listener?.onCallDecline(peer)
                            Protocol.CALL_END -> listener?.onCallEnd(peer)
                            Protocol.CALL_AUDIO -> if (parts.size >= 4)
                                listener?.onCallAudio(peer,
                                    parts[2].toLongOrNull() ?: 0L, parts[3])
                        }
                    }
                }
                Protocol.CALL_RING, Protocol.CALL_ACCEPT,
                Protocol.CALL_DECLINE, Protocol.CALL_END -> {
                    // Legacy call signalling (old builds): plaintext
                    // from/to, routed by the host to me only.
                    // Never stored, never acked.
                    if (p.size >= 3) {
                        when (p[0]) {
                            Protocol.CALL_RING -> listener?.onCallRing(p[1])
                            Protocol.CALL_ACCEPT -> listener?.onCallAccept(p[1])
                            Protocol.CALL_DECLINE -> listener?.onCallDecline(p[1])
                            Protocol.CALL_END -> listener?.onCallEnd(p[1])
                        }
                    }
                }
                Protocol.CALL_AUDIO -> {
                    // Legacy call audio (old builds), for me only.
                    if (p.size >= 5)
                        listener?.onCallAudio(p[1],
                            p[3].toLongOrNull() ?: 0L, p[4])
                }
                // Cover traffic (Feature 6): dummy frames, dropped
                // silently — never stored, replayed, acked or shown.
                Protocol.PAD -> {}
                Protocol.TYPING -> {
                    if (p.size >= 2 && p[1].isNotEmpty())
                        listener?.onTyping(p[1])
                }
                Protocol.ACK -> {
                    if (p.size >= 3) {
                        clearAck(p[1])
                        listener?.onAck(p[1], p[2])
                    } else if (p.size >= 2) {
                        clearAck(p[1])
                        listener?.onAck(p[1], "_host")
                    }
                }
                Protocol.READ -> {
                    if (p.size >= 3) listener?.onRead(p[1], p[2])
                }
                Protocol.PONG -> {}
                Protocol.NAMES -> {
                    if (p.size >= 2) {
                        val names = p[1].split(",").filter { it.isNotEmpty() }
                        listener?.onNames(names)
                    }
                }
                Protocol.CITY -> {
                    // Host + backups only: any CITY the host relays
                    // is, by the server's check, a host/backup city.
                    // Old builds ignore this verb entirely.
                    if (p.size >= 3) {
                        val city = CityLabel.sanitize(p[2])
                        if (city != null &&
                            CityLabel.isMajorCityLabel(city)) {
                            listener?.onCity(p[1], city)
                        } else if (p[2].isEmpty()) {
                            listener?.onCity(p[1], "")
                        }
                    }
                }
                Protocol.LEADER_GONE -> {
                    heartbeat?.forceDead()
                    leaderGone = true
                    listener?.onStatus("Host is gone — waiting for a backup to take over")
                    closeSocket()
                    // The host left gracefully and a backup is about
                    // to take over on the SAME onion. Do not stay
                    // dead: give the winner time to publish, then
                    // re-enter the retry loop so we reconnect to it.
                    // (A force-stopped host sends no LEADER_GONE,
                    // so that path already retries on its own.)
                    // The winner's own node was stopped by the
                    // promotion, so its `running` is false and this
                    // restart is skipped there.
                    Thread({
                        try { Thread.sleep(10_000) }
                        catch (_: Exception) {}
                        if (running && !fatalError && leaderGone) {
                            leaderGone = false
                            connectWithRetries()
                        }
                    }, "mesh-node-rejoin").also {
                        it.isDaemon = true; it.start()
                    }
                }
                Protocol.FULL -> {
                    fatalError = true
                    running = false
                    listener?.onStatus("We're full — all 100 " +
                        "numbers are taken. Try again later.")
                    closeSocket()
                }
                Protocol.NAME_TAKEN -> {
                    // Ghost numbers (0.5.3): this number is already
                    // live on another connection. Fatal, like FULL:
                    // stop retrying and tell the user to pick another.
                    fatalError = true
                    running = false
                    listener?.onStatus(
                        "That number is already taken — pick another one")
                    closeSocket()
                }
                Protocol.BACKUP_FULL -> {
                    val info = if (p.size >= 2) p[1] else "?"
                    listener?.onStatus("Backup slots full ($info)")
                }
                Protocol.BACKUP_RANK -> {
                    if (p.size >= 3) {
                        backupRank = p[1].toIntOrNull() ?: -1
                        val joinedAt = p[2].toLongOrNull()
                        if (joinedAt != null) {
                            election?.register(ElectionCoordinator.Candidate(
                                myName, joinedAt))
                        }
                    }
                }
                Protocol.CANDIDATE -> {
                    if (p.size >= 3) {
                        val joinedAt = p[2].toLongOrNull()
                        if (joinedAt != null) {
                            election?.register(ElectionCoordinator.Candidate(
                                p[1], joinedAt))
                        }
                    }
                }
                Protocol.REPLAY_BEGIN -> {
                    inReplay = true
                    listener?.onReplayBegin()
                    listener?.onClearHistory()
                }
                Protocol.REPLAY_END -> {
                    inReplay = false
                    listener?.onReplayEnd()
                }
                Protocol.ROSTER -> {
                    if (p.size >= 5) {
                        val c  = p[1].toIntOrNull() ?: 0
                        val mc = p[2].toIntOrNull() ?: 0
                        val b  = p[3].toIntOrNull() ?: 0
                        val mb = p[4].toIntOrNull() ?: 0
                        listener?.onRoster(c, mc, b, mb)
                    }
                }
                else -> {
                    // Unknown verb (e.g. a future verb, or PAD on
                    // an old build): ignore it outright. A parser
                    // that crashes or acts on verbs it does not
                    // know is a remote-input bug waiting to happen.
                }
            }
        } catch (e: Exception) {
            Log.w(TRACE, "MeshNode handle failed: ${e.message}")
        }
    }

    private fun parsePlainAndDispatch(plain: String,
                                      conversation: String?,
                                      msgId: String? = null) {
        // Defensive: strip the PAD marker here too, so a
        // padded plaintext arriving via a path that bypasses
        // decryptAuth (e.g. a sealed DM) can never shift
        // the field positions below. Idempotent.
        val parts = SenderKeys.unpadPlain(plain).split("\u0001")

        if (parts.isNotEmpty() &&
            parts[0] == Protocol.T_REACT && parts.size >= 4) {
            listener?.onReaction(parts[1], parts[2], parts[3])
            return
        }

        // Posts feed: a post is not a chat message — route it to the
        // feed, not to the chat bubbles. Same for comments and for
        // un-likes (UNREACT removes a like).
        if (parts.isNotEmpty() &&
            parts[0] == Protocol.T_POST && parts.size >= 5) {
            // Optional photo fields (0.5.0): parts[5] = mime,
            // parts[6] = base64 JPEG. Missing / absurd payloads are
            // treated as "no photo", never a crash.
            val mime = parts.getOrNull(5)?.takeIf { it.isNotEmpty() }
            val b64 = parts.getOrNull(6)?.takeIf {
                it.isNotEmpty() && it.length <= 4_000_000 }
            listener?.onPost(parts[2], parts[1],
                parts[3].toLongOrNull() ?: System.currentTimeMillis(),
                parts[4], mime, b64)
            return
        }
        if (parts.isNotEmpty() &&
            parts[0] == Protocol.T_COMMENT && parts.size >= 6) {
            listener?.onPostComment(parts[4], parts[1],
                parts[3].toLongOrNull() ?: System.currentTimeMillis(),
                parts[5], parts[2])
            return
        }
        if (parts.isNotEmpty() &&
            parts[0] == Protocol.T_UNREACT && parts.size >= 4) {
            listener?.onReactionRemoved(parts[1], parts[2], parts[3])
            return
        }

        // Polls (0.5.3+): 2-part plaintext — type + one
        // \u0002-joined payload. Old builds drop any plaintext
        // with fewer than 3 parts, so a poll never shows up as a
        // stray chat message there.
        if (parts.isNotEmpty() &&
            parts[0] == Protocol.T_POLL && parts.size >= 2) {
            val f = parts[1].split("\u0002")
            if (f.size >= 6) {
                listener?.onPoll(f[1], f[0],
                    f[2].toLongOrNull() ?: System.currentTimeMillis(),
                    f[3], f[4], f[5])
            }
            return
        }
        if (parts.isNotEmpty() &&
            parts[0] == Protocol.T_VOTE && parts.size >= 2) {
            val f = parts[1].split("\u0002")
            if (f.size >= 3) {
                listener?.onVote(f[0], f[1], f[2].toIntOrNull() ?: 0)
            }
            return
        }

        val cm: PeerState.ChatMessage? = when {
            parts[0] == Protocol.T_PHOTO && parts.size >= 6 -> {
                val ts  = parts[2].toLongOrNull() ?: System.currentTimeMillis()
                val ttl = parts[3].toLongOrNull() ?: 0L
                val exp = if (ttl > 0) ts + ttl else 0L
                PeerState.ChatMessage(parts[1], "[photo]",
                    myName == parts[1], ts, null, null, exp,
                    parts[5], parts[4], conversation)
            }
            parts.size >= 7 -> {
                val ts  = parts[2].toLongOrNull() ?: System.currentTimeMillis()
                val ttl = parts[6].toLongOrNull() ?: 0L
                val exp = if (ttl > 0) ts + ttl else 0L
                val rs = parts[3].ifEmpty { null }
                val rb = parts[4].ifEmpty { null }
                PeerState.ChatMessage(parts[1], parts[5],
                    myName == parts[1], ts, rs, rb, exp, null, null,
                    conversation)
            }
            parts.size == 6 -> {
                val ts = parts[2].toLongOrNull() ?: System.currentTimeMillis()
                val rs = parts[3].ifEmpty { null }
                val rb = parts[4].ifEmpty { null }
                PeerState.ChatMessage(parts[1], parts[5],
                    myName == parts[1], ts, rs, rb, 0L, null, null,
                    conversation)
            }
            parts.size == 5 -> {
                val ts  = parts[2].toLongOrNull() ?: System.currentTimeMillis()
                val ttl = parts[4].toLongOrNull() ?: 0L
                val exp = if (ttl > 0) ts + ttl else 0L
                PeerState.ChatMessage(parts[1], parts[3],
                    myName == parts[1], ts, null, null, exp, null, null,
                    conversation)
            }
            parts.size >= 4 -> {
                val ts = parts[2].toLongOrNull() ?: System.currentTimeMillis()
                PeerState.ChatMessage(parts[1], parts[3],
                    myName == parts[1], ts, null, null, 0L, null, null,
                    conversation)
            }
            parts.size >= 3 -> PeerState.ChatMessage(parts[1], parts[2],
                myName == parts[1], System.currentTimeMillis(),
                null, null, 0L, null, null, conversation)
            else -> null
        }
        if (cm != null) listener?.onMessage(cm, msgId)
    }

    private fun sendAck(msgId: String) {
        safeExecute(writeExecutor) {
            out?.let { writeLine(it, Protocol.pack(Protocol.ACK, msgId, myName)) }
        }
    }

    // Sealed-blob ACKs are rate-limited: every client ACKs
    // every sealed blob (to hide the recipient), so without a
    // cap one sender could make the whole room ACK at line
    // rate. Excess ACKs are dropped — the host already ACKs
    // the sender, so nothing depends on mine arriving.
    private val sealedAckTimes = ArrayDeque<Long>()
    private fun sendSealedAck(msgId: String) {
        val now = System.currentTimeMillis()
        synchronized(sealedAckTimes) {
            while (sealedAckTimes.isNotEmpty() &&
                now - sealedAckTimes.first() > 1000L)
                sealedAckTimes.removeFirst()
            if (sealedAckTimes.size >= SEALED_ACK_PER_SEC) return
            sealedAckTimes.addLast(now)
        }
        sendAck(msgId)
    }

    fun getBackupRank(): Int = backupRank
    fun isFatalError(): Boolean = fatalError

    @JvmOverloads
    fun sendChat(text: String, msgId: String?,
                 replySender: String? = null, replyBody: String? = null,
                 ttlMs: Long = 0L, tsMs: Long = 0L) {
        safeExecute(sendExecutor) {
            try {
                val ts = if (tsMs > 0) tsMs else System.currentTimeMillis()
                val safeBody = text.replace('\u0001', ' ')
                val safeReplyBody = replyBody?.replace('\u0001', ' ') ?: ""
                val plain = if (replySender != null) {
                    "MSG\u0001$myName\u0001$ts\u0001$replySender" +
                        "\u0001$safeReplyBody\u0001$safeBody\u0001$ttlMs"
                } else {
                    "MSG\u0001$myName\u0001$ts\u0001$safeBody\u0001$ttlMs"
                }
                val k = keyHolder.get()
                if (k == null) {
                    notifySendFailed(msgId, "No group key yet")
                    return@safeExecute
                }
                // Sealed group messages: no sender tag on the
                // wire. The sender is inside the encrypted
                // payload; the receiver trial-decrypts with
                // known sender keys and requires the key owner
                // to match the claimed sender. The wire line is
                // just MSG<msgId><cipher> — opaque.
                val (cipher, _) = if (msgId != null)
                    SenderKeys.encryptPlain(plain, k)
                else Pair(CryptoUtils.encrypt(plain, k), "")
                val line = if (msgId != null) {
                    Protocol.pack(Protocol.MSG, msgId, cipher)
                } else Protocol.pack(Protocol.MSG, cipher)
                replica.append(line)
                trackAck(msgId, line)

                val w = out
                if (w == null) { pending.enqueue(line); return@safeExecute }
                maybeAnnounceSenderKey(w)
                if (!writeLine(w, line)) {
                    pending.enqueue(line)
                    notifySendFailed(msgId, "Connection lost")
                }
            } catch (e: Exception) {
                Log.e(TRACE, "MeshNode send failed", e)
                notifySendFailed(msgId, e.message)
            }
        }
    }

    @JvmOverloads
    fun sendPrivate(target: String, text: String, msgId: String,
                    replySender: String? = null, replyBody: String? = null,
                    ttlMs: Long = 0L, tsMs: Long = 0L) {
        if (target.isEmpty()) return
        safeExecute(sendExecutor) {
            try {
                val ts = if (tsMs > 0) tsMs else System.currentTimeMillis()
                val safeBody = text.replace('\u0001', ' ')
                val safeReplyBody = replyBody?.replace('\u0001', ' ') ?: ""
                val plain = if (replySender != null) {
                    "MSG\u0001$myName\u0001$ts\u0001$replySender" +
                        "\u0001$safeReplyBody\u0001$safeBody\u0001$ttlMs"
                } else {
                    "MSG\u0001$myName\u0001$ts\u0001$safeBody\u0001$ttlMs"
                }
                val k = keyHolder.get()
                if (k == null) {
                    notifySendFailed(msgId, "No group key yet")
                    return@safeExecute
                }
                // Sealed DM (Feature 2): ECDH with the
                // recipient's identity key, sent as an opaque
                // broadcast blob — the host cannot tell the
                // recipient, and nobody else can open it. If
                // the recipient's key is not known yet, hold
                // the message and send it when their SENDER_KEY
                // arrives; never fall back to a form the host
                // can open — that would not be a DM any more.
                val sealed = IdentityKeys.encryptSealed(
                    target, msgId, plain, "DM")
                if (sealed == null) {
                    holdDm(msgId, target) {
                        sendPrivate(target, text, msgId, replySender,
                            replyBody, ttlMs, tsMs)
                    }
                    return@safeExecute
                }
                val (hint, cipher) = sealed
                val line = Protocol.pack(
                    Protocol.DM, msgId, hint, cipher)
                replica.append(line)
                trackAck(msgId, line)

                val w = out
                if (w == null) { pending.enqueue(line); return@safeExecute }
                maybeAnnounceSenderKey(w)
                if (!writeLine(w, line)) {
                    pending.enqueue(line)
                    notifySendFailed(msgId, "Connection lost")
                }
            } catch (e: Exception) {
                notifySendFailed(msgId, e.message)
            }
        }
    }

    @JvmOverloads
    fun sendPhoto(b64: String?, mime: String?, msgId: String, ttlMs: Long,
                  tsMs: Long = 0L) {
        safeExecute(sendExecutor) {
            try {
                val ts = if (tsMs > 0) tsMs else System.currentTimeMillis()
                val plain = "PHOTO\u0001$myName\u0001$ts\u0001$ttlMs\u0001" +
                    "${mime ?: "image/jpeg"}\u0001${b64 ?: ""}"
                val k = keyHolder.get()
                if (k == null) {
                    notifySendFailed(msgId, "No group key yet")
                    return@safeExecute
                }
                val (cipher, _) = SenderKeys.encryptPlain(plain, k)
                val line = Protocol.pack(Protocol.MSG, msgId, cipher)
                replica.append(line)
                trackAck(msgId, line)

                val w = out
                if (w == null) { pending.enqueue(line); return@safeExecute }
                maybeAnnounceSenderKey(w)
                if (!writeLine(w, line)) {
                    pending.enqueue(line)
                    notifySendFailed(msgId, "Connection lost")
                }
            } catch (e: Exception) {
                notifySendFailed(msgId, e.message)
            }
        }
    }

    @JvmOverloads
    fun sendPrivatePhoto(target: String, b64: String?, mime: String?,
                         msgId: String, ttlMs: Long, tsMs: Long = 0L) {
        if (target.isEmpty()) return
        safeExecute(sendExecutor) {
            try {
                val ts = if (tsMs > 0) tsMs else System.currentTimeMillis()
                val plain = "PHOTO\u0001$myName\u0001$ts\u0001$ttlMs\u0001" +
                    "${mime ?: "image/jpeg"}\u0001${b64 ?: ""}"
                val k = keyHolder.get()
                if (k == null) {
                    notifySendFailed(msgId, "No group key yet")
                    return@safeExecute
                }
                // Sealed DM photo (Feature 2): same opaque
                // broadcast blob as a text DM — the host sees
                // no sender, no target, and cannot open it.
                // Held in memory if the recipient's key is not
                // known yet, and sent when it arrives.
                val sealed = IdentityKeys.encryptSealed(
                    target, msgId, plain, "DM")
                if (sealed == null) {
                    holdDm(msgId, target) {
                        sendPrivatePhoto(target, b64, mime, msgId,
                            ttlMs, tsMs)
                    }
                    return@safeExecute
                }
                val (hint, cipher) = sealed
                val line = Protocol.pack(
                    Protocol.DM, msgId, hint, cipher)
                replica.append(line)
                trackAck(msgId, line)

                val w = out
                if (w == null) { pending.enqueue(line); return@safeExecute }
                maybeAnnounceSenderKey(w)
                if (!writeLine(w, line)) {
                    pending.enqueue(line)
                    notifySendFailed(msgId, "Connection lost")
                }
            } catch (e: Exception) {
                notifySendFailed(msgId, e.message)
            }
        }
    }

    /** Send an already-built plaintext sealed to one peer
     *  (DM reactions): the same opaque blob as a DM, so the
     *  reaction, its target and the conversation never reach
     *  the group. Held like a DM when the peer's key is not
     *  known yet. */
    fun sendPrivatePlain(target: String, msgId: String, plain: String) {
        if (target.isEmpty()) return
        safeExecute(sendExecutor) {
            try {
                val sealed = IdentityKeys.encryptSealed(
                    target, msgId, plain, "DM")
                if (sealed == null) {
                    holdDm(msgId, target) {
                        sendPrivatePlain(target, msgId, plain)
                    }
                    return@safeExecute
                }
                val (hint, cipher) = sealed
                val line = Protocol.pack(Protocol.DM, msgId, hint, cipher)
                replica.append(line)
                trackAck(msgId, line)
                val w = out
                if (w == null) { pending.enqueue(line); return@safeExecute }
                maybeAnnounceSenderKey(w)
                if (!writeLine(w, line)) pending.enqueue(line)
            } catch (_: Exception) {}
        }
    }

    fun sendReaction(targetSig: String?, emoji: String?, msgId: String) {
        safeExecute(sendExecutor) {
            try {
                val safeSig = targetSig?.replace('\u0001', ' ') ?: ""
                val plain = "REACT\u0001$myName\u0001$safeSig\u0001${emoji ?: "\uD83D\uDC4D"}"
                val k = keyHolder.get() ?: return@safeExecute
                val (cipher, _) = SenderKeys.encryptPlain(plain, k)
                val line = Protocol.pack(Protocol.MSG, msgId, cipher)
                replica.append(line)
                trackAck(msgId, line)

                val w = out
                if (w == null) { pending.enqueue(line); return@safeExecute }
                maybeAnnounceSenderKey(w)
                if (!writeLine(w, line)) pending.enqueue(line)
            } catch (_: Exception) {}
        }
    }

    private fun notifySendFailed(msgId: String?, reason: String?) {
        if (msgId == null) return
        try { listener?.onSendFailed(msgId, reason ?: "Send failed") }
        catch (_: Exception) {}
    }

    /** Post to the feed: POST<author><postId><ts><text>, inside
     *  the normal encrypted MSG envelope so the server stores and
     *  replays it like any message. Photo posts (0.5.0) append two
     *  optional fields: <mime><b64>. Old builds read only the
     *  first five fields, so a photo post shows as text-only there. */
    fun sendPost(postId: String, text: String,
                 photoB64: String? = null, photoMime: String? = null) {
        safeExecute(sendExecutor) {
            try {
                val ts = System.currentTimeMillis()
                val safeBody = text.replace('\u0001', ' ')
                val plain = if (photoB64 != null) {
                    "POST\u0001$myName\u0001$postId\u0001$ts\u0001$safeBody" +
                        "\u0001${photoMime ?: "image/jpeg"}\u0001$photoB64"
                } else {
                    "POST\u0001$myName\u0001$postId\u0001$ts\u0001$safeBody"
                }
                val k = keyHolder.get() ?: return@safeExecute
                val (cipher, _) = SenderKeys.encryptPlain(plain, k)
                val line = Protocol.pack(Protocol.MSG, postId, cipher)
                replica.append(line)
                trackAck(postId, line)
                val w = out
                if (w == null) { pending.enqueue(line); return@safeExecute }
                maybeAnnounceSenderKey(w)
                if (!writeLine(w, line)) {
                    pending.enqueue(line)
                    notifySendFailed(postId, "Connection lost")
                }
            } catch (e: Exception) {
                notifySendFailed(postId, e.message)
            }
        }
    }

    fun sendPostComment(postId: String, commentId: String, text: String) {
        safeExecute(sendExecutor) {
            try {
                val ts = System.currentTimeMillis()
                val safeBody = text.replace('\u0001', ' ')
                val plain = "COMMENT\u0001$myName\u0001$commentId" +
                    "\u0001$ts\u0001$postId\u0001$safeBody"
                val k = keyHolder.get() ?: return@safeExecute
                val (cipher, _) = SenderKeys.encryptPlain(plain, k)
                val line = Protocol.pack(Protocol.MSG, commentId, cipher)
                replica.append(line)
                trackAck(commentId, line)
                val w = out
                if (w == null) { pending.enqueue(line); return@safeExecute }
                maybeAnnounceSenderKey(w)
                if (!writeLine(w, line)) {
                    pending.enqueue(line)
                    notifySendFailed(commentId, "Connection lost")
                }
            } catch (e: Exception) {
                notifySendFailed(commentId, e.message)
            }
        }
    }

    /** Poll post (0.5.3+): same MSG envelope as a post, but a
     *  2-part plaintext so old builds drop it instead of showing
     *  it as a chat message. The payload is \u0002-joined and
     *  sanitised, since \u0002 is the inner separator. */
    fun sendPoll(postId: String, question: String,
                 opt1: String, opt2: String) {
        safeExecute(sendExecutor) {
            try {
                val ts = System.currentTimeMillis()
                val q = question.replace('\u0001', ' ').replace('\u0002', ' ')
                val o1 = opt1.replace('\u0001', ' ').replace('\u0002', ' ')
                val o2 = opt2.replace('\u0001', ' ').replace('\u0002', ' ')
                val payload = "$myName\u0002$postId\u0002$ts\u0002$q\u0002$o1\u0002$o2"
                val plain = "${Protocol.T_POLL}\u0001$payload"
                val k = keyHolder.get() ?: return@safeExecute
                val (cipher, _) = SenderKeys.encryptPlain(plain, k)
                val line = Protocol.pack(Protocol.MSG, postId, cipher)
                replica.append(line)
                trackAck(postId, line)
                val w = out
                if (w == null) { pending.enqueue(line); return@safeExecute }
                maybeAnnounceSenderKey(w)
                if (!writeLine(w, line)) {
                    pending.enqueue(line)
                    notifySendFailed(postId, "Connection lost")
                }
            } catch (e: Exception) {
                notifySendFailed(postId, e.message)
            }
        }
    }

    /** Vote on a poll: one vote per ghost number; voting again
     *  for the other option moves the vote. Same 2-part shape
     *  as a poll, so old builds drop it. */
    fun sendVote(postId: String, optionIndex: Int) {
        safeExecute(sendExecutor) {
            try {
                val payload = "$postId\u0002$myName\u0002$optionIndex"
                val plain = "${Protocol.T_VOTE}\u0001$payload"
                val k = keyHolder.get() ?: return@safeExecute
                val (cipher, _) = SenderKeys.encryptPlain(plain, k)
                val voteId = UUID.randomUUID().toString()
                val line = Protocol.pack(Protocol.MSG, voteId, cipher)
                replica.append(line)
                trackAck(voteId, line)
                val w = out
                if (w == null) { pending.enqueue(line); return@safeExecute }
                maybeAnnounceSenderKey(w)
                if (!writeLine(w, line)) {
                    pending.enqueue(line)
                    notifySendFailed(voteId, "Connection lost")
                }
            } catch (e: Exception) {
                notifySendFailed(null, e.message)
            }
        }
    }

    /** Unlike: same shape as a reaction, but removes it. */
    fun sendUnreaction(targetSig: String, emoji: String, msgId: String) {
        safeExecute(sendExecutor) {
            try {
                val safeSig = targetSig.replace('\u0001', ' ')
                val plain = "UNREACT\u0001$myName\u0001$safeSig\u0001$emoji"
                val k = keyHolder.get() ?: return@safeExecute
                val (cipher, _) = SenderKeys.encryptPlain(plain, k)
                val line = Protocol.pack(Protocol.MSG, msgId, cipher)
                replica.append(line)
                trackAck(msgId, line)
                val w = out
                if (w == null) { pending.enqueue(line); return@safeExecute }
                maybeAnnounceSenderKey(w)
                if (!writeLine(w, line)) pending.enqueue(line)
            } catch (_: Exception) {}
        }
    }

    /** Private call signalling, sealed: the inner line names
     *  the caller, encrypted with the shared key — the host
     *  broadcasts the sealed blob to the room and only the
     *  target can open it. Synchronous and honest: returns
     *  true only when the line was actually written, so the
     *  caller never commits call state (or shows "Calling…")
     *  for a ring that never left the phone. PrintWriter is
     *  internally synchronized, so writing off the write
     *  executor cannot interleave with queued lines. */
    fun sendCall(target: String, verb: String): Boolean {
        if (!running) return false
        val nonce = IdentityKeys.randomNonce()
        val sealed = IdentityKeys.encryptSealed(
            target, nonce, "$verb\u0001$myName", "CALL") ?: return false
        val (hint, cipher) = sealed
        val w = out ?: return false
        return writeLine(w, Protocol.pack(
            Protocol.CALL_SEAL, hint, nonce, cipher))
    }

    /** One call-audio frame, sealed the same way (the frame
     *  itself is already ECDH-encrypted; the seal hides the
     *  sender/target of the frame). When sealing fails the
     *  frame is dropped outright — there is no plaintext
     *  fallback, which would name the caller and the target. */
    fun sendCallAudio(target: String, seq: Long, audioB64: String) {
        safeExecute(writeExecutor) {
            val nonce = IdentityKeys.randomNonce()
            val sealed = IdentityKeys.encryptSealed(target, nonce,
                "CALL_AUDIO\u0001$myName\u0001$seq\u0001$audioB64", "CALL")
            if (sealed == null) return@safeExecute
            val (hint, cipher) = sealed
            out?.let {
                writeLine(it, Protocol.pack(
                    Protocol.CALL_SEAL, hint, nonce, cipher))
            }
        }
    }

    fun sendTyping() {
        safeExecute(writeExecutor) {
            out?.let { writeLine(it, Protocol.pack(Protocol.TYPING, myName)) }
        }
    }

    /** Share my city ("City, Country" only) with the host, who
     *  relays it to the group. Callers must only call this when
     *  I am the host's backup (or the host, via the server) and
     *  city sharing is on. Empty city clears my label. If the
     *  socket isn't up yet, the line queues and goes out on
     *  connect, like a chat message. */
    fun sendCity(city: String) {
        val clean = if (city.isEmpty()) "" else
            CityLabel.sanitize(city) ?: return
        val line = Protocol.pack(Protocol.CITY, myName, clean)
        safeExecute(sendExecutor) {
            val w = out
            if (w == null) { pending.enqueue(line); return@safeExecute }
            if (!writeLine(w, line)) pending.enqueue(line)
        }
    }

    fun getPendingCount(): Int = pendingAcks.size + pending.size()

    fun stop() {
        running = false
        leaderGone = false
        // Held sealed DMs will never go out now — tell the
        // sender they were not sent instead of dropping them
        // silently.
        for ((msgId, _) in pendingDm) {
            notifySendFailed(msgId, "Recipient's key not known")
        }
        pendingDm.clear()
        inReplay = false
        synchronized(seenCallSeals) { seenCallSeals.clear() }
        padThread?.interrupt()
        pending.clear()
        pendingAcks.clear()
        pendingAckTimes.clear()
        keepaliveSocket = null
        closeSocket()
        try { writeExecutor.shutdownNow() } catch (_: Exception) {}
        try { sendExecutor.shutdownNow() } catch (_: Exception) {}
    }

    private fun closeSocket() {
        try { socket?.close() } catch (_: Exception) {}
        socket = null
        out = null
    }

    companion object {
        private const val TRACE = "MeshTrace"
        private const val ATTEMPTS_PER_ROUND = 6
        private const val ATTEMPT_TIMEOUT_MS = 6000
        private const val BACKOFF_MIN_MS = 500L
        private const val BACKOFF_MAX_MS = 15_000L
        private const val HANDSHAKE_TIMEOUT_MS = 25_000
        private const val HANDSHAKE_FAILURE_LIMIT = 3
        private const val ACK_MAX_AGE_MS = 5 * 60 * 1000L
        private const val ACK_MAX_ENTRIES = 200
        private const val CALL_SEAL_CACHE_CAP = 512
        private const val SEALED_ACK_PER_SEC = 30
        private const val HELD_DM_CAP = 50
        private const val HELD_DM_MAX_AGE_MS = 10 * 60 * 1000L
    }
}