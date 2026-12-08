package com.bitzlink

import android.util.Base64
import android.util.Log
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.PrintWriter
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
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
        fun onMessage(m: PeerState.ChatMessage)
        fun onStatus(status: String?)
        fun onTyping(who: String)
        fun onBackupsChanged(backups: List<String>?)
        fun onRoster(clients: Int, maxClients: Int, backups: Int, maxBackups: Int)
        fun onNames(names: List<String>?)
        fun onAck(msgId: String, acker: String)
        fun onRead(msgId: String, reader: String)
        fun onReaction(sender: String, targetSig: String, emoji: String)
        fun onLiveStarted(liveId: String, host: String, title: String) {}
        fun onLiveEnded(liveId: String) {}
        fun onLiveViewers(count: Int) {}
        fun onVideoStarted(videoId: String, host: String, title: String,
                           addrs: String, port: Int) {}
        fun onVideoEnded(videoId: String) {}
        // Live video love + comments (0.5.3): live only, never stored.
        fun onVideoLove(videoId: String, from: String) {}
        fun onVideoComment(videoId: String, from: String, text: String) {}
        // Photo posts (0.5.0): optional photo fields at the end.
        // Old builds ignore them; a photo post shows as text-only.
        fun onPost(postId: String, author: String, ts: Long, text: String,
                   photoMime: String? = null, photoB64: String? = null) {}
        fun onPostComment(postId: String, author: String, ts: Long, text: String) {}
        fun onReactionRemoved(sender: String, targetSig: String, emoji: String) {}
        fun onVoiceFrame(speaker: String, seq: Long, audioB64: String) {}
        fun onGroupKeyRotated(newKeyB64: String) {}
    }

    private val pool = Executors.newCachedThreadPool()
    // All broadcasts go through one thread, in submission order, so
    // two messages can never arrive at a client reversed, and a live
    // message can never overtake a replay in progress.
    private val writeExecutor = Executors.newSingleThreadExecutor()
    private val scheduler: ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor()
    private val clients = ConcurrentHashMap<String, PrintWriter>()
    private val backups = ConcurrentHashMap<String, String>()
    private val msgSenders = ConcurrentHashMap<String, String>()
    private val lastTypingAt = ConcurrentHashMap<String, Long>()
    // Twitch-style live room: at most one live session per group.
    // Viewers are the clients that sent LIVE_JOIN; the broadcaster
    // is not counted as a viewer.
    private var liveId: String? = null
    private var liveHost: String? = null
    private var liveTitle: String? = null
    private val liveViewers = ConcurrentHashMap.newKeySet<String>()
    // Direct video: at most one video stream per group. The video
    // itself goes straight from the broadcaster to each viewer over
    // a direct TCP socket (not Tor); only the announcement travels
    // over the mesh. addrs is the broadcaster's local IPs, comma
    // separated, and port is AppConfig.VIDEO_PORT.
    private var videoId: String? = null
    private var videoHost: String? = null
    private var videoTitle: String? = null
    private var videoAddrs: String? = null
    private var videoPort: Int = 0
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
        running.set(true)
        pool.submit { acceptLoop() }
        scheduler.scheduleAtFixedRate({ rebroadcastCandidates() },
            CANDIDATE_REBROADCAST_MS, CANDIDATE_REBROADCAST_MS,
            TimeUnit.MILLISECONDS)
        scheduler.scheduleAtFixedRate({ sweepStaleClients() },
            CLIENT_SWEEP_MS, CLIENT_SWEEP_MS, TimeUnit.MILLISECONDS)
    }

    fun stop() {
        running.set(false)
        try { serverSocket?.close() } catch (_: Exception) {}
        for (w in clients.values) {
            try { w.close() } catch (_: Exception) {}
        }
        clients.clear(); backups.clear(); msgSenders.clear()
        lastTypingAt.clear(); lastHeardFrom.clear()
        liveId = null; liveHost = null; liveTitle = null
        liveViewers.clear()
        pool.shutdownNow(); scheduler.shutdownNow(); writeExecutor.shutdownNow()
    }

    private fun acceptLoop() {
        try {
            val ss = ServerSocket(listenPort)
            serverSocket = ss
            Log.i(TRACE, "MeshServer: bound successfully on $listenPort")
            listener?.onStatus("Host listening on $listenPort")
            while (running.get()) {
                val s = ss.accept()
                pool.submit { handleClient(s) }
            }
        } catch (e: Exception) {
            Log.w(TRACE, "MeshServer acceptLoop stopped: ${e.message}")
        }
    }

    private fun handleClient(s: Socket) {
        var clientName: String? = null
        var accepted = false
        var myWriter: PrintWriter? = null
        try {
            s.tcpNoDelay = true
            val input = BufferedReader(InputStreamReader(s.getInputStream()))
            val output = PrintWriter(s.getOutputStream(), true)
            myWriter = output

            // Challenge first: every connection gets a fresh random
            // nonce, and the HELLO proof must echo it. A proof
            // captured from an earlier session has a stale nonce
            // and is rejected, so it cannot be replayed to join
            // as someone else.
            val challengeNonce = CryptoUtils.randomToken()
            safeWrite(output, Protocol.pack(Protocol.CHALLENGE, challengeNonce))

            var line = input.readLine()
            while (running.get() && line != null) {
                val now = System.currentTimeMillis()
                clientName?.let { lastHeardFrom[it] = now }

                try {
                    val p = Protocol.unpack(line)
                    if (p.isEmpty()) { line = input.readLine(); continue }
                    if (!accepted && p[0] != Protocol.HELLO) {
                        Log.w(TRACE, "MeshServer: dropping ${p[0]} before HELLO")
                        line = input.readLine(); continue
                    }
                    when (p[0]) {
                        Protocol.HELLO -> {
                            if (p.size >= 2) {
                                // Auth first: the old code sent the group
                                // key to ANY client that said HELLO with
                                // any name — anyone who found the .onion
                                // address got the key and could decrypt
                                // everything. Now the client must prove
                                // it already knows the group key
                                // (HELLO-PROOF encrypted with it).
                                // No proof / bad proof = no key, no
                                // roster, no history, connection closed.
                                // This breaks old clients that send a
                                // bare HELLO; that is intentional.
                                if (!verifyHelloProof(p, challengeNonce)) {
                                    Log.w(TRACE,
                                        "MeshServer: HELLO without valid " +
                                        "proof from ${p[1]}, rejecting")
                                    listener?.onStatus(
                                        "Rejected unauthenticated client " +
                                        p[1])
                                    return
                                }
                                synchronized(output) {
                                    val proposed = p[1]
                                    // Ghost numbers (0.5.3): no two
                                    // live connections may share a
                                    // number. If the number is already
                                    // connected AND was heard from in
                                    // the last 30s (live, not a stale
                                    // reconnect), reject this HELLO
                                    // before sending the group key.
                                    // Older than 30s: the old socket
                                    // is stale, so the replace-old-
                                    // socket behaviour below applies.
                                    val lastHeard =
                                        lastHeardFrom[proposed]
                                    if (clients.containsKey(proposed) &&
                                        lastHeard != null &&
                                        System.currentTimeMillis() -
                                            lastHeard < NAME_TAKEN_LIVE_MS) {
                                        output.println(Protocol.pack(
                                            Protocol.NAME_TAKEN, proposed))
                                        Log.w(TRACE,
                                            "MeshServer: NAME_TAKEN " +
                                            proposed)
                                        return
                                    }
                                    val gkB64 = keyHolder.toBase64()
                                    if (!gkB64.isNullOrEmpty()) {
                                        output.println(Protocol.pack(
                                            Protocol.GROUPKEY, gkB64))
                                    }
                                    var full: Boolean
                                    synchronized(clients) {
                                        full = clients.size >= MAX_CLIENTS &&
                                            !clients.containsKey(proposed)
                                        if (!full) {
                                            val old = clients[proposed]
                                            if (old != null && old !== output) {
                                                // Reconnect before the old
                                                // socket timed out: close the
                                                // stale session so two threads
                                                // cannot both act as this name.
                                                try { old.close() } catch (_: Exception) {}
                                            }
                                            clients[proposed] = output
                                            accepted = true
                                            clientName = proposed
                                            lastHeardFrom[proposed] = System.currentTimeMillis()
                                        }
                                    }
                                    if (full) {
                                        output.println(Protocol.pack(
                                            Protocol.FULL,
                                            "${clients.size}/$MAX_CLIENTS"))
                                        return
                                    }
                                    output.println(Protocol.pack(
                                        Protocol.ROSTER,
                                        "${clients.size}|$MAX_CLIENTS|" +
                                        "${backups.size}|$MAX_BACKUPS"))
                                    Log.i(TRACE,
                                        "MeshServer: client HELLO from " +
                                        "$clientName (${clients.size}/$MAX_CLIENTS)")
                                    listener?.onStatus("$clientName joined " +
                                        "(${clients.size}/$MAX_CLIENTS)")
                                    output.println("PONG|$myName")
                                    replayTo(output)
                                    liveId?.let { id ->
                                        output.println(Protocol.pack(
                                            Protocol.LIVE_START, id,
                                            liveHost ?: "",
                                            liveTitle ?: ""))
                                        output.println(Protocol.pack(
                                            Protocol.LIVE_VIEWERS,
                                            liveViewers.size.toString()))
                                    }
                                    videoId?.let { id ->
                                        output.println(Protocol.pack(
                                            Protocol.VIDEO_START, id,
                                            videoHost ?: "",
                                            videoTitle ?: "",
                                            videoAddrs ?: "",
                                            videoPort.toString()))
                                    }
                                }
                                broadcastRoster()
                            }
                        }
                        Protocol.BACKUP_JOIN -> {
                            if (p.size >= 2) {
                                val backupName = p[1]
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
                                            rank = backups.keys.toList()
                                                .indexOf(backupName)
                                        }
                                    }
                                }
                                if (backupFull) {
                                    safeWrite(output, Protocol.pack(
                                        Protocol.BACKUP_FULL,
                                        "${backups.size}/$MAX_BACKUPS"))
                                } else {
                                    safeWrite(output, Protocol.pack(
                                        Protocol.BACKUP_RANK,
                                        "$rank|$joinedAt"))
                                    for ((n, t) in backups) {
                                        safeWrite(output, Protocol.pack(
                                            Protocol.CANDIDATE, "$n|$t"))
                                    }
                                    broadcastExcept(backupName,
                                        Protocol.pack(Protocol.CANDIDATE,
                                            "$backupName|$joinedAt"))
                                    listener?.onStatus(
                                        "$backupName is backup #$rank")
                                    listener?.onBackupsChanged(
                                        backups.keys.toList())
                                    broadcastRoster()
                                }
                            }
                        }
                        Protocol.CANDIDATE ->
                            broadcastExcept(clientName, line)

                        Protocol.MSG -> {
                            var msgId: String? = null
                            var cipher: String? = null
                            if (p.size >= 3) { msgId = p[1]; cipher = p[2] }
                            else if (p.size == 2) cipher = p[1]

                            if (msgId != null && replica.seen(msgId)) {
                                safeWrite(output, Protocol.pack(
                                    Protocol.ACK, msgId, "_host"))
                                line = input.readLine(); continue
                            }
                            replica.append(line)
                            if (msgId != null) {
                                msgSenders[msgId] = clientName ?: ""
                                trimMsgSenders()
                                safeWrite(output, Protocol.pack(
                                    Protocol.ACK, msgId, "_host"))
                            }
                            broadcastExcept(clientName, line)

                            if (cipher != null) {
                                val plain = decryptWithKeys(cipher)
                                if (plain == null) {
                                    Log.w(TRACE,
                                        "MeshServer: MSG decrypt failed")
                                } else {
                                    val parts = plain.split("\u0001")

                                        if (parts.isNotEmpty() &&
                                            parts[0] == Protocol.T_REACT &&
                                            parts.size >= 4) {
                                            listener?.onReaction(
                                                parts[1], parts[2], parts[3])
                                        } else if (parts.isNotEmpty() &&
                                            parts[0] == Protocol.T_POST &&
                                            parts.size >= 5) {
                                            // Optional photo fields
                                            // (0.5.0): parts[5] = mime,
                                            // parts[6] = base64 JPEG.
                                            // Absurd payloads are
                                            // treated as "no photo".
                                            val mime = parts.getOrNull(5)
                                                ?.takeIf { it.isNotEmpty() }
                                            val b64 = parts.getOrNull(6)
                                                ?.takeIf {
                                                    it.isNotEmpty() &&
                                                    it.length <= 4_000_000 }
                                            listener?.onPost(parts[2],
                                                parts[1],
                                                parts[3].toLongOrNull()
                                                    ?: System.currentTimeMillis(),
                                                parts[4], mime, b64)
                                        } else if (parts.isNotEmpty() &&
                                            parts[0] == Protocol.T_COMMENT &&
                                            parts.size >= 6) {
                                            listener?.onPostComment(parts[4],
                                                parts[1],
                                                parts[3].toLongOrNull()
                                                    ?: System.currentTimeMillis(),
                                                parts[5])
                                        } else if (parts.isNotEmpty() &&
                                            parts[0] == Protocol.T_UNREACT &&
                                            parts.size >= 4) {
                                            listener?.onReactionRemoved(
                                                parts[1], parts[2], parts[3])
                                        } else {
                                            val cm = parsePlainToMessage(
                                                plain, null)
                                            if (cm != null)
                                                listener?.onMessage(cm)
                                        }
                                }
                            }
                        }
                        Protocol.DM -> {
                            if (p.size < 4) { line = input.readLine(); continue }
                            val msgId = p[1]
                            val target = p[2]
                            val cipher = p[3]
                            val sender = clientName ?: "?"

                            if (replica.seen(msgId)) {
                                safeWrite(output, Protocol.pack(
                                    Protocol.ACK, msgId, "_host"))
                                line = input.readLine(); continue
                            }
                            if (target != myName && clients[target] == null) {
                                // Target offline: do NOT ack. Acking
                                // would tell the sender it was
                                // delivered when it was not.
                                Log.i(TRACE, "MeshServer: DM to '$target' but " +
                                    "that peer isn't connected — not acked")
                                line = input.readLine(); continue
                            }

                            msgSenders[msgId] = sender
                            trimMsgSenders()

                            if (target == myName) {
                                var delivered = false
                                val plain = decryptWithKeys(cipher)
                                if (plain != null) {
                                    val cm = parsePlainToMessage(
                                        plain, sender)
                                    if (cm != null) {
                                        listener?.onMessage(cm)
                                        delivered = true
                                    }
                                } else {
                                    Log.w(TRACE,
                                        "MeshServer: DM self decrypt failed")
                                }
                                if (delivered) safeWrite(output, Protocol.pack(
                                    Protocol.ACK, msgId, "_host"))
                            } else {
                                val targetWriter = clients[target]
                                if (targetWriter != null) {
                                    val fwd = Protocol.pack(
                                        Protocol.DM, msgId, sender, cipher)
                                    safeWrite(targetWriter, fwd)
                                    safeWrite(output, Protocol.pack(
                                        Protocol.ACK, msgId, "_host"))
                                }
                            }
                        }
                        Protocol.ACK -> {
                            if (p.size >= 3) {
                                val ackedMsgId = p[1]
                                val acker = p[2]
                                val origSender = msgSenders[ackedMsgId]
                                when {
                                    origSender == SENDER_HOST ->
                                        listener?.onAck(ackedMsgId, acker)
                                    origSender != null &&
                                        origSender != clientName ->
                                        clients[origSender]?.let {
                                            safeWrite(it, Protocol.pack(
                                                Protocol.ACK,
                                                ackedMsgId, acker))
                                        }
                                }
                            }
                        }
                        Protocol.READ -> {
                            if (p.size >= 3) {
                                val readMsgId = p[1]
                                val reader = p[2]
                                val origSender = msgSenders[readMsgId]
                                when {
                                    origSender == SENDER_HOST ->
                                        listener?.onRead(readMsgId, reader)
                                    origSender != null ->
                                        clients[origSender]?.let {
                                            safeWrite(it, Protocol.pack(
                                                Protocol.READ,
                                                readMsgId, reader))
                                        }
                                }
                            }
                        }
                        Protocol.LIVE_START -> {
                            // First live wins; anyone in the group can
                            // go live, host or member.
                            if (p.size >= 4 && liveId == null) {
                                // Host is the authenticated HELLO name,
                                // not the claimed field — a client must
                                // not be able to go live as someone else.
                                val host = clientName ?: p[2]
                                liveId = p[1]; liveHost = host
                                liveTitle = p[3]
                                broadcastAll(Protocol.pack(
                                    Protocol.LIVE_START, p[1], host, p[3]))
                                listener?.onLiveStarted(p[1], host, p[3])
                            }
                        }
                        Protocol.LIVE_END -> {
                            if (p.size >= 2 && p[1] == liveId) {
                                liveId = null; liveHost = null
                                liveTitle = null
                                liveViewers.clear()
                                broadcastAll(Protocol.pack(
                                    Protocol.LIVE_END, p[1]))
                                listener?.onLiveEnded(p[1])
                            }
                        }
                        Protocol.VIDEO_START -> {
                            // First video wins; anyone in the group
                            // can stream, host or member. The host
                            // is the authenticated HELLO name, not
                            // the claimed field. The addresses are
                            // the broadcaster's local IPs — viewers
                            // connect to them directly, not over Tor.
                            if (p.size >= 6 && videoId == null) {
                                val host = clientName ?: p[2]
                                videoId = p[1]; videoHost = host
                                videoTitle = p[3]
                                videoAddrs = p[4]
                                videoPort = p[5].toIntOrNull()
                                    ?: AppConfig.VIDEO_PORT
                                broadcastAll(Protocol.pack(
                                    Protocol.VIDEO_START, p[1], host,
                                    p[3], p[4], p[5]))
                                listener?.onVideoStarted(p[1], host,
                                    p[3], p[4], videoPort)
                            }
                        }
                        Protocol.VIDEO_END -> {
                            if (p.size >= 2 && p[1] == videoId) {
                                videoId = null; videoHost = null
                                videoTitle = null; videoAddrs = null
                                videoPort = 0
                                broadcastAll(Protocol.pack(
                                    Protocol.VIDEO_END, p[1]))
                                listener?.onVideoEnded(p[1])
                            }
                        }
                        Protocol.VIDEO_LOVE -> {
                            // Live only: never stored, never acked.
                            // The sender is the authenticated HELLO
                            // name, never the claimed field — a
                            // client must not love as someone else.
                            if (p.size >= 3) {
                                clientName?.let { from ->
                                    broadcastExcept(clientName,
                                        Protocol.pack(
                                            Protocol.VIDEO_LOVE,
                                            p[1], from))
                                    listener?.onVideoLove(p[1], from)
                                }
                            }
                        }
                        Protocol.VIDEO_COMMENT -> {
                            // Live only: never stored, never acked.
                            // Same authenticated-sender rule as love.
                            if (p.size >= 4) {
                                clientName?.let { from ->
                                    broadcastExcept(clientName,
                                        Protocol.pack(
                                            Protocol.VIDEO_COMMENT,
                                            p[1], from, p[3]))
                                    listener?.onVideoComment(
                                        p[1], from, p[3])
                                }
                            }
                        }
                        Protocol.LIVE_JOIN -> {
                            val who = clientName
                            if (who != null && liveId != null &&
                                liveViewers.add(who)) {
                                broadcastAll(Protocol.pack(
                                    Protocol.LIVE_VIEWERS,
                                    liveViewers.size.toString()))
                                listener?.onLiveViewers(liveViewers.size)
                            }
                        }
                        Protocol.VOICE -> {
                            // Live voice only: never stored in the
                            // replica, never acked, never replayed.
                            // Just pass it to everyone else, live.
                            broadcastExcept(clientName, line)
                        }
                        Protocol.TYPING -> {
                            val nowT = System.currentTimeMillis()
                            val prev = lastTypingAt[clientName]
                            if (prev != null &&
                                nowT - prev < TYPING_MIN_INTERVAL_MS) {
                                line = input.readLine(); continue
                            }
                            lastTypingAt[clientName ?: ""] = nowT
                            broadcastExcept(clientName, line)
                            if (p.size >= 2 && p[1].isNotEmpty()) {
                                listener?.onTyping(p[1])
                            }
                        }
                        Protocol.PING -> safeWrite(output, "PONG|$myName")
                        // CLAIM was an unauthenticated remote
                        // kill-switch (any client could shut the
                        // server down) with no sender anywhere in
                        // the app. It is deliberately not handled:
                        // backup takeover is decided locally by the
                        // backup's heartbeat/election, never by a
                        // network line.
                        Protocol.CLAIM -> { /* ignored */ }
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
            val writer = myWriter
            if (accepted && clientName != null && writer != null) {
                if (clients[clientName] === writer) {
                    clients.remove(clientName)
                    val wasBackup = backups.remove(clientName) != null
                    lastTypingAt.remove(clientName)
                    lastHeardFrom.remove(clientName)
                    val it = msgSenders.entries.iterator()
                    while (it.hasNext()) {
                        if (it.next().value == clientName) it.remove()
                    }
                    if (liveViewers.remove(clientName)) {
                        broadcastAll(Protocol.pack(
                            Protocol.LIVE_VIEWERS,
                            liveViewers.size.toString()))
                        listener?.onLiveViewers(liveViewers.size)
                    }
                    listener?.onStatus("$clientName left " +
                        "(${clients.size}/$MAX_CLIENTS)")
                    if (wasBackup) listener?.onBackupsChanged(
                        backups.keys.toList())
                    broadcastRoster()
                }
            }
            try { s.close() } catch (_: Exception) {}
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

    /** Decrypt a group-key ciphertext, trying the current key
     *  first and the grace key second, so a message encrypted
     *  just before a rotation still opens. Null when neither
     *  key opens it. */
    private fun decryptWithKeys(cipher: String): String? {
        val keys = listOfNotNull(keyHolder.get(), graceKey())
        for (key in keys) {
            try { return CryptoUtils.decrypt(cipher, key) } catch (_: Exception) { }
        }
        return null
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
            val w = clients.remove(name) ?: continue
            try { w.close() } catch (_: Exception) {}
            backups.remove(name); lastTypingAt.remove(name)
            lastHeardFrom.remove(name)
            val it = msgSenders.entries.iterator()
            while (it.hasNext()) if (it.next().value == name) it.remove()
            listener?.onStatus("$name timed out (no heartbeat)")
            Log.i(TRACE, "MeshServer: dropped stale client $name")
        }
        broadcastRoster()
    }

    private fun trimMsgSenders() {
        if (msgSenders.size <= MSGID_MAP_CAP) return
        val it = msgSenders.keys.iterator()
        var removed = 0
        while (it.hasNext() && removed < msgSenders.size / 2) {
            it.next(); it.remove(); removed++
        }
    }

    private fun replayTo(out: PrintWriter) {
        val hist = replica.snapshot()
        writeExecutor.submit {
            safeWrite(out, Protocol.pack(Protocol.REPLAY_BEGIN,
                hist.size.toString()))
            for (h in hist) safeWrite(out, h)
            safeWrite(out, Protocol.pack(Protocol.REPLAY_END,
                hist.size.toString()))
        }
    }

    private fun rebroadcastCandidates() {
        if (!running.get()) return
        for ((n, t) in backups) {
            broadcastAll(Protocol.pack(Protocol.CANDIDATE, "$n|$t"))
        }
        broadcastAll(Protocol.pack(Protocol.PONG, myName))
    }

    private fun broadcastRoster() {
        val c = clients.size
        val b = backups.size
        val roster = "$c|$MAX_CLIENTS|$b|$MAX_BACKUPS"
        broadcastAll(Protocol.pack(Protocol.ROSTER, roster))
        listener?.onRoster(c, MAX_CLIENTS, b, MAX_BACKUPS)

        val names = ArrayList<String>()
        names.add(myName)
        for (n in clients.keys) if (n != myName) names.add(n)
        broadcastAll(Protocol.pack(Protocol.NAMES, names.joinToString(",")))
        listener?.onNames(names)
    }

    private fun broadcastExcept(skipName: String?, line: String) {
        for ((k, v) in clients) {
            if (k == skipName) continue
            writeExecutor.submit { safeWrite(v, line) }
        }
    }

    private fun broadcastAll(line: String) {
        for (w in clients.values) writeExecutor.submit { safeWrite(w, line) }
    }

    /** The host's own device going live: record it, tell every
     *  client, and tell the local UI (via the listener). */
    fun startLiveSession(id: String, host: String, title: String) {
        if (liveId != null) return
        liveId = id; liveHost = host; liveTitle = title
        broadcastAll(Protocol.pack(
            Protocol.LIVE_START, id, host, title))
        listener?.onLiveStarted(id, host, title)
    }

    fun endLiveSession(id: String) {
        if (liveId != id) return
        liveId = null; liveHost = null; liveTitle = null
        liveViewers.clear()
        broadcastAll(Protocol.pack(Protocol.LIVE_END, id))
        listener?.onLiveEnded(id)
    }

    /** Start a direct video stream. The video itself goes straight
     *  from the broadcaster to viewers over a direct TCP socket;
     *  only this announcement travels over the mesh. */
    fun startVideoSession(id: String, host: String, title: String,
                          addrs: String, port: Int) {
        if (videoId != null) return
        videoId = id; videoHost = host; videoTitle = title
        videoAddrs = addrs; videoPort = port
        broadcastAll(Protocol.pack(
            Protocol.VIDEO_START, id, host, title, addrs, port.toString()))
        listener?.onVideoStarted(id, host, title, addrs, port)
    }

    fun endVideoSession(id: String) {
        if (videoId != id) return
        videoId = null; videoHost = null; videoTitle = null
        videoAddrs = null; videoPort = 0
        broadcastAll(Protocol.pack(Protocol.VIDEO_END, id))
        listener?.onVideoEnded(id)
    }

    /** The host's own voice frame, out to every client. */
    fun broadcastVoice(line: String) {
        broadcastAll(line)
    }

    /** The host's own love on a live video: out to every client
     *  and to the local UI. Live only, never stored. */
    fun broadcastVideoLove(videoId: String, from: String) {
        broadcastAll(Protocol.pack(Protocol.VIDEO_LOVE, videoId, from))
        listener?.onVideoLove(videoId, from)
    }

    /** The host's own comment on a live video: same, live only. */
    fun broadcastVideoComment(videoId: String, from: String, text: String) {
        broadcastAll(Protocol.pack(
            Protocol.VIDEO_COMMENT, videoId, from, text))
        listener?.onVideoComment(videoId, from, text)
    }

    fun sendFromHost(wireLine: String) {
        val p = Protocol.unpack(wireLine)
        if (p.size >= 3 && p[0] == Protocol.MSG) {
            msgSenders[p[1]] = SENDER_HOST
            trimMsgSenders()
        }
        replica.append(wireLine)
        broadcastAll(wireLine)
    }

    fun sendPrivateTo(target: String, msgId: String, cipher: String) {
        msgSenders[msgId] = SENDER_HOST
        trimMsgSenders()
        val targetWriter = clients[target] ?: run {
            Log.i(TRACE, "MeshServer: DM to '$target' but not connected")
            return
        }
        val line = Protocol.pack(Protocol.DM, msgId, myName, cipher)
        safeWrite(targetWriter, line)
    }

    fun sendReadTo(clientName: String?, msgId: String?) {
        if (clientName.isNullOrEmpty() || msgId.isNullOrEmpty()) return
        val w = clients[clientName] ?: return
        safeWrite(w, Protocol.pack(Protocol.READ, msgId, myName))
    }

    fun announceLeaderGone(oldHost: String?) {
        broadcastAll(Protocol.pack(Protocol.LEADER_GONE, oldHost ?: ""))
    }

    fun getBackups(): List<String> = backups.keys.toList()
    fun getClientCount(): Int = clients.size
    fun getBackupCount(): Int = backups.size
    fun isFull(): Boolean = clients.size >= MAX_CLIENTS
    fun areBackupsFull(): Boolean = backups.size >= MAX_BACKUPS

    private fun safeWrite(w: PrintWriter?, line: String?) {
        if (w == null || line == null) return
        synchronized(w) {
            try {
                w.println(line)
                w.flush()
                if (w.checkError()) Log.w(TRACE, "MeshServer write error")
            } catch (_: Exception) {}
        }
    }

    companion object {
        private const val TRACE = "MeshTrace"
        const val MAX_CLIENTS = 30
        // Every phone is a backup host now (0.5.3): the whole group
        // is backup-ready, not just the first 5 joiners.
        const val MAX_BACKUPS = 30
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
        // Ghost numbers (0.5.3): a number counts as live (and
        // therefore taken) if heard from within this window.
        private const val NAME_TAKEN_LIVE_MS = 30_000L
    }
}