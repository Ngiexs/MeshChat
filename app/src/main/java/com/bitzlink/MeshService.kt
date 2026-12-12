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
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Base64
import android.util.Log
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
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
    // True from the moment a connect starts until the node or
    // server exists (or Tor errors). Tor bootstrap takes
    // seconds to minutes; without this the ticker re-restored
    // every 10 s during bootstrap, stacking Tor listeners and
    // duplicate nodes fighting over one ghost number.
    @Volatile private var connectInProgress = false
    // True while history replay is arriving: no notifications
    // for old messages.
    @Volatile private var replaying = false
    private val pendingServiceSends = ArrayList<String>()
    private var ticker: ScheduledExecutorService? = null

    fun setActivityForeground(v: Boolean) { activityForeground = v }

    /** One listener for MeshNode / MeshServer, owned by the service.
     *  Forwards to the activity when it is listening, and notifies
     *  when it is not in the foreground. */
    val serviceNodeListener = object : MeshNode.Listener {
        override fun onMessage(m: PeerState.ChatMessage, msgId: String?) {
            activityNodeListener?.onMessage(m, msgId)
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
        override fun onPost(postId: String, author: String, ts: Long, text: String,
                            photoMime: String?, photoB64: String?) {
            activityNodeListener?.onPost(postId, author, ts, text,
                photoMime, photoB64)
        }
        override fun onPostComment(postId: String, author: String, ts: Long, text: String,
                                   commentId: String?) {
            activityNodeListener?.onPostComment(postId, author, ts, text,
                commentId)
        }
        override fun onPoll(postId: String, author: String, ts: Long,
                            question: String, opt1: String, opt2: String) {
            activityNodeListener?.onPoll(postId, author, ts, question,
                opt1, opt2)
        }
        override fun onVote(postId: String, voter: String, optionIndex: Int) {
            activityNodeListener?.onVote(postId, voter, optionIndex)
        }
        override fun onReactionRemoved(sender: String, targetSig: String, emoji: String) {
            activityNodeListener?.onReactionRemoved(sender, targetSig, emoji)
        }
        override fun onGroupKeyRotated(newKeyB64: String) {
            activityNodeListener?.onGroupKeyRotated(newKeyB64)
        }
        override fun onCity(name: String, city: String) {
            recordCity(name, city)
            activityNodeListener?.onCity(name, city)
        }
        override fun onCallRing(from: String) {
            synchronized(callLock) {
            if (inCall || callPeer != null) {
                try { node?.sendCall(from, Protocol.CALL_DECLINE) } catch (_: Exception) {}
                return
            }
            callPeer = from
            callOutgoing = false
            callRingStartedMs = System.currentTimeMillis()
            armCallTimeout()
            if (isActivityLiveForCalls()) {
                activityNodeListener?.onCallRing(from)
            } else {
                // Fix 2: no activity in the foreground to show
                // the ringing dialog — notify + ring here.
                showIncomingCallNotification(from)
                startCallRingtone()
            }
                    }
        }
        override fun onCallAccept(from: String) {
            synchronized(callLock) {
            if (callPeer == from && callOutgoing) {
                disarmCallTimeout()
                cancelIncomingCall()
                if (beginCallAudio(from)) {
                    activityNodeListener?.onCallAccept(from)
                } else {
                    // Audio failed to start: hang up instead of
                    // showing an in-call bar for a dead call.
                    endCall()
                    activityNodeListener?.onCallEnd(from)
                }
            }
                    }
        }
        override fun onCallDecline(from: String) {
            synchronized(callLock) {
            if (callPeer == from) {
                disarmCallTimeout()
                cancelIncomingCall()
                callPeer = null
                callOutgoing = false
                callRingStartedMs = 0L
                activityNodeListener?.onCallDecline(from)
            }
                    }
        }
        override fun onCallEnd(from: String) {
            synchronized(callLock) {
            if (callPeer == from) {
                disarmCallTimeout()
                cancelIncomingCall()
                callPeer = null
                inCall = false
                callOutgoing = false
                callRingStartedMs = 0L
                stopCallAudio()
                activityNodeListener?.onCallEnd(from)
            }
                    }
        }
        override fun onCallAudio(from: String, seq: Long, audioB64: String) {
            playCallFrame(from, seq, audioB64)
        }
        override fun onReplayBegin() {
            replaying = true
            activityNodeListener?.onReplayBegin()
        }
        override fun onReplayEnd() {
            replaying = false
            activityNodeListener?.onReplayEnd()
        }
    }

    val serviceServerListener = object : MeshServer.Listener {
        override fun onMessage(m: PeerState.ChatMessage, msgId: String?) {
            activityServerListener?.onMessage(m, msgId)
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
        override fun onPost(postId: String, author: String, ts: Long, text: String,
                            photoMime: String?, photoB64: String?) {
            activityServerListener?.onPost(postId, author, ts, text,
                photoMime, photoB64)
        }
        override fun onPostComment(postId: String, author: String, ts: Long, text: String,
                                   commentId: String?) {
            activityServerListener?.onPostComment(postId, author, ts, text,
                commentId)
        }
        override fun onPoll(postId: String, author: String, ts: Long,
                            question: String, opt1: String, opt2: String) {
            activityServerListener?.onPoll(postId, author, ts, question,
                opt1, opt2)
        }
        override fun onVote(postId: String, voter: String, optionIndex: Int) {
            activityServerListener?.onVote(postId, voter, optionIndex)
        }
        override fun onReactionRemoved(sender: String, targetSig: String, emoji: String) {
            activityServerListener?.onReactionRemoved(sender, targetSig, emoji)
        }
        override fun onGroupKeyRotated(newKeyB64: String) {
            activityServerListener?.onGroupKeyRotated(newKeyB64)
        }
        override fun onCity(name: String, city: String) {
            recordCity(name, city)
            activityServerListener?.onCity(name, city)
        }
        override fun onIdentityKeyKnown(name: String) {
            retryPendingHostDmFor(name)
        }
        override fun onCallRing(from: String) {
            synchronized(callLock) {
            if (inCall || callPeer != null) {
                try { server?.sendCallTo(from, Protocol.CALL_DECLINE) } catch (_: Exception) {}
                return
            }
            callPeer = from
            callOutgoing = false
            callRingStartedMs = System.currentTimeMillis()
            armCallTimeout()
            if (isActivityLiveForCalls()) {
                activityServerListener?.onCallRing(from)
            } else {
                // Fix 2: no activity in the foreground to show
                // the ringing dialog — notify + ring here.
                showIncomingCallNotification(from)
                startCallRingtone()
            }
                    }
        }
        override fun onCallAccept(from: String) {
            synchronized(callLock) {
            if (callPeer == from && callOutgoing) {
                disarmCallTimeout()
                cancelIncomingCall()
                if (beginCallAudio(from)) {
                    activityServerListener?.onCallAccept(from)
                } else {
                    // Audio failed to start: hang up instead of
                    // showing an in-call bar for a dead call.
                    endCall()
                    activityServerListener?.onCallEnd(from)
                }
            }
                    }
        }
        override fun onCallDecline(from: String) {
            synchronized(callLock) {
            if (callPeer == from) {
                disarmCallTimeout()
                cancelIncomingCall()
                callPeer = null
                callOutgoing = false
                callRingStartedMs = 0L
                activityServerListener?.onCallDecline(from)
            }
                    }
        }
        override fun onCallEnd(from: String) {
            synchronized(callLock) {
            if (callPeer == from) {
                disarmCallTimeout()
                cancelIncomingCall()
                callPeer = null
                inCall = false
                callOutgoing = false
                callRingStartedMs = 0L
                stopCallAudio()
                activityServerListener?.onCallEnd(from)
            }
                    }
        }
        override fun onCallAudio(from: String, seq: Long, audioB64: String) {
            playCallFrame(from, seq, audioB64)
        }
    }

    // --- City labels -------------------------------------------------
    // "City, Country" only, host + backups only. Stored in memory
    // only — never in the replica, never on disk, never lat/lon.
    private val cities = java.util.concurrent.ConcurrentHashMap<String, String>()
    @Volatile private var myCity: String? = null

    private fun recordCity(name: String, city: String) {
        if (city.isEmpty()) cities.remove(name)
        else CityLabel.sanitize(city)
            ?.takeIf { CityLabel.isMajorCityLabel(it) }
            ?.let { cities[name] = it }
    }

    fun getCities(): Map<String, String> = cities.toMap()
    fun getMyCity(): String? = myCity
    fun isEffectiveBackup(): Boolean = currentIsBackup || isHostMode

    /** Share my city, if I am the host or a backup and sharing is
     *  on. Hosts announce through their own server; backups send
     *  to the host, which relays it (and only accepts CITY from
     *  backups). Regular members never call this. */
    fun announceMyCity(city: String) {
        val clean = CityLabel.sanitize(city) ?: return
        myCity = clean
        if (isHostMode) {
            server?.announceCity(currentName, clean)
        } else {
            node?.sendCity(clean)
        }
    }

    /** Stop sharing my city: clear it locally and tell the group
     *  to drop my label. */
    fun clearMyCity() {
        val name = currentName
        myCity = null
        if (name.isEmpty()) return
        cities.remove(name)
        if (isHostMode) server?.clearCity(name)
        else node?.sendCity("")
    }

    /** The ONE place chat notifications are posted. The body
     *  is never shown: a lock-screen notification must not
     *  carry plaintext (DM or group), only that a message
     *  arrived and from which ghost. Inline reply still works.
     *  Suppressed while history replay is arriving. */
    private fun notifyIncoming(m: PeerState.ChatMessage) {
        if (m.mine) return
        if (activityForeground) return
        if (replaying) return
        val s = SessionStore(this)
        if (s.isMuted() || s.isQuietNow()) return
        val body = when {
            m.isPrivate -> "\uD83D\uDD12 Private message"
            m.isImage -> "\uD83D\uDCF7 Photo"
            else -> "New message"
        }
        showChatNotification(m.sender, body)
    }



    // ── Private calls (1-to-1, in a DM, over Tor) ──────────────
    // The group voice room is gone; a call is just you and one
    // other ghost. Signalling and audio travel inside sealed
    // CALL_SEAL envelopes broadcast to the room — only the
    // target can open them, so the host cannot tell who is
    // calling whom. Audio is IMA-ADPCM (~8 KB/s), encrypted
    // with the ECDH identity key shared with the other ghost
    // (same derivation as private DM text). The sender epoch
    // key is used only while the peer's identity public key is
    // genuinely unknown; once it is known, a frame that does
    // not open under ECDH is dropped, never downgraded.
    // All call-state transitions hold callLock: they are driven
    // from network threads, the UI and the timeout handler.
    private val callLock = Object()
    @Volatile var callPeer: String? = null
        private set
    @Volatile var callOutgoing: Boolean = false
        private set
    @Volatile var inCall: Boolean = false
        private set
    private var callEngine: VoiceEngine? = null
    private var callMuted = false
    /** Fix 1: when the current ring started (0 = no ring). The
     *  activity reads the elapsed time so its own 30 s timeout
     *  counts from the ring, not from when its dialog opened. */
    @Volatile var callRingStartedMs: Long = 0L
        private set
    /** Fix 1: service-side ring timeout, armed on every ring. */
    private val callTimeoutHandler = Handler(Looper.getMainLooper())
    private val callTimeoutRunnable = Runnable { onCallRingTimeout() }
    /** Fix 2: ringtone played by the service itself, only on
     *  the notification path (no activity in the foreground). */
    private var callRingtone: Ringtone? = null

    fun isCallMuted(): Boolean = callMuted
    fun setCallMuted(m: Boolean) {
        callMuted = m
        callEngine?.muted = m
    }

    /** Ring `peer`: send CALL_RING and wait for their answer.
     *  Returns false when the ring was not sent — either already
     *  in a call, or the peer's identity key is not known yet.
     *  A sealed ring needs their key, and there is no plaintext
     *  fallback for call signalling, so the caller waits for
     *  the key instead of ringing blind. */
    fun startCall(peer: String): Boolean {
        synchronized(callLock) {
            if (inCall || callPeer != null) return false
            if (!IdentityKeys.hasPeerPublic(peer)) return false
            // Send first, commit state only on success: a ring
            // that never left the phone must not leave the UI
            // showing "Calling…" for a call nobody received.
            val sent = try {
                if (isHostMode)
                    server?.sendCallTo(peer, Protocol.CALL_RING) == true
                else node?.sendCall(peer, Protocol.CALL_RING) == true
            } catch (_: Exception) { false }
            if (!sent) return false
            callPeer = peer
            callOutgoing = true
            callRingStartedMs = System.currentTimeMillis()
            armCallTimeout()
            return true
        }
    }

    // Sealed DMs the host tried to send before the
    // recipient's identity key was known: msgId ->
    // (target, plain). Retried when the server learns that
    // peer's key (onIdentityKeyKnown); dropped if the service
    // stops first. In memory only — a held DM never touches
    // the wire in a form the room could read.
    private val pendingHostDm =
        ConcurrentHashMap<String, Triple<String, String, Long>>()

    private fun holdHostDm(target: String, msgId: String,
                           plain: String) {
        val now = System.currentTimeMillis()
        val expired = pendingHostDm.filter {
            now - it.value.third > HELD_DM_MAX_AGE_MS }.keys
        for (id in expired) pendingHostDm.remove(id)
        if (pendingHostDm.size >= HELD_DM_CAP &&
            !pendingHostDm.containsKey(msgId)) return
        pendingHostDm[msgId] = Triple(target, plain, now)
    }

    /** Send a DM from the host: seal + broadcast via the
     *  server. Returns true if it went out now, false if it
     *  is held — until the recipient's identity key arrives,
     *  or until a server exists at all. A DM composed while
     *  the server is down is held, never silently lost while
     *  the UI shows its bubble. */
    fun sendHostDm(target: String, msgId: String,
                   plain: String): Boolean {
        val srv = server
        if (srv != null && srv.sendPrivateTo(target, msgId, plain))
            return true
        holdHostDm(target, msgId, plain)
        return false
    }

    /** Retry host DMs held for this peer now that their
     *  identity key is known. A DM that still cannot be
     *  sealed is held once more. */
    private fun retryPendingHostDmFor(target: String) {
        val srv = server ?: return
        val now = System.currentTimeMillis()
        val due = ArrayList<Triple<String, String, String>>()
        for ((id, entry) in pendingHostDm) {
            if (now - entry.third > HELD_DM_MAX_AGE_MS) {
                pendingHostDm.remove(id)
            } else if (entry.first == target &&
                pendingHostDm.remove(id) != null)
                due.add(Triple(id, entry.first, entry.second))
        }
        for ((msgId, tgt, plain) in due) {
            if (!srv.sendPrivateTo(tgt, msgId, plain))
                holdHostDm(tgt, msgId, plain)
        }
    }

    /** Retry every held host DM (e.g. the server just came
     *  up after DMs were composed while it was down). */
    private fun retryAllPendingHostDm() {
        for (target in pendingHostDm.values.map { it.first }
            .distinct()) retryPendingHostDmFor(target)
    }

    /** Apply the cover-traffic drawer toggle to the live node
     *  and server (Feature 6). Called after either is created,
     *  and from the drawer toggle itself. */
    fun applyCoverTrafficSetting() {
        val on = SessionStore(this).isCoverTrafficEnabled()
        node?.coverTrafficEnabled = on
        server?.coverTrafficEnabled = on
    }

    /** " via obfs4 bridge" style suffix for status text, so
     *  Dylon can tell bridges are actually in use. Mode name
     *  only — bridge addresses never reach status or logs. */
    private fun bridgeSuffix(): String =
        TorBridges.statusSuffix(this)

    /** Bridge settings changed in the drawer: restart the
     *  live session so Tor comes back with the new torrc.
     *  Unlike stopAll this keeps the replica, activity
     *  listeners, keys and foreground state — only the
     *  node/server and the Tor process cycle. TorManager.stop
     *  + start joins the old Tor thread before the new one
     *  touches the shared tor_data dir, so no orphan Tor.
     *  Returns true when a live session was restarted; false
     *  when there was nothing live (settings then simply
     *  apply on the next connect). If bridges are on but
     *  unusable, TorManager fails closed and the status
     *  line says why — never a silent direct connection. */
    @Synchronized
    fun restartForBridgeChange(): Boolean {
        val name = currentName
        val kh = currentKeyHolder
        val live = server != null || node != null ||
            connectInProgress || serverProbeInProgress
        if (!live || name.isEmpty() || kh == null) {
            // Nothing to restart. Stop any Tor left running
            // (e.g. a host probe) so the next start reads the
            // new bridge settings instead of reusing the old
            // process and its old torrc.
            try { TorManager.get(this).stop() }
            catch (_: Exception) {}
            return false
        }
        val wasHost = isHostMode
        val peer = currentPeer
        val port = currentPort
        val backup = currentIsBackup
        val nodeListener = currentNodeListener
            ?: serviceNodeListener
        endCall()
        // Invalidate callbacks from the Tor/node being torn
        // down, so a late onTorReady/onError from the old
        // generation cannot create a second node or status.
        generation.incrementAndGet()
        try { server?.stop() } catch (_: Exception) {}
        server = null
        try { node?.stop() } catch (_: Exception) {}
        node = null
        connectInProgress = false
        serverProbeInProgress = false
        restoring = false
        heartbeat.clear()
        try { TorManager.get(this).stop() } catch (_: Exception) {}
        if (wasHost) {
            startAsServer(name, kh, port, serviceServerListener)
        } else {
            startAsClient(name, kh, peer, port, nodeListener,
                backup)
        }
        return true
    }

    /** Accept an incoming ring from `callPeer`. */
    fun acceptCall() {
        synchronized(callLock) {
        val peer = callPeer ?: return
        // No identity key for the caller: no audible call is
        // possible — ECDH audio needs it, and the epoch
        // fallback needs their sender key too. Decline
        // instead of accepting a call that can never carry
        // audio (the caller retries once keys are exchanged).
        if (!IdentityKeys.hasPeerPublic(peer)) {
            declineCall()
            return
        }
        disarmCallTimeout()
        cancelIncomingCall()
        val sent = try {
            if (isHostMode)
                server?.sendCallTo(peer, Protocol.CALL_ACCEPT) == true
            else node?.sendCall(peer, Protocol.CALL_ACCEPT) == true
        } catch (_: Exception) { false }
        if (!sent) {
            // The accept never left the phone: clear the ring
            // instead of opening audio for a call the caller
            // thinks is still ringing.
            callPeer = null
            callOutgoing = false
            callRingStartedMs = 0L
            notifyActivityCallEnd(peer)
            return
        }
        if (!beginCallAudio(peer)) {
            // Audio failed to start: tell the peer the call is
            // over and clear the state — never show an in-call
            // bar for a call with no audio.
            endCall()
            return
        }
        // The caller learns the call started from the peer's
        // CALL_ACCEPT, but the callee gets nothing back — so
        // tell this UI directly, or the callee would have audio
        // with no in-call bar and no way to hang up.
        notifyActivityCallAccept(peer)
        }
    }

    private fun notifyActivityCallEnd(peer: String) {
        if (isHostMode) activityServerListener?.onCallEnd(peer)
        else activityNodeListener?.onCallEnd(peer)
    }

    private fun notifyActivityCallAccept(peer: String) {
        if (isHostMode) activityServerListener?.onCallAccept(peer)
        else activityNodeListener?.onCallAccept(peer)
    }

    /** Decline an incoming ring. */
    fun declineCall() {
        synchronized(callLock) {
        val peer = callPeer ?: return
        disarmCallTimeout()
        cancelIncomingCall()
        callPeer = null
        callOutgoing = false
        callRingStartedMs = 0L
        try {
            if (isHostMode) server?.sendCallTo(peer, Protocol.CALL_DECLINE)
            else node?.sendCall(peer, Protocol.CALL_DECLINE)
        } catch (_: Exception) {}
        }
    }

    /** Hang up: stop audio and tell the peer. */
    fun endCall() {
        synchronized(callLock) {
        val peer = callPeer
        disarmCallTimeout()
        cancelIncomingCall()
        callPeer = null
        inCall = false
        callOutgoing = false
        callRingStartedMs = 0L
        stopCallAudio()
        if (peer != null) {
            try {
                if (isHostMode) server?.sendCallTo(peer, Protocol.CALL_END)
                else node?.sendCall(peer, Protocol.CALL_END)
            } catch (_: Exception) {}
        }
        }
    }

    /** Start call audio for `peer`. Returns false when the
     *  engine fails to start, so the caller can hang up
     *  instead of leaving a zombie call with no audio. */
    private fun beginCallAudio(peer: String): Boolean {
        if (inCall) return true
        try {
            val engine = VoiceEngine(this) { seq, bytes ->
                sendCallAudioFrame(peer, seq, bytes)
            }
            engine.muted = callMuted
            callEngine = engine
            if (!engine.start()) {
                // Mic/record failure is reported, not swallowed:
                // the caller hangs up instead of showing an
                // in-call bar for a call with no audio.
                callEngine = null
                return false
            }
            inCall = true
            return true
        } catch (e: Exception) {
            Log.w(TAG, "call audio start failed: ${e.message}")
            callEngine = null
            return false
        }
    }

    private fun stopCallAudio() {
        inCall = false
        try { callEngine?.stop() } catch (_: Exception) {}
        callEngine = null
    }

    private fun sendCallAudioFrame(peer: String, seq: Long, bytes: ByteArray) {
        try {
            // Fix 3: ECDH identity-key audio first — the host
            // holds neither private key, so it cannot decrypt.
            // Fall back to the sender epoch key only when the
            // peer's public key is unknown (it has not announced
            // yet). There is no plain-Base64 last resort: if
            // neither encryption works the frame is dropped
            // outright, never sent in a form the host could
            // decode and hear.
            // Epoch fallback ONLY while the peer's identity
            // key is genuinely unknown. Once it is known, a
            // frame that fails ECDH is dropped — downgrading
            // to the host-held epoch key would let the host
            // hear a call it should not be able to.
            val b64 = IdentityKeys.encryptCallAudio(peer, bytes)
                ?: if (!IdentityKeys.hasPeerPublic(peer))
                    SenderKeys.encryptVoice(bytes) else null
                ?: return
            if (isHostMode) server?.sendCallAudioTo(peer, seq, b64)
            else node?.sendCallAudio(peer, seq, b64)
        } catch (_: Exception) {}
    }

    /** Incoming call-audio frame: only when I am in a call with
     *  this peer. Fix 3: try the ECDH call key first. The epoch
     *  key is only tried when the peer's public key is unknown.
     *  A frame that fails every decryption is dropped outright
     *  and never played: ECDH ciphertext played as ADPCM would
     *  be loud garbage, and there is no plain-audio sender left
     *  in the room to fall back to (old builds cannot join
     *  since the PBKDF2 600k change, and current builds never
     *  send unencrypted audio). */
    private fun playCallFrame(from: String, seq: Long, audioB64: String) {
        if (!inCall || callPeer != from) return
        try {
            val keyKnown = IdentityKeys.hasPeerPublic(from)
            val raw: ByteArray? = if (keyKnown) {
                IdentityKeys.decryptCallAudio(from, audioB64)
            } else {
                SenderKeys.decryptVoice(from, audioB64)
            }
            if (raw == null) return
            callEngine?.playFrame(from, seq,
                Base64.encodeToString(raw, Base64.NO_WRAP))
        } catch (_: Exception) {}
    }

    // ── Call ring timeout (Fix 1) + incoming-call
    //    notification (Fix 2) ──────────────────────────────

    /** True when an activity is in the foreground to show the
     *  ringing dialog itself. Otherwise the service notifies
     *  (Fix 2) and owns the timeout (Fix 1). */
    private fun isActivityLiveForCalls(): Boolean {
        return (activityNodeListener != null ||
            activityServerListener != null) && activityForeground
    }

    private fun armCallTimeout() {
        callTimeoutHandler.removeCallbacks(callTimeoutRunnable)
        callTimeoutHandler.postDelayed(callTimeoutRunnable,
            CALL_RING_TIMEOUT_MS)
    }

    private fun disarmCallTimeout() {
        callTimeoutHandler.removeCallbacks(callTimeoutRunnable)
    }

    /** Milliseconds since the current ring started (0 = no ring). */
    fun callRingElapsedMs(): Long {
        val start = callRingStartedMs
        if (start == 0L) return 0L
        return (System.currentTimeMillis() - start).coerceAtLeast(0L)
    }

    /** Fix 1 (service side): the backstop for when no activity
     *  is handling the ring — the activity arms its own 30 s
     *  timeout and owns the UI, so this only acts when the
     *  activity is not live for calls. Outgoing: hang up
     *  (covers the offline target, whose ring the host drops
     *  silently). Incoming: auto-decline. */
    private fun onCallRingTimeout() {
        val peer = callPeer ?: return
        if (inCall) return
        if (isActivityLiveForCalls()) return
        if (callOutgoing) endCall() else declineCall()
    }

    private fun startCallRingtone() {
        try {
            stopCallRingtone()
            val uri = RingtoneManager.getDefaultUri(
                RingtoneManager.TYPE_RINGTONE)
            callRingtone = RingtoneManager.getRingtone(this, uri)
            callRingtone?.play()
        } catch (_: Exception) {}
    }

    private fun stopCallRingtone() {
        try { callRingtone?.stop() } catch (_: Exception) {}
        callRingtone = null
    }

    /** Stop the service ringtone and clear the incoming-call
     *  notification. Called on answer, decline, hang-up and
     *  timeout — every path out of a ring. */
    private fun cancelIncomingCall() {
        stopCallRingtone()
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE)
                    as NotificationManager
            nm.cancel(CALL_NOTIF_ID)
        } catch (_: Exception) {}
    }

    /** App lock: while locked, every notification tap target
     *  goes to the lock screen instead of ChatActivity, with
     *  the original intent carried as the return intent —
     *  unlocking replays it (call extras and all), so a call
     *  can be answered from the lock screen and chat is never
     *  entered without the PIN. Unlocked (or no PIN set) the
     *  intent passes through unchanged. */
    private fun lockAwareIntent(chatIntent: Intent): Intent {
        if (!AppLock.shouldLock(this)) return chatIntent
        return Intent(this, LockActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(AppLock.EXTRA_RETURN_INTENT, chatIntent)
        }
    }

    /** A ring reached ChatActivity's listener while the app
     *  is locked (rare race: activity attached but covered).
     *  The lock screen owns ringing, so take the normal
     *  service path: notification (lock-aware intents) plus
     *  ringtone. */
    fun notifyIncomingCallWhileLocked(from: String) {
        showIncomingCallNotification(from)
        startCallRingtone()
    }

    /** Re-post the foreground notification so its tap target
     *  matches the current lock state. Called when the app
     *  backgrounds (lock may engage) and after unlock. The
     *  stale CLEAR_TOP ChatActivity intent must not survive
     *  into the locked state, where it could clear the lock
     *  screen off the stack. */
    fun refreshForegroundNotification() {
        if (!foregroundStarted) return
        val notif = buildForegroundNotification(
            "MeshChat is running")
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(FG_NOTIF_ID, notif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC or
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING)
            } else {
                startForeground(FG_NOTIF_ID, notif)
            }
        } catch (e: Exception) {
            Log.w(TAG, "refreshForeground failed: ${e.message}")
        }
    }

    /** Fix 2: incoming call while no activity is in the
     *  foreground. High-priority notification with a
     *  full-screen intent into ChatActivity — it carries the
     *  peer number, so the activity opens the right DM and
     *  shows the ringing dialog. Accept opens the activity
     *  and answers; Decline answers the service directly.
     *  The service also rings here; the activity plays its
     *  own ringtone when it handles the ring itself.
     *  App lock: while locked, content/Accept target the
     *  lock screen (which shows Accept/Decline and answers
     *  without unlocking chat); Decline still answers the
     *  service directly — declining needs no unlock. */
    private fun showIncomingCallNotification(from: String) {
        val contentIntent = lockAwareIntent(
            Intent(this, ChatActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(EXTRA_CALL_PEER, from)
            })
        val contentPi = PendingIntent.getActivity(this, 1001,
            contentIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or
                PendingIntent.FLAG_IMMUTABLE)

        val acceptIntent = lockAwareIntent(
            Intent(this, ChatActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(EXTRA_CALL_PEER, from)
                putExtra(EXTRA_CALL_ACCEPT, true)
            })
        val acceptPi = PendingIntent.getActivity(this, 1002,
            acceptIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or
                PendingIntent.FLAG_IMMUTABLE)

        val declineIntent = Intent(this, MeshService::class.java).apply {
            action = ACTION_CALL_DECLINE
        }
        val declinePi = PendingIntent.getService(this, 1003,
            declineIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or
                PendingIntent.FLAG_IMMUTABLE)

        val notification = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, CALL_CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION") Notification.Builder(this)
        }
            .setContentTitle("Incoming call")
            .setContentText("${Ghost.display(from)} is calling")
            .setSmallIcon(android.R.drawable.ic_menu_call)
            .setContentIntent(contentPi)
            .setFullScreenIntent(contentPi, true)
            .setCategory(Notification.CATEGORY_CALL)
            .setPriority(Notification.PRIORITY_HIGH)
            .setOngoing(true)
            .setAutoCancel(false)
            .addAction(Notification.Action.Builder(
                android.R.drawable.ic_menu_call, "Accept",
                acceptPi).build())
            .addAction(Notification.Action.Builder(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Decline", declinePi).build())
            .build()

        val nm = getSystemService(Context.NOTIFICATION_SERVICE)
                as NotificationManager
        nm.notify(CALL_NOTIF_ID, notification)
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
        // Random key, not a PBKDF2 derivation — mark it current
        // so the KDF migration never discards it.
        SessionStore(this).setKdfVersion(AppConfig.KDF_VERSION)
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
        instance = this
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
            ACTION_CALL_DECLINE -> declineCall()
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
                if (!restoring && !connectInProgress &&
                    !serverProbeInProgress &&
                    (server != null || node != null) &&
                    !tor.isRunning()
                ) {
                    Log.w(TAG, "Tor died under us — reconnecting")
                    try { server?.stop() } catch (_: Exception) {}
                    server = null
                    try { node?.stop() } catch (_: Exception) {}
                    node = null
                    restoreSessionAndConnect()
                } else if (!restoring && !connectInProgress &&
                    !serverProbeInProgress &&
                    server == null && node == null) {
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
        if (restoring || connectInProgress || serverProbeInProgress)
            return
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
                val cached = if (session.getKdfVersion() ==
                    AppConfig.KDF_VERSION) session.getGroupKey() else ""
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
                    session.setKdfVersion(AppConfig.KDF_VERSION)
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
            if (!tor.isReady()) return "Starting Tor…${bridgeSuffix()}"
            val onion = onionAddress
                ?: tor.readOnionFromDisk(SessionStore(this).getGroupName())
            return "Host live: ${shortOnion(onion)}${bridgeSuffix()}"
        }
        if (node != null) {
            return if (tor.isReady()) "Connected${bridgeSuffix()}"
                else "Starting Tor…${bridgeSuffix()}"
        }
        return null
    }

    fun getCachedClientCount(): Int = server?.getClientCount() ?: 0
    fun getCachedBackupCount(): Int = server?.getBackupCount() ?: 0

    fun tickHeartbeat() {
        heartbeat.tick()
        if (isHostMode) heartbeat.markSelfAlive(server != null)
    }

    /** Make sure the ACTIVE room's hidden-service identity is
     *  on disk before Tor starts, in every path that starts Tor
     *  (host, client/backup, takeover). Public room: the shared
     *  build-time identity, exactly as before. Private room: the
     *  identity from the saved room record (it arrived inside
     *  the invite). Without it a phone would publish a different
     *  onion and the room would split, so private hosting must
     *  refuse rather than let Tor invent one. Cheap and
     *  idempotent once installed. */
    private fun ensureCurrentRoomIdentity(): Boolean {
        val group = SessionStore(this).getGroupName()
        return when {
            group == AppConfig.PUBLIC_GROUP ->
                TorManager.get(this).installPublicHsIdentity()
            PrivateRooms.isPrivateGroup(group) -> {
                val room = PrivateRoomStore(this).getByGroupId(group)
                    ?: return false
                TorManager.get(this).installHsIdentity(
                    room.groupId, room.onion, room.hsSecretB64,
                    room.hsPublicB64, "private-room")
            }
            else -> true
        }
    }

    /** Per-sender epoch keys: load my persisted epoch key (or
     *  start epoch 1), rotate if 24 hours have passed, and save
     *  the result back. Called on every host / client start, so
     *  a rotation is never missed after a restart. */
    private fun initSenderKeys(name: String) {
        try {
            val session = SessionStore(this)
            val groupId = session.getGroupName()
            SenderKeys.init(name, session.getSenderEpoch(),
                session.getSenderKey(), session.getSenderEpochStart(),
                groupId)
            // Persist immediately on every future rotation, so
            // a process death after rotating cannot resurrect
            // the old epoch key. Capture THIS room's session: a
            // later room switch must not write this room's sender
            // key into the other room's session file.
            SenderKeys.persistCallback = {
                val ss = SessionStore(this, groupId)
                ss.setSenderEpoch(SenderKeys.myEpoch)
                ss.setSenderEpochStart(SenderKeys.epochStartMs)
                SenderKeys.myKeyB64()?.let { ss.setSenderKey(it) }
            }
            SenderKeys.rotateIfDue()
            session.setSenderEpoch(SenderKeys.myEpoch)
            session.setSenderEpochStart(SenderKeys.epochStartMs)
            SenderKeys.myKeyB64()?.let { session.setSenderKey(it) }
            IdentityKeys.init(this)
        } catch (_: Exception) {}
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
        if (!ensureCurrentRoomIdentity() &&
            PrivateRooms.isPrivateGroup(
                SessionStore(this).getGroupName())) {
            listener.onStatus("Private room identity is missing " +
                "on this phone — join again with the invite")
            return
        }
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
                status.onStatus("Tor bootstrap $percent%${bridgeSuffix()}")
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
        initSenderKeys(name)

        val s = MeshServer(name, keyHolder, port, listener, replica)
        server = s
        connectInProgress = false
        s.start()
        applyCoverTrafficSetting()
        retryAllPendingHostDm()
        // I am the host: my city goes out with the server, so
        // late joiners get it on connect.
        myCity?.let { s.announceCity(name, it) }

        val group = SessionStore(this).getGroupName()
        val myGen = generation.get()
        TorManager.get(this).start(true, object : TorManager.SimpleListener() {
            override fun onTorReady(socksPort: Int, onion: String?) {
                if (myGen != generation.get()) return
                val resolved = onion
                    ?: TorManager.get(this@MeshService)
                        .readOnionFromDisk(group)
                onionAddress = resolved
                listener.onStatus(
                    "Host live: ${shortOnion(resolved)}" +
                        bridgeSuffix())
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
                listener.onStatus(
                    "Tor bootstrap $percent%${bridgeSuffix()}")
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
        // A client can join without the identity; it just cannot
        // be a backup/take over. ensureCurrentRoomIdentity
        // installs it when the saved room record has it.
        ensureCurrentRoomIdentity()
        val existingNode = node
        if (existingNode != null && !existingNode.isFatalError()) {
            currentStatusText()?.let { listener.onStatus(it) }
            return
        }
        if (connectInProgress) {
            // A connect is already bootstrapping Tor: a second
            // one would stack Tor listeners and duplicate nodes
            // fighting over one ghost number.
            listener.onStatus("Connecting…${bridgeSuffix()}")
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
        initSenderKeys(name)

        val group = SessionStore(this).getGroupName()
        // Legacy sessions joined before every-phone-is-a-backup may
        // still carry isBackup=false even though this phone holds
        // the group's hidden-service identity. Derive it here so
        // takeover works without the user having to re-join.
        // AND in the user's menu switch: capable AND enabled.
        // When the user turns backup off, this phone will not
        // register as a backup candidate and will not take over.
        val effectiveBackup = (isBackup ||
            TorManager.get(this).hasExistingHsIdentity(group)) &&
            SessionStore(this).isBackupEnabled()
        if (effectiveBackup && !isBackup) {
            SessionStore(this).setBackup(true)
        }
        currentIsBackup = effectiveBackup
        connectInProgress = true
        val myGen = generation.get()
        TorManager.get(this).start(false, object : TorManager.SimpleListener() {
            override fun onTorReady(socksPort: Int, onion: String?) {
                if (myGen != generation.get()) return
                connectInProgress = false
                heartbeat.setCurrentHost(peer)
                val n = MeshNode(name, keyHolder, this@MeshService, peer, port,
                    listener, replica, heartbeat, election, effectiveBackup)
                node = n
                n.start()
                applyCoverTrafficSetting()
                // Backups re-share their city on every reconnect;
                // sendCity queues if the socket isn't up yet.
                if (effectiveBackup) myCity?.let { n.sendCity(it) }
                drainPendingServiceSends()
            }
            override fun onError(err: String?) {
                if (myGen != generation.get()) return
                connectInProgress = false
                listener.onStatus("Tor error: ${err ?: "unknown"}")
            }
            override fun onProgress(percent: Int) {
                if (myGen != generation.get()) return
                listener.onStatus(
                    "Tor bootstrap $percent%${bridgeSuffix()}")
            }
        }, group)

        ensureForeground()
    }

    /** Re-join as a client with the current backup preference.
     *  Used when the user toggles backup in the menu: stops the
     *  live node and re-runs startAsClient with the stored params,
     *  so the new effectiveBackup (capable && user-enabled) applies
     *  now instead of on the next reconnect. Tor is already up in
     *  client mode for this group, so TorManager.start just re-fires
     *  onTorReady — no full reconnect, no new Tor bootstrap. */
    @Synchronized
    fun rejoinAsClient() {
        if (isHostMode) return
        val name = currentName
        val kh = currentKeyHolder ?: return
        val peer = currentPeer
        val listener = currentNodeListener ?: return
        if (name.isEmpty() || peer.isEmpty()) return
        try { node?.stop() } catch (_: Exception) {}
        node = null
        startAsClient(name, kh, peer, currentPort, listener,
            SessionStore(this).isBackup())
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
        // Takeover only works if this backup holds the room's
        // hidden-service identity (public room: build-time keys;
        // private room: carried in the invite). Without it, Tor
        // would publish a brand-new onion on promotion and no
        // other client could ever find the new host.
        val identityOk = ensureCurrentRoomIdentity()
        val groupName = SessionStore(this).getGroupName()
        if (!identityOk ||
            !TorManager.get(this).hasExistingHsIdentity(groupName)) {
            Log.w(TAG, "host dead, I won but have no host identity — cannot take over")
            currentNodeListener?.onStatus(
                "Host is gone and I can't take over — room " +
                "identity is missing on this phone")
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
        applyCoverTrafficSetting()
        retryAllPendingHostDm()
        myCity?.let { s.announceCity(currentName, it) }
        // Tor is already running (client mode); re-use it as a host
        // by restarting Tor in publish mode for the same group.
        val group = groupName
        val myGen = generation.get()
        TorManager.get(this).start(true, object : TorManager.SimpleListener() {
            override fun onTorReady(socksPort: Int, onion: String?) {
                if (myGen != generation.get()) return
                onionAddress = onion ?: TorManager.get(this@MeshService).readOnionFromDisk(group)
                nodeListener?.onStatus(
                    "You are now the host${bridgeSuffix()}")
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
        if (instance === this) instance = null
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

    /** Stop everything and clear ALL session state, so nothing
     *  crosses into the next session: pending sends, held DMs,
     *  cities, listeners, identity, role, onion. [cancelAlarms]
     *  is for panic/leave: onDestroy must NOT cancel the
     *  restart alarm it just scheduled, or swipe-kill recovery
     *  breaks. */
    fun stopAll(cancelAlarms: Boolean = false) {
        endCall()
        generation.incrementAndGet()
        if (cancelAlarms) cancelAlarms(this)
        try { server?.stop() } catch (_: Exception) {}
        server = null
        try { node?.stop() } catch (_: Exception) {}
        node = null
        currentNodeListener = null
        activityNodeListener = null
        activityServerListener = null
        onPromotedToHost = null
        election.clear()
        heartbeat.clear()
        // Old-group history must not be replayed to a new group.
        replica.clear()
        // In-memory sender/identity keys belong to the room that
        // just stopped. Clear them so a room switch in the same
        // process cannot authenticate or decrypt with the old
        // room's keys; restore/start re-inits from the active
        // room's session.
        try { SenderKeys.clear() } catch (_: Exception) {}
        try { IdentityKeys.clear() } catch (_: Exception) {}
        synchronized(pendingServiceSends) { pendingServiceSends.clear() }
        pendingHostDm.clear()
        cities.clear()
        myCity = null
        currentName = ""
        currentPeer = ""
        currentIsBackup = false
        isHostMode = false
        onionAddress = null
        restoring = false
        connectInProgress = false
        serverProbeInProgress = false
        replaying = false
        currentKeyHolder = null
        try { TorManager.get(this).stop() } catch (_: Exception) {}
        if (foregroundStarted) {
            @Suppress("DEPRECATION")
            try { stopForeground(true) } catch (_: Exception) {}
            foregroundStarted = false
        }
        stopSelf()
    }

    /** Typing indicator for the group, host or client. The
     *  host previously never sent typing at all. */
    fun sendTyping() {
        if (isHostMode) server?.broadcastTyping()
        else node?.sendTyping()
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
                // Sealed group message (Feature 2): no sender
                // tag on the wire — the sender is inside the
                // encrypted payload.
                val (cipher, _) = SenderKeys.encryptPlain(plain, key)
                val line = Protocol.pack(Protocol.MSG, msgId, cipher)
                srv.announceSenderKey()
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
        // App lock: tapping goes to the lock screen while
        // locked, then into chat after unlock.
        val intent = lockAwareIntent(
            Intent(this, ChatActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            })
        val pi = PendingIntent.getActivity(this, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= 23)
                    PendingIntent.FLAG_IMMUTABLE else 0))

        // Inline reply straight from the notification. RemoteInput
        // needs a MUTABLE pending intent on Android 12+.
        // App lock: no inline Reply while a PIN is set — it
        // would let whoever holds the phone send as Dylon
        // without unlocking. Tap, unlock, reply there.
        val pinSet = AppLock.isPinSet(this)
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

        val builder = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, CHAT_CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION") Notification.Builder(this)
        }
            .setContentTitle(Ghost.display(sender))
            .setContentText(message)
            .setSmallIcon(android.R.drawable.ic_dialog_email)
            .setContentIntent(pi)
            .setAutoCancel(true)
        if (!pinSet) builder.addAction(replyAction)
        val notification = builder.build()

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
        // App lock: tap target is the lock screen while
        // locked (see lockAwareIntent/refreshForegroundNotification).
        val intent = lockAwareIntent(
            Intent(this, ChatActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            })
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
            // Incoming calls (Fix 2): HIGH so the notification
            // can use a full-screen intent and actually ring
            // instead of sitting silently.
            val calls = NotificationChannel(
                CALL_CHANNEL_ID, "MeshChat Calls",
                NotificationManager.IMPORTANCE_HIGH)
            calls.description = "Incoming calls"
            nm.createNotificationChannel(calls)
        }
    }

    private fun shortOnion(o: String?): String {
        if (o.isNullOrEmpty()) return "—"
        if (o.length <= 16) return o
        return o.substring(0, 6) + "…" + o.substring(o.length - 6)
    }

    companion object {
        private const val TAG = "MeshTrace"

        /** The live service, for the panic wipe: stopService()
         *  does not destroy a bound service, so panic stops the
         *  app through here (stopAll) instead. */
        @Volatile var instance: MeshService? = null
            private set

        private const val HELD_DM_CAP = 50
        private const val HELD_DM_MAX_AGE_MS = 10 * 60 * 1000L

        /** Cancel the watchdog + restart alarms (panic/leave),
         *  so nothing resurrects the service afterwards. */
        fun cancelAlarms(ctx: Context) {
            try {
                val am = ctx.getSystemService(Context.ALARM_SERVICE)
                    as? AlarmManager ?: return
                for ((action, code) in listOf(
                    ServiceRestartReceiver.ACTION_RESTART to
                        RESTART_REQUEST_CODE,
                    ServiceRestartReceiver.ACTION_WATCHDOG to
                        WATCHDOG_REQUEST_CODE)) {
                    val pi = PendingIntent.getBroadcast(
                        ctx, code,
                        Intent(ctx, ServiceRestartReceiver::class.java)
                            .setAction(action),
                        PendingIntent.FLAG_NO_CREATE or
                            PendingIntent.FLAG_IMMUTABLE)
                    if (pi != null) {
                        am.cancel(pi)
                        pi.cancel()
                    }
                }
            } catch (_: Exception) {}
        }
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
        private const val CALL_CHANNEL_ID = "meshchat_calls"
        private const val CHAT_NOTIF_ID = 101
        private const val CALL_NOTIF_ID = 102
        private const val FG_NOTIF_ID = 100

        /** Fix 1: a ring unanswered for this long is ended
         *  (outgoing) or auto-declined (incoming). */
        private const val CALL_RING_TIMEOUT_MS = 30_000L

        const val ACTION_SEND_TEXT = "com.bitzlink.ACTION_SEND_TEXT"

        /** Fix 2: Decline action on the incoming-call
         *  notification, delivered back to this service. */
        const val ACTION_CALL_DECLINE = "com.bitzlink.ACTION_CALL_DECLINE"
        /** Fix 2: peer ghost number carried into ChatActivity
         *  by the incoming-call notification. */
        const val EXTRA_CALL_PEER = "com.bitzlink.EXTRA_CALL_PEER"
        /** Fix 2: set on the notification's Accept action — the
         *  activity answers straight away instead of ringing. */
        const val EXTRA_CALL_ACCEPT = "com.bitzlink.EXTRA_CALL_ACCEPT"
        const val EXTRA_TEXT = "com.bitzlink.EXTRA_TEXT"

        const val STATUS_HOST_ALREADY_LIVE = "HOST_ALREADY_LIVE"
    }
}