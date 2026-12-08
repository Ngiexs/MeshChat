package com.bitzlink

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.Base64
import android.util.Log
import android.util.LruCache
import android.view.Gravity
import android.view.MenuItem
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID
import javax.crypto.SecretKey

class ChatActivity : Activity() {

    private var service: MeshService? = null
    private lateinit var messagesBox: LinearLayout
    private lateinit var scroller: ScrollView
    private lateinit var typingBar: TextView
    private lateinit var scrollBtn: Button
    private lateinit var searchBtn: Button
    private lateinit var input: EditText
    private lateinit var sendBtn: ImageButton
    private var photoBtn: ImageButton? = null
    private var headerDot: View? = null
    private var headerBackBtn: Button? = null

    private var searchBar: LinearLayout? = null
    private var searchInput: EditText? = null
    private var searchClose: Button? = null
    private var searchActive = false

    private var replyBar: LinearLayout? = null
    private var replyWho: TextView? = null
    private var replyPreview: TextView? = null
    private var replyCancel: Button? = null

    private lateinit var avatarBtn: Button
    private lateinit var headerGroup: TextView
    private lateinit var menuGroup: TextView
    private lateinit var menuName: TextView
    private lateinit var menuType: TextView
    private lateinit var menuStatus: TextView
    private lateinit var menuOnion: TextView
    private lateinit var peopleMembers: TextView
    private lateinit var peopleBackups: TextView
    private lateinit var menuGroupName: TextView
    private var versionLabel: TextView? = null
    private lateinit var muteBtn: Button
    private lateinit var soundBtn: Button
    private lateinit var quietBtn: Button
    private lateinit var leaveBtn: Button
    private lateinit var clearHistoryBtn: Button
    private lateinit var copyOnionBtn: Button
    private lateinit var ttlBtn: Button
    private lateinit var liveTab: Button
    private lateinit var voiceTab: Button
    private var voiceMuteTab: Button? = null
    private val speakingPeers = HashMap<String, Long>()
    private var liveBadge: TextView? = null
    private var liveViewers: TextView? = null
    // Posts feed (Facebook-style): Chat | Posts tabs.
    private lateinit var chatTab: Button
    private lateinit var postsTab: Button
    private lateinit var peopleTab: Button
    private lateinit var peopleView: LinearLayout
    private lateinit var peopleContainer: LinearLayout
    private lateinit var menuView: LinearLayout
    private lateinit var composerRow: LinearLayout
    private lateinit var feedView: LinearLayout
    private lateinit var feedScroller: ScrollView
    private lateinit var feedContainer: LinearLayout
    private lateinit var postInput: EditText
    private lateinit var postBtn: Button
    private lateinit var postPhotoBtn: Button
    private lateinit var postPhotoRow: LinearLayout
    private lateinit var postPhotoPreview: ImageView
    private lateinit var postPhotoRemove: Button
    // Photo attached to the post composer (0.5.0): compressed JPEG
    // bytes + decoded thumbnail. Cleared after the post is sent.
    private var postPhotoJpeg: ByteArray? = null
    private var postPhotoBmp: Bitmap? = null
    private var liveNowCard: LinearLayout? = null
    private var liveNowText: TextView? = null
    private var liveNowWatchBtn: Button? = null
    private var showingFeed = false
    private var currentTab = "chat"
    private var feedEmptyView: TextView? = null

    private class FeedComment(val id: String, val author: String,
                              val ts: Long, val text: String)
    private class FeedPost(val id: String, val author: String,
                           val ts: Long, val text: String,
                           val imageB64: String? = null,
                           val mime: String? = null) {
        val likes = LinkedHashSet<String>()
        val comments = ArrayList<FeedComment>()
        var card: LinearLayout? = null
        var likeTv: TextView? = null
        var commentCountTv: TextView? = null
        var commentList: LinearLayout? = null
    }
    private val feedPosts = LinkedHashMap<String, FeedPost>()
    // Comments that arrived before their post (replay order is
    // normally post-first, but don't lose one if it isn't).
    private val pendingPostComments = HashMap<String, ArrayList<FeedComment>>()
    // Twitch-style live room: who is live, and am I the one live?
    private var liveId: String? = null
    private var liveHost: String? = null
    private var liveTitle: String? = null
    // Direct video (not over Tor): who is streaming, and where to
    // connect to watch. The video itself goes straight to the
    // broadcaster's local IP; only the announcement comes over Tor.
    private var videoId: String? = null
    private var videoHost: String? = null
    private var videoTitle: String? = null
    private var videoAddrs: String? = null
    private var videoPort: Int = 0
    private var videoStreamer: VideoStreamer? = null
    private var videoViewer: VideoViewer? = null
    private var videoCard: LinearLayout? = null
    private var videoView: TextureView? = null
    private var videoTitleText: TextView? = null
    private var videoEndBtn: Button? = null
    private var videoLoveBtn: Button? = null
    private var videoCommentRow: LinearLayout? = null
    private var videoCommentInput: EditText? = null
    private var videoCommentSend: Button? = null
    private var videoCommentsTv: TextView? = null
    // Live video love + comments (0.5.3): live only, never stored.
    private var videoLoveCount = 0
    private var lastVideoLoveAt = 0L
    private val videoLoveComments = ArrayList<String>()
    private var videoSurface: Surface? = null
    private var pendingVideoAction: ((Surface) -> Unit)? = null
    private var announcedVideoId: String? = null
    // True only while the video TextureView has a live, valid
    // SurfaceTexture. A texture from before the card was hidden is
    // abandoned — using it makes the camera fail with "abandoned".
    private var videoTextureReady = false
    // The exact SurfaceTexture instance the listener last reported
    // as available. withVideoSurface only trusts a texture that is
    // this same object — a different/stale one is abandoned.
    private var videoSurfaceTexture: SurfaceTexture? = null
    private var exportLogBtn: Button? = null
    private var menuOpen = false

    private var memberListContainer: LinearLayout? = null
    private var lastKnownNames: List<String>? = null

    private var name: String? = null
    private var peer: String = ""
    private var isHost = false
    private var isBackup = false
    private var activeGroup = ""
    private var keyHolder: GroupKeyHolder? = null
    // Key rotation: the key rotated out most recently, kept so a
    // message encrypted just before the rotation still opens.
    private var previousKey: SecretKey? = null
    private var currentTtlMs = 0L
    private var lastTypingSent = 0L
    private var handler: Handler? = null

    private var typeLabel = "Client"
    private var fullOnion: String? = null

    private var typingClearRunnable: Runnable? = null
    private var userAtBottom = true

    private var lastBackPress = 0L
    private var backCallback: android.window.OnBackInvokedCallback? = null

    private var isForeground = false
    private var lastClearHistoryAt = 0L

    private var lastSender: String? = null
    private var lastMessageTs = 0L
    private var lastDividerDay = -1

    private var currentlyUnstable = false
    private var replyTo: PeerState.ChatMessage? = null

    private var unreadThresholdTs = 0L
    private var unreadDividerDrawn = false
    private var maxRenderedTs = 0L

    private var deletedSigs: MutableSet<String> = HashSet()
    private val renderedSigs = HashSet<String>()
    private val failedSends = HashSet<String>()

    private var networkStarted = false

    private val pendingTicks = HashMap<String, TextView>()
    private val ackedBy = HashMap<String, MutableSet<String>>()
    private val readBy = HashMap<String, MutableSet<String>>()
    private val readSent = HashSet<String>()
    private val reactions = HashMap<String, HashMap<String, MutableSet<String>>>()
    private val reactionRows = HashMap<String, LinearLayout>()
    private val typingPeers = HashMap<String, Long>()

    private var emptyStateView: View? = null

    private var dotPulse: android.animation.ObjectAnimator? = null

    // ── Private-messaging state ─────────────────────────────────────

    /** null = group view, else = DM thread with that peer. */
    @Volatile private var activeConversation: String? = null

    /** DM message store, keyed by the *other* peer's name. UI thread only. */
    private val dmHistories = HashMap<String, MutableList<PeerState.ChatMessage>>()

    /** Unread counts per DM peer. UI thread only. */
    private val dmUnread = HashMap<String, Int>()

    // Without sizeOf(), LruCache counts 1 per entry, so the "8 MB"
    // limit was really ~8 million photos — unbounded memory.
    private val photoCache = object : LruCache<String, Bitmap>(PHOTO_CACHE_BYTES) {
        override fun sizeOf(key: String, bmp: Bitmap): Int = bmp.byteCount
    }

    private val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val dayFmt = SimpleDateFormat("d MMM", Locale.getDefault())

