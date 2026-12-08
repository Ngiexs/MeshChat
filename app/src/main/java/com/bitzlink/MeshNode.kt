package com.bitzlink

import android.content.Context
import android.util.Log
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.PrintWriter
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketTimeoutException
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
        fun onMessage(m: PeerState.ChatMessage)
        fun onStatus(status: String?)
        fun onTyping(who: String)
        fun onRoster(clients: Int, maxClients: Int, backups: Int, maxBackups: Int)
        fun onNames(names: List<String>?)
        fun onAck(msgId: String, acker: String)
        fun onRead(msgId: String, reader: String)
        fun onReaction(sender: String, targetSig: String, emoji: String)
        fun onClearHistory()
        fun onSendFailed(msgId: String?, reason: String?)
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
            listener?.onStatus("No host onion set — re-scan the QR or paste " +
                "the credentials again")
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
                val reader = BufferedReader(
                    InputStreamReader(winner.getInputStream()))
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

                listener?.onStatus("Connected")
                Log.i(TRACE,
                    "MeshNode: handshake OK first=${firstLine.take(60)}")

                handle(firstLine)
                if (fatalError) return

                startKeepalive()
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

    private fun awaitFirstLine(s: Socket, reader: BufferedReader): String? {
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

    private fun continueReadLoop(reader: BufferedReader) {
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
        trackAck(msgId, line)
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

    /** Decrypt a group-key ciphertext, trying the current key
     *  first and the previous (rotated-out) key second, so a
     *  message encrypted just before a rotation still opens. */
    private fun decryptWithKeys(cipher: String): String? {
        val keys = listOfNotNull(keyHolder.get(), previousKey)
        for (key in keys) {
            try { return CryptoUtils.decrypt(cipher, key) } catch (_: Exception) { }
        }
        return null
    }

    /** Read the server's CHALLENGE line, if it sends one. Waits at
     *  most CHALLENGE_TIMEOUT_MS; returns the nonce, or null when
     *  the server is an older build that sends no challenge (the
     *  caller then sends a legacy proof). Uses the connection's
     *  single reader so no bytes are lost. */
    private fun readChallenge(s: Socket, reader: BufferedReader): String? {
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
                    if (p.size >= 2 && p[1].isNotEmpty()) {
                        keyHolder.setFromBase64(p[1])
                        SessionStore(ctx).setGroupKey(p[1])
                        listener?.onStatus("Group key received")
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

                    if (msgId != null && replica.hasSeen(msgId)) {
                        sendAck(msgId)
                        return
                    }
                    if (!replica.contains(line)) replica.append(line)

                    val plain = decryptWithKeys(cipher)
                    if (plain == null) {
                        // Don't mark seen: the sender will resend on
                        // reconnect, and this copy must not be dropped.
                        Log.w(TRACE, "MeshNode: MSG decrypt failed, dropping")
                        return
                    }
                    parsePlainAndDispatch(plain, null)
                    if (msgId != null) { replica.markSeen(msgId); sendAck(msgId) }
                }
                Protocol.DM -> {
                    if (p.size < 4) return
                    val msgId = p[1]
                    val sender = p[2]
                    val cipher = p[3]

                    if (replica.hasSeen(msgId)) { sendAck(msgId); return }

                    val plain = decryptWithKeys(cipher)
                    if (plain == null) {
                        Log.w(TRACE, "MeshNode: DM decrypt failed, dropping")
                        return
                    }
                    val parts = plain.split("\u0001")
                    val actualSender =
                        if (parts.size >= 2 && parts[1].isNotEmpty()) parts[1]
                        else sender
                    parsePlainAndDispatch(plain, actualSender)
                    replica.markSeen(msgId)
                    sendAck(msgId)
                }
                Protocol.LIVE_START -> {
                    if (p.size >= 4)
                        listener?.onLiveStarted(p[1], p[2], p[3])
                }
                Protocol.LIVE_END -> {
                    if (p.size >= 2) listener?.onLiveEnded(p[1])
                }
                Protocol.VIDEO_START -> {
                    if (p.size >= 6)
                        listener?.onVideoStarted(p[1], p[2], p[3],
                            p[4], p[5].toIntOrNull() ?: AppConfig.VIDEO_PORT)
                }
                Protocol.VIDEO_END -> {
                    if (p.size >= 2) listener?.onVideoEnded(p[1])
                }
                Protocol.VIDEO_LOVE -> {
                    // Live only: never stored, never acked.
                    if (p.size >= 3)
                        listener?.onVideoLove(p[1], p[2])
                }
                Protocol.VIDEO_COMMENT -> {
                    // Live only: never stored, never acked.
                    if (p.size >= 4)
                        listener?.onVideoComment(p[1], p[2], p[3])
                }
                Protocol.LIVE_VIEWERS -> {
                    if (p.size >= 2)
                        listener?.onLiveViewers(p[1].toIntOrNull() ?: 0)
                }
                Protocol.VOICE -> {
                    // Live only: never stored, never acked.
                    if (p.size >= 4)
                        listener?.onVoiceFrame(p[1],
                            p[2].toLongOrNull() ?: 0L, p[3])
                }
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
                    val info = if (p.size >= 2) p[1] else "?"
                    fatalError = true
                    running = false
                    listener?.onStatus("Group is full ($info)")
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
                Protocol.REPLAY_BEGIN -> listener?.onClearHistory()
                Protocol.ROSTER -> {
                    if (p.size >= 5) {
                        val c  = p[1].toIntOrNull() ?: 0
                        val mc = p[2].toIntOrNull() ?: 0
                        val b  = p[3].toIntOrNull() ?: 0
                        val mb = p[4].toIntOrNull() ?: 0
                        listener?.onRoster(c, mc, b, mb)
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TRACE, "MeshNode handle failed: ${e.message}")
        }
    }

    private fun parsePlainAndDispatch(plain: String,
                                      conversation: String?) {
        val parts = plain.split("\u0001")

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
                parts[5])
            return
        }
        if (parts.isNotEmpty() &&
            parts[0] == Protocol.T_UNREACT && parts.size >= 4) {
            listener?.onReactionRemoved(parts[1], parts[2], parts[3])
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
        if (cm != null) listener?.onMessage(cm)
    }

    private fun sendAck(msgId: String) {
        safeExecute(writeExecutor) {
            out?.let { writeLine(it, Protocol.pack(Protocol.ACK, msgId, myName)) }
        }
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
                val cipher = CryptoUtils.encrypt(plain, k)
                val line = if (msgId != null)
                    Protocol.pack(Protocol.MSG, msgId, cipher)
                else Protocol.pack(Protocol.MSG, cipher)
                replica.append(line)
                trackAck(msgId, line)

                val w = out
                if (w == null) { pending.enqueue(line); return@safeExecute }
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
                val cipher = CryptoUtils.encrypt(plain, k)
                val line = Protocol.pack(Protocol.DM, msgId, target, cipher)
                trackAck(msgId, line)

                val w = out
                if (w == null) { pending.enqueue(line); return@safeExecute }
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
                val cipher = CryptoUtils.encrypt(plain, k)
                val line = Protocol.pack(Protocol.MSG, msgId, cipher)
                replica.append(line)
                trackAck(msgId, line)

                val w = out
                if (w == null) { pending.enqueue(line); return@safeExecute }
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
                val cipher = CryptoUtils.encrypt(plain, k)
                val line = Protocol.pack(Protocol.DM, msgId, target, cipher)
                trackAck(msgId, line)

                val w = out
                if (w == null) { pending.enqueue(line); return@safeExecute }
                if (!writeLine(w, line)) {
                    pending.enqueue(line)
                    notifySendFailed(msgId, "Connection lost")
                }
            } catch (e: Exception) {
                notifySendFailed(msgId, e.message)
            }
        }
    }

    fun sendReaction(targetSig: String?, emoji: String?, msgId: String) {
        safeExecute(sendExecutor) {
            try {
                val safeSig = targetSig?.replace('\u0001', ' ') ?: ""
                val plain = "REACT\u0001$myName\u0001$safeSig\u0001${emoji ?: "\uD83D\uDC4D"}"
                val k = keyHolder.get() ?: return@safeExecute
                val cipher = CryptoUtils.encrypt(plain, k)
                val line = Protocol.pack(Protocol.MSG, msgId, cipher)
                replica.append(line)
                trackAck(msgId, line)

                val w = out
                if (w == null) { pending.enqueue(line); return@safeExecute }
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
                val cipher = CryptoUtils.encrypt(plain, k)
                val line = Protocol.pack(Protocol.MSG, postId, cipher)
                replica.append(line)
                trackAck(postId, line)
                val w = out
                if (w == null) { pending.enqueue(line); return@safeExecute }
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
                val cipher = CryptoUtils.encrypt(plain, k)
                val line = Protocol.pack(Protocol.MSG, commentId, cipher)
                replica.append(line)
                trackAck(commentId, line)
                val w = out
                if (w == null) { pending.enqueue(line); return@safeExecute }
                if (!writeLine(w, line)) {
                    pending.enqueue(line)
                    notifySendFailed(commentId, "Connection lost")
                }
            } catch (e: Exception) {
                notifySendFailed(commentId, e.message)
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
                val cipher = CryptoUtils.encrypt(plain, k)
                val line = Protocol.pack(Protocol.MSG, msgId, cipher)
                replica.append(line)
                trackAck(msgId, line)
                val w = out
                if (w == null) { pending.enqueue(line); return@safeExecute }
                if (!writeLine(w, line)) pending.enqueue(line)
            } catch (_: Exception) {}
        }
    }

    /** One live voice frame. Dropped silently if the link is
     *  down — voice is never queued or re-sent. */
    fun sendVoiceFrame(seq: Long, audioB64: String) {
        safeExecute(writeExecutor) {
            out?.let { writeLine(it, Protocol.pack(
                Protocol.VOICE, myName, seq.toString(), audioB64)) }
        }
    }

    fun sendLiveStart(liveId: String, title: String) {
        safeExecute(writeExecutor) {
            out?.let { writeLine(it, Protocol.pack(
                Protocol.LIVE_START, liveId, myName, title)) }
        }
    }

    fun sendLiveEnd(liveId: String) {
        safeExecute(writeExecutor) {
            out?.let { writeLine(it, Protocol.pack(
                Protocol.LIVE_END, liveId)) }
        }
    }

    /** Announce a direct video stream: my local IPs + port, so
     *  viewers can connect straight to me, not over Tor. */
    fun sendVideoStart(videoId: String, title: String,
                       addrs: String, port: Int) {
        safeExecute(writeExecutor) {
            out?.let { writeLine(it, Protocol.pack(
                Protocol.VIDEO_START, videoId, myName, title,
                addrs, port.toString())) }
        }
    }

    fun sendVideoEnd(videoId: String) {
        safeExecute(writeExecutor) {
            out?.let { writeLine(it, Protocol.pack(
                Protocol.VIDEO_END, videoId)) }
        }
    }

    /** Love on a live video. Live only: never stored, never acked,
     *  never replayed — same shape as sendVideoEnd. */
    fun sendVideoLove(videoId: String) {
        safeExecute(writeExecutor) {
            out?.let { writeLine(it, Protocol.pack(
                Protocol.VIDEO_LOVE, videoId, myName)) }
        }
    }

    /** Comment on a live video. Live only, max 200 chars. */
    fun sendVideoComment(videoId: String, text: String) {
        val safe = text.replace('\u0001', ' ').take(200)
        safeExecute(writeExecutor) {
            out?.let { writeLine(it, Protocol.pack(
                Protocol.VIDEO_COMMENT, videoId, myName, safe)) }
        }
    }

    /** Tell the host I'm watching, so it can count viewers. */
    fun sendLiveJoin() {
        safeExecute(writeExecutor) {
            out?.let { writeLine(it, Protocol.pack(
                Protocol.LIVE_JOIN, myName)) }
        }
    }

    fun sendTyping() {
        safeExecute(writeExecutor) {
            out?.let { writeLine(it, Protocol.pack(Protocol.TYPING, myName)) }
        }
    }

    fun getPendingCount(): Int = pendingAcks.size + pending.size()

    fun stop() {
        running = false
        leaderGone = false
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
    }
}