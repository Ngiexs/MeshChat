package com.bitzlink

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.util.Base64
import android.util.Log
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class MeshService : Service() {

    private val binder = LocalBinder()
    private val replica = Replica()
    private val election = ElectionCoordinator()

    private val heartbeat = Heartbeat("local", object : Heartbeat.Callbacks {
        override fun onHostDead() {
            Log.w(TAG, "host dead")
            promoteIfBackupWinner()
        }
        override fun onHostAlive() { Log.i(TAG, "host alive") }
    })

    /** Generation token: async Tor callbacks captured it at start
     *  and bail out if stopAll() has run since, so a node is never
     *  created (and a status never delivered) after the service
     *  was stopped. */
    private val generation = AtomicLong(0)
    private var currentIsBackup = false
    private var currentPeer = ""
    private var currentPort = AppConfig.DEFAULT_PORT
    private var currentNodeListener: MeshNode.Listener? = null
    /** Set by ChatActivity when it is a backup: fired on promotion. */
    var onPromotedToHost: (() -> Unit)? = null

    /** The activity's listeners, registered by ChatActivity. The
     *  service's own listeners (below) fan out to them AND to
     *  notifications, so messages still reach the UI / notifications
     *  when the service reconnected on its own after a swipe-kill
     *  and ChatActivity's startAs* call was a no-op (already running).
     *  @Volatile because the ticker / network threads read them. */
    @Volatile var activityNodeListener: MeshNode.Listener? = null
    @Volatile var activityServerListener: MeshServer.Listener? = null
    @Volatile private var activityForeground = false
    @Volatile private var activityBound = false
    @Volatile private var restoring = false
    private val pendingServiceSends = ArrayList<String>()
    private var ticker: ScheduledExecutorService? = null

    fun setActivityForeground(v: Boolean) { activityForeground = v }

    /** One listener for MeshNode / MeshServer, owned by the service.
     *  Forwards to the activity when it is listening, and notifies
     *  when it is not in the foreground. */
    val serviceNodeListener = object : MeshNode.Listener {
        override fun onMessage(m: PeerState.ChatMessage) {
            activityNodeListener?.onMessage(m)
            notifyIncoming(m)
        }
        override fun onStatus(s: String?) { activityNodeListener?.onStatus(s) }
        override fun onTyping(who: String) { activityNodeListener?.onTyping(who) }
        override fun onClearHistory() { activityNodeListener?.onClearHistory() }
        override fun onRoster(c: Int, mc: Int, b: Int, mb: Int) { activityNodeListener?.onRoster(c, mc, b, mb) }
        override fun onNames(names: List<String>?) { activityNodeListener?.onNames(names) }
        override fun onAck(msgId: String, acker: String) { activityNodeListener?.onAck(msgId, acker) }
        override fun onRead(msgId: String, reader: String) { activityNodeListener?.onRead(msgId, reader) }
        override fun onReaction(s: String, t: String, e: String) { activityNodeListener?.onReaction(s, t, e) }
        override fun onSendFailed(msgId: String?, reason: String?) { activityNodeListener?.onSendFailed(msgId, reason) }
        override fun onLiveStarted(liveId: String, host: String, title: String) {
            this@MeshService.liveId = liveId
            this@MeshService.liveHost = host
            this@MeshService.liveTitle = title
            activityNodeListener?.onLiveStarted(liveId, host, title)
        }
        override fun onLiveEnded(liveId: String) {
            if (this@MeshService.liveId == liveId) {
                this@MeshService.liveId = null
                this@MeshService.liveHost = null
                this@MeshService.liveTitle = null
                this@MeshService.liveViewers = 0
            }
            activityNodeListener?.onLiveEnded(liveId)
        }
        override fun onLiveViewers(count: Int) {
            this@MeshService.liveViewers = count
            activityNodeListener?.onLiveViewers(count)
        }
        override fun onVideoStarted(videoId: String, host: String, title: String,
                                    addrs: String, port: Int) {
            this@MeshService.videoId = videoId
            this@MeshService.videoHost = host
            this@MeshService.videoTitle = title
            this@MeshService.videoAddrs = addrs
            this@MeshService.videoPort = port
            activityNodeListener?.onVideoStarted(videoId, host, title, addrs, port)
        }
        override fun onVideoEnded(videoId: String) {
            if (this@MeshService.videoId == videoId) {
                this@MeshService.videoId = null
                this@MeshService.videoHost = null
                this@MeshService.videoTitle = null
                this@MeshService.videoAddrs = null
                this@MeshService.videoPort = 0
            }
            activityNodeListener?.onVideoEnded(videoId)
        }
        override fun onVideoLove(videoId: String, from: String) {
            activityNodeListener?.onVideoLove(videoId, from)
        }
        override fun onVideoComment(videoId: String, from: String, text: String) {
            activityNodeListener?.onVideoComment(videoId, from, text)
        }
        override fun onPost(postId: String, author: String, ts: Long, text: String,
                            photoMime: String?, photoB64: String?) {
            activityNodeListener?.onPost(postId, author, ts, text,
                photoMime, photoB64)
        }
        override fun onPostComment(postId: String, author: String, ts: Long, text: String) {
            activityNodeListener?.onPostComment(postId, author, ts, text)
        }
        override fun onReactionRemoved(sender: String, targetSig: String, emoji: String) {
            activityNodeListener?.onReactionRemoved(sender, targetSig, emoji)
        }
        override fun onVoiceFrame(speaker: String, seq: Long, audioB64: String) {
            try { voiceEngine?.playFrame(speaker, seq, audioB64) } catch (_: Exception) {}
            activityNodeListener?.onVoiceFrame(speaker, seq, audioB64)
        }
        override fun onGroupKeyRotated(newKeyB64: String) {
            activityNodeListener?.onGroupKeyRotated(newKeyB64)
        }
    }

    val serviceServerListener = object : MeshServer.Listener {
        override fun onMessage(m: PeerState.ChatMessage) {
            activityServerListener?.onMessage(m)
            notifyIncoming(m)
        }
        override fun onStatus(s: String?) { activityServerListener?.onStatus(s) }
        override fun onTyping(who: String) { activityServerListener?.onTyping(who) }
        override fun onBackupsChanged(b: List<String>?) { activityServerListener?.onBackupsChanged(b) }
        override fun onRoster(c: Int, mc: Int, b: Int, mb: Int) { activityServerListener?.onRoster(c, mc, b, mb) }
        override fun onNames(names: List<String>?) { activityServerListener?.onNames(names) }
        override fun onAck(msgId: String, acker: String) { activityServerListener?.onAck(msgId, acker) }
        override fun onRead(msgId: String, reader: String) { activityServerListener?.onRead(msgId, reader) }
        override fun onReaction(s: String, t: String, e: String) { activityServerListener?.onReaction(s, t, e) }
        override fun onLiveStarted(liveId: String, host: String, title: String) {
            this@MeshService.liveId = liveId
            this@MeshService.liveHost = host
            this@MeshService.liveTitle = title
            activityServerListener?.onLiveStarted(liveId, host, title)
        }
        override fun onLiveEnded(liveId: String) {
            if (this@MeshService.liveId == liveId) {
                this@MeshService.liveId = null
                this@MeshService.liveHost = null
                this@MeshService.liveTitle = null
                this@MeshService.liveViewers = 0
            }
            activityServerListener?.onLiveEnded(liveId)
        }
        override fun onLiveViewers(count: Int) {
            this@MeshService.liveViewers = count
            activityServerListener?.onLiveViewers(count)
        }
        override fun onVideoStarted(videoId: String, host: String, title: String,
                                    addrs: String, port: Int) {
            this@MeshService.videoId = videoId
            this@MeshService.videoHost = host
            this@MeshService.videoTitle = title
            this@MeshService.videoAddrs = addrs
            this@MeshService.videoPort = port
            activityServerListener?.onVideoStarted(videoId, host, title, addrs, port)
        }
        override fun onVideoEnded(videoId: String) {
            if (this@MeshService.videoId == videoId) {
                this@MeshService.videoId = null
                this@MeshService.videoHost = null
                this@MeshService.videoTitle = null
                this@MeshService.videoAddrs = null
                this@MeshService.videoPort = 0
            }
            activityServerListener?.onVideoEnded(videoId)
        }
        override fun onVideoLove(videoId: String, from: String) {
            activityServerListener?.onVideoLove(videoId, from)
        }
        override fun onVideoComment(videoId: String, from: String, text: String) {
            activityServerListener?.onVideoComment(videoId, from, text)
        }
        override fun onPost(postId: String, author: String, ts: Long, text: String,
                            photoMime: String?, photoB64: String?) {
            activityServerListener?.onPost(postId, author, ts, text,
                photoMime, photoB64)
        }
        override fun onPostComment(postId: String, author: String, ts: Long, text: String) {
            activityServerListener?.onPostComment(postId, author, ts, text)
        }
        override fun onReactionRemoved(sender: String, targetSig: String, emoji: String) {
            activityServerListener?.onReactionRemoved(sender, targetSig, emoji)
        }
        override fun onVoiceFrame(speaker: String, seq: Long, audioB64: String) {
            try { voiceEngine?.playFrame(speaker, seq, audioB64) } catch (_: Exception) {}
            activityServerListener?.onVoiceFrame(speaker, seq, audioB64)
        }
        override fun onGroupKeyRotated(newKeyB64: String) {
            activityServerListener?.onGroupKeyRotated(newKeyB64)
        }
    }

    private fun notifyIncoming(m: PeerState.ChatMessage) {
        if (m.mine) return
        if (activityForeground) return
        val s = SessionStore(this)
        if (s.isMuted() || s.isQuietNow()) return
        val prefix = if (m.isPrivate) "\uD83D\uDD12 " else ""
        val body = if (m.isImage) "\uD83D\uDCF7 Photo" else m.body
        showChatNotification(m.sender, prefix + body)
    }

    // Live voice room.
    private var voiceEngine: VoiceEngine? = null
    @Volatile private var inVoiceRoom = false
    @Volatile private var voiceMuted = false

    fun isInVoiceRoom(): Boolean = inVoiceRoom
    fun isVoiceMuted(): Boolean = voiceMuted

    fun setVoiceMuted(m: Boolean) {
        voiceMuted = m
        voiceEngine?.muted = m
    }

    /** Join the voice room: mic on, speaker on. Frames go out over
     *  the mesh (host broadcasts, client sends to the host). */
    fun startVoiceRoom() {
        if (inVoiceRoom) return
        try {
            val engine = VoiceEngine(this) { seq, bytes ->
                sendVoiceFrame(seq, bytes)
            }
            engine.muted = voiceMuted
            voiceEngine = engine
            engine.start()
            inVoiceRoom = true
        } catch (e: Exception) {
            Log.w(TAG, "voice room start failed: ${e.message}")
            voiceEngine = null
        }
    }

    fun stopVoiceRoom() {
        inVoiceRoom = false
        try { voiceEngine?.stop() } catch (_: Exception) {}
        voiceEngine = null
    }

    private fun sendVoiceFrame(seq: Long, bytes: ByteArray) {
        try {
            val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
            val line = Protocol.pack(Protocol.VOICE, currentName,
                seq.toString(), b64)
            if (isHostMode) server?.broadcastVoice(line)
            else node?.sendVoiceFrame(seq, b64)
        } catch (_: Exception) {}
    }

    // Twitch-style live room state, shared by host and viewers.
    @Volatile var liveId: String? = null
    @Volatile var liveHost: String? = null
    @Volatile var liveTitle: String? = null
    @Volatile var liveViewers: Int = 0

    // Direct video state, shared by host and viewers. The video
    // itself travels direct, not over Tor; only the announcement
    // (and the addresses to connect to) travels over the mesh.
    @Volatile var videoId: String? = null
    @Volatile var videoHost: String? = null
    @Volatile var videoTitle: String? = null
    @Volatile var videoAddrs: String? = null
    @Volatile var videoPort: Int = 0

    fun isLive(): Boolean = liveId != null
    fun isVideoLive(): Boolean = videoId != null

    /** Go live with a title. Anyone in the group can go live; the
     *  server only allows one live session at a time. The live
     *  state arrives back via the broadcast echo, so the UI updates
     *  from the listener, not from here. */
    fun startLive(title: String) {
        if (liveId != null) return
        val id = UUID.randomUUID().toString()
        val me = currentName
        if (isHostMode) {
            val srv = server
            if (srv != null) srv.startLiveSession(id, me, title)
            else { liveId = id; liveHost = me; liveTitle = title }
        } else {
            node?.sendLiveStart(id, title)
        }
    }

    fun endLive() {
        val id = liveId ?: return
        if (isHostMode) server?.endLiveSession(id)
        else node?.sendLiveEnd(id)
        liveId = null; liveHost = null; liveTitle = null
        liveViewers = 0
    }

    /** Go live with real video. The video itself goes direct, not
     *  over Tor — `addrs` is this phone's local IPs and `port` is
     *  AppConfig.VIDEO_PORT. Only the announcement travels over the
     *  mesh, so viewers know where to connect. The video state
     *  arrives back via the broadcast echo, so the UI updates from
     *  the listener, not from here. */
    fun startVideo(title: String, addrs: String, port: Int) {
        if (videoId != null) return
        val id = UUID.randomUUID().toString()
        val me = currentName
        if (isHostMode) {
            val srv = server
            if (srv != null) srv.startVideoSession(id, me, title, addrs, port)
            else {
                videoId = id; videoHost = me; videoTitle = title
                videoAddrs = addrs; videoPort = port
            }
        } else {
            node?.sendVideoStart(id, title, addrs, port)
        }
    }

    fun endVideo() {
        val id = videoId ?: return
        if (isHostMode) server?.endVideoSession(id)
        else node?.sendVideoEnd(id)
        videoId = null; videoHost = null; videoTitle = null
        videoAddrs = null; videoPort = 0
    }

    /** Love on a live video (Protocol.VIDEO_LOVE). Host broadcasts
     *  it; a client sends it to the host, which relays it. Live
     *  only, never stored. A duplicate number is refused by the
     *  host with Protocol.NAME_TAKEN — that arrives here as an
     *  onStatus message from MeshNode, not as a separate callback. */
    fun sendVideoLove(videoId: String) {
        if (isHostMode) server?.broadcastVideoLove(videoId, currentName)
        else node?.sendVideoLove(videoId)
    }

    /** Comment on a live video (Protocol.VIDEO_COMMENT). Same
     *  routing as love. Max 200 chars. */
    fun sendVideoComment(videoId: String, text: String) {
        val safe = text.take(200)
        if (isHostMode) server?.broadcastVideoComment(videoId, currentName, safe)
        else node?.sendVideoComment(videoId, safe)
    }

    /** A viewer telling the host they're watching. */
    fun joinLive() {
        if (!isHostMode) node?.sendLiveJoin()
    }

    /** Rotate the group key (host only). Generates a fresh key,
     *  broadcasts it to current members encrypted under the old
     *  key, and persists it. Members who were briefly offline can
     *  still reconnect within the grace window and pick it up;
     *  after that the old key is dead, so a removed member cannot
     *  get back in. */
    fun rotateGroupKey() {
        if (!isHostMode) return
        val srv = server ?: return
        val newB64 = srv.rotateGroupKey() ?: return
        SessionStore(this).setGroupKey(newB64)
    }

    @Volatile private var server: MeshServer? = null
    @Volatile private var node: MeshNode? = null
    @Volatile private var isHostMode = false
    @Volatile private var onionAddress: String? = null
    @Volatile private var currentKeyHolder: GroupKeyHolder? = null
    @Volatile private var currentName: String = ""
    @Volatile private var currentTtlMs: Long = 0L
    @Volatile private var foregroundStarted = false

    inner class LocalBinder : Binder() {
        fun get(): MeshService = this@MeshService
    }

    override fun onBind(intent: Intent?): IBinder {
        activityBound = true
        return binder
    }

    override fun onUnbind(intent: Intent?): Boolean {
        activityBound = false
        activityForeground = false
        return false
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        ensureForeground()
        startTicker()
        scheduleWatchdog(this)
        restoreSessionAndConnect()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureForeground()
        // START_STICKY restart after a swipe-kill arrives with a null
        // intent: restore the session instead of sitting idle.
        if (intent == null || intent.action == null) restoreSessionAndConnect()
        when (intent?.action) {
            ACTION_SEND_TEXT -> {
                val text = intent.getStringExtra(EXTRA_TEXT)
                if (!text.isNullOrEmpty()) {
                    if (currentKeyHolder == null && server == null && node == null) {
                        restoreSessionAndConnect()
                    }
                    sendTextFromAnywhere(text)
                }
            }
        }
        return START_STICKY
    }

    /** Swiping the app away kills the process on many phones even
     *  with stopWithTask=false — and Tor dies with it, since Tor is
     *  a child process. The direct restart below often never runs
     *  because the process is already dying, so the real fix is the
     *  alarm: it fires 1 s later even after the process is gone,
     *  and the receiver restarts the service (and Tor) for real.
     *  The watchdog (requested every 10 s, throttled by Android to
     *  about every minute while awake, up to about 15 minutes in
     *  deep Doze) is the safety net if that ever fails. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        try { scheduleRestart(this, 1000) } catch (_: Exception) {}
        try { scheduleWatchdog(this) } catch (_: Exception) {}
        try {
            val svc = Intent(this, MeshService::class.java)
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(svc)
            else startService(svc)
        } catch (_: Exception) {}
        super.onTaskRemoved(rootIntent)
    }

    /** Heartbeat + keepalive while the activity is gone: without
     *  this, host-death was never detected and the host swept the
     *  silent backup as stale after 90 s. */
    private fun startTicker() {
        if (ticker != null) return
        val t = Executors.newSingleThreadScheduledExecutor()
        ticker = t
        t.scheduleAtFixedRate({
            try {
                tickHeartbeat()
                node?.sendPing()
                // Tor is a child process: if it dies while the service
                // is still alive, the node/server are useless. Drop
                // them and reconnect instead of sitting connected to
                // nothing. (TorManager sets running=false when its
                // process exits, so this only fires on a real death,
                // not while Tor is still starting up.)
                val tor = TorManager.get(this@MeshService)
                if (!restoring && (server != null || node != null) &&
                    !tor.isRunning()
                ) {
                    Log.w(TAG, "Tor died under us — reconnecting")
                    try { server?.stop() } catch (_: Exception) {}
                    server = null
                    try { node?.stop() } catch (_: Exception) {}
                    node = null
                    restoreSessionAndConnect()
                } else if (!restoring && server == null && node == null) {
                    // Node/server died silently: reconnect if a session
                    // is waiting. restoreSessionAndConnect() no-ops
                    // when there is no session / auto-connect is off.
                    restoreSessionAndConnect()
                }
            } catch (_: Exception) {}
        }, 10, 10, TimeUnit.SECONDS)
    }

    /** Reconnect from the saved session after a swipe-kill, a
     *  START_STICKY restart, or a reboot. Runs off the main thread
     *  because key derivation (PBKDF2, 200k rounds) is slow. */
    @Synchronized
    private fun restoreSessionAndConnect() {
        if (restoring) return
        if (server != null || node != null) return
        val session = SessionStore(this)
        if (!session.hasSession() || !session.shouldAutoConnect()) return
        restoring = true
        Thread({
            try {
                val name = session.getName()
                val peer = session.getPeer()
                val group = session.getGroupName()
                val isHost = session.isHost()
                val isBackup = session.isBackup()
                val kh = GroupKeyHolder(null)
                val cached = session.getGroupKey()
                if (cached.isNotEmpty()) {
                    kh.setFromBase64(cached)
                } else {
                    val pass = session.getGroupPassphrase()
                    if (pass.isEmpty()) return@Thread
                    val saltB64 = CryptoUtils.effectiveSaltB64(
                        session.getGroupSalt(), group)
                    val derived = CryptoUtils.deriveKeyB64(pass, saltB64)
                    session.setGroupKey(Base64.encodeToString(
                        derived.encoded, Base64.NO_WRAP))
                    kh.set(derived)
                }
                if (!kh.hasKey()) return@Thread
                if (isHost) {
                    startAsServer(name, kh, AppConfig.DEFAULT_PORT,
                        serviceServerListener)
                } else {
                    startAsClient(name, kh, peer, AppConfig.DEFAULT_PORT,
                        serviceNodeListener, isBackup)
                }
            } catch (e: Exception) {
                Log.w(TAG, "restoreSession failed: ${e.message}")
            } finally {
                restoring = false
            }
        }, "mesh-restore").also { it.isDaemon = true; it.start() }
    }

    private fun ensureForeground() {
        if (foregroundStarted) return
        foregroundStarted = true
        val notif = buildForegroundNotification("MeshChat is running")
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(FG_NOTIF_ID, notif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC or
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING)
            } else {
                startForeground(FG_NOTIF_ID, notif)
            }
        } catch (e: Exception) {
            Log.w(TAG, "startForeground failed: ${e.message}")
            foregroundStarted = false
        }
    }

    fun getReplica(): Replica = replica
    fun getHeartbeat(): Heartbeat = heartbeat
    fun getNode(): MeshNode? = node
    fun getServer(): MeshServer? = server
    fun amHost(): Boolean = isHostMode
    fun getOnionAddress(): String? = onionAddress
    fun getElection(): ElectionCoordinator = election

    /** The live status for a UI that just attached. ChatActivity
     *  sets "Connecting..." when it opens; if the service already
     *  restored the session on its own (after a swipe-kill), the
     *  "Host live" / "Connected" status fired before the activity
     *  registered its listener — and startAsServer/startAsClient
     *  early-return without re-firing it, so the menu said
     *  "Connecting..." forever even though the host was live.
     *  Callers use this to correct the stale text on attach. */
    fun currentStatusText(): String? {
        val tor = TorManager.get(this)
        if (server != null) {
            if (!tor.isReady()) return "Starting Tor…"
            val onion = onionAddress
                ?: tor.readOnionFromDisk(SessionStore(this).getGroupName())
            return "Host live: ${shortOnion(onion)}"
        }
        if (node != null) {
            return if (tor.isReady()) "Connected" else "Starting Tor…"
        }
        return null
    }

    fun getCachedClientCount(): Int = server?.getClientCount() ?: 0
    fun getCachedBackupCount(): Int = server?.getBackupCount() ?: 0

    fun tickHeartbeat() {
        heartbeat.tick()
        if (isHostMode) heartbeat.markSelfAlive(server != null)
    }

    /** Public room (0.5.3): make sure the shared hidden-service
     *  identity is on disk before Tor starts, in every path that
     *  starts Tor for the public group (host, client, takeover).
     *  Without it a phone would publish a different onion and the
     *  group would split. Cheap and idempotent — a no-op once the
     *  identity is installed. */
    private fun ensurePublicRoomIdentity() {
        TorManager.get(this).installPublicHsIdentity()
    }

    /** A host may already be live on this group's onion (this
     *  phone was the host, died, and a backup took over). Probing
     *  first is what stops this phone publishing the same onion a
     *  second time and splitting the group in two. */
    @Volatile private var serverProbeInProgress = false

    @Synchronized
    fun startAsServer(name: String,
                      keyHolder: GroupKeyHolder,
                      port: Int,
                      listener: MeshServer.Listener) {
        ensurePublicRoomIdentity()
        if (server != null) {
            // Already live (e.g. restored by the service itself):
            // re-tell the caller the current state instead of
            // leaving it on "Connecting..." — the original
            // "Host live" fired before this UI registered.
            currentStatusText()?.let { listener.onStatus(it) }
            return
        }
        if (serverProbeInProgress) {
            listener.onStatus("Checking if another host is already live…")
            return
        }
        val group = SessionStore(this).getGroupName()
        val ownOnion = TorManager.get(this).readOnionFromDisk(group)
        if (ownOnion.isNullOrEmpty()) {
            // Brand-new group, no hidden-service identity on disk
            // yet: nobody else can be hosting this onion.
            startAsServerInternal(name, keyHolder, port, listener)
            return
        }
        serverProbeInProgress = true
        listener.onStatus("Checking if another host is already live…")
        Thread({
            try {
                val live = probeHostLive(ownOnion, name, listener)
                serverProbeInProgress = false
                if (live) {
                    // Another host is already serving this onion:
                    // demote silently and join as a client/backup
                    // instead of starting a second server.
                    val backupCapable = TorManager.get(this)
                        .hasExistingHsIdentity(group)
                    val st = SessionStore(this)
                    st.setHost(false)
                    st.setBackup(backupCapable)
                    st.setPeer(ownOnion)
                    Log.i(TAG, "startAsServer: host already live, " +
                        "joining as client/backup instead")
                    startAsClient(name, keyHolder, ownOnion, port,
                        serviceNodeListener, backupCapable)
                } else {
                    startAsServerInternal(name, keyHolder, port, listener)
                }
            } catch (e: Exception) {
                serverProbeInProgress = false
                Log.w(TAG, "startAsServer probe failed: ${e.message}")
                startAsServerInternal(name, keyHolder, port, listener)
            }
        }, "mesh-host-probe").also { it.isDaemon = true; it.start() }
    }

    /** Is a host already serving this group's onion? Starts Tor
     *  in client mode, waits for it to be ready, then probes the
     *  onion (PING — no HELLO, so no group-key proof is offered).
     *  False when Tor never becomes ready or nothing answers:
     *  the caller then hosts as normal. */
    private fun probeHostLive(onion: String, probeName: String,
                              status: MeshServer.Listener): Boolean {
        val tor = TorManager.get(this)
        val latch = CountDownLatch(1)
        val ready = AtomicBoolean(false)
        tor.start(false, object : TorManager.SimpleListener() {
            override fun onTorReady(socksPort: Int, o: String?) {
                ready.set(true)
                latch.countDown()
            }
            override fun onError(err: String?) { latch.countDown() }
            override fun onProgress(percent: Int) {
                // The probe starts Tor in client mode and waits for it
                // to bootstrap — without this the UI sits on a static
                // "Checking if another host is already live…" and looks
                // stuck. Show the bootstrap so it's clear Tor is
                // actually working.
                status.onStatus("Tor bootstrap $percent%")
            }
        }, SessionStore(this).getGroupName())
        // Short waits: Tor is ready in seconds on a warm start (cached
        // consensus/guards), and on a cold start it takes minutes, so
        // waiting 90s for it just burns time before we host anyway.
        // A live host answers the probe in a few seconds; if nothing
        // answers in 10s there is no live host to find.
        val ok = try { latch.await(30, TimeUnit.SECONDS) }
        catch (_: Exception) { false }
        if (!ok || !ready.get()) {
            Log.w(TAG, "probeHostLive: Tor not ready, assuming no host")
            return false
        }
        return tor.probeExistingHost(onion, AppConfig.DEFAULT_PORT,
            probeName, 10_000)
    }

    @Synchronized
    private fun startAsServerInternal(name: String,
                      keyHolder: GroupKeyHolder,
                      port: Int,
                      listener: MeshServer.Listener) {
        if (server != null) {
            currentStatusText()?.let { listener.onStatus(it) }
            return
        }
        // Stop the opposite role first: running as both host and
        // client delivered every message twice.
        try { node?.stop() } catch (_: Exception) {}
        node = null
        currentNodeListener = null
        isHostMode = true
        currentIsBackup = false
        currentPort = port
        currentKeyHolder = keyHolder
        currentName = name
        currentTtlMs = SessionStore(this).getMessageTtlMs()

        val s = MeshServer(name, keyHolder, port, listener, replica)
        server = s
        s.start()

        val group = SessionStore(this).getGroupName()
        val myGen = generation.get()
        TorManager.get(this).start(true, object : TorManager.SimpleListener() {
            override fun onTorReady(socksPort: Int, onion: String?) {
                if (myGen != generation.get()) return
                val resolved = onion
                    ?: TorManager.get(this@MeshService)
                        .readOnionFromDisk(group)
                onionAddress = resolved
                listener.onStatus("Host live: ${shortOnion(resolved)}")
                heartbeat.markSelfAlive(true)
                drainPendingServiceSends()
            }
            override fun onError(err: String?) {
                if (myGen != generation.get()) return
                listener.onStatus("Tor error: ${err ?: "unknown"}")
                heartbeat.markSelfAlive(false)
            }
            override fun onProgress(percent: Int) {
                if (myGen != generation.get()) return
                listener.onStatus("Tor bootstrap $percent%")
            }
        }, group)

        ensureForeground()
    }

    @Synchronized
    fun startAsClient(name: String,
                      keyHolder: GroupKeyHolder,
                      peer: String,
                      port: Int,
                      listener: MeshNode.Listener,
                      isBackup: Boolean) {
        ensurePublicRoomIdentity()
        val existingNode = node
        if (existingNode != null && !existingNode.isFatalError()) {
            currentStatusText()?.let { listener.onStatus(it) }
            return
        }
        try { node?.stop() } catch (_: Exception) {}
        node = null
        try { server?.stop() } catch (_: Exception) {}
        server = null
        isHostMode = false
        currentPeer = peer
        currentPort = port
        currentNodeListener = listener
        currentKeyHolder = keyHolder
        currentName = name
        currentTtlMs = SessionStore(this).getMessageTtlMs()

        val group = SessionStore(this).getGroupName()
        // Legacy sessions joined before every-phone-is-a-backup may
        // still carry isBackup=false even though this phone holds
        // the group's hidden-service identity. Derive it here so
        // takeover works without the user having to re-join.
        val effectiveBackup = isBackup ||
            TorManager.get(this).hasExistingHsIdentity(group)
        if (effectiveBackup && !isBackup) {
            SessionStore(this).setBackup(true)
        }
        currentIsBackup = effectiveBackup
        val myGen = generation.get()
        TorManager.get(this).start(false, object : TorManager.SimpleListener() {
            override fun onTorReady(socksPort: Int, onion: String?) {
                if (myGen != generation.get()) return
                heartbeat.setCurrentHost(peer)
                val n = MeshNode(name, keyHolder, this@MeshService, peer, port,
                    listener, replica, heartbeat, election, effectiveBackup)
                node = n
                n.start()
                drainPendingServiceSends()
            }
            override fun onError(err: String?) {
                if (myGen != generation.get()) return
                listener.onStatus("Tor error: ${err ?: "unknown"}")
            }
            override fun onProgress(percent: Int) {
                if (myGen != generation.get()) return
                listener.onStatus("Tor bootstrap $percent%")
            }
        }, group)

        ensureForeground()
    }

    /** Promote this backup to host when the leader is dead and
     *  this device is the election winner (earliest joiner). Before
     *  this, onHostDead only logged and backups reconnected to the
     *  dead host forever — takeover was dead code. */
    private fun promoteIfBackupWinner() {
        if (isHostMode || !currentIsBackup) return
        val kh = currentKeyHolder ?: return
        election.pruneDead()
        val winner = election.pickWinner() ?: return
        if (winner != currentName) {
            Log.i(TAG, "host dead, winner is $winner (not me)")
            currentNodeListener?.onStatus("Host is gone — $winner should take over")
            return
        }
        // Takeover only works if this backup holds the public
        // room's hidden-service identity (installed from the
        // build-time keys — every phone has it). Without it, Tor
        // would publish a brand-new onion on promotion and no
        // other client could ever find the new host.
        ensurePublicRoomIdentity()
        val groupName = SessionStore(this).getGroupName()
        if (!TorManager.get(this).hasExistingHsIdentity(groupName)) {
            Log.w(TAG, "host dead, I won but have no host identity — cannot take over")
            currentNodeListener?.onStatus(
                "Host is gone and I can't take over — public room " +
                "identity is missing, rebuild the app")
            return
        }
        Log.i(TAG, "host dead, I won the election — promoting to host")
        try { node?.stop() } catch (_: Exception) {}
        node = null
        isHostMode = true
        currentIsBackup = false
        SessionStore(this).setHost(true)
        SessionStore(this).setBackup(false)
        val nodeListener = currentNodeListener
        val serverListener = serviceServerListener
        val s = MeshServer(currentName, kh, currentPort, serverListener, replica)
        server = s
        s.start()
        // Tor is already running (client mode); re-use it as a host
        // by restarting Tor in publish mode for the same group.
        val group = groupName
        val myGen = generation.get()
        TorManager.get(this).start(true, object : TorManager.SimpleListener() {
            override fun onTorReady(socksPort: Int, onion: String?) {
                if (myGen != generation.get()) return
                onionAddress = onion ?: TorManager.get(this@MeshService).readOnionFromDisk(group)
                nodeListener?.onStatus("You are now the host")
                heartbeat.markSelfAlive(true)
            }
            override fun onError(err: String?) {
                if (myGen != generation.get()) return
                nodeListener?.onStatus("Tor error: ${err ?: "unknown"}")
            }
        }, group)
        try { onPromotedToHost?.invoke() } catch (_: Exception) {}
    }

    override fun onDestroy() {
        try { ticker?.shutdownNow() } catch (_: Exception) {}
        ticker = null
        // System kill / crash: come back in 1 s if the user is still
        // meant to be connected. Leaving a group turns auto-connect
        // off, so this never resurrects a group the user left.
        try {
            val s = SessionStore(this)
            if (s.hasSession() && s.shouldAutoConnect()) {
                scheduleRestart(this, 1000)
            }
        } catch (_: Exception) {}
        stopAll()
        super.onDestroy()
    }

    fun stopAll() {
        stopVoiceRoom()
        liveId = null; liveHost = null; liveTitle = null
        liveViewers = 0
        generation.incrementAndGet()
        try { server?.stop() } catch (_: Exception) {}
        server = null
        try { node?.stop() } catch (_: Exception) {}
        node = null
        currentNodeListener = null
        onPromotedToHost = null
        election.clear()
        heartbeat.clear()
        // Old-group history must not be replayed to a new group.
        replica.clear()
        currentKeyHolder = null
        try { TorManager.get(this).stop() } catch (_: Exception) {}
        if (foregroundStarted) {
            @Suppress("DEPRECATION")
            try { stopForeground(true) } catch (_: Exception) {}
            foregroundStarted = false
        }
        stopSelf()
    }

    private fun drainPendingServiceSends() {
        val queued: List<String>
        synchronized(pendingServiceSends) {
            if (pendingServiceSends.isEmpty()) return
            queued = ArrayList(pendingServiceSends)
            pendingServiceSends.clear()
        }
        for (t in queued) sendTextFromAnywhere(t)
    }

    private fun sendTextFromAnywhere(text: String) {
        val kh = currentKeyHolder
        if (kh == null || !kh.hasKey()) {
            // Not restored yet (e.g. a notification reply while the
            // service was restarting): queue it instead of dropping it.
            synchronized(pendingServiceSends) {
                if (pendingServiceSends.size < 20) pendingServiceSends.add(text)
            }
            return
        }
        val key = kh.get() ?: return
        val ts = System.currentTimeMillis()
        val msgId = UUID.randomUUID().toString()
        val name = currentName.ifEmpty { "Me" }
        val ttl = currentTtlMs

        val srv = server
        val nd = node

        if (srv == null && nd == null) {
            // Connected to Tor but no role yet: queue, don't drop.
            synchronized(pendingServiceSends) {
                if (pendingServiceSends.size < 20) pendingServiceSends.add(text)
            }
            return
        }
        if (srv != null && isHostMode) {
            try {
                val safe = text.replace('\u0001', ' ')
                val plain = "MSG\u0001$name\u0001$ts\u0001$safe\u0001$ttl"
                val cipher = CryptoUtils.encrypt(plain, key)
                val line = Protocol.pack(Protocol.MSG, msgId, cipher)
                srv.sendFromHost(line)
            } catch (e: Exception) {
                Log.w(TAG, "sendTextFromAnywhere (host) failed: ${e.message}")
            }
        } else if (nd != null) {
            try { nd.sendChat(text, msgId, null, null, ttl, ts) }
            catch (_: Exception) {}
        }
    }

    fun showChatNotification(sender: String, message: String) {
        val intent = Intent(this, ChatActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pi = PendingIntent.getActivity(this, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= 23)
                    PendingIntent.FLAG_IMMUTABLE else 0))

        // Inline reply straight from the notification. RemoteInput
        // needs a MUTABLE pending intent on Android 12+.
        val replyIntent = Intent(this, ReplyReceiver::class.java).apply {
            action = ReplyReceiver.ACTION_REPLY
        }
        val replyPi = PendingIntent.getBroadcast(this, 0, replyIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= 31)
                    PendingIntent.FLAG_MUTABLE else 0))
        val remoteInput = RemoteInput.Builder(ReplyReceiver.KEY_TEXT)
            .setLabel("Reply")
            .build()
        val replyAction = Notification.Action.Builder(
            android.R.drawable.ic_dialog_email, "Reply", replyPi)
            .addRemoteInput(remoteInput)
            .build()

        val notification = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, CHAT_CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION") Notification.Builder(this)
        }
            .setContentTitle(sender)
            .setContentText(message)
            .setSmallIcon(android.R.drawable.ic_dialog_email)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .addAction(replyAction)
            .build()

        val nm = getSystemService(Context.NOTIFICATION_SERVICE)
                as NotificationManager
        nm.notify(CHAT_NOTIF_ID, notification)
    }

    fun clearChatNotifications(@Suppress("UNUSED_PARAMETER") activeGroup: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE)
                as NotificationManager
        nm.cancel(CHAT_NOTIF_ID)
    }

    private fun buildForegroundNotification(text: String): Notification {
        val intent = Intent(this, ChatActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pi = PendingIntent.getActivity(this, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= 23)
                    PendingIntent.FLAG_IMMUTABLE else 0))

        val builder = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION") Notification.Builder(this)
        }
        return builder
            .setContentTitle("MeshChat")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_share)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE)
                    as NotificationManager
            nm.createNotificationChannel(NotificationChannel(
                CHANNEL_ID, "MeshChat Service",
                NotificationManager.IMPORTANCE_LOW))
            // Chat messages: HIGH so they actually alert instantly
            // instead of sitting silently in the low-priority service
            // channel they used to share.
            val chat = NotificationChannel(
                CHAT_CHANNEL_ID, "MeshChat Messages",
                NotificationManager.IMPORTANCE_HIGH)
            chat.description = "New messages in your groups"
            nm.createNotificationChannel(chat)
        }
    }

    private fun shortOnion(o: String?): String {
        if (o.isNullOrEmpty()) return "—"
        if (o.length <= 16) return o
        return o.substring(0, 6) + "…" + o.substring(o.length - 6)
    }

    companion object {
        private const val TAG = "MeshTrace"
        private const val RESTART_REQUEST_CODE = 1001
        private const val WATCHDOG_REQUEST_CODE = 1002

        /** One-shot restart alarm, e.g. 1 s after a swipe-kill. */
        fun scheduleRestart(ctx: Context, delayMs: Long) {
            scheduleAlarm(ctx, ServiceRestartReceiver.ACTION_RESTART,
                RESTART_REQUEST_CODE, delayMs)
        }

        /** Repeating watchdog, requested every 10 seconds: re-arms itself
         *  on every fire. Android throttles exact alarms to about every
         *  minute while awake, up to about 15 minutes in deep Doze. */
        fun scheduleWatchdog(ctx: Context) {
            scheduleAlarm(ctx, ServiceRestartReceiver.ACTION_WATCHDOG,
                WATCHDOG_REQUEST_CODE,
                ServiceRestartReceiver.WATCHDOG_INTERVAL_MS)
        }

        private fun scheduleAlarm(ctx: Context, action: String,
                                  requestCode: Int, delayMs: Long) {
            try {
                val am = ctx.getSystemService(Context.ALARM_SERVICE)
                    as? AlarmManager ?: return
                val pi = PendingIntent.getBroadcast(
                    ctx, requestCode,
                    Intent(ctx, ServiceRestartReceiver::class.java)
                        .setAction(action),
                    PendingIntent.FLAG_UPDATE_CURRENT or
                        PendingIntent.FLAG_IMMUTABLE)
                val at = System.currentTimeMillis() + delayMs
                if (Build.VERSION.SDK_INT >= 23) {
                    am.setExactAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP, at, pi)
                } else {
                    am.setExact(AlarmManager.RTC_WAKEUP, at, pi)
                }
            } catch (e: Exception) {
                Log.w(TAG, "scheduleAlarm failed: ${e.message}")
            }
        }
        private const val CHANNEL_ID = "meshchat_service_channel"
        private const val CHAT_CHANNEL_ID = "meshchat_messages"
        private const val CHAT_NOTIF_ID = 101
        private const val FG_NOTIF_ID = 100

        const val ACTION_SEND_TEXT = "com.bitzlink.ACTION_SEND_TEXT"
        const val EXTRA_TEXT = "com.bitzlink.EXTRA_TEXT"

        const val STATUS_HOST_ALREADY_LIVE = "HOST_ALREADY_LIVE"
    }
}