    private inner class RowMeta {
        var searchText: String = ""
        var msgId: String? = null
        var signature: String = ""
        var sender: String = ""
        var mine: Boolean = false
        var ts: Long = 0L
        var expiresAt: Long = 0L
        var conversation: String? = null
    }

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(n: ComponentName?, b: IBinder?) {
            service = (b as MeshService.LocalBinder).get()
            tryStartNetwork()
            refreshOnion()
            refreshPeopleSnapshot()
        }
        override fun onServiceDisconnected(n: ComponentName?) {
            service = null
        }
    }

    private val networkPoll = object : Runnable {
        override fun run() {
            val svc = service
            if (svc != null) {
                svc.tickHeartbeat()
                svc.getNode()?.let {
                    it.sendPing()
                    val pending = it.getPendingCount()
                    if (pending > 0) setStatus("$pending queued (offline)")
                }
                refreshOnion()
                refreshPeopleSnapshot()
                updateSendBtn()
                checkStability()
                refreshTypingBar()
            }
            handler?.postDelayed(this, nextPollDelay())
        }
    }

    private fun nextPollDelay(): Long =
        if (fullOnion.isNullOrEmpty()) POLL_FAST_MS else POLL_SLOW_MS

    private val expiryTicker = object : Runnable {
        override fun run() {
            sweepExpired()
            handler?.postDelayed(this, EXPIRY_TICK_MS)
        }
    }

    private fun dp(v: Float): Int =
        (v * resources.displayMetrics.density).toInt()

    private fun avatarColor(who: String?): Int {
        val w = who ?: "?"
        val idx = Math.abs(w.hashCode()) % AVATAR_PALETTE.size
        return AVATAR_PALETTE[idx]
    }

    // ── Animation helpers ───────────────────────────────────────────

    private fun animateBubbleIn(v: View) {
        v.alpha = 0f
        v.translationY = dp(14f).toFloat()
        v.animate()
            .alpha(1f).translationY(0f)
            .setDuration(BUBBLE_ENTER_MS)
            .setInterpolator(DecelerateInterpolator(1.6f))
            .start()
    }

    private fun animateChipIn(v: View) {
        v.alpha = 0f
        v.scaleX = 0.6f; v.scaleY = 0.6f
        v.animate()
            .alpha(1f).scaleX(1f).scaleY(1f)
            .setDuration(CHIP_POP_MS)
            .setInterpolator(OvershootInterpolator(1.6f))
            .start()
    }

    private fun animateEmptyStateIn(v: View) {
        v.alpha = 0f
        v.translationY = dp(8f).toFloat()
        v.animate().alpha(1f).translationY(0f)
            .setDuration(320)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    private fun startDotPulse() {
        if (dotPulse != null) return
        val d = headerDot ?: return
        dotPulse = android.animation.ObjectAnimator.ofFloat(
            d, View.ALPHA, 1f, 0.35f, 1f).apply {
            duration = 1400L
            repeatCount = android.animation.ValueAnimator.INFINITE
            interpolator =
                android.view.animation.AccelerateDecelerateInterpolator()
            start()
        }
    }

    private fun stopDotPulse() {
        dotPulse?.cancel(); dotPulse = null
        headerDot?.alpha = 1f
    }

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        // No screenshots or screen recordings of the chat, and no
        // chat content in the recent-apps preview. This also covers
        // the QR screen, which shows the full group credential.
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE)
        setContentView(R.layout.activity_chat)
        handler = Handler(Looper.getMainLooper())

        messagesBox = findViewById(R.id.messagesContainer)
        scroller = findViewById(R.id.scrollView)
        typingBar = findViewById(R.id.typingBar)
        scrollBtn = findViewById(R.id.scrollBtn)
        searchBtn = findViewById(R.id.searchBtn)
        input = findViewById(R.id.msgInput)
        sendBtn = findViewById(R.id.sendBtn)
        photoBtn = findViewById<ImageButton>(R.id.photoBtn)
        headerDot = findViewById<View>(R.id.headerDot)
        headerBackBtn = findViewById(R.id.headerBackBtn)

        searchBar = findViewById(R.id.searchBar)
        searchInput = findViewById(R.id.searchInput)
        searchClose = findViewById(R.id.searchClose)

        replyBar = findViewById(R.id.replyBar)
        chatTab = findViewById(R.id.chatTab)
        postsTab = findViewById(R.id.postsTab)
        composerRow = findViewById(R.id.composerRow)
        feedView = findViewById(R.id.feedView)
        feedScroller = findViewById(R.id.feedScroller)
        feedContainer = findViewById(R.id.feedContainer)
        postInput = findViewById(R.id.postInput)
        postBtn = findViewById(R.id.postBtn)
        postPhotoBtn = findViewById(R.id.postPhotoBtn)
        postPhotoRow = findViewById(R.id.postPhotoRow)
        postPhotoPreview = findViewById(R.id.postPhotoPreview)
        postPhotoRemove = findViewById(R.id.postPhotoRemove)
        liveNowCard = findViewById(R.id.liveNowCard)
        liveNowText = findViewById(R.id.liveNowText)
        liveNowWatchBtn = findViewById(R.id.liveNowWatchBtn)
        replyWho = findViewById(R.id.replyWho)
        replyPreview = findViewById(R.id.replyPreview)
        replyCancel = findViewById(R.id.replyCancel)

        avatarBtn = findViewById(R.id.avatarBtn)
        headerGroup = findViewById(R.id.headerGroup)
        menuGroup = findViewById(R.id.menuGroup)
        menuName = findViewById(R.id.menuName)
        menuType = findViewById(R.id.menuType)
        menuStatus = findViewById(R.id.menuStatus)
        menuOnion = findViewById(R.id.menuOnion)
        peopleMembers = findViewById(R.id.peopleMembers)
        peopleBackups = findViewById(R.id.peopleBackups)
        menuGroupName = findViewById(R.id.menuGroupName)
        peopleTab = findViewById(R.id.peopleTab)
        peopleView = findViewById(R.id.peopleView)
        peopleContainer = findViewById(R.id.peopleContainer)
        menuView = findViewById(R.id.menuView)
        versionLabel = findViewById(R.id.versionLabel)
        muteBtn = findViewById(R.id.muteBtn)
        soundBtn = findViewById(R.id.soundBtn)
        quietBtn = findViewById(R.id.quietBtn)
        leaveBtn = findViewById(R.id.leaveBtn)
        clearHistoryBtn = findViewById(R.id.clearHistoryBtn)
        copyOnionBtn = findViewById(R.id.copyOnionBtn)
        ttlBtn = findViewById(R.id.ttlBtn)
        liveTab = findViewById(R.id.liveTab)
        voiceTab = findViewById(R.id.voiceTab)
        voiceMuteTab = findViewById(R.id.voiceMuteTab)
        liveBadge = findViewById(R.id.liveBadge)
        liveViewers = findViewById(R.id.liveViewers)
        videoCard = findViewById(R.id.videoCard)
        videoView = findViewById(R.id.videoView)
        videoTitleText = findViewById(R.id.videoTitleText)
        videoEndBtn = findViewById(R.id.videoEndBtn)
        videoLoveBtn = findViewById(R.id.videoLoveBtn)
        videoCommentRow = findViewById(R.id.videoCommentRow)
        videoCommentInput = findViewById(R.id.videoCommentInput)
        videoCommentSend = findViewById(R.id.videoCommentSend)
        videoCommentsTv = findViewById(R.id.videoCommentsText)
        videoLoveBtn?.setOnClickListener { sendVideoLove() }
        videoCommentSend?.setOnClickListener { sendVideoComment() }
        // The TextureView only gets a SurfaceTexture once the video
        // card is visible. If a video was waiting on it, start it
        // as soon as the texture is ready.
        videoView?.surfaceTextureListener =
            object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(
                    st: SurfaceTexture, w: Int, h: Int) {
                    videoTextureReady = true
                    videoSurfaceTexture = st
                    pendingVideoAction?.let { action ->
                        pendingVideoAction = null
                        releaseVideoSurface()
                        // Tell the camera/decoder what size the
                        // frames are, or it can't measure the
                        // surface at all.
                        st.setDefaultBufferSize(
                            VideoStreamer.VIDEO_WIDTH,
                            VideoStreamer.VIDEO_HEIGHT)
                        val surface = Surface(st)
                        videoSurface = surface
                        action(surface)
                    }
                }
                override fun onSurfaceTextureSizeChanged(
                    st: SurfaceTexture, w: Int, h: Int) {}
                override fun onSurfaceTextureDestroyed(
                    st: SurfaceTexture): Boolean {
                    // The texture is gone — any Surface built from
                    // it is abandoned and must not be reused.
                    videoTextureReady = false
                    videoSurfaceTexture = null
                    // Return false so the TextureView releases the
                    // stale texture itself. Returning true kept it
                    // around, so getSurfaceTexture() could hand it
                    // back later and the camera failed with
                    // "abandoned".
                    return false
                }
                override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
            }
        exportLogBtn = findViewById(R.id.exportLogBtn)

        installMemberList()

        versionLabel?.text = "version ${AppConfig.VERSION_LABEL}"
        updateHeaderDot(COLOR_STATUS_OFFLINE)

        activeGroup = GroupRegistry(this).getActiveGroup()
        val session = SessionStore(this)
        currentTtlMs = session.getMessageTtlMs()

        name = intent.getStringExtra("name")
        peer = intent.getStringExtra("peer") ?: ""
        if (name.isNullOrEmpty()) {
            val sn = session.getName()
            if (sn.isNotEmpty()) name = sn
        }
        if (peer.isEmpty()) {
            val sp = session.getPeer()
            if (sp.isNotEmpty()) peer = sp
        }

        // Facebook-style composer: "What's on your mind, #73?"
        if (!name.isNullOrEmpty()) {
            postInput.hint = "What's on your mind, ${Ghost.display(name)}?"
        }

        isHost = if (intent.hasExtra("isHost"))
            intent.getBooleanExtra("isHost", false) else session.isHost()
        isBackup = if (intent.hasExtra("isBackup"))
            intent.getBooleanExtra("isBackup", false) else session.isBackup()

        Log.i("MeshTrace", "ChatActivity launch: name=$name " +
            "peer=${peer.isNotEmpty()} isHost=$isHost isBackup=$isBackup")

        typeLabel = computeTypeLabel()

        val cachedKey = session.getGroupKey()
        val passphrase = session.getGroupPassphrase()
        var groupName = session.getGroupName()
        if (groupName.isEmpty()) groupName = activeGroup

        if (cachedKey.isNotEmpty()) {
            val kh = GroupKeyHolder(null)
            kh.setFromBase64(cachedKey)
            keyHolder = kh
        } else if (passphrase.isNotEmpty()) {
            setStatus("Deriving key…")
            val fPass = passphrase
            val fGroup = if (groupName.isNotEmpty()) groupName else "MeshChat"
            val fSession = session
            Thread({
                try {
                    val saltB64 = CryptoUtils.effectiveSaltB64(
                        fSession.getGroupSalt(), fGroup)
                    val derived = CryptoUtils.deriveKeyB64(fPass, saltB64)
                    val b64 = Base64.encodeToString(derived.encoded,
                        Base64.NO_WRAP)
                    fSession.setGroupKey(b64)
                    val kh = GroupKeyHolder(derived)
                    keyHolder = kh
                    runOnUiThread {
                        setStatus("Key ready")
                        updateSendBtn()
                        tryStartNetwork()
                    }
                } catch (e: Exception) {
                    runOnUiThread { setStatus("Key derivation failed") }
                }
            }, "key-derive").start()
            keyHolder = GroupKeyHolder(null)
        } else {
            // No passphrase and no cached key: do NOT fall back to a
            // shared test key. Stay without a key; tryStartNetwork()
            // refuses to connect and send is blocked until a key exists.
            keyHolder = GroupKeyHolder(null)
            setStatus("No group key — set a group passphrase")
        }

        deletedSigs = session.getDeletedSigs()
        unreadThresholdTs = session.getLastReadTs()
        if (unreadThresholdTs == 0L) unreadDividerDrawn = true

        menuGroup.text = if (groupName.isNotEmpty()) groupName else "MeshChat"
        headerGroup.text = if (groupName.isNotEmpty()) groupName else "MeshChat"
        menuName.text = Ghost.display(name)
        avatarBtn.text = Ghost.display(name)
        menuType.text = typeLabel
        menuType.setTextColor(typeColor())

        menuGroupName.text =
            if (groupName.isNotEmpty()) groupName else "MeshChat"

        menuOnion.setOnLongClickListener {
            copyOnionToClipboard(); true
        }

        setStatus("Connecting...")
        showEmptyStateIfNeeded()
        updateMuteBtn(); updateSoundBtn(); updateQuietBtn(); updateTtlBtn()

        scroller.setOnScrollChangeListener {
            _: View, _: Int, _: Int, _: Int, _: Int ->
            val child = scroller.getChildAt(0)
            if (child == null) { userAtBottom = true; updateScrollBtn() }
            else {
                val distFromBottom = child.bottom -
                    (scroller.height + scroller.scrollY)
                userAtBottom = distFromBottom <= AUTO_SCROLL_THRESHOLD_PX
                updateScrollBtn()
            }
        }

        scrollBtn.setOnClickListener {
            val child = scroller.getChildAt(0)
            if (child != null) scroller.smoothScrollTo(0, child.bottom)
        }
        avatarBtn.setOnClickListener { toggleMenu() }
        searchBtn.setOnClickListener { openSearch() }
        searchClose?.setOnClickListener { closeSearch() }
        searchInput?.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                applySearchFilter(s?.toString() ?: "")
            }
            override fun beforeTextChanged(
                s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(
                s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        replyCancel?.setOnClickListener { clearReply() }

        headerBackBtn?.setOnClickListener { switchConversation(null) }

        if (Build.VERSION.SDK_INT >= 33) {
            backCallback = android.window.OnBackInvokedCallback { handleBack() }
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                backCallback!!)
        }

        muteBtn.setOnClickListener { showMuteDialog() }
        soundBtn.setOnClickListener {
            val ss = SessionStore(this)
            ss.setSoundEnabled(!ss.isSoundEnabled())
            updateSoundBtn()
        }
        quietBtn.setOnClickListener { showQuietDialog() }
        clearHistoryBtn.setOnClickListener { showClearHistoryConfirm() }
        copyOnionBtn.setOnClickListener { copyOnionToClipboard() }
        ttlBtn.setOnClickListener { showTtlDialog() }
        liveTab.setOnClickListener {
            if (liveId != null) {
                // I'm watching someone live, or I'm live: only the
                // broadcaster can end it.
                if (liveHost == name) service?.endLive()
            } else if ((service?.videoId ?: videoId) != null) {
                // A video is live but no text live: watch / end it.
                onVideoAction()
            } else {
                showLiveChooser()
            }
        }
        videoEndBtn?.setOnClickListener { onVideoAction() }
        voiceTab.setOnClickListener {
            val svc = service
            if (svc?.isInVoiceRoom() == true) {
                svc.stopVoiceRoom()
                voiceTab.text = "🎙️ Voice"
                voiceMuteTab?.visibility = View.GONE
            } else {
                if (checkSelfPermission(
                        android.Manifest.permission.RECORD_AUDIO)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(
                        arrayOf(android.Manifest.permission.RECORD_AUDIO),
                        REQ_MIC)
                } else {
                    joinVoiceRoom()
                }
            }
        }
        voiceMuteTab?.setOnClickListener {
            val svc = service ?: return@setOnClickListener
            val muted = !svc.isVoiceMuted()
            svc.setVoiceMuted(muted)
            voiceMuteTab?.text = if (muted) "🔊 Unmute" else "🔇 Mute"
        }
        exportLogBtn?.setOnClickListener { exportLog() }
        photoBtn?.setOnClickListener { pickPhoto() }

        leaveBtn.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Leave group?")
                .setMessage("This stops the MeshChat service on this device. " +
                    "You can rejoin at any time.")
                .setPositiveButton("Leave") { _, _ -> doLeave() }
                .setNegativeButton("Cancel", null)
                .show()
        }

        bindService(Intent(this, MeshService::class.java), conn,
            Context.BIND_AUTO_CREATE)

        sendBtn.setOnClickListener { sendCurrentText() }
        chatTab.setOnClickListener { showTab("chat") }
        postsTab.setOnClickListener { showTab("posts") }
        peopleTab.setOnClickListener { showTab("people") }
        postBtn.setOnClickListener { sendPostFromComposer() }
        postPhotoBtn.setOnClickListener { pickPhotoForPost() }
        postPhotoRemove.setOnClickListener { clearPostPhoto() }
        liveNowWatchBtn?.setOnClickListener { showTab("chat") }

        updateSendBtn()

        input.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                updateSendBtn()
                val now = System.currentTimeMillis()
                if (now - lastTypingSent > 2000) {
                    lastTypingSent = now
                    // Only group typing is broadcast.
                    if (activeConversation == null && !isHost)
                        service?.getNode()?.sendTyping()
                }
            }
            override fun beforeTextChanged(
                s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(
                s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
    }

    // ── Member list ─────────────────────────────────────────────────

    // Member list lives on the People tab now (was in the drawer).
    // The rows go straight into the People tab's container.
    private fun installMemberList() {
        memberListContainer = peopleContainer
        rebuildMemberList(emptyList())
    }

    private fun rebuildMemberList(names: List<String>?) {
        val container = memberListContainer ?: return
        container.removeAllViews()

        val me = name ?: ""
        var rows = 0
        if (!names.isNullOrEmpty()) {
            for (peerName in names) {
                if (peerName.isNullOrEmpty()) continue
                if (peerName == me) continue
                container.addView(makeMemberRow(peerName))
                rows++
            }
        }

        if (rows == 0) {
            val empty = TextView(this).apply {
                text = "No other members yet"
                textSize = 12f
                setTextColor(0xFF5B6A75.toInt())
                setPadding(dp(6f), dp(4f), 0, dp(4f))
            }
            container.addView(empty)
        }
    }

    private fun makeMemberRow(peerName: String): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4f), dp(6f), dp(4f), dp(6f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT)
            isClickable = true
            setBackgroundColor(0x00000000)
        }

        val av = TextView(this).apply {
            text = if (Ghost.isGhostNumber(peerName)) peerName else "??"
            textSize = 14f
            setTextColor(0xFFFFFFFF.toInt())
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            val size = dp(30f)
            layoutParams = LinearLayout.LayoutParams(size, size)
            val bg = GradientDrawable()
            bg.shape = GradientDrawable.OVAL
            bg.setColor(avatarColor(peerName))
            background = bg
        }
        row.addView(av)

        val nameTv = TextView(this).apply {
            text = Ghost.display(peerName)
            textSize = 14f
            setTextColor(0xFFE7E9EA.toInt())
            setPadding(dp(10f), 0, dp(10f), 0)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        row.addView(nameTv)

        // Unread badge
        val unread = dmUnread[peerName] ?: 0
        if (unread > 0) {
            val badge = TextView(this).apply {
                text = if (unread > 99) "99+" else unread.toString()
                textSize = 11f
                // White on Facebook blue — the old near-black text
                // worked on the yellow accent, not on blue.
                setTextColor(0xFFFFFFFF.toInt())
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(dp(7f), dp(2f), dp(7f), dp(2f))
                val bg = GradientDrawable()
                bg.shape = GradientDrawable.RECTANGLE
                bg.cornerRadius = dp(10f).toFloat()
                bg.setColor(COLOR_ACCENT)
                background = bg
            }
            row.addView(badge)
        }

        row.setOnClickListener { startDmWith(peerName) }

        return row
    }

    // ── Conversation switching ──────────────────────────────────────

    private fun startDmWith(peerName: String) {
        if (peerName.isEmpty()) return
        if (peerName == (name ?: "")) return
        closeMenu()
        switchConversation(peerName)
    }

    private fun switchConversation(target: String?) {
        if (activeConversation == target) return
        activeConversation = target
        clearReply()
        if (searchActive) closeSearch()

        if (target == null) {
            headerGroup.text =
                if (activeGroup.isNotEmpty()) activeGroup else "MeshChat"
            headerBackBtn?.visibility = View.GONE
            input.hint = "Message"
        } else {
            headerGroup.text = Ghost.display(target)
            headerBackBtn?.visibility = View.VISIBLE
            input.hint = "Private message to ${Ghost.display(target)}"
            dmUnread.remove(target)
            rebuildMemberList(lastKnownNames)
        }
        rebuildMessagesForConversation()
        updateSendBtn()
    }

    private fun rebuildMessagesForConversation() {
        messagesBox.removeAllViews()
        renderedSigs.clear()
        pendingTicks.clear()
        ackedBy.clear()
        readBy.clear()
        readSent.clear()
        reactions.clear()
        reactionRows.clear()
        failedSends.clear()
        emptyStateView = null

        lastSender = null
        lastMessageTs = 0L
        lastDividerDay = -1
        maxRenderedTs = 0L

        val conv = activeConversation
        if (conv == null) {
            loadHistoryFromReplica()
        } else {
            val list = dmHistories[conv]
            if (!list.isNullOrEmpty()) {
                for (m in list) addBubble(m, null)
            }
        }

        if (messagesBox.childCount == 0) showEmptyStateIfNeeded()
        scroller.post { scroller.fullScroll(View.FOCUS_DOWN) }
    }

    // ── Intent / lifecycle ──────────────────────────────────────────

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent == null) return
        setIntent(intent)

        val newGroup = GroupRegistry(this).getActiveGroup()
        if (newGroup.isNotEmpty() && newGroup != activeGroup) {
            activeGroup = newGroup
            if (activeConversation == null) headerGroup.text = activeGroup
            menuGroup.text = activeGroup
            menuGroupName.text = activeGroup
        }

        val nName = intent.getStringExtra("name")
        val nPeer = intent.getStringExtra("peer")
        val nHost = if (intent.hasExtra("isHost"))
            intent.getBooleanExtra("isHost", false) else isHost
        val nBackup = if (intent.hasExtra("isBackup"))
            intent.getBooleanExtra("isBackup", false) else isBackup

        var changed = false
        if (!nName.isNullOrEmpty() && nName != name) {
            name = nName
            menuName.text = Ghost.display(name)
            avatarBtn.text = Ghost.display(name)
            changed = true
        }
        if (!nPeer.isNullOrEmpty() && nPeer != peer) {
            peer = nPeer
            changed = true
        }
        if (nHost != isHost) {
            isHost = nHost; typeLabel = computeTypeLabel()
            menuType.text = typeLabel
            menuType.setTextColor(typeColor())
            changed = true
        }
        if (nBackup != isBackup) {
            isBackup = nBackup; typeLabel = computeTypeLabel()
            menuType.text = typeLabel
            menuType.setTextColor(typeColor())
            changed = true
        }
        if (changed) Log.i("MeshTrace",
            "ChatActivity onNewIntent: refreshed")

        refreshOnion()
        refreshPeopleSnapshot()
        updateSendBtn()
    }

    private fun sendCurrentText() {
        val text = input.text.toString().trim()
        if (text.isEmpty()) return
        if (keyHolder?.hasKey() != true) {
            Toast.makeText(this, "Waiting for group key…",
                Toast.LENGTH_SHORT).show()
            return
        }
        val ts = System.currentTimeMillis()
        val replySender = replyTo?.sender
        val replyBody = replyTo?.body
        val ttl = currentTtlMs
        val expiresAt = if (ttl > 0) ts + ttl else 0L
        val conv = activeConversation

        // Clear the input only once the send was accepted: the old
        // code cleared it first, so a failed send lost the text.
        val sent = if (conv == null) {
            sendGroupText(text, ts, replySender, replyBody, ttl, expiresAt)
        } else {
            sendPrivateText(conv, text, ts, replySender, replyBody, ttl,
                expiresAt)
        }
        if (sent) { input.setText(""); clearReply() }
    }

    private fun sendGroupText(text: String, ts: Long,
                              replySender: String?, replyBody: String?,
                              ttl: Long, expiresAt: Long): Boolean {
        val svc = service
        if (svc != null && svc.amHost() && svc.getServer() != null) {
            val msgId = UUID.randomUUID().toString()
            val plain = if (replySender != null) {
                val safeReplyBody =
                    replyBody?.replace('\u0001', ' ') ?: ""
                "MSG\u0001$name\u0001$ts\u0001$replySender\u0001" +
                    "$safeReplyBody\u0001$text\u0001$ttl"
            } else {
                "MSG\u0001$name\u0001$ts\u0001$text\u0001$ttl"
            }
            if (!sendFromHost(plain, msgId)) return false
            addBubble(PeerState.ChatMessage(name ?: "", text, true, ts,
                replySender, replyBody, expiresAt), msgId)
            return true
        } else if (svc != null && svc.getNode() != null &&
            svc.getNode()?.isFatalError() == false) {
            val msgId = UUID.randomUUID().toString()
            svc.getNode()?.sendChat(text, msgId, replySender, replyBody,
                ttl, ts)
            addBubble(PeerState.ChatMessage(name ?: "", text, true, ts,
                replySender, replyBody, expiresAt), msgId)
            return true
        } else {
            Toast.makeText(this, "Not connected — message not sent",
                Toast.LENGTH_SHORT).show()
            return false
        }
    }

    private fun sendPrivateText(target: String, text: String, ts: Long,
                                replySender: String?, replyBody: String?,
                                ttl: Long, expiresAt: Long): Boolean {
        val svc = service
        val msgId = UUID.randomUUID().toString()
        val m = PeerState.ChatMessage(name ?: "", text, true, ts,
            replySender, replyBody, expiresAt, null, null, target)

        if (svc != null && svc.amHost() && svc.getServer() != null) {
            try {
                val safeBody = text.replace('\u0001', ' ')
                val safeReplyBody =
                    replyBody?.replace('\u0001', ' ') ?: ""
                val plain = if (replySender != null) {
                    "MSG\u0001$name\u0001$ts\u0001$replySender\u0001" +
                        "$safeReplyBody\u0001$safeBody\u0001$ttl"
                } else {
                    "MSG\u0001$name\u0001$ts\u0001$safeBody\u0001$ttl"
                }
                val k = keyHolder?.get()
                val cipher = CryptoUtils.encrypt(plain, k!!)
                svc.getServer()?.sendPrivateTo(target, msgId, cipher)
                dmHistories.getOrPut(target) { ArrayList() }.add(m)
                addBubble(m, msgId)
                return true
            } catch (e: Exception) {
                handleSendFailed(msgId, e.message)
                return false
            }
        } else if (svc != null && svc.getNode() != null &&
            svc.getNode()?.isFatalError() == false) {
            svc.getNode()?.sendPrivate(target, text, msgId,
                replySender, replyBody, ttl, ts)
            dmHistories.getOrPut(target) { ArrayList() }.add(m)
            addBubble(m, msgId)
            return true
        } else {
            Toast.makeText(this, "Not connected — DM not sent",
                Toast.LENGTH_SHORT).show()
            return false
        }
    }

    private fun pickPhoto() {
        if (keyHolder?.hasKey() != true) {
            Toast.makeText(this, "Waiting for group key…",
                Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val i = Intent(Intent.ACTION_GET_CONTENT)
            i.type = "image/*"
            i.addCategory(Intent.CATEGORY_OPENABLE)
            @Suppress("DEPRECATION")
            startActivityForResult(i, REQ_PHOTO)
        } catch (e: Exception) {
            Toast.makeText(this, "No picker available: ${e.message}",
                Toast.LENGTH_LONG).show()
        }
    }

    /** Photo posts (0.5.0): same image picker as chat photos, but
     *  the compressed JPEG goes to the post composer instead of
     *  the chat photo confirm dialog. */
    private fun pickPhotoForPost() {
        if (keyHolder?.hasKey() != true) {
            Toast.makeText(this, "Waiting for group key…",
                Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val i = Intent(Intent.ACTION_GET_CONTENT)
            i.type = "image/*"
            i.addCategory(Intent.CATEGORY_OPENABLE)
            @Suppress("DEPRECATION")
            startActivityForResult(i, REQ_POST_PHOTO)
        } catch (e: Exception) {
            Toast.makeText(this, "No picker available: ${e.message}",
                Toast.LENGTH_LONG).show()
        }
    }

    /** Photo posts (0.5.0): attach the compressed photo to the post
     *  composer and show a small thumbnail with a tap-to-remove. */
    private fun showPostPhotoPreview(bmp: Bitmap, jpeg: ByteArray) {
        if (isFinishing) return
        postPhotoBmp?.recycle()
        postPhotoBmp = bmp
        postPhotoJpeg = jpeg
        postPhotoPreview.setImageBitmap(bmp)
        postPhotoRow.visibility = View.VISIBLE
    }

    private fun clearPostPhoto() {
        postPhotoJpeg = null
        postPhotoBmp?.recycle()
        postPhotoBmp = null
        postPhotoPreview.setImageDrawable(null)
        postPhotoRow.visibility = View.GONE
    }

    @Deprecated("Deprecated in API 30")
    override fun onActivityResult(
        requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PHOTO && requestCode != REQ_POST_PHOTO) return
        if (resultCode != RESULT_OK || data == null) return
        val uri = data.data ?: return

        Thread({
            try {
                val jpeg = loadAndCompressPhoto(uri)
                if (jpeg == null || jpeg.isEmpty()) {
                    runOnUiThread { Toast.makeText(this,
                        "Couldn't process that image",
                        Toast.LENGTH_SHORT).show() }
                    return@Thread
                }
                if (jpeg.size > PHOTO_MAX_BYTES) {
                    runOnUiThread { Toast.makeText(this,
                        "Image too large after compression",
                        Toast.LENGTH_SHORT).show() }
                    return@Thread
                }
                val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
                if (bmp == null) {
                    runOnUiThread { Toast.makeText(this,
                        "Couldn't decode that image",
                        Toast.LENGTH_SHORT).show() }
                    return@Thread
                }
                val forPost = requestCode == REQ_POST_PHOTO
                runOnUiThread {
                    if (forPost) showPostPhotoPreview(bmp, jpeg)
                    else showPhotoConfirmDialog(bmp, jpeg)
                }
            } catch (e: Exception) {
                Log.w("MeshTrace", "photo load failed", e)
                runOnUiThread { Toast.makeText(this,
                    "Couldn't load that image",
                    Toast.LENGTH_SHORT).show() }
            }
        }, "photo-encode").start()
    }

    private fun showPhotoConfirmDialog(bmp: Bitmap, jpeg: ByteArray) {
        if (isFinishing) return

        val wrap = LinearLayout(this)
        wrap.orientation = LinearLayout.VERTICAL
        wrap.setPadding(dp(16f), dp(8f), dp(16f), dp(8f))

        val iv = ImageView(this)
        iv.setImageBitmap(bmp)
        iv.scaleType = ImageView.ScaleType.FIT_CENTER
        iv.adjustViewBounds = true
        val maxW = (resources.displayMetrics.widthPixels * 0.80f).toInt()
        val maxH = (resources.displayMetrics.heightPixels * 0.55f).toInt()
        iv.maxWidth = maxW; iv.maxHeight = maxH
        wrap.addView(iv)

        val info = TextView(this).apply {
            text = "${bmp.width}×${bmp.height}  ·  ${jpeg.size / 1024} KB"
            textSize = 12f
            setTextColor(0xFF8B98A5.toInt())
            gravity = Gravity.CENTER
            setPadding(0, dp(10f), 0, 0)
        }
        wrap.addView(info)

        val title = if (activeConversation == null) "Send photo?"
                    else "Send photo privately?"
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(wrap)
            .setPositiveButton("Send") { _, _ ->
                val b64 = Base64.encodeToString(jpeg, Base64.NO_WRAP)
                sendPhotoBytes(b64, "image/jpeg")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun loadAndCompressPhoto(uri: Uri): ByteArray? {
        val ins = contentResolver.openInputStream(uri) ?: return null
        val opts = BitmapFactory.Options()
        opts.inJustDecodeBounds = true
        BitmapFactory.decodeStream(ins, null, opts)
        try { ins.close() } catch (_: Exception) {}

        val w = opts.outWidth; val h = opts.outHeight
        if (w <= 0 || h <= 0) return null

        var sample = 1
        while ((w / sample) > PHOTO_MAX_DIM ||
            (h / sample) > PHOTO_MAX_DIM) sample *= 2

        val opts2 = BitmapFactory.Options()
        opts2.inSampleSize = sample
        val ins2 = contentResolver.openInputStream(uri) ?: return null
        var bmp = BitmapFactory.decodeStream(ins2, null, opts2)
        try { ins2.close() } catch (_: Exception) {}
        if (bmp == null) return null

        val maxDim = Math.max(bmp.width, bmp.height)
        if (maxDim > PHOTO_MAX_DIM) {
            val scale = PHOTO_MAX_DIM.toFloat() / maxDim
            val nw = Math.max(1, (bmp.width * scale).toInt())
            val nh = Math.max(1, (bmp.height * scale).toInt())
            val scaled = Bitmap.createScaledBitmap(bmp, nw, nh, true)
            if (scaled !== bmp) bmp.recycle()
            bmp = scaled
        }

        var best: ByteArray? = null
        for (q in PHOTO_QUALITIES) {
            val bos = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, q, bos)
            val b = bos.toByteArray()
            best = b
            if (b.size <= PHOTO_MAX_BYTES) break
        }
        bmp.recycle()
        return best
    }

    /** Decode a photo down to bubble size instead of full resolution:
     *  a peer can send a huge image, and decoding it at full size on
     *  the UI thread used to jank / OOM. Rejects absurd payloads. */
    private fun decodeSampledPhoto(b64: String?, maxW: Int, maxH: Int): Bitmap? {
        if (b64.isNullOrEmpty() || b64.length > 4_000_000) return null
        return try {
            val bytes = Base64.decode(b64, Base64.NO_WRAP)
            if (bytes.size > 3_000_000) return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            while (bounds.outWidth / sample > maxW ||
                bounds.outHeight / sample > maxH) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        } catch (_: Exception) { null }
    }

    private fun sendPhotoBytes(b64: String, mime: String) {
        val ts = System.currentTimeMillis()
        val ttl = currentTtlMs
        val expiresAt = if (ttl > 0) ts + ttl else 0L
        val msgId = UUID.randomUUID().toString()
        val conv = activeConversation

        val m = PeerState.ChatMessage(name ?: "", "[photo]", true, ts,
            null, null, expiresAt, b64, mime, conv)

        val svc = service
        if (conv == null) {
            if (svc != null && svc.amHost() && svc.getServer() != null) {
                try {
                    val plain = "PHOTO\u0001$name\u0001$ts\u0001$ttl\u0001" +
                        "$mime\u0001$b64"
                    val k = keyHolder?.get()
                    val cipher = CryptoUtils.encrypt(plain, k!!)
                    val line = Protocol.pack(Protocol.MSG, msgId, cipher)
                    svc.getServer()?.sendFromHost(line)
                    addBubble(m, msgId)
                } catch (e: Exception) { handleSendFailed(msgId, e.message) }
            } else if (svc != null && svc.getNode() != null &&
                svc.getNode()?.isFatalError() == false) {
                svc.getNode()?.sendPhoto(b64, mime, msgId, ttl, ts)
                addBubble(m, msgId)
            } else {
                Toast.makeText(this, "Not connected — photo not sent",
                    Toast.LENGTH_SHORT).show()
            }
        } else {
            if (svc != null && svc.amHost() && svc.getServer() != null) {
                try {
                    val plain = "PHOTO\u0001$name\u0001$ts\u0001$ttl\u0001" +
                        "$mime\u0001$b64"
                    val k = keyHolder?.get()
                    val cipher = CryptoUtils.encrypt(plain, k!!)
                    svc.getServer()?.sendPrivateTo(conv, msgId, cipher)
                    dmHistories.getOrPut(conv) { ArrayList() }.add(m)
                    addBubble(m, msgId)
                } catch (e: Exception) { handleSendFailed(msgId, e.message) }
            } else if (svc != null && svc.getNode() != null &&
                svc.getNode()?.isFatalError() == false) {
                svc.getNode()?.sendPrivatePhoto(conv, b64, mime, msgId, ttl, ts)
                dmHistories.getOrPut(conv) { ArrayList() }.add(m)
                addBubble(m, msgId)
            } else {
                Toast.makeText(this, "Not connected — DM photo not sent",
                    Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** Decrypt a group-key ciphertext, trying the current key
     *  first and the previous (rotated-out) key second, so a
     *  message encrypted just before a rotation still opens.
     *  Throws when neither key opens it — callers already skip
     *  a line whose decrypt fails. */
    @Throws(Exception::class)
    private fun decryptWithKeys(cipher: String): String {
        val keys = listOfNotNull(keyHolder?.get(), previousKey)
        var last: Exception? = null
        for (key in keys) {
            try { return CryptoUtils.decrypt(cipher, key) }
            catch (e: Exception) { last = e }
        }
        throw last ?: IllegalStateException("no group key")
    }

    private fun saveImageToGallery(m: PeerState.ChatMessage) {
        val b64 = m.imageB64
        if (b64.isNullOrEmpty()) return
        Thread({
            var toast: String
            try {
                val bytes = Base64.decode(b64, Base64.NO_WRAP)
                val filename =
                    "meshchat_${System.currentTimeMillis()}.jpg"

                // App-private storage, NOT the shared gallery. A
                // photo saved through MediaStore lands decrypted in
                // Pictures/MeshChat, where any app and Google Photos
                // can see it. The app-specific folder below is not
                // scanned by the gallery and is not cloud-backed-up,
                // so the photo stays inside MeshChat. It is still
                // reachable with a file manager if the user wants it.
                val dir = getExternalFilesDir(
                    Environment.DIRECTORY_PICTURES) ?: filesDir
                if (!dir.exists()) dir.mkdirs()
                val f = File(dir, filename)
                FileOutputStream(f).use { out ->
                    out.write(bytes)
                    out.flush()
                }
                toast = "Saved privately in MeshChat (not in your gallery)"
                runOnUiThread {
                    if (!isFinishing) Toast.makeText(this, toast,
                        Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                Log.w("MeshTrace", "save image failed", e)
                runOnUiThread {
                    if (!isFinishing) Toast.makeText(this,
                        "Save failed: ${e.message}",
                        Toast.LENGTH_LONG).show()
                }
            }
        }, "save-image").start()
    }

    // ── Reactions ───────────────────────────────────────────────────

    private fun applyReaction(
        sender: String?, targetSig: String?, emoji: String?) {
        if (targetSig == null || emoji == null) return
        val byEmoji = reactions.getOrPut(targetSig) { HashMap() }
        val senders = byEmoji.getOrPut(emoji) { HashSet() }
        senders.add(sender ?: "?")
        refreshReactionRow(targetSig)
        // A heart on a post id is a like on that post.
        if (emoji == "❤️") {
            feedPosts[targetSig]?.let { post ->
                post.likes.add(sender ?: "?")
                refreshPostLike(post)
            }
        }
    }

    private fun removeReaction(
        sender: String?, targetSig: String?, emoji: String?) {
        if (targetSig == null || emoji == null) return
        val byEmoji = reactions[targetSig] ?: return
        byEmoji[emoji]?.remove(sender ?: "?")
        if (byEmoji[emoji].isNullOrEmpty()) byEmoji.remove(emoji)
        refreshReactionRow(targetSig)
        if (emoji == "❤️") {
            feedPosts[targetSig]?.let { post ->
                post.likes.remove(sender ?: "?")
                refreshPostLike(post)
            }
        }
    }

    private fun refreshReactionRow(targetSig: String) {
        val row = reactionRows[targetSig] ?: return
        runOnUiThread {
            row.removeAllViews()
            val byEmoji = reactions[row.tag as String]
            if (byEmoji.isNullOrEmpty()) {
                row.visibility = View.GONE; return@runOnUiThread
            }
            row.visibility = View.VISIBLE
            for ((emoji, senders) in byEmoji) {
                if (senders.isEmpty()) continue
                val chip = TextView(this)
                chip.text = "$emoji ${senders.size}"
                chip.textSize = 13f
                chip.setTextColor(COLOR_MINE_TEXT)
                chip.setPadding(dp(10f), dp(4f), dp(10f), dp(4f))
                val bg = GradientDrawable()
                bg.shape = GradientDrawable.RECTANGLE
                bg.cornerRadius = dp(12f).toFloat()
                bg.setColor(COLOR_REACT_FILL)
                bg.setStroke(dp(1f), COLOR_REACT_BORDER)
                chip.background = bg
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT)
                lp.rightMargin = dp(4f); lp.topMargin = dp(4f)
                chip.layoutParams = lp
                row.addView(chip)
                animateChipIn(chip)
            }
        }
    }

    private fun sendReaction(target: PeerState.ChatMessage?, emoji: String?) {
        if (target == null || emoji == null) return
        if (keyHolder?.hasKey() != true) return
        val sig = signatureOf(target)
        val msgId = UUID.randomUUID().toString()
        applyReaction(name ?: "?", sig, emoji)

        // Reactions always route via the group channel so everyone sees them
        // (matches the current behaviour; switching to per-conversation
        // reactions would need a DM-frame variant).
        val svc = service
        if (svc != null && svc.amHost() && svc.getServer() != null) {
            try {
                val plain = "REACT\u0001$name\u0001$sig\u0001$emoji"
                val k = keyHolder?.get()
                val cipher = CryptoUtils.encrypt(plain, k!!)
                val line = Protocol.pack(Protocol.MSG, msgId, cipher)
                svc.getServer()?.sendFromHost(line)
            } catch (_: Exception) {}
        } else if (svc != null && svc.getNode() != null) {
            svc.getNode()?.sendReaction(sig, emoji, msgId)
        }
    }

    private fun showReactionPicker(m: PeerState.ChatMessage) {
        AlertDialog.Builder(this)
            .setTitle("React")
            .setItems(REACTION_EMOJIS) { _, which ->
                sendReaction(m, REACTION_EMOJIS[which])
            }
            .show()
    }

    // ── Typing ──────────────────────────────────────────────────────

    private fun showTyping(who: String) {
        if (who.isEmpty()) return
        synchronized(typingPeers) {
            typingPeers[who] = System.currentTimeMillis()
        }
        refreshTypingBar()
    }

    private fun refreshTypingBar() {
        if (activeConversation != null) {
            typingBar.text = "🔒 Private"
            return
        }
        val now = System.currentTimeMillis()
        val speaking = ArrayList<String>()
        synchronized(speakingPeers) {
            val stale = ArrayList<String>()
            for ((k, v) in speakingPeers) {
                if (now - v > 2000) stale.add(k) else speaking.add(k)
            }
            for (s in stale) speakingPeers.remove(s)
        }
        if (speaking.isNotEmpty()) {
            typingBar.text = when {
                speaking.size == 1 -> "🎙️ ${Ghost.display(speaking[0])} is speaking"
                else -> "🎙️ ${Ghost.display(speaking[0])} +${speaking.size - 1} speaking"
            }
            return
        }
        val active = ArrayList<String>()
        synchronized(typingPeers) {
            val stale = ArrayList<String>()
            for ((k, v) in typingPeers) {
                if (now - v > TYPING_TTL_MS) stale.add(k) else active.add(k)
            }
            for (s in stale) typingPeers.remove(s)
        }
        if (active.isEmpty()) { typingBar.text = ""; return }
        typingBar.text = when {
            active.size == 1 -> "✏️ ${Ghost.display(active[0])} is typing…"
            active.size == 2 -> "✏️ ${Ghost.display(active[0])} and ${Ghost.display(active[1])} are typing…"
            else -> "✏️ ${Ghost.display(active[0])}, ${Ghost.display(active[1])} +${active.size - 2} are typing…"
        }
    }

    // ── Status dot / stability ──────────────────────────────────────

    private fun updateHeaderDot(color: Int) {
        val d = GradientDrawable()
        d.shape = GradientDrawable.OVAL
        d.setColor(color)
        headerDot?.background = d
        if (color == COLOR_STATUS_UNSTABLE) startDotPulse() else stopDotPulse()
    }

    private fun checkStability() {
        val svc = service
        val dotColor = when {
            svc == null -> COLOR_STATUS_OFFLINE
            isHost -> if (svc.getServer() != null) COLOR_STATUS_OK
                      else COLOR_STATUS_UNSTABLE
            else -> {
                val hb = svc.getHeartbeat()
                val age = hb.ageMs(peer)
                if (age == Long.MAX_VALUE || age > UNSTABLE_AGE_MS)
                    COLOR_STATUS_UNSTABLE else COLOR_STATUS_OK
            }
        }
        updateHeaderDot(dotColor)

        val unstable = if (isHost) false else {
            val hb = svc?.getHeartbeat() ?: return
            val age = hb.ageMs(peer)
            age != Long.MAX_VALUE && age > UNSTABLE_AGE_MS
        }
        if (unstable != currentlyUnstable) {
            currentlyUnstable = unstable
            menuStatus.setTextColor(
                if (unstable) COLOR_STATUS_UNSTABLE else COLOR_STATUS_OK)
        }
    }

    // ── Export log ──────────────────────────────────────────────────

    private fun exportLog() {
        val r = service?.getReplica() ?: run {
            Toast.makeText(this, "No history to export",
                Toast.LENGTH_SHORT).show()
            return
        }
        val k = keyHolder?.get() ?: run {
            Toast.makeText(this, "No group key available",
                Toast.LENGTH_SHORT).show()
            return
        }
        val df = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        val lines = r.snapshot()
        val sb = StringBuilder()
        var count = 0
        for (line in lines) {
            try {
                val p = Protocol.unpack(line)
                if (p.size < 2 || p[0] != Protocol.MSG) continue
                val cipher = if (p.size >= 3) p[2] else p[1]
                val plain = decryptWithKeys(cipher)
                if (plain.startsWith("REACT\u0001")) continue
                val parts = plain.split("\u0001")
                if (parts.size < 4) continue
                val ts = parts[2].toLongOrNull()
                    ?: System.currentTimeMillis()
                val sender = parts[1]
                val body = if (parts[0] == "PHOTO") "[photo]" else
                    if (parts.size >= 6) parts[5] else parts[3]
                sb.append(df.format(Date(ts))).append("  ")
                    .append(Ghost.display(sender)).append(": ").append(body).append('\n')
                count++
            } catch (_: Exception) {}
        }
        if (sb.isEmpty()) {
            Toast.makeText(this, "Nothing to export",
                Toast.LENGTH_SHORT).show()
            return
        }
        val cm = getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(
            ClipData.newPlainText("meshchat-log", sb.toString()))
        Toast.makeText(this, "Copied $count messages",
            Toast.LENGTH_SHORT).show()
    }

    // ── Tick / ack ──────────────────────────────────────────────────

    private fun markAcked(msgId: String?, acker: String) {
        if (msgId == null) return
        failedSends.remove(msgId)
        val set = ackedBy.getOrPut(msgId) { HashSet() }
        set.add(acker)
        updateTick(msgId)
    }

    private fun markRead(msgId: String?, reader: String) {
        if (msgId == null || reader.isEmpty()) return
        val set = readBy.getOrPut(msgId) { HashSet() }
        set.add(reader)
        updateTick(msgId)
    }

    private fun maybeSendRead(m: PeerState.ChatMessage, msgId: String) {
        if (m.mine) return
        if (!isForeground) return
        if (readSent.contains(msgId)) return
        val svc = service ?: return
        readSent.add(msgId)
        try {
            if (svc.amHost() && svc.getServer() != null) {
                svc.getServer()?.sendReadTo(m.sender, msgId)
            } else svc.getNode()?.sendRead(msgId)
        } catch (_: Exception) {}
    }

    private fun handleSendFailed(msgId: String?, reason: String?) {
        if (msgId != null) { failedSends.add(msgId); updateTick(msgId) }
        if (isFinishing) return
        Toast.makeText(this, "Message not delivered — $reason",
            Toast.LENGTH_LONG).show()
    }

    // ── Host-already-live ──────────────────────────────────────────

    private fun handleHostAlreadyLive() {
        if (isFinishing) return
        SessionStore(this).setAutoConnect(false)
        AlertDialog.Builder(this)
            .setTitle("Group already live")
            .setMessage("Another device is already hosting this group " +
                "on this onion address.\n\nIf you host here too, both " +
                "devices will publish the same hidden service and " +
                "messages will split into two disconnected groups.\n\n" +
                "Tap OK to go back, then choose Join instead if you want " +
                "to connect to the existing host.")
            .setPositiveButton("OK") { _, _ ->
                try { service?.stopAll() } catch (_: Exception) {}
                try { stopService(Intent(this, MeshService::class.java)) }
                catch (_: Exception) {}
                startActivity(Intent(this, MainActivity::class.java)
                    .apply {
                        addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_NEW_TASK)
                    })
                finish()
            }
            .setCancelable(false)
            .show()
    }

    // ── TTL ─────────────────────────────────────────────────────────

    private fun updateTtlBtn() {
        val label = AppConfig.ttlLabel(currentTtlMs)
        ttlBtn.text = "Disappearing: $label"
        ttlBtn.setTextColor(
            if (currentTtlMs > 0) COLOR_ACCENT else 0xFF8B98A5.toInt())
    }

    private fun showTtlDialog() {
        val values = longArrayOf(AppConfig.TTL_OFF, AppConfig.TTL_30S,
            AppConfig.TTL_5M, AppConfig.TTL_1H, AppConfig.TTL_1D)
        val labels = arrayOf("Off — keep messages", "30 seconds",
            "5 minutes", "1 hour", "1 day")
        AlertDialog.Builder(this)
            .setTitle("Disappearing messages")
            .setItems(labels) { _, which ->
                currentTtlMs = values[which]
                SessionStore(this).setMessageTtlMs(currentTtlMs)
                updateTtlBtn()
            }
            .show()
    }

    private fun sweepExpired() {
        val now = System.currentTimeMillis()
        for (list in dmHistories.values) {
            list.removeAll { it.expiresAt > 0 && now >= it.expiresAt }
        }
        val replica = service?.getReplica()
        for (i in messagesBox.childCount - 1 downTo 0) {
            val v = messagesBox.getChildAt(i)
            val tag = v.tag
            if (tag !is RowMeta) continue
            if (tag.expiresAt <= 0 || now < tag.expiresAt) continue
            messagesBox.removeViewAt(i)
            renderedSigs.remove(tag.signature)
            reactionRows.remove(tag.signature)
            reactions.remove(tag.signature)
            photoCache.remove(tag.signature)
            tag.msgId?.let { id ->
                try { replica?.removeById(id) } catch (_: Exception) {}
                photoCache.remove(id)
                pendingTicks.remove(id)
                ackedBy.remove(id)
                readBy.remove(id)
                readSent.remove(id)
                failedSends.remove(id)
            }
        }
    }

    private fun sweepReplicaExpiry(replica: Replica, k: SecretKey) {
        if (currentTtlMs <= 0L) return

        val now = System.currentTimeMillis()
        for (line in replica.snapshot()) {
            try {
                val p = Protocol.unpack(line)
                if (p.size < 2 || p[0] != Protocol.MSG) continue
                val msgId = if (p.size >= 3) p[1] else null
                val cipher = if (p.size >= 3) p[2] else p[1]
                val plain = decryptWithKeys(cipher)
                if (plain.startsWith("REACT\u0001")) continue
                val parts = plain.split("\u0001")
                var ts = 0L; var ttl = 0L
                if (parts[0] == "PHOTO" && parts.size >= 4) {
                    ts = parts[2].toLongOrNull() ?: 0L
                    ttl = parts[3].toLongOrNull() ?: 0L
                } else if (parts.size >= 7) {
                    ts = parts[2].toLongOrNull() ?: 0L
                    ttl = parts[6].toLongOrNull() ?: 0L
                } else if (parts.size == 5) {
                    ts = parts[2].toLongOrNull() ?: 0L
                    ttl = parts[4].toLongOrNull() ?: 0L
                }
                if (ttl > 0 && ts > 0 && now >= ts + ttl && msgId != null) {
                    replica.removeById(msgId)
                }
            } catch (_: Exception) {}
        }
    }

    // ── Network start ───────────────────────────────────────────────

    private fun tryStartNetwork() {
        if (networkStarted) return
        if (service == null) return
        if (keyHolder?.hasKey() != true) return
        networkStarted = true
        initNetwork()
    }

    private fun computeTypeLabel(): String = when {
        isHost -> "Host"
        isBackup -> "Backup node"
        else -> "Client"
    }

    private fun typeColor(): Int = when {
        isHost -> 0xFFFFB300.toInt()
        isBackup -> 0xFFFFD100.toInt()
        else -> 0xFF8B98A5.toInt()
    }

    // ── Credentials / QR ────────────────────────────────────────────

    private fun copyOnionToClipboard() {
        var value = fullOnion
        if (value.isNullOrEmpty()) value = peer
        if (value.isNullOrEmpty()) {
            Toast.makeText(this, "No onion yet", Toast.LENGTH_SHORT).show()
            return
        }
        val cm = getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("onion", value))
        Toast.makeText(this, "Onion copied", Toast.LENGTH_SHORT).show()
    }

    // ── Clear history ───────────────────────────────────────────────

    private fun showClearHistoryConfirm() {
        AlertDialog.Builder(this)
            .setTitle("Clear chat history?")
            .setMessage("This removes all messages on this device, " +
                "including private conversations.")
            .setPositiveButton("Clear") { _, _ -> clearLocalHistory() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun clearLocalHistory() {
        try { service?.getReplica()?.clear() } catch (_: Exception) {}
        messagesBox.removeAllViews()
        pendingTicks.clear(); ackedBy.clear(); readBy.clear()
        readSent.clear()
        renderedSigs.clear(); failedSends.clear()
        reactions.clear(); reactionRows.clear()
        dmHistories.clear()
        dmUnread.clear()
        photoCache.evictAll()
        synchronized(typingPeers) { typingPeers.clear() }
        typingBar.text = ""
        lastSender = null; lastMessageTs = 0; lastDividerDay = -1
        maxRenderedTs = 0L
        unreadThresholdTs = 0L
        unreadDividerDrawn = false
        emptyStateView = null
        // Return to group view after a wipe.
        if (activeConversation != null) {
            switchConversation(null)
        } else {
            showEmptyStateIfNeeded()
        }
        rebuildMemberList(lastKnownNames)
    }

    // ── History replay ──────────────────────────────────────────────

    private var historyLoadAttempts = 0

    private fun loadHistoryFromReplica() {
        val replica = service?.getReplica()
        val k = keyHolder?.get()
        if (replica == null || k == null) {
            // One 200 ms shot used to mean history never loaded if the
            // service/key wasn't ready yet. Retry a few times.
            if (historyLoadAttempts < 10) {
                historyLoadAttempts++
                handler?.postDelayed({ loadHistoryFromReplica() }, 500)
            }
            return
        }
        historyLoadAttempts = 0
        sweepReplicaExpiry(replica, k)

        val lines = replica.snapshot()
        if (lines.isEmpty()) return

        val now = System.currentTimeMillis()
        for (line in lines) {
            try {
                val p = Protocol.unpack(line)
                if (p.size < 2 || p[0] != Protocol.MSG) continue
                val msgId = if (p.size >= 3) p[1] else null
                val cipher = if (p.size >= 3) p[2] else p[1]
                val plain = decryptWithKeys(cipher)

                if (plain.startsWith("REACT\u0001")) {
                    val rp = plain.split("\u0001")
                    if (rp.size >= 4) applyReaction(rp[1], rp[2], rp[3])
                    continue
                }

                // Posts feed: posts, comments and un-likes live in
                // the feed, not in the chat bubbles.
                if (plain.startsWith("POST\u0001")) {
                    val pp = plain.split("\u0001")
                    if (pp.size >= 5) addPost(pp[2], pp[1],
                        pp[3].toLongOrNull() ?: 0L, pp[4])
                    continue
                }
                if (plain.startsWith("COMMENT\u0001")) {
                    val pp = plain.split("\u0001")
                    if (pp.size >= 6) addPostComment(pp[4], pp[1],
                        pp[3].toLongOrNull() ?: 0L, pp[5])
                    continue
                }
                if (plain.startsWith("UNREACT\u0001")) {
                    val pp = plain.split("\u0001")
                    if (pp.size >= 4) removeReaction(pp[1], pp[2], pp[3])
                    continue
                }

                val parts = plain.split("\u0001")
                val m = when {
                    parts[0] == "PHOTO" && parts.size >= 6 -> {
                        val ts = parts[2].toLongOrNull() ?: 0L
                        val ttl = parts[3].toLongOrNull() ?: 0L
                        val exp = if (ttl > 0) ts + ttl else 0L
                        PeerState.ChatMessage(parts[1], "[photo]",
                            name == parts[1], ts, null, null, exp,
                            parts[5], parts[4], null)
                    }
                    parts.size >= 7 -> {
                        val ts = parts[2].toLongOrNull() ?: 0L
                        val ttl = parts[6].toLongOrNull() ?: 0L
                        val exp = if (ttl > 0) ts + ttl else 0L
                        val rs = parts[3].ifEmpty { null }
                        val rb = parts[4].ifEmpty { null }
                        PeerState.ChatMessage(parts[1], parts[5],
                            name == parts[1], ts, rs, rb, exp, null, null,
                            null)
                    }
                    parts.size == 6 -> {
                        val ts = parts[2].toLongOrNull() ?: 0L
                        val rs = parts[3].ifEmpty { null }
                        val rb = parts[4].ifEmpty { null }
                        PeerState.ChatMessage(parts[1], parts[5],
                            name == parts[1], ts, rs, rb, 0L, null, null,
                            null)
                    }
                    parts.size == 5 -> {
                        val ts = parts[2].toLongOrNull() ?: 0L
                        val ttl = parts[4].toLongOrNull() ?: 0L
                        val exp = if (ttl > 0) ts + ttl else 0L
                        PeerState.ChatMessage(parts[1], parts[3],
                            name == parts[1], ts, null, null, exp,
                            null, null, null)
                    }
                    parts.size >= 4 -> {
                        val ts = parts[2].toLongOrNull() ?: 0L
                        PeerState.ChatMessage(parts[1], parts[3],
                            name == parts[1], ts, null, null, 0L,
                            null, null, null)
                    }
                    parts.size >= 3 -> PeerState.ChatMessage(parts[1],
                        parts[2], name == parts[1], now, null, null, 0L,
                        null, null, null)
                    else -> null
                } ?: continue

                if (m.expiresAt > 0 && now >= m.expiresAt) continue
                addBubble(m, msgId)
            } catch (_: Exception) {}
        }

        if (renderedSigs.isNotEmpty()) {
            scroller.post { scroller.fullScroll(View.FOCUS_DOWN) }
        }
    }

    // ── Twitch-style live room ──────────────────────────────────────

    /** Swap this screen's key to a rotated-in group key, keeping
     *  the old key as a grace key so messages encrypted just
     *  before the rotation still open. Called from both listeners
     *  (host rotation and a client's REKEY). */
    private fun applyRotatedKey(newKeyB64: String) {
        val old = keyHolder?.get()
        val kh = GroupKeyHolder(null)
        kh.setFromBase64(newKeyB64)
        if (!kh.hasKey()) return
        if (old != null) previousKey = old
        keyHolder = kh
        setStatus("Group key rotated")
        updateSendBtn()
    }

    /** The onion-leaked flow finished: a new onion address is live.
     *  Show it in the QR straight away, so the host can share it
     *  with everyone who has to re-scan. */
    private fun showGoLiveDialog() {
        val input = EditText(this).apply {
            hint = "What's this live about?"
            maxLines = 1
            setPadding(dp(16f), dp(12f), dp(16f), dp(12f))
        }
        AlertDialog.Builder(this)
            .setTitle("🔴 Go Live")
            .setMessage("Everyone in the group will see the LIVE badge " +
                "and your chat becomes the live chat.")
            .setView(input)
            .setPositiveButton("Go Live") { _, _ ->
                val title = input.text.toString().trim()
                service?.startLive(
                    if (title.isEmpty()) "${if (Ghost.isGhostNumber(name)) Ghost.display(name) else "Someone"} is live"
                    else title)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // Live tab chooser: text live (chat) or live with video.
    // Video goes direct, not over Tor — the video dialog says so.
    private fun showLiveChooser() {
        AlertDialog.Builder(this)
            .setTitle("Go Live")
            .setPositiveButton("🔴 Go Live") { _, _ -> showGoLiveDialog() }
            .setNeutralButton("📹 Go Live with Video") { _, _ -> onVideoAction() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showLive(id: String, host: String, title: String) {
        val firstTime = liveId != id
        liveId = id; liveHost = host; liveTitle = title
        liveBadge?.visibility = View.VISIBLE
        liveViewers?.visibility = View.VISIBLE
        liveNowCard?.visibility = View.VISIBLE
        liveNowText?.text = "🔴 LIVE NOW — ${Ghost.display(host)}: $title"
        if (host == name) {
            liveTab.text = "■ End Live"
            liveTab.isEnabled = true
        } else {
            liveTab.text = "🔴 ${Ghost.display(host)} is live"
            liveTab.isEnabled = false
            // Tell the host I'm watching, so the viewer count moves.
            if (firstTime) service?.joinLive()
        }
        if (firstTime) addLiveAnnouncement(host, title)
    }

    private fun hideLiveUi() {
        liveId = null; liveHost = null; liveTitle = null
        liveBadge?.visibility = View.GONE
        liveViewers?.visibility = View.GONE
        liveNowCard?.visibility = View.GONE
        liveTab.text = "🔴 Live"
        liveTab.isEnabled = true
    }

    // ── Direct video (not over Tor) ──────────────────────────────

    /** Scroll the chat to the bottom. (addLiveAnnouncement called
     *  this but it was never defined — adding it here so the live
     *  and video announcements compile.) */
    private fun scrollToBottom() {
        if (userAtBottom) scroller.post { scroller.fullScroll(View.FOCUS_DOWN) }
    }

    /** "Go Live with Video" dialog. Real video goes direct, not
     *  over Tor, so it shows this phone's local address to the
     *  group — the dialog says so, because that is the anonymity
     *  trade-off. Only works when everyone's on the same WiFi. */
    private fun showGoLiveVideoDialog() {
        if (checkSelfPermission(android.Manifest.permission.CAMERA)
            != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                arrayOf(android.Manifest.permission.CAMERA), REQ_CAMERA)
            return
        }
        val input = EditText(this).apply {
            hint = "What's this video about?"
            maxLines = 1
            setPadding(dp(16f), dp(12f), dp(16f), dp(12f))
        }
        AlertDialog.Builder(this)
            .setTitle("📹 Go Live with Video")
            .setMessage("Real video goes DIRECT to the group, not over " +
                "Tor — it shows your local address (WiFi) to the group, " +
                "and only works when everyone's on the same WiFi. The " +
                "video itself is still encrypted with the group key.")
            .setView(input)
            .setPositiveButton("Go Live") { _, _ ->
                val title = input.text.toString().trim()
                startVideoBroadcast(
                    if (title.isEmpty()) "${if (Ghost.isGhostNumber(name)) Ghost.display(name) else "Someone"} is streaming"
                    else title)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Start broadcasting: camera + encoder + direct server, then
     *  announce it over the Tor mesh so the group knows where to
     *  connect. */
    private fun startVideoBroadcast(title: String) {
        val key = keyHolder?.get() ?: run {
            Toast.makeText(this, "No group key — can't stream video",
                Toast.LENGTH_SHORT).show()
            return
        }
        val addrs = VideoNet.localAddresses()
        if (addrs.isEmpty()) {
            Toast.makeText(this,
                "No WiFi / local connection — video needs WiFi",
                Toast.LENGTH_LONG).show()
            return
        }
        // Stop any old video BEFORE asking for a surface: the old
        // stop releases the old Surface, and doing it inside the
        // lambda below released the brand-new Surface just handed
        // to the streamer — the camera then failed with "Surface
        // had no valid native window".
        stopVideoViewer()
        stopVideoStreamer()
        withVideoSurface { surface ->
            val streamer = VideoStreamer(this, key, surface)
            streamer.listener = object : VideoStreamer.Listener {
                override fun onError(reason: String) {
                    runOnUiThread {
                        Toast.makeText(this@ChatActivity, reason,
                            Toast.LENGTH_LONG).show()
                        stopVideoStreamer()
                        service?.endVideo()
                        hideVideoUi()
                    }
                }
            }
            videoStreamer = streamer
            streamer.start()
            service?.startVideo(title, addrs.joinToString(","),
                AppConfig.VIDEO_PORT)
        }
    }

    /** Start watching a broadcast: connect straight to the
     *  broadcaster's local IP, not over Tor. */
    private fun startVideoViewer(addrs: List<String>, port: Int) {
        val key = keyHolder?.get() ?: return
        // Same trap as the broadcaster: stop the old video before
        // asking for a surface, never inside the lambda — stopping
        // inside released the new Surface before the decoder got it.
        stopVideoViewer()
        stopVideoStreamer()
        withVideoSurface { surface ->
            val viewer = VideoViewer(addrs, port, key, surface)
            viewer.listener = object : VideoViewer.Listener {
                override fun onUnreachable() {
                    runOnUiThread {
                        Toast.makeText(this@ChatActivity,
                            "Can't reach the video directly — are you " +
                            "both on the same WiFi?",
                            Toast.LENGTH_LONG).show()
                        stopVideoViewer()
                        hideVideoUi()
                    }
                }
                override fun onEnded() {
                    runOnUiThread { stopVideoViewer(); hideVideoUi() }
                }
                override fun onError(reason: String) {
                    runOnUiThread {
                        Toast.makeText(this@ChatActivity, reason,
                            Toast.LENGTH_LONG).show()
                        stopVideoViewer()
                        hideVideoUi()
                    }
                }
            }
            videoViewer = viewer
            viewer.start()
        }
    }

    private fun stopVideoStreamer() {
        videoStreamer?.stop()
        videoStreamer = null
        releaseVideoSurface()
    }

    private fun stopVideoViewer() {
        videoViewer?.stop()
        videoViewer = null
        releaseVideoSurface()
    }

    /** Get a Surface for the video view, running `action` with it.
     *  The TextureView only has a SurfaceTexture once the video
     *  card is visible, so this shows the card first and waits for
     *  the texture if it is not ready yet. It never uses a texture
     *  from before the card was hidden — that one is abandoned and
     *  makes the camera fail. */
    private fun withVideoSurface(action: (Surface) -> Unit) {
        videoCard?.visibility = View.VISIBLE
        val st = videoView?.surfaceTexture
        if (videoTextureReady && st != null &&
            st === videoSurfaceTexture) {
            releaseVideoSurface()
            st.setDefaultBufferSize(
                VideoStreamer.VIDEO_WIDTH,
                VideoStreamer.VIDEO_HEIGHT)
            val surface = Surface(st)
            videoSurface = surface
            action(surface)
        } else {
            pendingVideoAction = action
        }
    }

    private fun releaseVideoSurface() {
        try { videoSurface?.release() } catch (_: Exception) {}
        videoSurface = null
    }

    // Video action (was the drawer's "Go Live with Video" button):
    // end it if I'm the broadcaster, stop watching if I'm a viewer,
    // watch it if it's live and I'm not, or offer to start one.
    // Uses the service's video state (the truth) over the local copy.
    private fun onVideoAction() {
        val svc = service
        val liveVideoId = svc?.videoId ?: videoId
        if (liveVideoId != null) {
            val host = svc?.videoHost ?: videoHost
            if (host == name) {
                // I'm the broadcaster: end the stream for everyone.
                stopVideoStreamer()
                svc?.endVideo()
                hideVideoUi()
            } else if (videoViewer != null) {
                // I'm watching: just stop watching on my phone.
                stopVideoViewer()
                hideVideoUi()
            } else {
                // A video is live but I'm not watching: watch it.
                videoAddrs = svc?.videoAddrs ?: videoAddrs
                videoPort = svc?.videoPort ?: videoPort
                showVideo(liveVideoId, host ?: "",
                    svc?.videoTitle ?: videoTitle ?: "")
            }
        } else {
            showGoLiveVideoDialog()
        }
    }

    private fun showVideo(id: String, host: String, title: String) {
        val firstTime = videoId != id
        videoId = id; videoHost = host; videoTitle = title
        // New video, new love count and comments (live only).
        if (firstTime) {
            videoLoveCount = 0
            videoLoveComments.clear()
            videoCommentsTv?.text = ""
            videoCommentsTv?.visibility = View.GONE
        }
        videoCard?.visibility = View.VISIBLE
        videoLoveBtn?.visibility = View.VISIBLE
        videoCommentRow?.visibility = View.VISIBLE
        updateVideoTitle()
        if (host == name) {
            videoEndBtn?.text = "■ End video"
        } else {
            videoEndBtn?.text = "✕ Stop watching"
            if (firstTime) {
                val addrs = (videoAddrs ?: "").split(",")
                    .map { it.trim() }.filter { it.isNotEmpty() }
                if (addrs.isNotEmpty()) startVideoViewer(addrs, videoPort)
            }
        }
        if (firstTime && announcedVideoId != id) {
            announcedVideoId = id
            addVideoAnnouncement(host, title)
        }
    }

    private fun hideVideoUi() {
        videoId = null; videoHost = null; videoTitle = null
        videoAddrs = null; videoPort = 0
        announcedVideoId = null
        videoLoveCount = 0
        videoLoveComments.clear()
        videoLoveBtn?.visibility = View.GONE
        videoCommentRow?.visibility = View.GONE
        videoCommentsTv?.visibility = View.GONE
        videoCommentInput?.setText("")
        // Stop the camera/decoder BEFORE hiding the card: hiding
        // kills the texture, and stopping after that races it.
        stopVideoViewer()
        stopVideoStreamer()
        // Hiding the card kills the texture even if the destroy
        // callback doesn't fire — never trust it after this.
        videoTextureReady = false
        videoSurfaceTexture = null
        pendingVideoAction = null
        videoCard?.visibility = View.GONE
    }

    /** Video title with the live love count, e.g.
     *  "📹 #73 is streaming: title  ❤️ 12". */
    private fun updateVideoTitle() {
        val host = videoHost ?: return
        val base = "📹 ${Ghost.display(host)} is streaming: " +
            (videoTitle ?: "")
        videoTitleText?.text =
            if (videoLoveCount > 0) "$base  ❤️ $videoLoveCount" else base
    }

    /** Tap ❤️ on a live video: count it and show a heart right
     *  away, then send it. Throttled to at most 1 per second. */
    private fun sendVideoLove() {
        val id = videoId ?: return
        val now = System.currentTimeMillis()
        if (now - lastVideoLoveAt < 1000) return
        lastVideoLoveAt = now
        videoLoveCount++
        updateVideoTitle()
        showFloatingHeart()
        service?.sendVideoLove(id)
    }

    /** Someone else's love arrived for the video I'm watching. */
    private fun onVideoLoveReceived(id: String, from: String) {
        // My own love comes back via the host broadcast — I already
        // counted it when I tapped, so ignore the echo.
        if (id != videoId || from == name) return
        videoLoveCount++
        updateVideoTitle()
        showFloatingHeart()
    }

    /** A ❤️ that floats up over the video card and fades out. */
    private fun showFloatingHeart() {
        val card = videoCard ?: return
        val root = findViewById<ViewGroup>(android.R.id.content)
            ?: return
        val loc = IntArray(2)
        card.getLocationOnScreen(loc)
        val rootLoc = IntArray(2)
        root.getLocationOnScreen(rootLoc)
        val heart = TextView(this).apply {
            text = "❤️"
            textSize = 28f
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        // Over the video card, roughly centred with a little
        // sideways scatter so hearts don't stack in one spot.
        heart.x = (loc[0] - rootLoc[0] + card.width / 2 +
            (Math.random() * 120 - 60)).toFloat()
        heart.y = (loc[1] - rootLoc[1] + card.height / 2).toFloat()
        root.addView(heart)
        heart.animate()
            .translationYBy(-dp(200f).toFloat())
            .alpha(0f)
            .setDuration(1200)
            .withEndAction { root.removeView(heart) }
            .start()
    }

    /** Add one live-video comment line, keeping only the last 3. */
    private fun addVideoCommentLine(from: String, text: String) {
        videoLoveComments.add("${Ghost.display(from)}: $text")
        while (videoLoveComments.size > 3) videoLoveComments.removeAt(0)
        videoCommentsTv?.text = videoLoveComments.joinToString("\n")
        videoCommentsTv?.visibility = View.VISIBLE
    }

    /** Send a comment on the live video. Live only, max 200 chars.
     *  Shows immediately, like sending a chat message. */
    private fun sendVideoComment() {
        val id = videoId ?: return
        val text = videoCommentInput?.text.toString().trim().take(200)
        if (text.isEmpty()) return
        videoCommentInput?.setText("")
        addVideoCommentLine(name ?: "", text)
        service?.sendVideoComment(id, text)
    }

    /** Someone else's live-video comment arrived. */
    private fun onVideoCommentReceived(id: String, from: String,
                                       text: String) {
        // My own comment comes back via the host broadcast — I
        // already showed it when I sent it, so ignore the echo.
        if (id != videoId || from == name) return
        addVideoCommentLine(from, text)
    }

    /** A "post" in the chat: someone started streaming video. Same
     *  centred pill style as the live announcement. */
    private fun addVideoAnnouncement(host: String, title: String) {
        hideEmptyState()
        val wrap = LinearLayout(this)
        wrap.orientation = LinearLayout.HORIZONTAL
        wrap.gravity = Gravity.CENTER
        wrap.setPadding(dp(8f), dp(14f), dp(8f), dp(6f))
        wrap.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT)
        val pill = TextView(this).apply {
            text = "📹 ${Ghost.display(host)} is streaming video: $title"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(0xFFFFFFFF.toInt())
            setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
        }
        val bg = GradientDrawable()
        bg.shape = GradientDrawable.RECTANGLE
        bg.cornerRadius = dp(12f).toFloat()
        bg.setColor(0xFFC8102E.toInt())
        pill.background = bg
        wrap.addView(pill)
        feedContainer.addView(wrap)
        scrollToBottom()
    }

    private fun updateLiveViewers(count: Int) {
        if (liveId == null) return
        liveViewers?.text = "👁 $count"
    }

    /** A "post" in the chat: someone went live. Same centred pill
     *  style as the date dividers. */
    private fun addLiveAnnouncement(host: String, title: String) {
        hideEmptyState()
        val wrap = LinearLayout(this)
        wrap.orientation = LinearLayout.HORIZONTAL
        wrap.gravity = Gravity.CENTER
        wrap.setPadding(dp(8f), dp(14f), dp(8f), dp(6f))
        wrap.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT)
        val pill = TextView(this).apply {
            text = "🔴 ${Ghost.display(host)} is live: $title"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(0xFFFFFFFF.toInt())
            setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
        }
        val bg = GradientDrawable()
        bg.shape = GradientDrawable.RECTANGLE
        bg.cornerRadius = dp(12f).toFloat()
        bg.setColor(0xFFC8102E.toInt())
        pill.background = bg
        wrap.addView(pill)
        messagesBox.addView(wrap)
        if (userAtBottom) scroller.post { scroller.fullScroll(View.FOCUS_DOWN) }
    }

    // ── Posts feed ────────────────────────────────────────────────
    // Facebook-style: post to the group, like, comment. Posts travel
    // inside the normal encrypted MSG envelope (POST / COMMENT /
    // REACT / UNREACT plaintext), so the server stores and replays
    // them like messages — a member who joins later still sees them.

    // Facebook-style tab bar: Chat | Posts | People | Live | Voice.
    // Chat, Posts and People are views; Live and Voice are actions
    // wired in onCreate. The menu (your number, status, settings)
    // is a view too, opened from the avatar in the header.
    private fun showTab(tab: String) {
        currentTab = tab
        menuOpen = tab == "menu"
        showingFeed = tab == "posts"
        if (searchActive) closeSearch()
        scroller.visibility = View.GONE
        composerRow.visibility = View.GONE
        replyBar?.visibility = View.GONE
        scrollBtn.visibility = View.GONE
        feedView.visibility = View.GONE
        peopleView.visibility = View.GONE
        menuView.visibility = View.GONE
        fun styleTab(btn: Button, active: Boolean) {
            if (active) {
                btn.setTextColor(COLOR_ACCENT)
                btn.setBackgroundResource(R.drawable.bg_drawer_button)
            } else {
                btn.setTextColor(0xFF8B98A5.toInt())
                btn.background = null
            }
        }
        styleTab(chatTab, tab == "chat")
        styleTab(postsTab, tab == "posts")
        styleTab(peopleTab, tab == "people")
        when (tab) {
            "posts" -> {
                feedView.visibility = View.VISIBLE
                if (feedPosts.isEmpty()) showFeedEmptyState()
            }
            "people" -> {
                peopleView.visibility = View.VISIBLE
                refreshPeopleSnapshot()
            }
            "menu" -> {
                menuView.visibility = View.VISIBLE
                manualRefreshQuiet()
            }
            else -> {
                scroller.visibility = View.VISIBLE
                composerRow.visibility = View.VISIBLE
                scrollBtn.visibility = View.VISIBLE
            }
        }
    }

    private fun showFeedEmptyState() {
        if (feedEmptyView != null) return
        val empty = TextView(this).apply {
            text = "No posts yet — be the first to post."
            textSize = 13f
            setTextColor(0xFF5B6A75.toInt())
            gravity = Gravity.CENTER
            setPadding(dp(16f), dp(32f), dp(16f), dp(32f))
        }
        feedEmptyView = empty
        feedContainer.addView(empty)
    }

    private fun timeAgo(ts: Long): String {
        val diff = System.currentTimeMillis() - ts
        if (diff < 60_000) return "now"
        val mins = diff / 60_000
        if (mins < 60) return "${mins}m"
        val hours = mins / 60
        if (hours < 24) return "${hours}h"
        val days = hours / 24
        return "${days}d"
    }

    private fun sendPostFromComposer() {
        val text = postInput.text.toString().trim()
        val jpeg = postPhotoJpeg
        // Photo-only posts are fine; need at least text OR a photo.
        if (text.isEmpty() && jpeg == null) return
        val postId = UUID.randomUUID().toString()
        val ts = System.currentTimeMillis()
        val me = name ?: ""
        // Same compression limits as chat photos; base64 of a
        // 400 KB JPEG is ~550 KB, well inside the MSG envelope.
        val b64 = jpeg?.let { Base64.encodeToString(it, Base64.NO_WRAP) }
        val mime = if (b64 != null) "image/jpeg" else null
        val svc = service
        var ok = false
        if (svc != null && svc.amHost() && svc.getServer() != null) {
            val safe = text.replace('\u0001', ' ')
            val plain = if (b64 != null) {
                "POST\u0001$me\u0001$postId\u0001$ts\u0001$safe" +
                    "\u0001$mime\u0001$b64"
            } else {
                "POST\u0001$me\u0001$postId\u0001$ts\u0001$safe"
            }
            ok = sendFromHost(plain, postId)
        } else if (svc?.getNode() != null &&
            svc.getNode()?.isFatalError() == false) {
            svc.getNode()?.sendPost(postId, text, b64, mime)
            ok = true
        }
        if (ok) {
            addPost(postId, me, ts, text, mime, b64)
            postInput.setText("")
            clearPostPhoto()
        } else {
            Toast.makeText(this, "Not connected — post not sent",
                Toast.LENGTH_SHORT).show()
        }
    }

    private fun addPost(postId: String, author: String, ts: Long,
                        text: String, photoMime: String? = null,
                        photoB64: String? = null) {
        if (feedPosts.containsKey(postId)) return
        // Treat a missing / absurd photo payload as "no photo".
        val b64 = photoB64?.takeIf { it.length <= 4_000_000 }
        val post = FeedPost(postId, author, ts, text, b64, photoMime)
        feedPosts[postId] = post
        feedEmptyView?.let { feedContainer.removeView(it) }
        feedEmptyView = null
        val card = buildPostCard(post)
        post.card = card
        // Newest first, like a feed.
        feedContainer.addView(card, 0)
        // Comments that arrived before their post.
        pendingPostComments.remove(postId)?.forEach { c ->
            addCommentToPost(post, c)
        }
    }

    private fun addPostComment(postId: String, author: String, ts: Long,
                               text: String) {
        val comment = FeedComment(
            UUID.randomUUID().toString(), author, ts, text)
        val post = feedPosts[postId]
        if (post == null) {
            pendingPostComments.getOrPut(postId) { ArrayList() }.add(comment)
            return
        }
        addCommentToPost(post, comment)
    }

    private fun addCommentToPost(post: FeedPost, c: FeedComment) {
        if (post.comments.any { it.text == c.text && it.author == c.author &&
                it.ts == c.ts }) return
        post.comments.add(c)
        post.commentCountTv?.text = "💬 Comment (${post.comments.size})"
        post.commentList?.let { list ->
            list.addView(buildCommentRow(c))
        }
    }

    private fun buildCommentRow(c: FeedComment): View {
        val row = TextView(this).apply {
            text = "${Ghost.display(c.author)}: ${c.text}"
            textSize = 13f
            setTextColor(0xFFE7E9EA.toInt())
            setPadding(dp(4f), dp(4f), dp(4f), dp(4f))
        }
        return row
    }

    private fun refreshPostLike(post: FeedPost) {
        val me = name ?: ""
        val liked = post.likes.contains(me)
        val n = post.likes.size
        post.likeTv?.text = if (liked) "❤️ Liked ($n)" else "❤️ Like ($n)"
        post.likeTv?.setTextColor(
            if (liked) 0xFF1877F2.toInt() else 0xFF8B98A5.toInt())
    }

    private fun togglePostLike(post: FeedPost) {
        val me = name ?: ""
        val liked = post.likes.contains(me)
        val msgId = UUID.randomUUID().toString()
        val svc = service
        if (svc != null && svc.amHost() && svc.getServer() != null) {
            val plain = if (liked)
                "UNREACT\u0001$me\u0001${post.id}\u0001❤️"
            else
                "REACT\u0001$me\u0001${post.id}\u0001❤️"
            if (!sendFromHost(plain, msgId)) return
        } else if (svc?.getNode() != null &&
            svc.getNode()?.isFatalError() == false) {
            if (liked) svc.getNode()?.sendUnreaction(post.id, "❤️", msgId)
            else svc.getNode()?.sendReaction(post.id, "❤️", msgId)
        } else {
            Toast.makeText(this, "Not connected",
                Toast.LENGTH_SHORT).show()
            return
        }
        if (liked) removeReaction(me, post.id, "❤️")
        else applyReaction(me, post.id, "❤️")
    }

    private fun sendPostComment(post: FeedPost, text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        val commentId = UUID.randomUUID().toString()
        val ts = System.currentTimeMillis()
        val me = name ?: ""
        val svc = service
        var ok = false
        if (svc != null && svc.amHost() && svc.getServer() != null) {
            val safe = trimmed.replace('\u0001', ' ')
            val plain = "COMMENT\u0001$me\u0001$commentId\u0001$ts" +
                "\u0001${post.id}\u0001$safe"
            ok = sendFromHost(plain, commentId)
        } else if (svc?.getNode() != null &&
            svc.getNode()?.isFatalError() == false) {
            svc.getNode()?.sendPostComment(post.id, commentId, trimmed)
            ok = true
        }
        if (ok) {
            addPostComment(post.id, me, ts, trimmed)
        } else {
            Toast.makeText(this, "Not connected — comment not sent",
                Toast.LENGTH_SHORT).show()
        }
    }

    /** Photo posts (0.5.0): tap a feed photo to see it full-screen.
     *  Decoded sampled, never at full resolution. */
    private fun showFullPhoto(b64: String?) {
        if (isFinishing) return
        val maxW = resources.displayMetrics.widthPixels
        val maxH = (resources.displayMetrics.heightPixels * 0.85f).toInt()
        val bmp = decodeSampledPhoto(b64, maxW, maxH) ?: run {
            Toast.makeText(this, "Couldn't open that photo",
                Toast.LENGTH_SHORT).show()
            return
        }
        val iv = ImageView(this).apply {
            setImageBitmap(bmp)
            scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = true
        }
        val dlg = AlertDialog.Builder(this)
            .setView(iv)
            .create()
        iv.setOnClickListener { dlg.dismiss() }
        dlg.show()
    }

    private fun buildPostCard(post: FeedPost): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
            val bg = GradientDrawable()
            bg.shape = GradientDrawable.RECTANGLE
            bg.cornerRadius = dp(12f).toFloat()
            bg.setColor(0xFF242526.toInt())
            background = bg
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.bottomMargin = dp(10f)
            layoutParams = lp
        }

        // Header: avatar + name + time.
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val av = TextView(this).apply {
            text = if (Ghost.isGhostNumber(post.author)) post.author else "??"
            textSize = 14f
            setTextColor(0xFFFFFFFF.toInt())
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            val size = dp(36f)
            layoutParams = LinearLayout.LayoutParams(size, size)
            val bg = GradientDrawable()
            bg.shape = GradientDrawable.OVAL
            bg.setColor(avatarColor(post.author))
            background = bg
        }
        head.addView(av)
        val nameCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10f), 0, 0, 0)
        }
        val nameTv = TextView(this).apply {
            text = Ghost.display(post.author)
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(avatarColor(post.author))
        }
        val timeTv = TextView(this).apply {
            text = timeAgo(post.ts)
            textSize = 11f
            setTextColor(0xFF8B98A5.toInt())
        }
        nameCol.addView(nameTv)
        nameCol.addView(timeTv)
        head.addView(nameCol)
        card.addView(head)

        // Photo-only posts have no text — skip the empty body.
        if (post.text.isNotBlank()) {
            val bodyTv = TextView(this).apply {
                text = post.text
                textSize = 15f
                setTextColor(0xFFF0F4F8.toInt())
                setPadding(0, dp(10f), 0, dp(8f))
            }
            card.addView(bodyTv)
        }

        // Photo post (0.5.0): sampled down, never full resolution.
        // Tap to open it full-screen.
        if (post.imageB64 != null) {
            val maxW = resources.displayMetrics.widthPixels -
                dp(28f) - dp(28f)
            val maxH = dp(420f)
            val bmp = decodeSampledPhoto(post.imageB64, maxW, maxH)
            if (bmp != null) {
                val photoIv = ImageView(this).apply {
                    setImageBitmap(bmp)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    adjustViewBounds = true
                    this.maxWidth = maxW; this.maxHeight = maxH
                    setPadding(0, dp(4f), 0, dp(8f))
                    isClickable = true
                    setOnClickListener { showFullPhoto(post.imageB64) }
                }
                card.addView(photoIv)
            }
        }

        // Divider, then the action row: "❤️ Like (n)  💬 Comment (n)
        //  ↗ Share" — Share copies the post so it can be pasted
        // into chat, matching the preview mockup.
        val divider = View(this).apply {
            setBackgroundColor(0xFF3A3B3C.toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(1f)).apply {
                topMargin = dp(4f)
                bottomMargin = dp(2f)
            }
        }
        card.addView(divider)

        // Actions: like + comment count.
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val likeTv = TextView(this).apply {
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            // Colour is set by refreshPostLike: Facebook blue when
            // I liked it, muted grey when I haven't.
            setPadding(dp(4f), dp(6f), dp(16f), dp(6f))
            isClickable = true
            setOnClickListener { togglePostLike(post) }
        }
        post.likeTv = likeTv
        val commentTv = TextView(this).apply {
            text = "💬 Comment (0)"
            textSize = 13f
            setTextColor(0xFF8B98A5.toInt())
            setPadding(dp(4f), dp(6f), dp(4f), dp(6f))
        }
        post.commentCountTv = commentTv
        val shareTv = TextView(this).apply {
            text = "↗ Share"
            textSize = 13f
            setTextColor(0xFF8B98A5.toInt())
            setPadding(dp(16f), dp(6f), dp(4f), dp(6f))
            isClickable = true
            setOnClickListener {
                val cm = getSystemService(CLIPBOARD_SERVICE)
                        as? ClipboardManager
                val shared = "${Ghost.display(post.author)}: ${post.text}"
                cm?.setPrimaryClip(
                    ClipData.newPlainText("meshchat-post", shared))
                Toast.makeText(this@ChatActivity,
                    "Copied — paste it in chat to share",
                    Toast.LENGTH_SHORT).show()
            }
        }
        actions.addView(likeTv)
        actions.addView(commentTv)
        actions.addView(shareTv)
        card.addView(actions)
        refreshPostLike(post)

        // Comments already on the post.
        val commentList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4f), 0, 0)
        }
        post.commentList = commentList
        post.comments.forEach { c -> commentList.addView(buildCommentRow(c)) }
        card.addView(commentList)

        // Comment composer.
        val commentRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8f), 0, 0)
        }
        val commentInput = EditText(this).apply {
            hint = "Write a comment…"
            textSize = 13f
            setTextColor(0xFFF0F4F8.toInt())
            setHintTextColor(0xFF5B6A75.toInt())
            background = resources.getDrawable(R.drawable.bg_input, null)
            setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
            maxLines = 3
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val commentSend = Button(this).apply {
            text = "Post"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(0xFFFFFFFF.toInt())
            background = resources.getDrawable(
                R.drawable.bg_accent_button, null)
            setPadding(dp(14f), 0, dp(14f), 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(40f)).apply {
                leftMargin = dp(8f)
            }
            setOnClickListener {
                val text = commentInput.text.toString()
                sendPostComment(post, text)
                commentInput.setText("")
            }
        }
        commentRow.addView(commentInput)
        commentRow.addView(commentSend)
        card.addView(commentRow)

        return card
    }

    // ── Drawer refresh ──────────────────────────────────────────────

    private fun refreshPeopleSnapshot() {
        val svc = service ?: return
        val srv = svc.getServer()
        if (srv != null) {
            val c = srv.getClientCount(); val b = srv.getBackupCount()
            if (c > 0)
                peopleMembers.text = "$c / ${MeshServer.MAX_CLIENTS}"
            if (b > 0)
                peopleBackups.text = "$b / ${MeshServer.MAX_BACKUPS}"
        } else {
            val cc = svc.getCachedClientCount()
            val cb = svc.getCachedBackupCount()
            if (cc > 0)
                peopleMembers.text = "$cc / ${MeshServer.MAX_CLIENTS}"
            if (cb > 0)
                peopleBackups.text = "$cb / ${MeshServer.MAX_BACKUPS}"
        }
    }

    private fun updateSoundBtn() {
        val on = SessionStore(this).isSoundEnabled()
        soundBtn.text = "Sound: ${if (on) "ON" else "OFF"}"
        soundBtn.setTextColor(
            if (on) 0xFF8B98A5.toInt() else 0xFFFFA726.toInt())
    }

    private fun updateQuietBtn() {
        val s = SessionStore(this)
        if (!s.isQuietEnabled()) {
            quietBtn.text = "Quiet hours: OFF"
            quietBtn.setTextColor(0xFF8B98A5.toInt())
            return
        }
        quietBtn.text =
            "Quiet: ${fmtTime(s.getQuietStart())}–${fmtTime(s.getQuietEnd())}"
        quietBtn.setTextColor(
            if (s.isQuietNow()) 0xFFFFA726.toInt() else 0xFF8B98A5.toInt())
    }

    private fun fmtTime(minutes: Int): String =
        String.format(Locale.US, "%02d:%02d", minutes / 60, minutes % 60)

    private fun showQuietDialog() {
        val options = arrayOf("Off", "22:00 – 07:00",
            "23:00 – 06:00", "00:00 – 08:00")
        val ranges = arrayOf(intArrayOf(0, 0), intArrayOf(22 * 60, 7 * 60),
            intArrayOf(23 * 60, 6 * 60), intArrayOf(0, 8 * 60))
        AlertDialog.Builder(this)
            .setTitle("Quiet hours")
            .setItems(options) { _, which ->
                val s = SessionStore(this)
                if (which == 0) s.setQuietEnabled(false)
                else {
                    s.setQuietEnabled(true)
                    s.setQuietStart(ranges[which][0])
                    s.setQuietEnd(ranges[which][1])
                }
                updateQuietBtn()
            }
            .show()
    }

    // ── Search ──────────────────────────────────────────────────────

    private fun openSearch() {
        searchActive = true
        val bar = searchBar ?: return
        if (bar.visibility != View.VISIBLE) {
            bar.visibility = View.VISIBLE
            bar.alpha = 0f
            bar.translationY = -dp(12f).toFloat()
            bar.animate().alpha(1f).translationY(0f)
                .setDuration(180)
                .setInterpolator(DecelerateInterpolator()).start()
        }
        searchInput?.setText("")
        searchInput?.requestFocus()
    }

    private fun closeSearch() {
        searchActive = false
        searchInput?.setText("")
        for (i in 0 until messagesBox.childCount)
            messagesBox.getChildAt(i).visibility = View.VISIBLE
        val bar = searchBar ?: return
        if (bar.visibility != View.VISIBLE) return
        bar.animate().alpha(0f).translationY(-dp(12f).toFloat())
            .setDuration(160)
            .withEndAction {
                bar.visibility = View.GONE
                bar.alpha = 1f
                bar.translationY = 0f
            }.start()
    }

    private fun applySearchFilter(query: String) {
        val q = query.trim().lowercase(Locale.US)
        for (i in 0 until messagesBox.childCount) {
            val v = messagesBox.getChildAt(i)
            if (q.isEmpty()) { v.visibility = View.VISIBLE; continue }
            val tag = v.tag
            if (tag is RowMeta) {
                v.visibility =
                    if (tag.searchText.contains(q)) View.VISIBLE
                    else View.GONE
            }
        }
    }

    // ── Reply ───────────────────────────────────────────────────────

    private fun setReplyTo(m: PeerState.ChatMessage) {
        replyTo = m
        replyWho?.text = Ghost.display(m.sender)
        val preview = if (m.isImage) "[photo]" else m.body
        replyPreview?.text = if (preview.length > 80)
            preview.substring(0, 80) + "…" else preview
        val bar = replyBar ?: return
        if (bar.visibility != View.VISIBLE) {
            bar.visibility = View.VISIBLE
            bar.alpha = 0f
            bar.translationY = dp(12f).toFloat()
            bar.animate().alpha(1f).translationY(0f)
                .setDuration(180)
                .setInterpolator(DecelerateInterpolator()).start()
        }
        input.requestFocus()
    }

    private fun clearReply() {
        replyTo = null
        val bar = replyBar ?: return
        if (bar.visibility != View.VISIBLE) return
        bar.animate().alpha(0f).translationY(dp(12f).toFloat())
            .setDuration(150)
            .withEndAction {
                bar.visibility = View.GONE
                bar.alpha = 1f
                bar.translationY = 0f
            }.start()
    }

    // ── Mute / sound ────────────────────────────────────────────────

    private fun updateMuteBtn() {
        val s = SessionStore(this)
        if (s.isMuted()) {
            val until = s.getMutedUntil()
            val mins = Math.max(1,
                (until - System.currentTimeMillis()) / 60000)
            muteBtn.text = "Muted (${mins}m left)"
            muteBtn.setTextColor(0xFFFFA726.toInt())
        } else {
            muteBtn.text = "Mute notifications"
            muteBtn.setTextColor(0xFF8B98A5.toInt())
        }
    }

    private fun showMuteDialog() {
        val options = arrayOf("1 hour", "8 hours", "1 day",
            "Forever", "Unmute")
        AlertDialog.Builder(this)
            .setTitle("Mute notifications")
            .setItems(options) { _, which ->
                val s = SessionStore(this)
                val now = System.currentTimeMillis()
                when (which) {
                    0 -> s.setMutedUntil(now + 60L * 60L * 1000L)
                    1 -> s.setMutedUntil(now + 8L * 60L * 60L * 1000L)
                    2 -> s.setMutedUntil(now + 24L * 60L * 60L * 1000L)
                    3 -> s.setMutedUntil(Long.MAX_VALUE)
                    4 -> s.setMutedUntil(0L)
                }
                updateMuteBtn()
            }
            .show()
    }

    // ── Send button ─────────────────────────────────────────────────

    private fun updateSendBtn() {
        val hasText = input.text.toString().trim().isNotEmpty()
        val keyReady = keyHolder?.hasKey() == true
        val enabled = hasText && keyReady
        sendBtn.isEnabled = enabled

        val targetAlpha = if (enabled) 1f else 0f
        val targetScale = if (enabled) 1f else 0.7f
        if (Math.abs(sendBtn.alpha - targetAlpha) > 0.01f) {
            sendBtn.animate().alpha(targetAlpha)
                .scaleX(targetScale).scaleY(targetScale)
                .setDuration(160).start()
        }
        photoBtn?.isEnabled = keyReady
        photoBtn?.alpha = if (keyReady) 0.75f else 0.3f
    }

    // ── Empty state ─────────────────────────────────────────────────

    private fun showEmptyStateIfNeeded() {
        if (emptyStateView != null) return
        if (messagesBox.childCount > 0) return
        val wrap = LinearLayout(this)
        wrap.orientation = LinearLayout.VERTICAL
        wrap.gravity = Gravity.CENTER
        wrap.setPadding(dp(24f), dp(48f), dp(24f), dp(48f))
        wrap.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT)

        val isDm = activeConversation != null
        val icon = TextView(this).apply {
            text = if (isDm) "🔒" else "💬"
            textSize = 48f; gravity = Gravity.CENTER
        }
        wrap.addView(icon)

        val line1 = TextView(this).apply {
            text = if (isDm) "No private messages yet"
                   else "No messages yet"
            textSize = 16f
            setTextColor(0xFF8B98A5.toInt()); gravity = Gravity.CENTER
            setPadding(0, dp(12f), 0, dp(4f))
        }
        wrap.addView(line1)

        val line2 = TextView(this).apply {
            text = if (isDm) "Say something only they will see"
                   else "Say hi to start the conversation"
            textSize = 13f
            setTextColor(0xFF5B6A75.toInt()); gravity = Gravity.CENTER
        }
        wrap.addView(line2)

        emptyStateView = wrap
        messagesBox.addView(wrap)
        animateEmptyStateIn(wrap)
    }

    private fun hideEmptyState() {
        emptyStateView?.let { messagesBox.removeView(it); emptyStateView = null }
    }

    // ── Date / divider ──────────────────────────────────────────────

    private fun dayOfYear(ts: Long): Int {
        val c = Calendar.getInstance(); c.timeInMillis = ts
        return c.get(Calendar.YEAR) * 1000 + c.get(Calendar.DAY_OF_YEAR)
    }

    private fun dayLabel(ts: Long): String {
        val now = Calendar.getInstance()
        val then = Calendar.getInstance().apply { timeInMillis = ts }
        if (now.get(Calendar.YEAR) == then.get(Calendar.YEAR) &&
            now.get(Calendar.DAY_OF_YEAR) == then.get(Calendar.DAY_OF_YEAR))
            return "Today"
        val yest = Calendar.getInstance().apply {
            add(Calendar.DAY_OF_YEAR, -1)
        }
        if (yest.get(Calendar.YEAR) == then.get(Calendar.YEAR) &&
            yest.get(Calendar.DAY_OF_YEAR) == then.get(Calendar.DAY_OF_YEAR))
            return "Yesterday"
        return dayFmt.format(Date(ts))
    }

    private fun maybeAddDateDivider(ts: Long) {
        val day = dayOfYear(ts)
        if (day == lastDividerDay) return
        lastDividerDay = day
        val wrap = LinearLayout(this)
        wrap.orientation = LinearLayout.HORIZONTAL
        wrap.gravity = Gravity.CENTER
        wrap.setPadding(dp(8f), dp(14f), dp(8f), dp(6f))
        wrap.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT)

        val pill = TextView(this).apply {
            text = dayLabel(ts); textSize = 11f
            setTextColor(0xFF8B98A5.toInt())
            setPadding(dp(12f), dp(4f), dp(12f), dp(4f))
        }
        val bg = GradientDrawable()
        bg.shape = GradientDrawable.RECTANGLE
        bg.cornerRadius = dp(12f).toFloat()
        bg.setColor(0xFF1E2732.toInt())
        pill.background = bg
        wrap.addView(pill)
        messagesBox.addView(wrap)
    }

    private fun maybeAddUnreadDivider(ts: Long) {
        if (activeConversation != null) return  // not for DMs
        if (unreadDividerDrawn) return
        if (ts <= unreadThresholdTs) return
        unreadDividerDrawn = true
        val wrap = LinearLayout(this)
        wrap.orientation = LinearLayout.HORIZONTAL
        wrap.gravity = Gravity.CENTER
        wrap.setPadding(dp(8f), dp(10f), dp(8f), dp(6f))
        wrap.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT)

        val l1 = View(this)
        l1.layoutParams = LinearLayout.LayoutParams(0, dp(1f), 1f)
        l1.setBackgroundColor(COLOR_ACCENT)
        wrap.addView(l1)

        val label = TextView(this).apply {
            text = "  New messages  "; textSize = 11f
            setTextColor(COLOR_ACCENT)
            setTypeface(null, Typeface.BOLD)
        }
        wrap.addView(label)

        val l2 = View(this)
        l2.layoutParams = LinearLayout.LayoutParams(0, dp(1f), 1f)
        l2.setBackgroundColor(COLOR_ACCENT)
        wrap.addView(l2)

        messagesBox.addView(wrap)
    }

    // ── Bubble helpers ──────────────────────────────────────────────

    private fun bubbleDrawable(isMine: Boolean, isPrivate: Boolean)
            : GradientDrawable {
        val d = GradientDrawable()
        d.shape = GradientDrawable.RECTANGLE
        d.setColor(
            if (isMine) {
                if (isPrivate) COLOR_MINE_DM_BUBBLE else COLOR_MINE_BUBBLE
            } else {
                if (isPrivate) COLOR_THEIRS_DM_BUBBLE else COLOR_THEIRS_BUBBLE
            })
        val r = dp(18f).toFloat()
        val small = dp(4f).toFloat()
        if (isMine) d.cornerRadii =
            floatArrayOf(r, r, r, r, small, small, r, r)
        else d.cornerRadii =
            floatArrayOf(r, r, r, r, r, r, small, small)
        if (isPrivate) d.setStroke(dp(1f), COLOR_DM_BORDER)
        return d
    }

    private fun makeAvatar(who: String): TextView {
        val size = dp(32f)
        val av = TextView(this)
        av.layoutParams = LinearLayout.LayoutParams(size, size)
        av.gravity = Gravity.CENTER
        av.textSize = 14f
        av.setTextColor(0xFFFFFFFF.toInt())
        av.setTypeface(null, Typeface.BOLD)
        av.text = if (Ghost.isGhostNumber(who)) who else "??"
        val bg = GradientDrawable()
        bg.shape = GradientDrawable.OVAL
        bg.setColor(avatarColor(who))
        av.background = bg
        return av
    }

    private fun updateTick(msgId: String?) {
        if (msgId == null) return
        val tick = pendingTicks[msgId] ?: return
        if (failedSends.contains(msgId)) {
            tick.text = "!"
            tick.setTextColor(COLOR_TICK_FAILED)
            return
        }
        val readers = readBy[msgId]
        if (!readers.isNullOrEmpty()) {
            tick.text = "✓✓"
            tick.setTextColor(COLOR_TICK_READ)
            return
        }
        val ackers = ackedBy[msgId]
        val n = ackers?.size ?: 0
        when {
            n == 0 -> {
                tick.text = "◯"
                tick.setTextColor(COLOR_TICK_PENDING)
            }
            n == 1 -> {
                tick.text = "✓ 1"
                tick.setTextColor(COLOR_TICK_PARTIAL)
            }
            else -> {
                tick.text = "✓ $n"
                tick.setTextColor(COLOR_TICK_DELIVERED)
            }
        }
    }

    /**
     * Signature includes the conversation so a group message and a DM
     * with the same (sender, ts) never collide.
     */
    private fun signatureOf(m: PeerState.ChatMessage): String =
        "${m.sender}|${m.timestampMs}|${m.conversation ?: ""}|" +
        "${m.body.hashCode()}|${m.imageB64?.hashCode() ?: 0}"

    private fun isEmojiOnlyMessage(s: String?): Boolean {
        if (s == null) return false
        val t = s.trim()
        if (t.isEmpty() || t.length > 16) return false
        var emojiCount = 0
        var i = 0
        while (i < t.length) {
            val cp = t.codePointAt(i)
            val cc = Character.charCount(cp)
            if (Character.isLetterOrDigit(cp)) return false
            if (isEmojiCodepoint(cp)) {
                if (cp != 0x200D && cp != 0xFE0F &&
                    !(cp in 0x1F3FB..0x1F3FF)) emojiCount++
            } else if (cp != ' '.code && cp != '\t'.code && cp != '\n'.code) {
                return false
            }
            i += cc
        }
        return emojiCount in 1..3
    }

    private fun isEmojiCodepoint(cp: Int): Boolean = when {
        cp == 0x200D -> true
        cp == 0xFE0F -> true
        cp in 0x1F3FB..0x1F3FF -> true
        cp in 0x1F300..0x1FAFF -> true
        cp in 0x2600..0x27BF -> true
        cp in 0x1F1E6..0x1F1FF -> true
        cp in 0x1F000..0x1F0FF -> true
        cp in 0x1F100..0x1F1FF -> true
        cp in 0x2B00..0x2BFF -> true
        cp == 0x2764 -> true
        else -> false
    }

    // ── Bubble ──────────────────────────────────────────────────────

    private fun addBubble(m: PeerState.ChatMessage, msgId: String?) {
        val sig = signatureOf(m)
        if (deletedSigs.contains(sig)) return
        if (renderedSigs.contains(sig)) return

        if (!m.mine && msgId != null) maybeSendRead(m, msgId)

        val outOfOrder = m.timestampMs < maxRenderedTs
        hideEmptyState()
        if (!outOfOrder) {
            maybeAddDateDivider(m.timestampMs)
            if (!m.mine) maybeAddUnreadDivider(m.timestampMs)
        }

        val isMine = m.mine
        val isPrivate = m.isPrivate
        val sameRun = !outOfOrder &&
            m.sender == lastSender &&
            (m.timestampMs - lastMessageTs) < GROUP_WINDOW_MS
        val showAvatar = !isMine && !sameRun
        val showSenderName = !isMine && !sameRun
        if (!outOfOrder) {
            lastSender = m.sender
            lastMessageTs = m.timestampMs
        }

        val outer = LinearLayout(this)
        outer.orientation = LinearLayout.VERTICAL
        outer.setPadding(dp(8f), if (sameRun) dp(1f) else dp(6f),
            dp(8f), if (sameRun) dp(1f) else dp(6f))
        outer.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT)

        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL

        val content = LinearLayout(this)
        content.orientation = LinearLayout.VERTICAL
        content.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT)
        content.gravity = if (isMine) Gravity.END else Gravity.START

        if (showSenderName) {
            val senderTv = TextView(this).apply {
                text = if (isPrivate) "🔒 ${Ghost.display(m.sender)}" else Ghost.display(m.sender)
                textSize = 11f
                // Twitch-style: every name gets its own colour.
                setTextColor(avatarColor(m.sender))
                setTypeface(null, Typeface.BOLD)
                setPadding(dp(8f), 0, dp(8f), dp(2f))
            }
            content.addView(senderTv)
        }

        if (m.replyToSender != null && m.replyToBody != null) {
            val maxQuoteW =
                (resources.displayMetrics.widthPixels * 0.72f).toInt()
            val quote = LinearLayout(this)
            quote.orientation = LinearLayout.VERTICAL
            quote.setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
            val qbg = GradientDrawable()
            qbg.shape = GradientDrawable.RECTANGLE
            qbg.cornerRadius = dp(8f).toFloat()
            qbg.setColor(0x33000000)
            quote.background = qbg

            val qWho = TextView(this).apply {
                text = Ghost.display(m.replyToSender); textSize = 10f
                setTextColor(COLOR_ACCENT)
                setTypeface(null, Typeface.BOLD)
                setPadding(0, 0, 0, dp(2f))
                maxWidth = maxQuoteW
            }
            val qBody = TextView(this).apply {
                text = m.replyToBody; textSize = 12f
                setTextColor(0xFF8B98A5.toInt())
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                maxWidth = maxQuoteW
            }
            quote.addView(qWho); quote.addView(qBody)

            val qlp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT)
            qlp.setMargins(dp(4f), 0, dp(4f), dp(4f))
            quote.layoutParams = qlp
            content.addView(quote)
        }

        var collapseToggle: TextView? = null

        val bubble: View = if (m.isImage) {
            val iv = ImageView(this)
            val cacheKey = msgId ?: sig
            val maxW = Math.min(
                (resources.displayMetrics.widthPixels * 0.72f).toInt(),
                dp(PHOTO_BUBBLE_MAX_W_DP.toFloat()))
            val maxH = Math.min(
                (resources.displayMetrics.heightPixels * 0.45f).toInt(),
                dp(PHOTO_BUBBLE_MAX_H_DP.toFloat()))
            var bmp = photoCache.get(cacheKey)
            if (bmp == null) {
                bmp = decodeSampledPhoto(m.imageB64, maxW, maxH)
                if (bmp != null) photoCache.put(cacheKey, bmp)
            }
            if (bmp != null) {
                iv.setImageBitmap(bmp)
                iv.alpha = 0f
                iv.animate().alpha(1f).setDuration(220).start()
            }
            iv.scaleType = ImageView.ScaleType.FIT_CENTER
            iv.maxWidth = maxW; iv.maxHeight = maxH
            iv.adjustViewBounds = true
            iv.setPadding(dp(4f), dp(4f), dp(4f), dp(4f))
            iv.background = bubbleDrawable(isMine, isPrivate)
            iv
        } else {
            val tv = TextView(this)
            val emojiOnly = isEmojiOnlyMessage(m.body)
            tv.text = m.body
            if (emojiOnly) {
                tv.textSize = 44f
                tv.setPadding(dp(18f), dp(6f), dp(18f), dp(6f))
            } else {
                tv.textSize = 15f
                tv.setPadding(dp(14f), dp(9f), dp(14f), dp(9f))
                if (m.body.length > LONG_MSG_THRESHOLD) {
                    tv.maxLines = LONG_MSG_MAX_LINES
                    tv.ellipsize = TextUtils.TruncateAt.END
                    collapseToggle = TextView(this).apply {
                        text = "Show more"
                        textSize = 12f
                        setTextColor(COLOR_ACCENT)
                        setPadding(dp(8f), dp(2f), dp(8f), dp(4f))
                        setOnClickListener {
                            if (tv.maxLines == LONG_MSG_MAX_LINES) {
                                tv.maxLines = Int.MAX_VALUE
                                tv.ellipsize = null
                                text = "Show less"
                            } else {
                                tv.maxLines = LONG_MSG_MAX_LINES
                                tv.ellipsize = TextUtils.TruncateAt.END
                                text = "Show more"
                            }
                        }
                    }
                }
            }
            tv.setTextColor(
                if (isMine) COLOR_MINE_TEXT else COLOR_THEIRS_TEXT)
            tv.background = bubbleDrawable(isMine, isPrivate)
            tv.maxWidth =
                (resources.displayMetrics.widthPixels * 0.72f).toInt()
            tv
        }

        bubble.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT)

        bubble.tag = outer

        bubble.setOnLongClickListener {
            showBubbleMenu(m, msgId, bubble); true
        }
        attachSwipeToReply(bubble, m)
        content.addView(bubble)

        collapseToggle?.let { content.addView(it) }

        val reactRow = LinearLayout(this)
        reactRow.orientation = LinearLayout.HORIZONTAL
        reactRow.gravity = if (isMine) Gravity.END else Gravity.START
        reactRow.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT)
        reactRow.visibility = View.GONE
        reactRow.tag = sig
        content.addView(reactRow)
        reactionRows[sig] = reactRow

        val meta = LinearLayout(this)
        meta.orientation = LinearLayout.HORIZONTAL
        meta.gravity = if (isMine) Gravity.END else Gravity.START
        meta.setPadding(dp(6f), dp(2f), dp(6f), 0)
        meta.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT)

        val time = TextView(this).apply {
            text = timeFmt.format(Date(m.timestampMs))
            textSize = 10f
            setTextColor(COLOR_TIME)
        }
        meta.addView(time)

        if (isMine) {
            val tick = TextView(this).apply {
                textSize = 11f
                setPadding(dp(4f), 0, 0, 0)
            }
            if (msgId == null) {
                tick.text = "✓ 1"
                tick.setTextColor(COLOR_TICK_DELIVERED)
            } else {
                tick.text = "◯"
                tick.setTextColor(COLOR_TICK_PENDING)
                pendingTicks[msgId] = tick
                if (!ackedBy.containsKey(msgId))
                    ackedBy[msgId] = HashSet()
                updateTick(msgId)
            }
            meta.addView(tick)
        }
        content.addView(meta)

        if (isMine) {
            val spacer = View(this)
            spacer.layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
            row.addView(spacer); row.addView(content)
        } else {
            if (showAvatar) {
                val avWrap = LinearLayout(this)
                avWrap.orientation = LinearLayout.HORIZONTAL
                avWrap.layoutParams =
                    LinearLayout.LayoutParams(dp(32f),
                        LinearLayout.LayoutParams.WRAP_CONTENT)
                avWrap.gravity = Gravity.TOP
                avWrap.addView(makeAvatar(m.sender))
                row.addView(avWrap)
            } else {
                val spacer = View(this)
                spacer.layoutParams =
                    LinearLayout.LayoutParams(dp(32f), 1)
                row.addView(spacer)
            }
            val cp2 = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT)
            cp2.leftMargin = dp(8f)
            content.layoutParams = cp2
            row.addView(content)
            val spacer = View(this)
            spacer.layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
            row.addView(spacer)
        }

        outer.addView(row)

        val tag = RowMeta().apply {
            searchText = if (m.isImage) "[photo]"
                else (m.body ?: "").lowercase(Locale.US)
            this.msgId = msgId
            signature = sig
            sender = m.sender
            mine = isMine
            ts = m.timestampMs
            expiresAt = m.expiresAt
            conversation = m.conversation
        }
        outer.tag = tag

        if (outOfOrder) {
            var insertAt = messagesBox.childCount
            for (i in 0 until messagesBox.childCount) {
                val t = messagesBox.getChildAt(i).tag
                if (t is RowMeta && m.timestampMs < t.ts) {
                    insertAt = i; break
                }
            }
            messagesBox.addView(outer, insertAt)
        } else {
            messagesBox.addView(outer)
        }

        renderedSigs.add(sig)
        if (m.timestampMs > maxRenderedTs) maxRenderedTs = m.timestampMs
        if (reactions.containsKey(sig)) refreshReactionRow(sig)

        if (!outOfOrder) animateBubbleIn(outer)

        if (userAtBottom && !outOfOrder) {
            scroller.post { scroller.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private fun attachSwipeToReply(v: View, m: PeerState.ChatMessage) {
        var startX = 0f; var startY = 0f
        val threshold = dp(72f); val ySlop = dp(50f)
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = e.x; startY = e.y
                    v.animate().scaleX(0.98f).scaleY(0.98f)
                        .setDuration(90).start()
                    false
                }
                MotionEvent.ACTION_UP -> {
                    v.animate().scaleX(1f).scaleY(1f)
                        .setDuration(120).start()
                    val dx = e.x - startX
                    val dy = Math.abs(e.y - startY)
                    if (dx > threshold && dy < ySlop) {
                        setReplyTo(m); true
                    } else false
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.animate().scaleX(1f).scaleY(1f)
                        .setDuration(120).start()
                    false
                }
                else -> false
            }
        }
    }

    private fun showBubbleMenu(
        m: PeerState.ChatMessage, msgId: String?, anchor: View) {
        val pm = PopupMenu(this, anchor)
        pm.menu.add(0, 1, 0, "Reply")
        pm.menu.add(0, 2, 1, "React")
        pm.menu.add(0, 3, 2, "Copy")
        pm.menu.add(0, 4, 3, "Forward to input")
        if (m.mine && msgId != null) pm.menu.add(0, 5, 4, "Who's seen this")
        if (m.isImage) pm.menu.add(0, 7, 5, "Save image")
        // "Open DM" only for messages that belong to a group thread.
        if (m.conversation == null && !m.mine) {
            pm.menu.add(0, 8, 6, "Message ${Ghost.display(m.sender)} privately")
        }
        pm.menu.add(0, 6, 7, "Delete for me")

        pm.setOnMenuItemClickListener(
            object : PopupMenu.OnMenuItemClickListener {
            override fun onMenuItemClick(item: MenuItem?): Boolean {
                when (item?.itemId) {
                    1 -> setReplyTo(m)
                    2 -> showReactionPicker(m)
                    3 -> {
                        val body = if (m.isImage) "[photo]" else m.body
                        val cm = getSystemService(CLIPBOARD_SERVICE)
                                as? ClipboardManager
                        cm?.setPrimaryClip(
                            ClipData.newPlainText("message", body))
                        Toast.makeText(this@ChatActivity, "Copied",
                            Toast.LENGTH_SHORT).show()
                    }
                    4 -> {
                        if (m.isImage) Toast.makeText(this@ChatActivity,
                            "Photos can't be forwarded yet",
                            Toast.LENGTH_SHORT).show()
                        else {
                            input.setText(m.body)
                            input.setSelection(input.text.length)
                            Toast.makeText(this@ChatActivity,
                                "Ready to send — edit and tap send",
                                Toast.LENGTH_SHORT).show()
                        }
                    }
                    5 -> showSeenBy(msgId)
                    6 -> deleteForMe(m, anchor)
                    7 -> saveImageToGallery(m)
                    8 -> startDmWith(m.sender)
                }
                return true
            }
        })
        pm.show()
    }

    private fun showSeenBy(msgId: String?) {
        val readers = readBy[msgId]
        val ackers = ackedBy[msgId]
        val sb = StringBuilder()
        if (!readers.isNullOrEmpty()) {
            sb.append("Read by:\n")
            for (s in readers)
                sb.append(if (s == "_host") "the host" else Ghost.display(s))
                    .append('\n')
        }
        if (!ackers.isNullOrEmpty()) {
            if (sb.isNotEmpty()) sb.append("\n")
            sb.append("Delivered to:\n")
            for (s in ackers)
                sb.append(if (s == "_host") "the host" else Ghost.display(s))
                    .append('\n')
        }
        if (sb.isEmpty()) {
            Toast.makeText(this, "Nobody has acknowledged this yet",
                Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Message status")
            .setMessage(sb.toString().trim())
            .setPositiveButton("OK", null)
            .show()
    }

    private fun deleteForMe(m: PeerState.ChatMessage, anchor: View) {
        AlertDialog.Builder(this)
            .setTitle("Delete for me?")
            .setMessage("This removes the message on this device only.")
            .setPositiveButton("Delete") { _, _ ->
                val sig = signatureOf(m)
                SessionStore(this).addDeletedSig(sig)
                deletedSigs.add(sig)

                var container = anchor.tag as? View
                if (container == null || container.parent !== messagesBox) {
                    var parent = anchor.parent
                    var hops = 0
                    while (parent != null && hops < 6) {
                        if (parent.parent === messagesBox) {
                            container = parent as? View
                            break
                        }
                        parent = parent.parent
                        hops++
                    }
                }
                if (container != null && container.parent === messagesBox) {
                    messagesBox.removeView(container)
                }

                // Also drop from the DM history if applicable.
                if (m.conversation != null) {
                    dmHistories[m.conversation]?.remove(m)
                }

                reactionRows.remove(sig)
                reactions.remove(sig)
                photoCache.remove(sig)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ── Scroll button ───────────────────────────────────────────────

    private fun updateScrollBtn() {
        val show = !userAtBottom && messagesBox.childCount > 0
        if (show && scrollBtn.visibility != View.VISIBLE) {
            scrollBtn.visibility = View.VISIBLE
            scrollBtn.alpha = 0f
            scrollBtn.animate().alpha(1f).setDuration(150).start()
        } else if (!show && scrollBtn.visibility == View.VISIBLE) {
            scrollBtn.animate().alpha(0f).setDuration(150)
                .withEndAction { scrollBtn.visibility = View.GONE }
                .start()
        }
    }

    // ── Menu ──────────────────────────────────────────────────────
    // The menu is a tab page now (was the side drawer). The avatar
    // in the header opens it; back goes to the chat tab.

    private fun toggleMenu() {
        if (menuOpen) closeMenu() else openMenu()
    }

    private fun openMenu() {
        menuOpen = true
        showTab("menu")
    }

    private fun manualRefreshQuiet() {
        if (service == null) return
        refreshOnion(); refreshPeopleSnapshot(); updateSendBtn()
    }

    private fun closeMenu() {
        menuOpen = false
        showTab("chat")
    }

    // ── Back ────────────────────────────────────────────────────────

    @Deprecated("Deprecated in API 33")
    override fun onBackPressed() { handleBack() }

    private fun handleBack() {
        if (menuOpen) { closeMenu(); return }
        if (searchActive) { closeSearch(); return }
        if (replyTo != null) { clearReply(); return }
        if (activeConversation != null) {
            switchConversation(null); return
        }
        val now = System.currentTimeMillis()
        if (now - lastBackPress > BACK_EXIT_WINDOW_MS) {
            lastBackPress = now
            Toast.makeText(this, "Press back again to exit",
                Toast.LENGTH_SHORT).show()
        } else {
            finishAffinity()
        }
    }

    // ── Leave ───────────────────────────────────────────────────────

    private fun doLeave() {
        SessionStore(this).setAutoConnect(false)
        val svc = service
        val wasHost = svc != null && svc.amHost() && svc.getServer() != null
        if (wasHost) {
            try { svc?.getServer()?.announceLeaderGone(name) }
            catch (_: Exception) {}
        }
        val teardown = {
            try { service?.stopAll() } catch (_: Exception) {}
            try { stopService(Intent(this, MeshService::class.java)) }
            catch (_: Exception) {}
            startActivity(Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_NEW_TASK)
            })
            finish()
        }
        if (wasHost)
            Handler(Looper.getMainLooper()).postDelayed(teardown, 500)
        else teardown()
    }

    private fun setStatus(text: String) {
        menuStatus.text = text
        menuStatus.setTextColor(
            if (currentlyUnstable) COLOR_STATUS_UNSTABLE
            else COLOR_STATUS_OK)
    }

    // ── Lifecycle ───────────────────────────────────────────────────

    override fun onResume() {
        super.onResume()
        service?.clearChatNotifications(activeGroup)
        service?.setActivityForeground(true)
        isForeground = true
        updateSendBtn()

        for (i in 0 until messagesBox.childCount) {
            val v = messagesBox.getChildAt(i)
            val tag = v.tag
            if (tag is RowMeta && !tag.mine && tag.msgId != null &&
                !readSent.contains(tag.msgId)) {
                val synthetic = PeerState.ChatMessage(tag.sender, "",
                    false, tag.ts, null, null, 0L,
                    null, null, tag.conversation)
                maybeSendRead(synthetic, tag.msgId!!)
            }
        }

        handler?.let {
            it.removeCallbacks(networkPoll); it.post(networkPoll)
            it.removeCallbacks(expiryTicker); it.post(expiryTicker)
        }
    }

    override fun onPause() {
        super.onPause()
        service?.setActivityForeground(false)
        isForeground = false
        if (maxRenderedTs > 0)
            SessionStore(this).setLastReadTs(maxRenderedTs)
        handler?.removeCallbacks(networkPoll)
        handler?.removeCallbacks(expiryTicker)
    }

    private fun maybeNotify(m: PeerState.ChatMessage) {
        if (m.mine) return
        if (isForeground) return
        if (service == null) return
        val now = System.currentTimeMillis()
        if (now - lastClearHistoryAt < REPLAY_NOTIFY_SUPPRESS_MS) return
        val s = SessionStore(this)
        if (s.isMuted() || s.isQuietNow()) return
        val prefix = if (m.isPrivate) "🔒 " else ""
        val body = if (m.isImage) "📷 Photo" else m.body
        service?.showChatNotification(m.sender, prefix + body)
    }

    // ── Network listeners ───────────────────────────────────────────

    private fun handleIncomingMessage(m: PeerState.ChatMessage) {
        val conv = m.conversation
        if (conv == null) {
            // Group message. Replica already holds it; only render when the
            // group view is active.
            if (activeConversation == null) addBubble(m, null)
        } else {
            // DM. Store in dmHistories for later rendering.
            dmHistories.getOrPut(conv) { ArrayList() }.add(m)
            if (activeConversation == conv) {
                addBubble(m, null)
            } else {
                dmUnread[conv] = (dmUnread[conv] ?: 0) + 1
                rebuildMemberList(lastKnownNames)
            }
        }
    }

    private fun initNetwork() {
        val kh = keyHolder ?: return
        handler?.removeCallbacks(networkPoll)
        handler?.post(networkPoll)
        handler?.removeCallbacks(expiryTicker)
        handler?.post(expiryTicker)

        val svc = service ?: return

        svc.onPromotedToHost = {
            runOnUiThread {
                isHost = true; isBackup = false
                typeLabel = computeTypeLabel()
                setStatus("You are now the host")
                updateSendBtn()
            }
        }

        // UI listeners, registered with the service. The service's
        // own listeners fan out to these AND to notifications, so a
        // service that reconnected on its own after a swipe-kill
        // still delivers to this UI.
        svc.activityServerListener = object : MeshServer.Listener {
            override fun onMessage(m: PeerState.ChatMessage) {
                runOnUiThread { handleIncomingMessage(m) }
                maybeNotify(m)
            }
            override fun onStatus(s: String?) {
                runOnUiThread {
                    if (s == MeshService.STATUS_HOST_ALREADY_LIVE) {
                        handleHostAlreadyLive()
                        return@runOnUiThread
                    }
                    setStatus(s ?: "")
                }
            }
            override fun onTyping(who: String) {
                runOnUiThread { showTyping(who) }
            }
            override fun onBackupsChanged(b: List<String>?) {}
            override fun onRoster(c: Int, mc: Int, b: Int, mb: Int) {
                runOnUiThread {
                    peopleMembers.text = "$c / $mc"
                    peopleBackups.text = "$b / $mb"
                }
            }
            override fun onNames(names: List<String>?) {
                updateNames(names)
            }
            override fun onAck(msgId: String, acker: String) {
                runOnUiThread { markAcked(msgId, acker) }
            }
            override fun onRead(msgId: String, reader: String) {
                runOnUiThread { markRead(msgId, reader) }
            }
            override fun onReaction(sender: String,
                                    targetSig: String,
                                    emoji: String) {
                runOnUiThread {
                    applyReaction(sender, targetSig, emoji)
                }
            }
            override fun onLiveStarted(liveId: String, host: String,
                                       title: String) {
                runOnUiThread { showLive(liveId, host, title) }
            }
            override fun onLiveEnded(liveId: String) {
                runOnUiThread { hideLiveUi() }
            }
            override fun onLiveViewers(count: Int) {
                runOnUiThread { updateLiveViewers(count) }
            }
            override fun onVideoStarted(videoId: String, host: String,
                                        title: String, addrs: String,
                                        port: Int) {
                runOnUiThread {
                    videoAddrs = addrs; videoPort = port
                    showVideo(videoId, host, title)
                }
            }
            override fun onVideoEnded(videoId: String) {
                runOnUiThread { hideVideoUi() }
            }
            override fun onVideoLove(videoId: String, from: String) {
                runOnUiThread { onVideoLoveReceived(videoId, from) }
            }
            override fun onVideoComment(videoId: String, from: String,
                                        text: String) {
                runOnUiThread { onVideoCommentReceived(videoId, from, text) }
            }
            override fun onPost(postId: String, author: String,
                              ts: Long, text: String,
                              photoMime: String?, photoB64: String?) {
                runOnUiThread {
                    addPost(postId, author, ts, text, photoMime, photoB64)
                }
            }
            override fun onPostComment(postId: String, author: String,
                                     ts: Long, text: String) {
                runOnUiThread { addPostComment(postId, author, ts, text) }
            }
            override fun onReactionRemoved(sender: String,
                                           targetSig: String, emoji: String) {
                runOnUiThread { removeReaction(sender, targetSig, emoji) }
            }
            override fun onVoiceFrame(speaker: String, seq: Long,
                                      audioB64: String) {
                runOnUiThread { showSpeaking(speaker) }
            }
            override fun onGroupKeyRotated(newKeyB64: String) {
                runOnUiThread { applyRotatedKey(newKeyB64) }
            }
        }

        svc.activityNodeListener = object : MeshNode.Listener {
            override fun onMessage(m: PeerState.ChatMessage) {
                runOnUiThread { handleIncomingMessage(m) }
                maybeNotify(m)
            }
            override fun onStatus(s: String?) {
                runOnUiThread {
                    setStatus(s ?: "")
                    // Host gone / reconnecting: any live session died
                    // with it, so don't leave a stale LIVE badge up.
                    val st = s ?: ""
                    if (st.contains("gone") || st.contains("Reconnecting"))
                        hideLiveUi()
                }
            }
            override fun onTyping(who: String) {
                runOnUiThread { showTyping(who) }
            }
            override fun onLiveStarted(liveId: String, host: String,
                                       title: String) {
                runOnUiThread { showLive(liveId, host, title) }
            }
            override fun onLiveEnded(liveId: String) {
                runOnUiThread { hideLiveUi() }
            }
            override fun onLiveViewers(count: Int) {
                runOnUiThread { updateLiveViewers(count) }
            }
            override fun onVideoStarted(videoId: String, host: String,
                                        title: String, addrs: String,
                                        port: Int) {
                runOnUiThread {
                    videoAddrs = addrs; videoPort = port
                    showVideo(videoId, host, title)
                }
            }
            override fun onVideoEnded(videoId: String) {
                runOnUiThread { hideVideoUi() }
            }
            override fun onVideoLove(videoId: String, from: String) {
                runOnUiThread { onVideoLoveReceived(videoId, from) }
            }
            override fun onVideoComment(videoId: String, from: String,
                                        text: String) {
                runOnUiThread { onVideoCommentReceived(videoId, from, text) }
            }
            override fun onPost(postId: String, author: String,
                              ts: Long, text: String,
                              photoMime: String?, photoB64: String?) {
                runOnUiThread {
                    addPost(postId, author, ts, text, photoMime, photoB64)
                }
            }
            override fun onPostComment(postId: String, author: String,
                                     ts: Long, text: String) {
                runOnUiThread { addPostComment(postId, author, ts, text) }
            }
            override fun onReactionRemoved(sender: String,
                                           targetSig: String, emoji: String) {
                runOnUiThread { removeReaction(sender, targetSig, emoji) }
            }
            override fun onVoiceFrame(speaker: String, seq: Long,
                                      audioB64: String) {
                runOnUiThread { showSpeaking(speaker) }
            }
            override fun onClearHistory() {
                lastClearHistoryAt = System.currentTimeMillis()
                runOnUiThread {
                    messagesBox.removeAllViews()
                    pendingTicks.clear(); ackedBy.clear()
                    readBy.clear(); readSent.clear()
                    renderedSigs.clear(); failedSends.clear()
                    reactions.clear(); reactionRows.clear()
                    dmHistories.clear(); dmUnread.clear()
                    deletedSigs.clear()
                    maxRenderedTs = 0L
                    unreadThresholdTs = 0L
                    unreadDividerDrawn = false
                    photoCache.evictAll()
                    lastSender = null; lastMessageTs = 0
                    lastDividerDay = -1
                    emptyStateView = null
                    showEmptyStateIfNeeded()
                }
            }
            override fun onRoster(c: Int, mc: Int, b: Int, mb: Int) {
                runOnUiThread {
                    peopleMembers.text = "$c / $mc"
                    peopleBackups.text = "$b / $mb"
                }
                SessionStore(this@ChatActivity)
                    .setBackupsFull(b >= mb)
            }
            override fun onNames(names: List<String>?) {
                updateNames(names)
            }
            override fun onAck(msgId: String, acker: String) {
                runOnUiThread { markAcked(msgId, acker) }
            }
            override fun onRead(msgId: String, reader: String) {
                runOnUiThread { markRead(msgId, reader) }
            }
            override fun onReaction(sender: String,
                                    targetSig: String,
                                    emoji: String) {
                runOnUiThread {
                    applyReaction(sender, targetSig, emoji)
                }
            }
            override fun onSendFailed(msgId: String?,
                                      reason: String?) {
                runOnUiThread { handleSendFailed(msgId, reason) }
            }
            override fun onGroupKeyRotated(newKeyB64: String) {
                runOnUiThread { applyRotatedKey(newKeyB64) }
            }
        }

        if (isHost) {
            svc.startAsServer(name ?: "", kh, AppConfig.DEFAULT_PORT,
                svc.serviceServerListener)
        } else {
            svc.startAsClient(name ?: "", kh, peer, AppConfig.DEFAULT_PORT,
                svc.serviceNodeListener, isBackup)
        }

        // The service may already be live (restored on its own after
        // a swipe-kill): correct the "Connecting..." set on open with
        // its real state, and refresh the member counts.
        svc.currentStatusText()?.let { setStatus(it) }
        refreshPeopleSnapshot()
        // ...and if someone is already live, show it: the
        // LIVE_START fired before this UI registered.
        svc.liveId?.let { id ->
            showLive(id, svc.liveHost ?: "", svc.liveTitle ?: "")
            updateLiveViewers(svc.liveViewers)
        }
        // ...and if someone is already streaming video, show it:
        // the VIDEO_START fired before this UI registered.
        svc.videoId?.let { id ->
            videoAddrs = svc.videoAddrs; videoPort = svc.videoPort
            showVideo(id, svc.videoHost ?: "", svc.videoTitle ?: "")
        }

        handler?.postDelayed({ loadHistoryFromReplica() }, 200)
    }

    private fun updateNames(names: List<String>?) {
        lastKnownNames = names
        runOnUiThread {
            rebuildMemberList(names)
        }
    }

    private fun refreshOnion() {
        if (isHost) {
            val onion = service?.getOnionAddress()
            if (onion.isNullOrEmpty()) {
                menuOnion.text = "Loading..."; return
            }
            fullOnion = onion
            menuOnion.text = shortenOnion(onion)
            return
        }
        if (peer.isNotEmpty()) {
            fullOnion = peer
            menuOnion.text = "[${peer.length}] ${shortenOnion(peer)}"
        } else {
            fullOnion = null
            menuOnion.text = "[0] (no host onion set)"
        }
    }

    private fun shortenOnion(onion: String?): String {
        if (onion.isNullOrEmpty()) return "—"
        if (onion.length <= 24) return onion
        return onion.substring(0, 6) + "…" +
            onion.substring(onion.length - 10)
    }

    private fun sendFromHost(plain: String, msgId: String): Boolean {
        val k = keyHolder?.get() ?: run {
            handleSendFailed(msgId, "No group key"); return false
        }
        return try {
            val cipher = CryptoUtils.encrypt(plain, k)
            val line = Protocol.pack(Protocol.MSG, msgId, cipher)
            val srv = service?.getServer() ?: run {
                handleSendFailed(msgId, "Host not ready"); return false
            }
            srv.sendFromHost(line)
            true
        } catch (e: Exception) {
            handleSendFailed(msgId, e.message)
            false
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int,
                                              permissions: Array<out String>,
                                              results: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, results)
        if (requestCode == REQ_MIC &&
            results.isNotEmpty() &&
            results[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            joinVoiceRoom()
        } else if (requestCode == REQ_MIC) {
            Toast.makeText(this, "Microphone needed for the voice room",
                Toast.LENGTH_SHORT).show()
        } else if (requestCode == REQ_CAMERA &&
            results.isNotEmpty() &&
            results[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            // Camera granted — show the video dialog again so the
            // user can enter a title and go live.
            showGoLiveVideoDialog()
        } else if (requestCode == REQ_CAMERA) {
            Toast.makeText(this, "Camera needed to stream video",
                Toast.LENGTH_SHORT).show()
        }
    }

    private fun joinVoiceRoom() {
        service?.startVoiceRoom()
        voiceTab.text = "🎙️ Leave"
        voiceMuteTab?.visibility = View.VISIBLE
        voiceMuteTab?.text = "🔇 Mute"
    }

    /** Someone's voice frame arrived: show who's speaking. */
    private fun showSpeaking(who: String) {
        if (who.isEmpty() || who == name) return
        synchronized(speakingPeers) {
            speakingPeers[who] = System.currentTimeMillis()
        }
        refreshTypingBar()
    }

    override fun onDestroy() {
        stopDotPulse()
        stopVideoStreamer()
        stopVideoViewer()
        pendingVideoAction = null
        if (Build.VERSION.SDK_INT >= 33 && backCallback != null) {
            try {
                onBackInvokedDispatcher
                    .unregisterOnBackInvokedCallback(backCallback!!)
            } catch (_: Exception) {}
            backCallback = null
        }
        handler?.removeCallbacksAndMessages(null)
        handler = null
        photoCache.evictAll()
        try { if (service != null) unbindService(conn) }
        catch (_: Exception) {}
        super.onDestroy()
    }

    companion object {
        private const val AUTO_SCROLL_THRESHOLD_PX = 120
        private const val BACK_HINT_DEBOUNCE_MS = 2000L
        private const val BACK_EXIT_WINDOW_MS = 2000L
        private const val REPLAY_NOTIFY_SUPPRESS_MS = 3000L
        private const val EXPIRY_TICK_MS = 3000L
        private const val POLL_FAST_MS = 1000L
        private const val POLL_SLOW_MS = 10000L
        private const val GROUP_WINDOW_MS = 60000L
        private const val UNSTABLE_AGE_MS = 30000L
        private const val TYPING_TTL_MS = 3500L

        private const val BUBBLE_ENTER_MS = 200L
        private const val CHIP_POP_MS = 180L

        private const val REQ_PHOTO = 1003
        private const val REQ_POST_PHOTO = 1006
        private const val REQ_MIC = 1004
        private const val REQ_CAMERA = 1005
        private const val PHOTO_MAX_DIM = 1024
        private const val PHOTO_MAX_BYTES = 400 * 1024
        private val PHOTO_QUALITIES = intArrayOf(75, 60, 50)
        private const val PHOTO_CACHE_BYTES = 8 * 1024 * 1024

        private const val PHOTO_BUBBLE_MAX_W_DP = 320
        private const val PHOTO_BUBBLE_MAX_H_DP = 420

        private const val LONG_MSG_THRESHOLD = 600
        private const val LONG_MSG_MAX_LINES = 12

        private const val COLOR_MINE_BUBBLE = 0xFF0084FF.toInt()
        private const val COLOR_MINE_DM_BUBBLE = 0xFF1877F2.toInt()
        private const val COLOR_MINE_TEXT = 0xFFFFFFFF.toInt()
        private const val COLOR_THEIRS_BUBBLE = 0xFF242526.toInt()
        private const val COLOR_THEIRS_DM_BUBBLE = 0xFF242526.toInt()
        private const val COLOR_THEIRS_TEXT = 0xFFE7E9EA.toInt()
        private const val COLOR_DM_BORDER = 0xFF3A5A7A.toInt()
        private const val COLOR_TIME = 0xFF8B98A5.toInt()
        private const val COLOR_NAME = 0xFF8B98A5.toInt()
        private const val COLOR_TICK_PENDING = 0xFF8B98A5.toInt()
        private const val COLOR_TICK_PARTIAL = 0xFFFFD100.toInt()
        private const val COLOR_TICK_DELIVERED = 0xFFC8102E.toInt()
        private const val COLOR_TICK_FAILED = 0xFFFF5252.toInt()
        private const val COLOR_TICK_READ = 0xFFFFD100.toInt()
        private const val COLOR_ACCENT = 0xFF1877F2.toInt()
        private const val COLOR_STATUS_OK = 0xFF2A5DB0.toInt()
        private const val COLOR_STATUS_UNSTABLE = 0xFFFFA726.toInt()
        private const val COLOR_STATUS_OFFLINE = 0xFF54606C.toInt()
        private const val COLOR_REACT_FILL = 0xFF243240.toInt()
        private const val COLOR_REACT_BORDER = 0xFF2E4055.toInt()

        private val REACTION_EMOJIS = arrayOf("👍", "❤️", "😂", "😮",
            "😢", "👎", "🔥", "👏")
        private val AVATAR_PALETTE = intArrayOf(
            0xFFE57373.toInt(), 0xFF81C784.toInt(),
            0xFF64B5F6.toInt(), 0xFFFFB74D.toInt(),
            0xFFBA68C8.toInt(), 0xFF4DB6AC.toInt(),
            0xFFF06292.toInt(), 0xFF9575CD.toInt())
    }
}