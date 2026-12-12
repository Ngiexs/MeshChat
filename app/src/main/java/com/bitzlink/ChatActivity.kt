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
import android.text.InputFilter
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.TextWatcher
import android.util.Base64
import android.util.Log
import android.util.LruCache
import android.view.Gravity
import android.view.MenuItem
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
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
    private lateinit var searchBtn: Button
    // Last connection status line, shown under the title when
    // nobody is typing (the header dot is gone — the mockup
    // shows status as text, not a dot).
    private var lastStatusText: String = ""
    private lateinit var input: EditText
    private lateinit var sendBtn: ImageButton
    private var photoBtn: ImageButton? = null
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
    private lateinit var relayMapBtn: Button
    private lateinit var backupStatusText: TextView
    private lateinit var backupToggleBtn: Button
    private lateinit var cityStatusText: TextView
    private lateinit var cityToggleBtn: Button
    private lateinit var screenshotStatusText: TextView
    private lateinit var screenshotToggleBtn: Button
    private lateinit var coverTrafficStatusText: TextView
    private lateinit var coverTrafficToggleBtn: Button
    private lateinit var bridgesStatusText: TextView
    private lateinit var bridgesModeBtn: Button
    private lateinit var bridgesLinesBtn: Button
    private lateinit var appLockStatusText: TextView
    private lateinit var appLockSetBtn: Button
    private lateinit var appLockChangeBtn: Button
    private lateinit var appLockFingerprintBtn: Button
    private lateinit var appLockNowBtn: Button
    private lateinit var appLockRemoveBtn: Button
    private lateinit var panicBtn: Button
    private lateinit var ttlBtn: Button
    // Facebook-style slide-in drawer (replaces the old menu
    // page): profile at the top, settings below, slides in from
    // the left over the chat.
    private lateinit var drawerScrim: View
    private lateinit var drawerPanel: LinearLayout
    private lateinit var drawerAvatar: TextView
    private lateinit var drawerNameText: TextView
    private lateinit var drawerStatusText: TextView
    private lateinit var drawerRoomKind: TextView
    private lateinit var switchRoomBtn: Button
    private lateinit var inviteRoomBtn: Button
    // Private call (DM, over Tor): header call button + in-call bar.
    private lateinit var callBtn: Button
    private lateinit var callBar: LinearLayout
    private lateinit var callPeerText: TextView
    private lateinit var callTimerText: TextView
    private lateinit var callMuteBtn: Button
    private lateinit var callEndBtn: Button
    // Posts feed (Facebook-style): Chat | Posts tabs.
    private lateinit var chatTab: Button
    private lateinit var postsTab: Button
    private lateinit var peopleTab: Button
    private lateinit var peopleView: LinearLayout
    private lateinit var peopleContainer: LinearLayout
    private lateinit var composerRow: LinearLayout
    private lateinit var feedView: LinearLayout
    private lateinit var feedScroller: ScrollView
    private lateinit var feedContainer: LinearLayout
    private lateinit var postInput: EditText
    private lateinit var postBtn: Button
    private lateinit var postPhotoBtn: Button
    private lateinit var postPollBtn: Button
    private lateinit var postPhotoRow: LinearLayout
    private lateinit var postPhotoPreview: ImageView
    private lateinit var postPhotoRemove: Button
    // Photo attached to the post composer (0.5.0): compressed JPEG
    // bytes + decoded thumbnail. Cleared after the post is sent.
    private var postPhotoJpeg: ByteArray? = null
    private var postPhotoBmp: Bitmap? = null
    private var showingFeed = false
    private var currentTab = "chat"
    private var feedEmptyView: TextView? = null

    private class FeedComment(val id: String, val author: String,
                              val ts: Long, val text: String)
    private class FeedPost(val id: String, val author: String,
                           val ts: Long, val text: String,
                           val imageB64: String? = null,
                           val mime: String? = null,
                           // Polls (0.5.3+): a post is a poll when
                           // both options are set. Votes are one
                           // per ghost number (voter -> 0/1).
                           val pollOpt1: String? = null,
                           val pollOpt2: String? = null) {
        val likes = LinkedHashSet<String>()
        val comments = ArrayList<FeedComment>()
        val pollVotes = LinkedHashMap<String, Int>()
        var card: LinearLayout? = null
        var likeTv: TextView? = null
        var commentCountTv: TextView? = null
        var commentList: LinearLayout? = null
        // Poll card views (built in buildPostCard when isPoll).
        var pollViews: ArrayList<FrameLayout> = ArrayList()
        var pollFills: ArrayList<View> = ArrayList()
        var pollLabels: ArrayList<TextView> = ArrayList()
        var pollMetaTv: TextView? = null
    }
    private val feedPosts = LinkedHashMap<String, FeedPost>()
    // Comments that arrived before their post (replay order is
    // normally post-first, but don't lose one if it isn't).
    private val pendingPostComments = HashMap<String, ArrayList<FeedComment>>()
    // Votes that arrived before their poll — same idea.
    private val pendingPollVotes = HashMap<String, ArrayList<Pair<String, Int>>>()
    private var drawerOpen = false

    private var memberListContainer: LinearLayout? = null
    private var lastKnownNames: List<String>? = null
    // City labels: ghost number -> "City, Country", host +
    // backups only. My own city, once resolved (never lat/lon).
    private val cityByName = HashMap<String, String>()
    private var myCity: String? = null
    private var cityResolveStarted = false
    // Latest roster counts, for the Relay Map.
    private var lastRosterClients = 0
    private var lastRosterBackups = 0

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
        var reactionSignature: String = ""
    }

    private var bindRequested = false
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
                // A peer's identity key changed since first seen:
                // warn once, never swap silently.
                for (who in IdentityKeys.consumeKeyChangeWarnings()) {
                    Toast.makeText(this@ChatActivity,
                        "⚠ ${Ghost.display(who)}'s identity key " +
                        "changed — they may have reinstalled, or " +
                        "someone is impersonating them",
                        Toast.LENGTH_LONG).show()
                }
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
        // Math.abs(Int.MIN_VALUE) is still negative — an
        // attacker-chosen sender name could crash rendering.
        val idx = (w.hashCode() and Int.MAX_VALUE) % AVATAR_PALETTE.size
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

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        // App lock gate: cold entry while locked goes to the
        // lock screen BEFORE anything renders — no chat, no
        // room contents behind it. Unlocking replays this
        // intent. No PIN set = no-op, behaviour unchanged.
        if (AppLock.gate(this)) return
        // Panic/traces flow rebinds to the newest activity, so
        // rotation mid-flow cannot strand it on a destroyed one.
        PanicWipe.noteActivity(this)
        TracesWipe.noteActivity(this)
        // Screenshots: allowed by default so Dylon can send
        // screenshots to Muse; blocked when the menu toggle is on.
        applyScreenshotBlockOnLaunch()
        // Tamper / environment checks: warnings only, never a
        // block. Runs off the main thread (it reads /proc).
        Thread({
            val warnings = TamperCheck.runChecks(this)
            if (warnings.isNotEmpty()) {
                runOnUiThread {
                    Toast.makeText(this,
                        "Security warning: " + warnings[0],
                        Toast.LENGTH_LONG).show()
                }
            }
        }, "tamper-check").also { it.isDaemon = true; it.start() }
        setContentView(R.layout.activity_chat)
        handler = Handler(Looper.getMainLooper())

        messagesBox = findViewById(R.id.messagesContainer)
        scroller = findViewById(R.id.scrollView)
        typingBar = findViewById(R.id.typingBar)
        searchBtn = findViewById(R.id.searchBtn)
        input = findViewById(R.id.msgInput)
        sendBtn = findViewById(R.id.sendBtn)
        photoBtn = findViewById<ImageButton>(R.id.photoBtn)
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
        postPollBtn = findViewById(R.id.postPollBtn)
        postPhotoRow = findViewById(R.id.postPhotoRow)
        postPhotoPreview = findViewById(R.id.postPhotoPreview)
        postPhotoRemove = findViewById(R.id.postPhotoRemove)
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
        versionLabel = findViewById(R.id.versionLabel)
        muteBtn = findViewById(R.id.muteBtn)
        soundBtn = findViewById(R.id.soundBtn)
        quietBtn = findViewById(R.id.quietBtn)
        leaveBtn = findViewById(R.id.leaveBtn)
        clearHistoryBtn = findViewById(R.id.clearHistoryBtn)
        relayMapBtn = findViewById(R.id.relayMapBtn)
        backupStatusText = findViewById(R.id.backupStatusText)
        backupToggleBtn = findViewById(R.id.backupToggleBtn)
        cityStatusText = findViewById(R.id.cityStatusText)
        cityToggleBtn = findViewById(R.id.cityToggleBtn)
        screenshotStatusText = findViewById(R.id.screenshotStatusText)
        screenshotToggleBtn = findViewById(R.id.screenshotToggleBtn)
        coverTrafficStatusText = findViewById(R.id.coverTrafficStatusText)
        coverTrafficToggleBtn = findViewById(R.id.coverTrafficToggleBtn)
        bridgesStatusText = findViewById(R.id.bridgesStatusText)
        bridgesModeBtn = findViewById(R.id.bridgesModeBtn)
        bridgesLinesBtn = findViewById(R.id.bridgesLinesBtn)
        appLockStatusText = findViewById(R.id.appLockStatusText)
        appLockSetBtn = findViewById(R.id.appLockSetBtn)
        appLockChangeBtn = findViewById(R.id.appLockChangeBtn)
        appLockFingerprintBtn = findViewById(R.id.appLockFingerprintBtn)
        appLockNowBtn = findViewById(R.id.appLockNowBtn)
        appLockRemoveBtn = findViewById(R.id.appLockRemoveBtn)
        panicBtn = findViewById(R.id.panicBtn)
        ttlBtn = findViewById(R.id.ttlBtn)
        drawerScrim = findViewById(R.id.drawerScrim)
        drawerPanel = findViewById(R.id.drawerPanel)
        drawerAvatar = findViewById(R.id.drawerAvatar)
        drawerNameText = findViewById(R.id.drawerNameText)
        drawerStatusText = findViewById(R.id.drawerStatusText)
        drawerRoomKind = findViewById(R.id.drawerRoomKind)
        switchRoomBtn = findViewById(R.id.switchRoomBtn)
        inviteRoomBtn = findViewById(R.id.inviteRoomBtn)
        callBtn = findViewById(R.id.callBtn)
        callBar = findViewById(R.id.callBar)
        callPeerText = findViewById(R.id.callPeerText)
        callTimerText = findViewById(R.id.callTimerText)
        callMuteBtn = findViewById(R.id.callMuteBtn)
        callEndBtn = findViewById(R.id.callEndBtn)

        installMemberList()

        versionLabel?.text = "version ${AppConfig.VERSION_LABEL}"
        activeGroup = GroupRegistry(this).getActiveGroup()
        val session = SessionStore(this)
        currentTtlMs = session.getMessageTtlMs()

        name = intent.getStringExtra("name")
        peer = intent.getStringExtra("peer") ?: ""
        // Fix 2: opened from the incoming-call notification.
        // Acted on once the service is connected (see
        // handlePendingCallIntent, called from initNetwork).
        pendingCallIntentFrom =
            intent.getStringExtra(MeshService.EXTRA_CALL_PEER)
        pendingCallIntentAccept =
            intent.getBooleanExtra(MeshService.EXTRA_CALL_ACCEPT, false)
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

        // KDF migration: a key derived at the old PBKDF2 count
        // (200k) is a different key from one derived at 600k, so
        // a stored key from an older version is discarded and
        // re-derived from the passphrase below.
        val cachedKey = if (session.getKdfVersion() == AppConfig.KDF_VERSION)
            session.getGroupKey() else ""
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
                    fSession.setKdfVersion(AppConfig.KDF_VERSION)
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

        menuGroup.text = PrivateRooms.displayNameForGroup(this, groupName)
        setHeaderTitle()
        menuName.text = Ghost.display(name)
        avatarBtn.text = Ghost.display(name)
        menuType.text = typeLabel
        menuType.setTextColor(typeColor())

        refreshRoomLabels()

        setStatus("Connecting...")
        showEmptyStateIfNeeded()
        updateMuteBtn(); updateSoundBtn(); updateQuietBtn(); updateTtlBtn()

        scroller.setOnScrollChangeListener {
            _: View, _: Int, _: Int, _: Int, _: Int ->
            val child = scroller.getChildAt(0)
            if (child == null) { userAtBottom = true }
            else {
                val distFromBottom = child.bottom -
                    (scroller.height + scroller.scrollY)
                userAtBottom = distFromBottom <= AUTO_SCROLL_THRESHOLD_PX
            }
        }
        avatarBtn.setOnClickListener { openDrawer() }
        drawerScrim.setOnClickListener { closeDrawer() }
        callBtn.setOnClickListener { startCall() }
        callMuteBtn.setOnClickListener { toggleCallMute() }
        callEndBtn.setOnClickListener { endCall() }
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
        relayMapBtn.setOnClickListener { openRelayMap() }
        backupToggleBtn.setOnClickListener { toggleBackup() }
        cityToggleBtn.setOnClickListener { toggleCitySharing() }
        screenshotToggleBtn.setOnClickListener { toggleScreenshotBlock() }
        coverTrafficToggleBtn.setOnClickListener { toggleCoverTraffic() }
        bridgesModeBtn.setOnClickListener { showBridgeModeDialog() }
        bridgesLinesBtn.setOnClickListener { showBridgeLinesDialog() }
        appLockSetBtn.setOnClickListener { showSetPinDialog() }
        appLockChangeBtn.setOnClickListener { showChangePinDialog() }
        appLockRemoveBtn.setOnClickListener { showRemovePinDialog() }
        appLockFingerprintBtn.setOnClickListener { toggleFingerprint() }
        appLockNowBtn.setOnClickListener {
            closeDrawer()
            AppLock.lockNow()
            AppLock.coverIfLocked(this)
        }
        panicBtn.setOnClickListener { showPanicConfirm() }
        ttlBtn.setOnClickListener { showTtlDialog() }
        // Live and the group voice room are gone: no Live tab,
        // no Voice tab. Calls now live in DMs (see startCall).
        photoBtn?.setOnClickListener { pickPhoto() }

        switchRoomBtn.setOnClickListener {
            closeDrawer()
            doSwitchRoom()
        }
        inviteRoomBtn.setOnClickListener {
            val room = PrivateRoomStore(this)
                .getByGroupId(activeGroup)
            if (room != null) {
                PrivateRooms.showInviteDialog(this, room)
            } else {
                Toast.makeText(this,
                    "The public room needs no invite — anyone " +
                        "with the app can join it",
                    Toast.LENGTH_LONG).show()
            }
        }
        leaveBtn.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Leave room?")
                .setMessage("This stops the MeshChat service on this device. " +
                    "You can rejoin at any time. A saved private " +
                    "room stays saved on this phone.")
                .setPositiveButton("Leave") { _, _ -> doLeave() }
                .setNegativeButton("Cancel", null)
                .show()
        }

        bindRequested = true
        bindService(Intent(this, MeshService::class.java), conn,
            Context.BIND_AUTO_CREATE)

        sendBtn.setOnClickListener { sendCurrentText() }
        chatTab.setOnClickListener { showTab("chat") }
        postsTab.setOnClickListener { showTab("posts") }
        peopleTab.setOnClickListener { showTab("people") }
        postBtn.setOnClickListener { sendPostFromComposer() }
        postPhotoBtn.setOnClickListener { pickPhotoForPost() }
        postPollBtn.setOnClickListener { showPollDialog() }
        postPhotoRemove.setOnClickListener { clearPostPhoto() }

        updateSendBtn()

        input.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                updateSendBtn()
                val now = System.currentTimeMillis()
                if (now - lastTypingSent > 2000) {
                    lastTypingSent = now
                    // Only group typing is broadcast — host
                    // included (the host never sent typing).
                    if (activeConversation == null)
                        service?.sendTyping()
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
        closeDrawer()
        switchConversation(peerName)
    }

    private fun switchConversation(target: String?) {
        if (activeConversation == target) return
        activeConversation = target
        clearReply()
        if (searchActive) closeSearch()

        if (target == null) {
            setHeaderTitle()
            headerBackBtn?.visibility = View.GONE
            callBtn.visibility = View.GONE
            input.hint = "Message"
        } else {
            headerGroup.text = Ghost.display(target)
            headerBackBtn?.visibility = View.VISIBLE
            callBtn.visibility = View.VISIBLE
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

        // App lock: nothing in this intent is acted on while
        // locked — no identity switch, no DM switch, no
        // ringing dialog. A call extra is kept pending for
        // after unlock; the lock screen owns the call itself
        // (notification intents target it directly when
        // locked, this is the belt-and-braces path).
        if (AppLock.shouldLock(this)) {
            val callFrom = intent.getStringExtra(
                MeshService.EXTRA_CALL_PEER)
            if (!callFrom.isNullOrEmpty()) {
                pendingCallIntentFrom = callFrom
                pendingCallIntentAccept = intent.getBooleanExtra(
                    MeshService.EXTRA_CALL_ACCEPT, false)
            }
            AppLock.coverIfLocked(this)
            return
        }

        val newGroup = GroupRegistry(this).getActiveGroup()
        var groupChanged = false
        if (newGroup.isNotEmpty() && newGroup != activeGroup) {
            // Room switch under a live screen: history, keys and
            // network all belong to the old room. Restart this
            // screen fresh (below) instead of relabelling it —
            // old-room history must never render in the new room.
            activeGroup = newGroup
            groupChanged = true
            refreshRoomLabels()
        }

        val nName = intent.getStringExtra("name")
        val nPeer = intent.getStringExtra("peer")
        val nHost = if (intent.hasExtra("isHost"))
            intent.getBooleanExtra("isHost", false) else isHost
        val nBackup = if (intent.hasExtra("isBackup"))
            intent.getBooleanExtra("isBackup", false) else isBackup

        var changed = groupChanged ||
            intent.getBooleanExtra("forceRestart", false)
        if (!nName.isNullOrEmpty() && nName != name) {
            name = nName
            menuName.text = Ghost.display(name)
            avatarBtn.text = Ghost.display(name)
            changed = true
        }
        if (nPeer != null && nPeer != peer) {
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
        if (changed && networkStarted) {
            // Identity/role changed under a live network: the
            // old code updated the labels but kept running as
            // the old identity. Restart this screen with the
            // new intent so name/peer/host/backup all apply
            // together, consistently.
            Log.i("MeshTrace",
                "ChatActivity onNewIntent: identity changed, restarting")
            val restart = Intent(this, ChatActivity::class.java)
            restart.putExtras(intent)
            restart.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP)
            startActivity(restart)
            finish()
            return
        }
        if (changed) Log.i("MeshTrace",
            "ChatActivity onNewIntent: refreshed")

        // Fix 2: opened from the incoming-call notification
        // while this activity already exists.
        val callFrom = intent.getStringExtra(MeshService.EXTRA_CALL_PEER)
        if (!callFrom.isNullOrEmpty()) {
            pendingCallIntentFrom = callFrom
            pendingCallIntentAccept = intent.getBooleanExtra(
                MeshService.EXTRA_CALL_ACCEPT, false)
            if (service != null && networkStarted) {
                handlePendingCallIntent()
            }
        }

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
                // Sealed DM (Feature 2): the service seals it
                // with the recipient's identity key and broadcasts
                // the opaque blob. When their key is not known yet
                // it is held and sent when it arrives — the bubble
                // still shows, with a toast saying so.
                if (!svc.sendHostDm(target, msgId, plain)) {
                    Toast.makeText(this,
                        "Waiting for their key — DM sends when they connect",
                        Toast.LENGTH_SHORT).show()
                }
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

    // Conversation captured when the photo picker opens: the
    // photo must go to the conversation it was picked in, not
    // whichever one is active when Send is tapped (switching
    // to a DM while the confirm dialog is up must not redirect
    // a group photo into the DM, or vice versa).
    private var pendingPhotoConversation: String? = null
    private var pendingPhotoCaptured = false

    private fun pickPhoto() {
        pendingPhotoConversation = activeConversation
        pendingPhotoCaptured = true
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
        // Panic "delete traces" flow (SAF folder pick / MediaStore
        // delete confirmation). Handled first; it owns its codes.
        if (TracesWipe.onActivityResult(this, requestCode, resultCode, data)) return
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
                val conv = if (pendingPhotoCaptured)
                    pendingPhotoConversation else activeConversation
                runOnUiThread {
                    if (forPost) showPostPhotoPreview(bmp, jpeg)
                    else showPhotoConfirmDialog(bmp, jpeg, conv)
                }
            } catch (e: Exception) {
                Log.w("MeshTrace", "photo load failed", e)
                runOnUiThread { Toast.makeText(this,
                    "Couldn't load that image",
                    Toast.LENGTH_SHORT).show() }
            }
        }, "photo-encode").start()
    }

    private fun showPhotoConfirmDialog(bmp: Bitmap, jpeg: ByteArray,
                                       conv: String?) {
        if (isFinishing || isDestroyed) return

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

        val title = if (conv == null) "Send photo?"
                    else "Send photo privately to ${Ghost.display(conv)}?"
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(wrap)
            .setPositiveButton("Send") { _, _ ->
                val b64 = Base64.encodeToString(jpeg, Base64.NO_WRAP)
                sendPhotoBytes(b64, "image/jpeg", conv)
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

    private fun sendPhotoBytes(b64: String, mime: String,
                               conv: String?) {
        val ts = System.currentTimeMillis()
        val ttl = currentTtlMs
        val expiresAt = if (ttl > 0) ts + ttl else 0L
        val msgId = UUID.randomUUID().toString()
        // Render only into the conversation it belongs to: if
        // the user switched away while picking, the bubble
        // must not appear in the wrong thread.
        val showBubble = conv == activeConversation

        val m = PeerState.ChatMessage(name ?: "", "[photo]", true, ts,
            null, null, expiresAt, b64, mime, conv)

        val svc = service
        if (conv == null) {
            if (svc != null && svc.amHost() && svc.getServer() != null) {
                try {
                    val plain = "PHOTO\u0001$name\u0001$ts\u0001$ttl\u0001" +
                        "$mime\u0001$b64"
                    val k = keyHolder?.get()
                    // Sealed group photo (Feature 2): no sender
                    // tag on the wire.
                    val (cipher, _) = SenderKeys.encryptPlain(plain, k!!)
                    val line = Protocol.pack(Protocol.MSG, msgId, cipher)
                    svc.getServer()?.sendFromHost(line)
                    if (showBubble) addBubble(m, msgId)
                } catch (e: Exception) { handleSendFailed(msgId, e.message) }
            } else if (svc != null && svc.getNode() != null &&
                svc.getNode()?.isFatalError() == false) {
                svc.getNode()?.sendPhoto(b64, mime, msgId, ttl, ts)
                if (showBubble) addBubble(m, msgId)
            } else {
                Toast.makeText(this, "Not connected — photo not sent",
                    Toast.LENGTH_SHORT).show()
            }
        } else {
            if (svc != null && svc.amHost() && svc.getServer() != null) {
                try {
                    val plain = "PHOTO\u0001$name\u0001$ts\u0001$ttl\u0001" +
                        "$mime\u0001$b64"
                    // Sealed DM photo (Feature 2): same hold-and-
                    // send as a text DM when their key is unknown.
                    if (!svc.sendHostDm(conv, msgId, plain)) {
                        Toast.makeText(this,
                            "Waiting for their key — photo sends when they connect",
                            Toast.LENGTH_SHORT).show()
                    }
                    dmHistories.getOrPut(conv) { ArrayList() }.add(m)
                    if (showBubble) addBubble(m, msgId)
                } catch (e: Exception) { handleSendFailed(msgId, e.message) }
            } else if (svc != null && svc.getNode() != null &&
                svc.getNode()?.isFatalError() == false) {
                svc.getNode()?.sendPrivatePhoto(conv, b64, mime, msgId, ttl, ts)
                dmHistories.getOrPut(conv) { ArrayList() }.add(m)
                if (showBubble) addBubble(m, msgId)
            } else {
                Toast.makeText(this, "Not connected — DM photo not sent",
                    Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** Decrypt a ciphertext and report whose key opened it
     *  (current + previous group keys as the unauthenticated
     *  fallback). Throws when nothing opens it — callers
     *  already skip a line whose decrypt fails. Rendering
     *  callers must require the key owner to match the
     *  plaintext's claimed sender. */
    @Throws(Exception::class)
    private fun decryptAuth(cipher: String, tag: String? = null)
            : SenderKeys.Decrypted {
        val keys = listOfNotNull(keyHolder?.get(), previousKey)
        return SenderKeys.decryptAuth(cipher, tag, keys)
            ?: throw IllegalStateException("no key opens this message")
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

    /** Signature a reaction targets. Group messages use the
     *  full signature. DM messages use a normalised form with
     *  no conversation name: the two sides store opposite
     *  conversation values (each names the other), so including
     *  it would never match — and putting it on the wire would
     *  leak the DM partner plus a body hash to the group. */
    private fun reactionSig(m: PeerState.ChatMessage): String =
        if (m.conversation == null) signatureOf(m)
        else "${m.sender}|${m.timestampMs}|DM|" +
            "${m.body.hashCode()}|${m.imageB64?.hashCode() ?: 0}"

    private fun sendReaction(target: PeerState.ChatMessage?, emoji: String?) {
        if (target == null || emoji == null) return
        if (keyHolder?.hasKey() != true) return
        val sig = reactionSig(target)
        val msgId = UUID.randomUUID().toString()
        applyReaction(name ?: "?", sig, emoji)
        val plain = "REACT\u0001$name\u0001$sig\u0001$emoji"
        val svc = service
        val conv = target.conversation
        if (conv != null) {
            // DM reaction: sealed to the DM peer only. It must
            // never travel the group channel — the old code
            // broadcast the partner's number and a hash of the
            // DM body to the whole room.
            if (svc != null && svc.amHost() && svc.getServer() != null) {
                svc.sendHostDm(conv, msgId, plain)
            } else if (svc != null && svc.getNode() != null) {
                svc.getNode()?.sendPrivatePlain(conv, msgId, plain)
            }
            return
        }
        if (svc != null && svc.amHost() && svc.getServer() != null) {
            try {
                val k = keyHolder?.get()
                // Sealed group reaction: no sender tag on the wire.
                val (cipher, _) = SenderKeys.encryptPlain(plain, k!!)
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
        val active = ArrayList<String>()
        synchronized(typingPeers) {
            val stale = ArrayList<String>()
            for ((k, v) in typingPeers) {
                if (now - v > TYPING_TTL_MS) stale.add(k) else active.add(k)
            }
            for (s in stale) typingPeers.remove(s)
        }
        if (active.isEmpty()) { typingBar.text = lastStatusText; return }
        typingBar.text = when {
            active.size == 1 -> "✏️ ${Ghost.display(active[0])} is typing…"
            active.size == 2 -> "✏️ ${Ghost.display(active[0])} and ${Ghost.display(active[1])} are typing…"
            else -> "✏️ ${Ghost.display(active[0])}, ${Ghost.display(active[1])} +${active.size - 2} are typing…"
        }
    }

    // ── Connection stability ──────────────────────────────────────
    // The header dot is gone: status shows as text under the
    // title (typingBar), like the mockup. The dot colour logic
    // is kept only for the menu status line colour.

    private fun checkStability() {
        val svc = service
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
        // No read receipts for DMs: a READ names its reader, and
        // for a sealed DM the reader IS the recipient — sending
        // one would tell the host exactly who received it. (The
        // host sees the READ line itself, so not forwarding it
        // server-side would not help; the only fix is not to
        // send it.) Group messages still send receipts.
        if (m.conversation != null) return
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
                try { service?.stopAll(cancelAlarms = true) } catch (_: Exception) {}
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
            if (tag.reactionSignature.isNotEmpty()) {
                reactionRows.remove(tag.reactionSignature)
                reactions.remove(tag.reactionSignature)
            }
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
        // Sweep by each message's OWN ttl, regardless of my
        // disappearing-messages setting: turning my setting off
        // must not keep other people's expired messages stored.

        val now = System.currentTimeMillis()
        for (line in replica.snapshot()) {
            try {
                val p = Protocol.unpack(line)
                if (p.size < 2) continue
                // Sealed DM lines expire the same way: open the
                // blob and read the TTL out of its plaintext, so
                // a disappearing DM is deleted from storage too.
                val msgId: String?
                val plain: String
                if (p[0] == Protocol.DM) {
                    if (p.size < 4 || !Protocol.isSealedHint(p[2])) continue
                    msgId = p[1]
                    val peer = IdentityKeys.findSealedPeer(p[2], msgId)
                        ?: continue
                    plain = IdentityKeys.decryptSealed(peer, msgId, p[3], "DM")
                        ?: continue
                } else if (p[0] == Protocol.MSG) {
                    msgId = if (p.size >= 3) p[1] else null
                    val cipher = if (p.size >= 3) p[2] else p[1]
                    val tag = if (p.size >= 4) p[3] else null
                    // Expiry only needs the plaintext; even a
                    // group-key-opened line is swept by its ttl.
                    plain = decryptAuth(cipher, tag).plain
                } else continue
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
        isHost -> 0xFF1877F2.toInt()
        isBackup -> 0xFF2A5DB0.toInt()
        else -> 0xFF8B98A5.toInt()
    }

    // ── Relay Map ───────────────────────────────────────────────────
    // Network-topology map: host at the centre, members around
    // it. No location is used or shown. The roster puts the host
    // first, so names[0] is the host when connected.

    private fun openRelayMap() {
        val my = name ?: ""
        val names = lastKnownNames
        val host = if (isHost) my else names?.firstOrNull() ?: my
        val members: ArrayList<String> = if (names == null) {
            arrayListOf(my)
        } else {
            ArrayList(names.filter { it != host })
        }
        val intent = Intent(this, RelayMapActivity::class.java)
        intent.putExtra(RelayMapActivity.EXTRA_MY_NAME, my)
        intent.putExtra(RelayMapActivity.EXTRA_IS_HOST, isHost)
        intent.putExtra(RelayMapActivity.EXTRA_HOST_NAME, host)
        intent.putStringArrayListExtra(
            RelayMapActivity.EXTRA_MEMBERS, members)
        intent.putExtra(RelayMapActivity.EXTRA_BACKUPS,
            lastRosterBackups)
        intent.putExtra(RelayMapActivity.EXTRA_CLIENTS,
            lastRosterClients)
        // Cities: service map + anything heard directly + my own.
        val allCities = HashMap<String, String>(
            service?.getCities() ?: emptyMap())
        allCities.putAll(cityByName)
        if (myCity != null && my.isNotEmpty()) allCities[my] = myCity!!
        val cityLines = ArrayList<String>()
        for ((n, c) in allCities) cityLines.add("$n|$c")
        intent.putStringArrayListExtra(
            RelayMapActivity.EXTRA_CITIES, cityLines)
        startActivity(intent)
    }

    // ── Backup ──────────────────────────────────────────────────────
    // Backup is automatic: every phone is backup-ready and the
    // earliest-joined (longest-connected) backup takes over when
    // the host dies. This is just the visible switch for it.

    private fun updateBackupUi() {
        val ss = SessionStore(this)
        if (isHost) {
            backupStatusText.text = "You are the host"
            backupToggleBtn.visibility = View.GONE
            return
        }
        backupToggleBtn.visibility = View.VISIBLE
        val enabled = ss.isBackupEnabled()
        val rank = service?.getNode()?.getBackupRank() ?: -1
        val sb = StringBuilder()
        if (enabled) {
            sb.append("Backup: ON — this phone will take over " +
                "if the host dies")
            // Rank is 0-based: 0 is first in line.
            if (rank >= 0) sb.append("\nYou're #${rank + 1} " +
                "in line to take over")
        } else {
            sb.append("Backup: OFF — this phone will not take over")
        }
        sb.append("\nLongest-connected phone takes over automatically.")
        backupStatusText.text = sb.toString()
        backupToggleBtn.text =
            if (enabled) "Turn backup off" else "Turn backup on"
    }

    private fun toggleBackup() {
        if (isHost) return
        val ss = SessionStore(this)
        val next = !ss.isBackupEnabled()
        ss.setBackupEnabled(next)
        updateBackupUi()
        val svc = service
        if (svc != null && !svc.amHost()) {
            // Take effect now: re-join as a client with the new
            // preference. Tor is already up, so this just swaps
            // the node — no full reconnect.
            svc.rejoinAsClient()
            Toast.makeText(this,
                if (next) "Backup on — you'll take over if the host dies"
                else "Backup off", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, "Takes effect when you reconnect",
                Toast.LENGTH_SHORT).show()
        }
    }

    // ── City labels (Relay Map) ───────────────────────────────────
    // Coarse "City, Country" only, host + backups only. Regular
    // members never resolve or share a city. Lat/lon are never
    // stored or sent — CityLabel only returns the city text.

    private fun onCityReceived(who: String, city: String) {
        if (city.isEmpty()) cityByName.remove(who)
        else CityLabel.sanitize(city)?.let { cityByName[who] = it }
        runOnUiThread { updateCityUi() }
    }

    private fun maybeAnnounceCity() {
        if (!SessionStore(this).isCitySharingEnabled()) return
        val svc = service ?: return
        if (!isHost && !isBackup && svc.isEffectiveBackup() != true) return
        if (myCity != null) {
            svc.announceMyCity(myCity!!)
            updateCityUi()
            return
        }
        if (cityResolveStarted) return
        cityResolveStarted = true
        if (checkSelfPermission(
                android.Manifest.permission.ACCESS_COARSE_LOCATION)
            != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                arrayOf(android.Manifest.permission.ACCESS_COARSE_LOCATION),
                REQ_CITY)
            return
        }
        CityLabel.resolve(this) { city ->
            runOnUiThread {
                if (city != null) {
                    myCity = city
                    service?.announceMyCity(city)
                } else {
                    // No fix this time: clear the flag so a later
                    // attempt can retry instead of being stuck
                    // on "finding your city…" forever.
                    cityResolveStarted = false
                }
                updateCityUi()
            }
        }
    }

    private fun updateCityUi() {
        val sharing = SessionStore(this).isCitySharingEnabled()
        val eligible = isHost || isBackup ||
            service?.isEffectiveBackup() == true
        cityToggleBtn.text =
            if (sharing) "Turn location sharing off"
            else "Turn location sharing on"
        cityStatusText.text = when {
            !sharing -> "Location sharing: OFF — your city is not shared"
            myCity != null -> "Your city: $myCity — shown on Relay " +
                "Map (host + backups only)"
            !eligible -> "Location sharing: ON, but only host + " +
                "backups share a city — you are a member"
            else -> "Location sharing: ON — finding your city…"
        }
    }

    // Screenshots: FLAG_SECURE blocks screenshots and screen
    // recording. Default OFF (screenshots allowed) because Dylon
    // sends screenshots to Muse; turn it on in the menu when
    // privacy matters more. Applies immediately, and on every
    // launch (see applyScreenshotBlock in onCreate). While an
    // app-lock PIN is set, FLAG_SECURE is forced on regardless
    // of the toggle — otherwise the Recents thumbnail would
    // show chat content while the app sits locked.
    private fun applyScreenshotBlockOnLaunch() {
        if (SessionStore(this).isScreenshotBlockEnabled() ||
            AppLock.isPinSet(this)) {
            window.setFlags(
                android.view.WindowManager.LayoutParams.FLAG_SECURE,
                android.view.WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    private fun applyScreenshotBlock() {
        val ss = SessionStore(this)
        val pinSet = AppLock.isPinSet(this)
        val blocked = ss.isScreenshotBlockEnabled() || pinSet
        if (blocked) {
            window.setFlags(
                android.view.WindowManager.LayoutParams.FLAG_SECURE,
                android.view.WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(
                android.view.WindowManager.LayoutParams.FLAG_SECURE)
        }
        if (::screenshotStatusText.isInitialized) {
            screenshotStatusText.text = when {
                pinSet -> "Screenshots: BLOCKED while app lock is on"
                blocked ->
                    "Screenshots: BLOCKED — no screenshots or recording"
                else -> "Screenshots: allowed"
            }
            screenshotToggleBtn.text =
                if (ss.isScreenshotBlockEnabled())
                    "Allow screenshots" else "Block screenshots"
        }
    }

    private fun toggleScreenshotBlock() {
        val ss = SessionStore(this)
        val next = !ss.isScreenshotBlockEnabled()
        ss.setScreenshotBlockEnabled(next)
        applyScreenshotBlock()
        Toast.makeText(this, if (next)
            "Screenshots blocked — turn it off in the menu to send a screenshot"
        else "Screenshots allowed", Toast.LENGTH_SHORT).show()
    }

    private fun toggleCitySharing() {
        val ss = SessionStore(this)
        val next = !ss.isCitySharingEnabled()
        ss.setCitySharingEnabled(next)
        if (!next) {
            service?.clearMyCity()
            name?.let { cityByName.remove(it) }
            myCity = null
            cityResolveStarted = false
            Toast.makeText(this, "Location sharing off — your city " +
                "is no longer shown", Toast.LENGTH_SHORT).show()
        } else {
            cityResolveStarted = false
            maybeAnnounceCity()
        }
        updateCityUi()
    }

    private fun updateCoverTrafficUi() {
        val ss = SessionStore(this)
        val enabled = ss.isCoverTrafficEnabled()
        coverTrafficStatusText.text = if (enabled)
            "Cover traffic: ON — dummy frames are sent every " +
            "~10 seconds so real messages blend in with silence"
        else
            "Cover traffic: OFF — no dummy frames are sent"
        coverTrafficToggleBtn.text =
            if (enabled) "Turn cover traffic off"
            else "Turn cover traffic on"
    }

    private fun toggleCoverTraffic() {
        val ss = SessionStore(this)
        val next = !ss.isCoverTrafficEnabled()
        ss.setCoverTrafficEnabled(next)
        updateCoverTrafficUi()
        service?.applyCoverTrafficSetting()
        Toast.makeText(this,
            if (next) "Cover traffic on — dummy frames every ~10 seconds"
            else "Cover traffic off", Toast.LENGTH_SHORT).show()
    }

    // ── Tor bridges (hide Tor use from the network) ─────────
    // Off by default: direct Tor, exactly as before. When a
    // bridge mode is on but cannot run (transport file
    // missing, bad lines), Tor does not start at all — it
    // never silently connects direct (see TorBridges).
    // Pasted lines are stored KeyStore-wrapped, app-wide.

    private fun updateBridgesUi() {
        if (!::bridgesStatusText.isInitialized) return
        val settings = TorBridges.load(this)
        val mode = settings.mode
        val lineCount = settings.linesText.lines()
            .count { it.isNotBlank() }
        val problem = TorBridges.validate(mode,
            settings.linesText)
        val missing = TorBridges.missingBinaryName(this, mode,
            settings.linesText)
        bridgesStatusText.text = when {
            mode == TorBridges.Mode.OFF ->
                "Bridges: OFF — your network can see this " +
                    "phone is using Tor." +
                    if (lineCount > 0)
                        " $lineCount saved line(s) kept."
                    else ""
            problem != null ->
                "Bridges: ${TorBridges.modeLabel(mode)} — " +
                    "NOT connecting. $problem"
            missing != null ->
                "Bridges: ${TorBridges.modeLabel(mode)} — " +
                    "NOT connecting. The $missing transport " +
                    "file is not in the app yet, and " +
                    "MeshChat will not connect direct " +
                    "while bridges are on."
            else ->
                "Bridges: ${TorBridges.modeLabel(mode)} ON" +
                    if (lineCount > 0)
                        " — $lineCount bridge line(s) saved."
                    else " — no lines needed."
        }
        bridgesModeBtn.text =
            "Bridge mode: ${TorBridges.modeLabel(mode)}"
        bridgesLinesBtn.text = if (lineCount > 0)
            "Bridge lines ($lineCount saved)"
        else "Paste bridge lines"
    }

    private fun showBridgeModeDialog() {
        val settings = TorBridges.load(this)
        val modes = TorBridges.Mode.values()
        val labels = arrayOf(
            "Off — direct Tor (network can see Tor use)",
            "obfs4 — disguised bridge (needs lines)",
            "Snowflake — looks like a video call " +
                "(no lines needed)",
            "Custom — paste any bridge lines")
        AlertDialog.Builder(this)
            .setTitle("Bridge mode")
            .setSingleChoiceItems(labels,
                modes.indexOf(settings.mode)) { dlg, which ->
                dlg.dismiss()
                val mode = modes[which]
                if (mode != settings.mode)
                    saveBridgeSettings(mode, settings.linesText)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showBridgeLinesDialog() {
        val settings = TorBridges.load(this)
        val field = EditText(this).apply {
            hint = "obfs4 1.2.3.4:443 FINGERPRINT " +
                "cert=... iat-mode=0"
            setText(settings.linesText)
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            minLines = 4
            maxLines = 8
            gravity = Gravity.TOP
        }
        val help = TextView(this).apply {
            text = "One bridge line per line. Get fresh " +
                "lines from bridges.torproject.org or the " +
                "Telegram bot @GetBridgesBot — bridges " +
                "rotate, so old lines stop working. Lines " +
                "are stored encrypted on this phone and " +
                "never shown in logs.\n\n" +
                TorBridges.binaryStatusText(this@ChatActivity)
            textSize = 13f
        }
        val pad = dp(20f)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, dp(8f), pad, 0)
            addView(help)
            addView(field)
        }
        AlertDialog.Builder(this)
            .setTitle("Bridge lines")
            .setView(layout)
            .setPositiveButton("Save") { _, _ ->
                saveBridgeSettings(settings.mode,
                    field.text.toString())
            }
            .setNeutralButton("Clear lines") { _, _ ->
                saveBridgeSettings(settings.mode, "")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Validate, save, warn, restart. Bad lines for the
     *  chosen mode are refused with a plain-words error and
     *  nothing is saved. A missing transport file is saved
     *  anyway (dropping the file in later then just works)
     *  but warned about loudly — Tor stays off until then,
     *  it does not fall back to direct. */
    private fun saveBridgeSettings(
        mode: TorBridges.Mode, linesText: String
    ) {
        val problem = TorBridges.validate(mode, linesText)
        if (problem != null) {
            AlertDialog.Builder(this)
                .setTitle("Bridge lines not saved")
                .setMessage(problem)
                .setPositiveButton("OK", null)
                .show()
            updateBridgesUi()
            return
        }
        if (!TorBridges.save(this, mode, linesText)) {
            AlertDialog.Builder(this)
                .setTitle("Bridge lines not saved")
                .setMessage("The lines could not be stored " +
                    "encrypted, so they were not stored " +
                    "at all. Try again.")
                .setPositiveButton("OK", null)
                .show()
            updateBridgesUi()
            return
        }
        updateBridgesUi()
        val missing = TorBridges.missingBinaryName(this, mode,
            linesText)
        val restarted = service?.restartForBridgeChange()
            ?: false
        when {
            mode == TorBridges.Mode.OFF -> Toast.makeText(
                this,
                if (restarted)
                    "Bridges off — reconnecting direct"
                else "Bridges off",
                Toast.LENGTH_SHORT).show()
            missing != null -> AlertDialog.Builder(this)
                .setTitle("Bridge file missing")
                .setMessage(
                    "${TorBridges.modeLabel(mode)} is saved, " +
                    "but $missing is not in the app yet, so " +
                    "MeshChat is NOT connecting — it will " +
                    "not connect direct while bridges are " +
                    "on.\n\nAdd $missing to " +
                    "app/src/main/jniLibs/arm64-v8a/ (from " +
                    "the Tor Browser for Android arm64 APK, " +
                    "lib/arm64-v8a/) and rebuild, or turn " +
                    "bridges off.")
                .setPositiveButton("OK", null)
                .show()
            else -> Toast.makeText(this,
                if (restarted)
                    "Bridges on — reconnecting via " +
                        TorBridges.modeLabel(mode)
                else "Bridges on — applies when you connect",
                Toast.LENGTH_SHORT).show()
        }
    }

    // ── App lock (PIN + fingerprint) ────────────────────────
    // Off until a PIN is set here. The PIN itself is never
    // stored — only a salted hash, KeyStore-wrapped (see
    // AppLock). Changing or removing it needs the current
    // PIN first, even though the drawer is only reachable
    // unlocked: a borrowed unlocked phone should not be
    // able to quietly change the lock.

    private fun updateAppLockUi() {
        if (!::appLockStatusText.isInitialized) return
        val pinSet = AppLock.isPinSet(this)
        val fpAvailable = AppLock.biometricAvailable(this)
        val fpOn = AppLock.isFingerprintEnabled(this)
        appLockStatusText.text = when {
            !pinSet -> "App lock: OFF — anyone with this " +
                "phone can open MeshChat"
            fpAvailable && fpOn -> "App lock: ON — PIN or " +
                "fingerprint after 1 minute away. " +
                "Screenshots blocked while lock is on."
            fpAvailable -> "App lock: ON — PIN after " +
                "1 minute away. Screenshots blocked while " +
                "lock is on."
            else -> "App lock: ON — PIN after 1 minute " +
                "away. Screenshots blocked while lock is on."
        }
        appLockSetBtn.visibility =
            if (pinSet) View.GONE else View.VISIBLE
        appLockChangeBtn.visibility =
            if (pinSet) View.VISIBLE else View.GONE
        appLockRemoveBtn.visibility =
            if (pinSet) View.VISIBLE else View.GONE
        appLockNowBtn.visibility =
            if (pinSet) View.VISIBLE else View.GONE
        appLockFingerprintBtn.visibility =
            if (pinSet && fpAvailable) View.VISIBLE else View.GONE
        appLockFingerprintBtn.text = if (fpOn)
            "Turn fingerprint unlock off"
        else "Turn fingerprint unlock on"
    }

    private fun pinField(hint: String): EditText =
        EditText(this).apply {
            this.hint = hint
            inputType = InputType.TYPE_CLASS_NUMBER or
                InputType.TYPE_NUMBER_VARIATION_PASSWORD
            filters = arrayOf(InputFilter.LengthFilter(
                AppLock.MAX_PIN_LENGTH))
            maxLines = 1
        }

    private fun pinDialogLayout(
        vararg fields: EditText
    ): LinearLayout {
        val pad = dp(20f)
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, dp(8f), pad, 0)
            for (f in fields) addView(f)
        }
    }

    /** Verify a PIN off the UI thread (PBKDF2 is slow on
     *  purpose), then run [then] on the UI thread. */
    private fun verifyPinAsync(
        pin: String,
        then: (AppLock.VerifyResult) -> Unit
    ) {
        Thread({
            val result = AppLock.verifyPin(this, pin)
            runOnUiThread {
                if (!isFinishing && !isDestroyed) then(result)
            }
        }, "applock-verify").start()
    }

    private fun pinVerifyErrorText(
        result: AppLock.VerifyResult
    ): String = when (result) {
        AppLock.VerifyResult.LOCKED_OUT -> {
            val secs = (AppLock.lockoutRemainingMs(this) +
                999L) / 1000L
            "Too many wrong tries — wait ${secs}s"
        }
        AppLock.VerifyResult.DAMAGED ->
            "Lock data is damaged"
        else -> "Wrong PIN"
    }

    private fun showSetPinDialog() {
        val newPin = pinField("New PIN (4-8 digits)")
        val confirm = pinField("Type it again")
        AlertDialog.Builder(this)
            .setTitle("Set app lock PIN")
            .setMessage("MeshChat will ask for this PIN " +
                "when it opens, and after 1 minute in the " +
                "background. Calls can still be answered " +
                "while locked. If you forget the PIN there " +
                "is no reset — the panic wipe is the only " +
                "way back in, and it deletes everything.")
            .setView(pinDialogLayout(newPin, confirm))
            .setPositiveButton("Set PIN") { _, _ ->
                val pin = newPin.text.toString()
                when {
                    !AppLock.isValidPinFormat(pin) ->
                        Toast.makeText(this,
                            "PIN must be 4-8 digits",
                            Toast.LENGTH_SHORT).show()
                    pin != confirm.text.toString() ->
                        Toast.makeText(this,
                            "PINs don't match",
                            Toast.LENGTH_SHORT).show()
                    else -> Thread({
                        val ok = AppLock.setPin(this, pin)
                        runOnUiThread {
                            if (isFinishing || isDestroyed) {
                                return@runOnUiThread
                            }
                            if (ok) {
                                updateAppLockUi()
                                // FLAG_SECURE now forced on.
                                applyScreenshotBlock()
                                Toast.makeText(this,
                                    "App lock on",
                                    Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(this,
                                    "Could not store the PIN " +
                                        "securely — lock not set",
                                    Toast.LENGTH_LONG).show()
                            }
                        }
                    }, "applock-set").start()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showChangePinDialog() {
        val current = pinField("Current PIN")
        val newPin = pinField("New PIN (4-8 digits)")
        val confirm = pinField("Type the new PIN again")
        AlertDialog.Builder(this)
            .setTitle("Change app lock PIN")
            .setView(pinDialogLayout(current, newPin, confirm))
            .setPositiveButton("Change PIN") { _, _ ->
                val pin = newPin.text.toString()
                when {
                    !AppLock.isValidPinFormat(pin) ->
                        Toast.makeText(this,
                            "PIN must be 4-8 digits",
                            Toast.LENGTH_SHORT).show()
                    pin != confirm.text.toString() ->
                        Toast.makeText(this,
                            "New PINs don't match",
                            Toast.LENGTH_SHORT).show()
                    else -> verifyPinAsync(
                        current.text.toString()) { result ->
                        if (result != AppLock.VerifyResult.OK) {
                            Toast.makeText(this,
                                pinVerifyErrorText(result),
                                Toast.LENGTH_SHORT).show()
                        } else {
                            Thread({
                                val ok = AppLock.setPin(this, pin)
                                runOnUiThread {
                                    if (isFinishing ||
                                        isDestroyed) {
                                        return@runOnUiThread
                                    }
                                    Toast.makeText(this,
                                        if (ok) "PIN changed"
                                        else "Could not store " +
                                            "the PIN securely",
                                        Toast.LENGTH_SHORT).show()
                                    updateAppLockUi()
                                }
                            }, "applock-set").start()
                        }
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showRemovePinDialog() {
        val current = pinField("Current PIN")
        AlertDialog.Builder(this)
            .setTitle("Remove app lock PIN?")
            .setMessage("MeshChat will open without a PIN " +
                "again, and fingerprint unlock turns off.")
            .setView(pinDialogLayout(current))
            .setPositiveButton("Remove PIN") { _, _ ->
                verifyPinAsync(current.text.toString()) { result ->
                    if (result != AppLock.VerifyResult.OK) {
                        Toast.makeText(this,
                            pinVerifyErrorText(result),
                            Toast.LENGTH_SHORT).show()
                    } else {
                        AppLock.removePin(this)
                        updateAppLockUi()
                        // FLAG_SECURE back to the toggle's say.
                        applyScreenshotBlock()
                        Toast.makeText(this, "App lock off",
                            Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun toggleFingerprint() {
        val next = !AppLock.isFingerprintEnabled(this)
        AppLock.setFingerprintEnabled(this, next)
        updateAppLockUi()
        Toast.makeText(this,
            if (next) "Fingerprint unlock on"
            else "Fingerprint unlock off — PIN only",
            Toast.LENGTH_SHORT).show()
    }

    /** Panic button (Feature 5): wipe everything, then uninstall.
     *  The wipe runs first and is gone even if the user cancels
     *  the system uninstall dialog — Android will not let an app
     *  uninstall itself silently without root, so the one tap on
     *  the system confirmation is honest and unavoidable. */
    private fun showPanicConfirm() {
        AlertDialog.Builder(this)
            .setTitle("Panic — delete MeshChat?")
            .setMessage("This permanently deletes all MeshChat messages, " +
                "keys, photos, settings, saved private rooms and " +
                "invites, and Tor data on this phone, " +
                "and then uninstalls the app. It cannot be undone.\n\n" +
                "After the wipe you will also be asked whether to " +
                "delete the traces left outside the app — the project " +
                "folder, the zip in Downloads, and any MeshChat APKs.\n\n" +
                "Android will ask you to confirm the uninstall — " +
                "one tap. Your data is already wiped before that " +
                "dialog appears, so it is gone even if you cancel it.")
            .setPositiveButton("Delete everything") { _, _ ->
                PanicWipe.wipeAndUninstall(this)
            }
            .setNegativeButton("Cancel", null)
            .show()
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
        // The feed is history too: posts, comments, votes and
        // anything pending must not survive a clear.
        feedPosts.clear()
        pendingPostComments.clear()
        pendingPollVotes.clear()
        feedContainer.removeAllViews()
        feedEmptyView = null
        if (showingFeed) showFeedEmptyState()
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
                // Guard the retry by conversation: if the user
                // opened a DM meanwhile, group history must not
                // render into it.
                handler?.postDelayed({
                    if (activeConversation == null)
                        loadHistoryFromReplica()
                }, 500)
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
                if (p.size < 2) continue
                // A DM line in the history: open the sealed blob
                // (the only kind current builds write) and render
                // it into that DM's conversation. Legacy DM lines
                // are skipped — no current build writes them.
                val dmPeer: String?
                val msgId: String?
                val plain: String
                if (p[0] == Protocol.DM) {
                    if (p.size < 4 || !Protocol.isSealedHint(p[2])) continue
                    msgId = p[1]
                    dmPeer = IdentityKeys.findSealedPeer(p[2], msgId)
                        ?: continue
                    plain = IdentityKeys.decryptSealed(
                        dmPeer, msgId, p[3], "DM") ?: continue
                    // The plaintext must name the peer whose key
                    // opened it (or me, for my own sent DMs).
                    val who = Protocol.claimedSender(plain)
                    if (who != dmPeer && who != name) continue
                } else if (p[0] == Protocol.MSG) {
                    dmPeer = null
                    msgId = if (p.size >= 3) p[1] else null
                    val cipher = if (p.size >= 3) p[2] else p[1]
                    val tag = if (p.size >= 4) p[3] else null
                    val dec = decryptAuth(cipher, tag)
                    // Same rule as live traffic: only render
                    // when the key owner matches the claimed
                    // sender. Group-key-only history (old
                    // builds / pre-fix garbage) is not trusted.
                    if (dec.sender == null ||
                        dec.sender != Protocol.claimedSender(dec.plain))
                        continue
                    plain = dec.plain
                } else continue

                if (plain.startsWith("REACT\u0001")) {
                    val rp = plain.split("\u0001")
                    if (rp.size >= 4) applyReaction(rp[1], rp[2], rp[3])
                    continue
                }

                // Posts feed: posts, comments and un-likes live in
                // the feed, not in the chat bubbles.
                if (plain.startsWith("POST\u0001")) {
                    val pp = plain.split("\u0001")
                    // Photo fields pp[5]/pp[6] must survive the
                    // reload, or photo posts come back text-only.
                    if (pp.size >= 5) addPost(pp[2], pp[1],
                        pp[3].toLongOrNull() ?: 0L, pp[4],
                        pp.getOrNull(5)?.takeIf { it.isNotEmpty() },
                        pp.getOrNull(6)?.takeIf {
                            it.isNotEmpty() && it.length <= 4_000_000 })
                    continue
                }
                if (plain.startsWith("COMMENT\u0001")) {
                    val pp = plain.split("\u0001")
                    if (pp.size >= 6) addPostComment(pp[4], pp[1],
                        pp[3].toLongOrNull() ?: 0L, pp[5], pp[2])
                    continue
                }
                if (plain.startsWith("POLL\u0001")) {
                    val pp = plain.split("\u0001")
                    if (pp.size >= 2) {
                        val f = pp[1].split("\u0002")
                        if (f.size >= 6) addPoll(f[1], f[0],
                            f[2].toLongOrNull() ?: 0L, f[3], f[4], f[5])
                    }
                    continue
                }
                if (plain.startsWith("VOTE\u0001")) {
                    val pp = plain.split("\u0001")
                    if (pp.size >= 2) {
                        val f = pp[1].split("\u0002")
                        // History votes count even after close:
                        // they were cast before it.
                        if (f.size >= 3) applyVote(f[0], f[1],
                            f[2].toIntOrNull() ?: 0, fromHistory = true)
                    }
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

                // A DM plaintext is in the same MSG format; the
                // only difference is which conversation it belongs
                // to, which comes from the sealed envelope.
                val dm = if (dmPeer != null) PeerState.ChatMessage(
                    m.sender, m.body, m.mine, m.timestampMs,
                    m.replyToSender, m.replyToBody, m.expiresAt,
                    m.imageB64, m.imageMime, dmPeer) else m

                if (dm.expiresAt > 0 && now >= dm.expiresAt) continue
                if (dmPeer != null) {
                    // DM: store in that conversation's history
                    // (deduped by signature, like the bubbles)
                    // and render it only when that DM is open.
                    // No unread bump here — these are old messages.
                    val list = dmHistories.getOrPut(dmPeer) { ArrayList() }
                    if (list.none { signatureOf(it) == signatureOf(dm) }) {
                        list.add(dm)
                    }
                    if (activeConversation == dmPeer) addBubble(dm, msgId)
                } else {
                    addBubble(dm, msgId)
                }
            } catch (_: Exception) {}
        }

        if (renderedSigs.isNotEmpty()) {
            scroller.post { scroller.fullScroll(View.FOCUS_DOWN) }
        }
    }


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

    // ── Posts feed ────────────────────────────────────────────────
    // Facebook-style: post to the group, like, comment. Posts travel
    // inside the normal encrypted MSG envelope (POST / COMMENT /
    // REACT / UNREACT plaintext), so the server stores and replays
    // them like messages — a member who joins later still sees them.

    // Facebook-style tab bar: Chat | Posts | People.
    // The menu (your number, status, settings)
    // is a view too, opened from the avatar in the header.
    private fun showTab(tab: String) {
        currentTab = tab
        showingFeed = tab == "posts"
        if (searchActive) closeSearch()
        // Tabs are Chat | Posts | People only. Live and the group
        // voice room are gone; the menu is now the slide-in
        // drawer, not a tab.
        scroller.visibility = View.GONE
        composerRow.visibility = View.GONE
        replyBar?.visibility = View.GONE
        feedView.visibility = View.GONE
        peopleView.visibility = View.GONE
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
            else -> {
                scroller.visibility = View.VISIBLE
                composerRow.visibility = View.VISIBLE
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
        // Future timestamps (clock skew / forged): a small skew
        // reads as "now", a large one shows the date instead of
        // pretending a future post just arrived.
        if (diff < -60_000) return dayFmt.format(Date(ts))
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
        trimFeed()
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

    /** Bound the feed: oldest posts (and their cards) fall
     *  out past the cap, and pending comments/votes for posts
     *  that never arrive cannot grow without limit. */
    private fun trimFeed() {
        while (feedPosts.size > FEED_MAX_POSTS) {
            val eldest = feedPosts.entries.firstOrNull() ?: break
            feedPosts.remove(eldest.key)
            eldest.value.card?.let { feedContainer.removeView(it) }
        }
        while (pendingPostComments.size > FEED_MAX_POSTS)
            pendingPostComments.remove(
                pendingPostComments.keys.first())
        while (pendingPollVotes.size > FEED_MAX_POSTS)
            pendingPollVotes.remove(pendingPollVotes.keys.first())
    }

    private fun addPostComment(postId: String, author: String, ts: Long,
                               text: String, commentId: String? = null) {
        // The wire comment id is the identity: two identical
        // comments in the same millisecond are two comments.
        val comment = FeedComment(
            commentId ?: UUID.randomUUID().toString(), author, ts, text)
        val post = feedPosts[postId]
        if (post == null) {
            val pending = pendingPostComments
                .getOrPut(postId) { ArrayList() }
            if (pending.size < FEED_MAX_COMMENTS) pending.add(comment)
            return
        }
        addCommentToPost(post, comment)
    }

    private fun addCommentToPost(post: FeedPost, c: FeedComment) {
        if (post.comments.any { it.id == c.id }) return
        if (post.comments.size >= FEED_MAX_COMMENTS) return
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
            addPostComment(post.id, me, ts, trimmed, commentId)
        } else {
            Toast.makeText(this, "Not connected — comment not sent",
                Toast.LENGTH_SHORT).show()
        }
    }

    // ── Polls (0.5.3+) ───────────────────────────────────────────

    /** A poll post arrived (or I just posted one): add it to the
     *  feed like a post, with its two options. Votes that arrived
     *  before the poll are applied now. */
    private fun addPoll(postId: String, author: String, ts: Long,
                        question: String, opt1: String, opt2: String) {
        if (feedPosts.containsKey(postId)) return
        val post = FeedPost(postId, author, ts, question,
            null, null, opt1, opt2)
        feedPosts[postId] = post
        trimFeed()
        feedEmptyView?.let { feedContainer.removeView(it) }
        feedEmptyView = null
        val card = buildPostCard(post)
        post.card = card
        feedContainer.addView(card, 0)
        pendingPostComments.remove(postId)?.forEach { c ->
            addCommentToPost(post, c)
        }
        pendingPollVotes.remove(postId)?.forEach { (voter, idx) ->
            post.pollVotes[voter] = idx
        }
        refreshPollUi(post)
    }

    /** A vote arrived (or I just voted): one vote per ghost
     *  number; voting again for the other option moves it. */
    private fun applyVote(postId: String, voter: String,
                          optionIndex: Int,
                          fromHistory: Boolean = false) {
        val post = feedPosts[postId]
        if (post == null) {
            val pending = pendingPollVotes
                .getOrPut(postId) { ArrayList() }
            if (pending.size < FEED_MAX_COMMENTS)
                pending.add(voter to optionIndex.coerceIn(0, 1))
            return
        }
        if (post.pollOpt1 == null || post.pollOpt2 == null) return
        // Live votes after the poll closes do not count.
        // History votes do: they were cast before it closed,
        // and a late joiner must see the final counts.
        if (!fromHistory && System.currentTimeMillis() >
            post.ts + POLL_DURATION_MS) return
        post.pollVotes[voter] = optionIndex.coerceIn(0, 1)
        refreshPollUi(post)
    }

    /** Re-render a poll card's option bars, counts and meta line. */
    private fun refreshPollUi(post: FeedPost) {
        val total = post.pollVotes.size
        val counts = intArrayOf(0, 0)
        post.pollVotes.values.forEach {
            if (it == 0) counts[0]++ else if (it == 1) counts[1]++
        }
        val closed = System.currentTimeMillis() >
            post.ts + POLL_DURATION_MS
        val me = name ?: ""
        for (i in 0..1) {
            val pct = if (total == 0) 0 else counts[i] * 100 / total
            val opt = if (i == 0) post.pollOpt1 else post.pollOpt2
            val mine = post.pollVotes[me] == i
            post.pollLabels.getOrNull(i)?.text =
                "${if (mine) "✓ " else ""}$opt — $pct% • ${counts[i]}"
            val row = post.pollViews.getOrNull(i)
            val fill = post.pollFills.getOrNull(i)
            row?.alpha = if (closed) 0.6f else 1f
            row?.post {
                val w = row.width * pct / 100
                fill?.layoutParams?.width = w
                fill?.requestLayout()
            }
        }
        val hoursLeft = ((post.ts + POLL_DURATION_MS -
            System.currentTimeMillis()) / 3_600_000).coerceAtLeast(0)
        post.pollMetaTv?.text = if (closed) "$total votes • Closed"
        else "$total votes • closes in ${hoursLeft}h"
    }

    /** Vote on a poll. Tapping the other option moves my vote;
     *  tapping the same one does nothing. */
    private fun sendPollVote(post: FeedPost, index: Int) {
        val me = name ?: ""
        if (System.currentTimeMillis() >
            post.ts + POLL_DURATION_MS) {
            Toast.makeText(this, "This poll is closed",
                Toast.LENGTH_SHORT).show()
            return
        }
        if (post.pollVotes[me] == index) return
        val svc = service
        if (svc != null && svc.amHost() && svc.getServer() != null) {
            val plain = "${Protocol.T_VOTE}\u0001${post.id}\u0002" +
                "$me\u0002$index"
            val voteId = UUID.randomUUID().toString()
            if (!sendFromHost(plain, voteId)) return
        } else if (svc?.getNode() != null &&
            svc.getNode()?.isFatalError() == false) {
            svc.getNode()?.sendVote(post.id, index)
        } else {
            Toast.makeText(this, "Not connected",
                Toast.LENGTH_SHORT).show()
            return
        }
        applyVote(post.id, me, index)
    }

    /** Post a poll from the composer: question + exactly 2
     *  options, travelling like a post (POLL verb). */
    private fun sendPollPost(question: String, opt1: String,
                             opt2: String) {
        val q = question.trim()
        val o1 = opt1.trim()
        val o2 = opt2.trim()
        if (q.isEmpty() || o1.isEmpty() || o2.isEmpty()) return
        val postId = UUID.randomUUID().toString()
        val ts = System.currentTimeMillis()
        val me = name ?: ""
        val svc = service
        if (svc != null && svc.amHost() && svc.getServer() != null) {
            val plain = "${Protocol.T_POLL}\u0001$me\u0002$postId\u0002" +
                "$ts\u0002${q.replace('\u0001', ' ').replace('\u0002', ' ')}" +
                "\u0002${o1.replace('\u0001', ' ').replace('\u0002', ' ')}" +
                "\u0002${o2.replace('\u0001', ' ').replace('\u0002', ' ')}"
            if (!sendFromHost(plain, postId)) {
                Toast.makeText(this, "Not connected — poll not sent",
                    Toast.LENGTH_SHORT).show()
                return
            }
        } else if (svc?.getNode() != null &&
            svc.getNode()?.isFatalError() == false) {
            svc.getNode()?.sendPoll(postId, q, o1, o2)
        } else {
            Toast.makeText(this, "Not connected — poll not sent",
                Toast.LENGTH_SHORT).show()
            return
        }
        addPoll(postId, me, ts, q, o1, o2)
        if (currentTab != "posts") showTab("posts")
    }

    /** "📊 Poll" button next to the post composer: question +
     *  two option fields. */
    private fun showPollDialog() {
        val qInput = EditText(this).apply {
            hint = "Ask a question…"
            maxLines = 2
            setPadding(dp(16f), dp(12f), dp(16f), dp(12f))
        }
        val o1Input = EditText(this).apply {
            hint = "Option 1"
            maxLines = 1
            setPadding(dp(16f), dp(12f), dp(16f), dp(12f))
        }
        val o2Input = EditText(this).apply {
            hint = "Option 2"
            maxLines = 1
            setPadding(dp(16f), dp(12f), dp(16f), dp(12f))
        }
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
            addView(qInput)
            addView(o1Input)
            addView(o2Input)
        }
        AlertDialog.Builder(this)
            .setTitle("📊 New poll")
            .setView(wrap)
            .setPositiveButton("Post poll") { _, _ ->
                sendPollPost(qInput.text.toString(),
                    o1Input.text.toString(), o2Input.text.toString())
            }
            .setNegativeButton("Cancel", null)
            .show()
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

        // Header: avatar + "ghost number #73 ✓" on line 1,
        // "@ghost73 • 2h" on line 2.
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
        // Line 1: ghost number in bold white + a small ✓ badge.
        val nameRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val nameTv = TextView(this).apply {
            text = Ghost.display(post.author)
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(0xFFFFFFFF.toInt())
        }
        val checkTv = TextView(this).apply {
            text = " ✓"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(0xFF1877F2.toInt())
        }
        nameRow.addView(nameTv)
        nameRow.addView(checkTv)
        // Line 2: "@ghost73 • 2h".
        val digits = post.author.filter { it.isDigit() }
        val handle = if (digits.length == 2) "@ghost$digits" else "@ghost"
        val timeTv = TextView(this).apply {
            text = "$handle • ${timeAgo(post.ts)}"
            textSize = 11f
            setTextColor(0xFF8B98A5.toInt())
        }
        nameCol.addView(nameRow)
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

        // Poll (0.5.3+): two option rows with a live percentage
        // bar and vote counts, plus a "N votes • closes in Xh"
        // line. The question is the post body above.
        if (post.pollOpt1 != null && post.pollOpt2 != null) {
            val opts = listOf(post.pollOpt1, post.pollOpt2)
            post.pollViews.clear()
            post.pollFills.clear()
            post.pollLabels.clear()
            for (i in 0..1) {
                val row = FrameLayout(this).apply {
                    val lp = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, dp(44f))
                    lp.bottomMargin = dp(8f)
                    layoutParams = lp
                    val bg = GradientDrawable()
                    bg.shape = GradientDrawable.RECTANGLE
                    bg.cornerRadius = dp(12f).toFloat()
                    bg.setColor(0xFF3A3B3C.toInt())
                    background = bg
                    isClickable = true
                }
                val fill = View(this).apply {
                    val fbg = GradientDrawable()
                    fbg.shape = GradientDrawable.RECTANGLE
                    fbg.cornerRadius = dp(12f).toFloat()
                    fbg.setColor(0xFF1877F2.toInt())
                    background = fbg
                    layoutParams = FrameLayout.LayoutParams(
                        0, FrameLayout.LayoutParams.MATCH_PARENT)
                }
                val label = TextView(this).apply {
                    text = opts[i]
                    textSize = 13f
                    setTextColor(0xFFFFFFFF.toInt())
                    setPadding(dp(12f), 0, dp(12f), 0)
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT)
                }
                row.addView(fill)
                row.addView(label)
                row.setOnClickListener { sendPollVote(post, i) }
                post.pollViews.add(row)
                post.pollFills.add(fill)
                post.pollLabels.add(label)
                card.addView(row)
            }
            val meta = TextView(this).apply {
                textSize = 11f
                setTextColor(0xFF8B98A5.toInt())
                setPadding(0, 0, 0, dp(4f))
            }
            post.pollMetaTv = meta
            card.addView(meta)
            refreshPollUi(post)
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
            // Non-message children (date/unread dividers, empty
            // state) hide while searching instead of floating
            // between filtered results.
            v.visibility = if (tag is RowMeta &&
                tag.searchText.contains(q)) View.VISIBLE else View.GONE
        }
    }

    // ── Reply ───────────────────────────────────────────────────────

    private fun setReplyTo(m: PeerState.ChatMessage) {
        replyTo = m
        replyWho?.text = Ghost.display(m.sender)
        val preview = if (m.isImage) "[photo]" else m.body
        replyPreview?.text = if (preview.length > 80) {
            // Never split a surrogate pair at the cut.
            var cut = 80
            if (Character.isHighSurrogate(preview[cut - 1])) cut--
            preview.substring(0, cut) + "…"
        } else preview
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
        val rsig = reactionSig(m)
        reactRow.tag = rsig
        content.addView(reactRow)
        reactionRows[rsig] = reactRow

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
            reactionSignature = reactionSig(m)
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
        if (reactions.containsKey(reactionSig(m)))
            refreshReactionRow(reactionSig(m))
        // A bubble arriving while searching obeys the filter.
        if (searchActive)
            applySearchFilter(searchInput?.text?.toString() ?: "")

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
                reactionRows.remove(reactionSig(m))
                reactions.remove(reactionSig(m))
                photoCache.remove(sig)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ── Slide-in drawer (Facebook-style) ────────────────────────
    // Slides in from the left over the chat, with a dim scrim
    // behind it. Profile at the top (your number + host/member
    // status), settings below — the same content the old menu
    // page had, just organised as a drawer.

    private fun openDrawer() {
        if (drawerOpen) return
        drawerOpen = true
        // Cancel any close animation still running: its end
        // action would hide the drawer we are reopening.
        drawerScrim.animate().cancel()
        drawerPanel.animate().cancel()
        refreshDrawerProfile()
        manualRefreshQuiet()
        updateBackupUi()
        updateCityUi()
        applyScreenshotBlock()
        updateCoverTrafficUi()
        updateBridgesUi()
        updateAppLockUi()
        drawerScrim.visibility = View.VISIBLE
        drawerScrim.alpha = 0f
        drawerScrim.animate().alpha(0.6f).setDuration(200).start()
        drawerPanel.visibility = View.VISIBLE
        // Post the slide so the panel has been measured (its
        // width is 0 while it was GONE on the first open).
        drawerPanel.post {
            drawerPanel.translationX = -drawerPanel.width.toFloat()
            drawerPanel.animate().translationX(0f).setDuration(250).start()
        }
    }

    private fun closeDrawer() {
        if (!drawerOpen) return
        drawerOpen = false
        drawerScrim.animate().alpha(0f).setDuration(200)
            .withEndAction {
                if (!drawerOpen) drawerScrim.visibility = View.GONE
            }.start()
        drawerPanel.animate().translationX(-drawerPanel.width.toFloat())
            .setDuration(250)
            .withEndAction {
                if (!drawerOpen) drawerPanel.visibility = View.GONE
            }.start()
    }

    /** Fill the drawer's profile header: your ghost number, and
     *  whether you are the host, a backup, or a member. */
    private fun refreshDrawerProfile() {
        val myName = name ?: ""
        drawerAvatar.text = Ghost.display(myName)
        drawerNameText.text = if (myName.isEmpty()) "You"
            else "You are ${Ghost.display(myName)}"
        val svc = service
        drawerStatusText.text = when {
            svc?.amHost() == true -> "Host of this room"
            svc?.isEffectiveBackup() == true ->
                "Backup — takes over if the host goes down"
            else -> "Member of this room"
        }
        refreshRoomLabels()
    }

    private fun manualRefreshQuiet() {
        if (service == null) return
        refreshOnion(); refreshPeopleSnapshot(); updateSendBtn()
    }

    // ── Back ────────────────────────────────────────────────────────

    @Deprecated("Deprecated in API 33")
    override fun onBackPressed() { handleBack() }

    private fun handleBack() {
        if (drawerOpen) { closeDrawer(); return }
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

    /** Current room name/kind in the drawer. Display name only —
     *  the internal priv-<id> group id never reaches the screen. */
    private fun refreshRoomLabels() {
        val room = PrivateRoomStore(this).getByGroupId(activeGroup)
        val label = PrivateRooms.displayNameForGroup(this, activeGroup)
        menuGroup.text = label
        menuGroupName.text = label
        drawerRoomKind.text = if (room != null)
            "Private room • invite only • encrypted over Tor"
        else "Public room • anyone with the app can join"
        inviteRoomBtn.visibility =
            if (room != null) View.VISIBLE else View.GONE
    }

    /** Switch rooms: stop this room cleanly (announce leader
     *  gone if hosting, clear replica/keys via stopAll), then
     *  show the room picker. Connecting there starts the chosen
     *  room fresh; nothing from this room carries over. */
    private fun doSwitchRoom() {
        val svc = service
        val wasHost = svc != null && svc.amHost() &&
            svc.getServer() != null
        if (wasHost) {
            try { svc?.getServer()?.announceLeaderGone(name) }
            catch (_: Exception) {}
        }
        val teardown = {
            try { service?.stopAll(cancelAlarms = true) }
            catch (_: Exception) {}
            try { stopService(Intent(this, MeshService::class.java)) }
            catch (_: Exception) {}
            startActivity(Intent(this, MainActivity::class.java).apply {
                putExtra("showRoomPicker", true)
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_NEW_TASK)
            })
            finish()
        }
        if (wasHost)
            Handler(Looper.getMainLooper()).postDelayed(teardown, 500)
        else teardown()
    }

    private fun doLeave() {
        SessionStore(this).setAutoConnect(false)
        val svc = service
        val wasHost = svc != null && svc.amHost() && svc.getServer() != null
        if (wasHost) {
            try { svc?.getServer()?.announceLeaderGone(name) }
            catch (_: Exception) {}
        }
        val teardown = {
            try { service?.stopAll(cancelAlarms = true) } catch (_: Exception) {}
            try { stopService(Intent(this, MeshService::class.java)) }
            catch (_: Exception) {}
            startActivity(Intent(this, MainActivity::class.java).apply {
                putExtra("showRoomPicker", true)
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
        // Header status line: shows under the title when nobody
        // is typing.
        lastStatusText = text
        refreshTypingBar()
    }

    // Header title, like the mockup: "Mesh" white + "Chat" blue.
    // The group name ("meshchat") is shown on the menu page
    // instead — the header is the app name, not the group.
    // A DM overrides it with the DM ghost number (see
    // switchConversation), which sets headerGroup.text directly.
    private fun setHeaderTitle() {
        val sb = SpannableStringBuilder("MeshChat")
        sb.setSpan(ForegroundColorSpan(Color.WHITE),
            0, 4, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.setSpan(ForegroundColorSpan(0xFF1877F2.toInt()),
            4, 8, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        headerGroup.text = sb
    }

    // ── Lifecycle ───────────────────────────────────────────────────

    override fun onResume() {
        super.onResume()
        // App lock: grace period expired while backgrounded —
        // cover with the lock screen before anything else.
        // While locked, do not clear notifications, do not
        // claim foreground (the service must keep notifying
        // and ringing via the lock screen), do not show the
        // ringing dialog, and do not send read receipts.
        if (AppLock.coverIfLocked(this)) return
        service?.clearChatNotifications(activeGroup)
        service?.setActivityForeground(true)
        isForeground = true
        updateSendBtn()
        // A call intent that arrived while locked (or before
        // this UI attached) is acted on now that we are
        // unlocked; it self-guards on the peer still ringing.
        val handledPendingCall = handlePendingCallIntent()
        // Fix 2: a ring may have arrived as a notification
        // while this UI was in the background — show the
        // ringing dialog on return, instead of silence.
        val svc = service
        // Capture once: the peer can clear between the null
        // check and a !! unwrap when a call ends concurrently.
        val peer = svc?.callPeer
        if (!handledPendingCall && svc != null && !svc.inCall &&
            peer != null && !svc.callOutgoing &&
            incomingCallDialog == null) {
            // The service is already ringing for the
            // notification: do not start a second ringtone.
            onIncomingCall(peer, ring = false)
        }

        for (i in 0 until messagesBox.childCount) {
            val v = messagesBox.getChildAt(i)
            val tag = v.tag
            val mid = (tag as? RowMeta)?.msgId
            if (tag is RowMeta && !tag.mine && mid != null &&
                !readSent.contains(mid)) {
                val synthetic = PeerState.ChatMessage(tag.sender, "",
                    false, tag.ts, null, null, 0L,
                    null, null, tag.conversation)
                maybeSendRead(synthetic, mid)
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

    // ── Network listeners ───────────────────────────────────────────

    private fun handleIncomingMessage(m: PeerState.ChatMessage,
                                      msgId: String? = null) {
        val conv = m.conversation
        if (conv == null) {
            // Group message. Replica already holds it; only render when the
            // group view is active. The real msgId rides along
            // so group read receipts actually send.
            if (activeConversation == null) addBubble(m, msgId)
        } else {
            // DM. Store in dmHistories for later rendering.
            dmHistories.getOrPut(conv) { ArrayList() }.add(m)
            if (activeConversation == conv) {
                addBubble(m, msgId)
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
                // New host now shares its city, like any host.
                maybeAnnounceCity()
            }
        }

        // UI listeners, registered with the service. The service's
        // own listeners fan out to these AND to notifications, so a
        // service that reconnected on its own after a swipe-kill
        // still delivers to this UI.
        svc.activityServerListener = object : MeshServer.Listener {
            override fun onMessage(m: PeerState.ChatMessage,
                                   msgId: String?) {
                runOnUiThread { handleIncomingMessage(m, msgId) }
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
            override fun onCity(name: String, city: String) {
                onCityReceived(name, city)
            }
            override fun onRoster(c: Int, mc: Int, b: Int, mb: Int) {
                lastRosterClients = c
                lastRosterBackups = b
                runOnUiThread {
                    peopleMembers.text = "$c / $mc"
                    peopleBackups.text = "$b / $mb"
                    updateBackupUi()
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
            override fun onPost(postId: String, author: String,
                              ts: Long, text: String,
                              photoMime: String?, photoB64: String?) {
                runOnUiThread {
                    addPost(postId, author, ts, text, photoMime, photoB64)
                }
            }
            override fun onPostComment(postId: String, author: String,
                                     ts: Long, text: String,
                                     commentId: String?) {
                runOnUiThread {
                    addPostComment(postId, author, ts, text, commentId)
                }
            }
            override fun onPoll(postId: String, author: String,
                                ts: Long, question: String,
                                opt1: String, opt2: String) {
                runOnUiThread {
                    addPoll(postId, author, ts, question, opt1, opt2)
                }
            }
            override fun onVote(postId: String, voter: String,
                                optionIndex: Int) {
                runOnUiThread { applyVote(postId, voter, optionIndex) }
            }
            override fun onReactionRemoved(sender: String,
                                           targetSig: String, emoji: String) {
                runOnUiThread { removeReaction(sender, targetSig, emoji) }
            }
            override fun onCallRing(from: String) { onIncomingCall(from) }
            override fun onCallAccept(from: String) { onCallAccepted(from) }
            override fun onCallDecline(from: String) { onCallDeclined(from) }
            override fun onCallEnd(from: String) { onCallEnded(from) }
            override fun onGroupKeyRotated(newKeyB64: String) {
                runOnUiThread { applyRotatedKey(newKeyB64) }
            }
        }

        svc.activityNodeListener = object : MeshNode.Listener {
            override fun onMessage(m: PeerState.ChatMessage,
                                   msgId: String?) {
                runOnUiThread { handleIncomingMessage(m, msgId) }
            }
            override fun onStatus(s: String?) {
                runOnUiThread {
                    setStatus(s ?: "")
                }
            }
            override fun onTyping(who: String) {
                runOnUiThread { showTyping(who) }
            }
            override fun onPost(postId: String, author: String,
                              ts: Long, text: String,
                              photoMime: String?, photoB64: String?) {
                runOnUiThread {
                    addPost(postId, author, ts, text, photoMime, photoB64)
                }
            }
            override fun onPostComment(postId: String, author: String,
                                     ts: Long, text: String,
                                     commentId: String?) {
                runOnUiThread {
                    addPostComment(postId, author, ts, text, commentId)
                }
            }
            override fun onPoll(postId: String, author: String,
                                ts: Long, question: String,
                                opt1: String, opt2: String) {
                runOnUiThread {
                    addPoll(postId, author, ts, question, opt1, opt2)
                }
            }
            override fun onVote(postId: String, voter: String,
                                optionIndex: Int) {
                runOnUiThread { applyVote(postId, voter, optionIndex) }
            }
            override fun onReactionRemoved(sender: String,
                                           targetSig: String, emoji: String) {
                runOnUiThread { removeReaction(sender, targetSig, emoji) }
            }
            override fun onCallRing(from: String) { onIncomingCall(from) }
            override fun onCallAccept(from: String) { onCallAccepted(from) }
            override fun onCallDecline(from: String) { onCallDeclined(from) }
            override fun onCallEnd(from: String) { onCallEnded(from) }
            override fun onClearHistory() {
                runOnUiThread {
                    // Replay begin: reset only the RENDERED
                    // group state so replay re-renders cleanly.
                    // DM histories, unread counts, deleted-sigs
                    // and the feed survive a reconnect — wiping
                    // them here lost every DM on each replay and
                    // resurrected deleted messages. In a DM view
                    // the bubbles are left untouched entirely.
                    if (activeConversation != null) return@runOnUiThread
                    messagesBox.removeAllViews()
                    pendingTicks.clear(); ackedBy.clear()
                    readBy.clear(); readSent.clear()
                    renderedSigs.clear(); failedSends.clear()
                    reactions.clear(); reactionRows.clear()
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
                lastRosterClients = c
                lastRosterBackups = b
                runOnUiThread {
                    peopleMembers.text = "$c / $mc"
                    peopleBackups.text = "$b / $mb"
                    updateBackupUi()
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
            override fun onSendFailed(msgId: String?,
                                      reason: String?) {
                runOnUiThread { handleSendFailed(msgId, reason) }
            }
            override fun onGroupKeyRotated(newKeyB64: String) {
                runOnUiThread { applyRotatedKey(newKeyB64) }
            }
            override fun onCity(name: String, city: String) {
                onCityReceived(name, city)
            }
        }

        if (isHost) {
            svc.startAsServer(name ?: "", kh, AppConfig.DEFAULT_PORT,
                svc.serviceServerListener)
        } else {
            svc.startAsClient(name ?: "", kh, peer, AppConfig.DEFAULT_PORT,
                svc.serviceNodeListener, isBackup)
        }
        // Hosts + backups share their coarse city for the Relay
        // Map; regular members share nothing. This asks for coarse
        // location permission the first time, if needed.
        maybeAnnounceCity()
        // Cities the service already heard (e.g. after a swipe-kill
        // restore): pull them into this UI's map too.
        for ((n, c) in svc.getCities()) cityByName[n] = c
        svc.getMyCity()?.let { myCity = it }

        // The service may already be live (restored on its own after
        // a swipe-kill): correct the "Connecting..." set on open with
        // its real state, and refresh the member counts.
        svc.currentStatusText()?.let { setStatus(it) }
        refreshPeopleSnapshot()
        handler?.postDelayed({ loadHistoryFromReplica() }, 200)
        // Fix 2: a call may already be live (e.g. accepted from
        // the notification before this UI attached) — show the
        // bar instead of leaving the user with no way to hang up.
        if (svc.inCall) svc.callPeer?.let { showCallBar(it) }
        handlePendingCallIntent()
    }

    /** Fix 2: the service opened us from the incoming-call
     *  notification (or its Accept action). Open the DM and
     *  show the ringing dialog — or answer straight away.
     *  Only acts while the service still has that peer ringing.
     *  While app-locked it does nothing and keeps the pending
     *  intent: the lock screen owns the call, and this runs
     *  again from onResume once unlocked. Returns true when
     *  a pending call intent was consumed. */
    private fun handlePendingCallIntent(): Boolean {
        if (AppLock.shouldLock(this)) return false
        val from = pendingCallIntentFrom ?: return false
        val svc = service ?: return false
        if (svc.callPeer != from || svc.inCall) {
            pendingCallIntentFrom = null
            pendingCallIntentAccept = false
            return false
        }
        pendingCallIntentFrom = null
        val accept = pendingCallIntentAccept
        pendingCallIntentAccept = false
        switchConversation(from)
        if (accept) {
            stopRingtone()
            acceptIncomingCall()
        } else {
            // The service is already ringing for the
            // notification: do not start a second ringtone.
            onIncomingCall(from, ring = false)
        }
        return true
    }

    private fun updateNames(names: List<String>?) {
        lastKnownNames = names
        runOnUiThread {
            rebuildMemberList(names)
            updateBackupUi()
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
            // Sealed group message (Feature 2): no sender tag.
            val (cipher, _) = SenderKeys.encryptPlain(plain, k)
            val line = Protocol.pack(Protocol.MSG, msgId, cipher)
            val srv = service?.getServer() ?: run {
                handleSendFailed(msgId, "Host not ready"); return false
            }
            srv.announceSenderKey()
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
        if (requestCode == REQ_MIC) {
            val pending = pendingAcceptFrom
            pendingAcceptFrom = null
            val outgoing = pendingOutgoingCallTarget
            pendingOutgoingCallTarget = null
            if (results.isNotEmpty() &&
                results[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                // An Accept tapped while the mic was missing
                // completes now — but only if that peer is
                // still the one ringing (they may have hung up
                // while the permission dialog was up).
                if (pending != null) {
                    val svc = service
                    if (svc != null && svc.callPeer == pending &&
                        !svc.inCall) svc.acceptCall()
                } else if (outgoing != null &&
                    activeConversation == outgoing) {
                    startCall()
                }
            } else {
                if (pending != null) service?.declineCall()
                Toast.makeText(this, "Microphone needed to call",
                    Toast.LENGTH_SHORT).show()
            }
        } else if (requestCode == REQ_CITY) {
            // Coarse location granted: resolve + share my city now.
            // Denied: stay silent — no city is shared, and the
            // menu toggle can try again later.
            cityResolveStarted = false
            if (results.isNotEmpty() &&
                results[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                maybeAnnounceCity()
            } else {
                updateCityUi()
            }
        }
    }

    // ── Private calls (DM, over Tor) ────────────────────────────
    // Ring one ghost from a DM. The other phone gets a ringing
    // dialog; when they accept, both phones open the mic and the
    // audio frames go straight to each other (routed by the host,
    // never broadcast to the room). Fix 3: audio is encrypted
    // with the ECDH identity key shared with the other ghost
    // (same derivation as private DM text) — the host routing
    // it cannot hear it. Only when the other phone's identity
    // key is genuinely not known yet does it fall back to the
    // sender epoch key (which the host could hear); once the
    // key is known, a frame that does not open under ECDH is
    // dropped, never retried under the epoch key.
    private var incomingCallFrom: String? = null
    /** Accept tapped while the mic permission was missing:
     *  the peer to accept once it is granted. */
    private var pendingAcceptFrom: String? = null
    /** Outgoing call target captured when the mic permission
     *  was requested, so granting it later cannot ring whoever
     *  happens to be open then. */
    private var pendingOutgoingCallTarget: String? = null
    /** Set when the 30 s ring timeout ended the call, so
     *  onCallEnded does not toast "Call ended" on top of the
     *  timeout's own "No answer" / "Missed call". */
    private var callEndedByTimeout = false
    private var outgoingCallDialog: AlertDialog? = null
    private var incomingCallDialog: AlertDialog? = null
    private var ringtone: android.media.Ringtone? = null
    private var callStartMs: Long = 0L
    /** Fix 1: 30 s ring timeout, armed on every ring. Counts
     *  from when the service started the ring, so opening the
     *  app late (notification) does not restart the clock. */
    private val callTimeoutRunnable = Runnable { onCallRingTimeout() }
    /** Fix 2: peer carried in by the incoming-call
     *  notification, acted on once the service is connected. */
    private var pendingCallIntentFrom: String? = null
    private var pendingCallIntentAccept: Boolean = false
    private val callTimerHandler = Handler(Looper.getMainLooper())
    private val callTimerRunnable = object : Runnable {
        override fun run() {
            val svc = service
            if (svc?.inCall == true) {
                val secs = (System.currentTimeMillis() - callStartMs) / 1000
                callTimerText.text = "%02d:%02d".format(secs / 60, secs % 60)
                callTimerHandler.postDelayed(this, 1000)
            }
        }
    }

    /** Accept the ringing call, asking for the microphone
     *  first when it is not granted yet (the outgoing path
     *  already does this; the Accept path did not). */
    private fun acceptIncomingCall() {
        callEndedByTimeout = false
        val svc = service ?: return
        if (checkSelfPermission(
                android.Manifest.permission.RECORD_AUDIO)
            != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            pendingAcceptFrom = incomingCallFrom ?: svc.callPeer
            requestPermissions(
                arrayOf(android.Manifest.permission.RECORD_AUDIO),
                REQ_MIC)
            return
        }
        svc.acceptCall()
    }

    private fun startCall() {
        val target = activeConversation ?: return
        val svc = service ?: return
        callEndedByTimeout = false
        if (svc.inCall || svc.callPeer != null) return
        if (checkSelfPermission(
                android.Manifest.permission.RECORD_AUDIO)
            != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            pendingOutgoingCallTarget = target
            requestPermissions(
                arrayOf(android.Manifest.permission.RECORD_AUDIO),
                REQ_MIC)
            return
        }
        // Sealed rings need the peer's identity key first;
        // when it is not known yet, no ring goes out — say
        // so instead of showing a ringing dialog for a call
        // that never started.
        if (!svc.startCall(target)) {
            Toast.makeText(this,
                "Waiting for their key — try again in a moment",
                Toast.LENGTH_SHORT).show()
            return
        }
        if (isFinishing || isDestroyed) return
        armCallTimeout()
        outgoingCallDialog = AlertDialog.Builder(this)
            .setTitle("Calling ${Ghost.display(target)}…")
            .setMessage("Ringing over Tor — this can take a few seconds.")
            .setNegativeButton("Cancel") { _, _ -> endCall() }
            .setOnCancelListener { endCall() }
            .show()
    }

    /** Fix 1: arm the 30 s ring timeout, counting from when the
     *  service started the ring (not from when this dialog
     *  opened, so a late open does not buy extra time). */
    private fun armCallTimeout() {
        callTimerHandler.removeCallbacks(callTimeoutRunnable)
        val elapsed = service?.callRingElapsedMs() ?: 0L
        val delay = (CALL_RING_TIMEOUT_MS - elapsed)
            .coerceAtLeast(0L)
        callTimerHandler.postDelayed(callTimeoutRunnable, delay)
    }

    private fun disarmCallTimeout() {
        callTimerHandler.removeCallbacks(callTimeoutRunnable)
    }

    /** Fix 1: 30 s with no answer. Outgoing: hang up and say
     *  "No answer" (also covers the offline target, whose ring
     *  the host drops silently). Incoming: auto-decline and
     *  say "Missed call". If the service already ended it,
     *  just clear any stale ringing dialog. */
    private fun onCallRingTimeout() {
        val svc = service
        if (svc == null || svc.inCall) return
        val peer = svc.callPeer
        if (peer == null) {
            incomingCallDialog?.dismiss()
            incomingCallDialog = null
            incomingCallFrom = null
            stopRingtone()
            return
        }
        // The timeout is ending this call: remember it, so a
        // "Call ended" arriving just after does not toast too.
        callEndedByTimeout = true
        if (svc.callOutgoing) {
            endCall()
            if (!AppLock.shouldLock(this)) {
                Toast.makeText(this, "No answer",
                    Toast.LENGTH_SHORT).show()
            }
        } else {
            incomingCallFrom = null
            stopRingtone()
            incomingCallDialog?.dismiss()
            incomingCallDialog = null
            svc.declineCall()
            if (!AppLock.shouldLock(this)) {
                Toast.makeText(this,
                    "Missed call from ${Ghost.display(peer)}",
                    Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun endCall() {
        disarmCallTimeout()
        outgoingCallDialog?.dismiss()
        outgoingCallDialog = null
        incomingCallDialog?.dismiss()
        incomingCallDialog = null
        stopRingtone()
        service?.endCall()
        hideCallBar()
    }

    private fun toggleCallMute() {
        val svc = service ?: return
        val muted = !svc.isCallMuted()
        svc.setCallMuted(muted)
        callMuteBtn.text = if (muted) "🔊 Unmute" else "🔇 Mute"
    }

    private fun showCallBar(peer: String) {
        // Called from both the accept callback and the
        // already-in-a-call check: showing it twice would reset
        // the timer and double-post the tick.
        if (callBar.visibility == View.VISIBLE) return
        callPeerText.text = "In call with ${Ghost.display(peer)}"
        callTimerText.text = "00:00"
        callStartMs = System.currentTimeMillis()
        callMuteBtn.text = "🔇 Mute"
        callBar.visibility = View.VISIBLE
        callTimerHandler.post(callTimerRunnable)
    }

    private fun hideCallBar() {
        callBar.visibility = View.GONE
        callTimerHandler.removeCallbacks(callTimerRunnable)
    }

    private fun startRingtone() {
        try {
            stopRingtone()
            val uri = android.media.RingtoneManager.getDefaultUri(
                android.media.RingtoneManager.TYPE_RINGTONE)
            ringtone = android.media.RingtoneManager.getRingtone(this, uri)
            ringtone?.play()
        } catch (_: Exception) {}
    }

    private fun stopRingtone() {
        try { ringtone?.stop() } catch (_: Exception) {}
        ringtone = null
    }

    /** Someone is ringing me: show the incoming-call dialog and
     *  ring until I answer, decline, or they hang up. `ring`
     *  is false when the service is already ringing for the
     *  notification (Fix 2) — two ringtones at once would be
     *  silly, and the service stops its own on answer/decline. */
    fun onIncomingCall(from: String, ring: Boolean = true) {
        // App lock: the lock screen owns ringing while
        // locked. Hand the ring to the service notification
        // path (full-screen intent into LockActivity) instead
        // of showing a dialog behind/over the lock.
        if (AppLock.shouldLock(this)) {
            service?.notifyIncomingCallWhileLocked(from)
            return
        }
        incomingCallFrom = from
        callEndedByTimeout = false
        if (ring) startRingtone()
        armCallTimeout()
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            // A second ring while one dialog is already up (the
            // notification path can show one, then the pending
            // intent shows another): dismiss the old one first,
            // or the two stack and the first can never be closed.
            incomingCallDialog?.dismiss()
            incomingCallDialog = null
            incomingCallDialog = AlertDialog.Builder(this)
                .setTitle("${Ghost.display(from)} is calling")
                .setMessage("Private call over Tor — only you two can hear it.")
                .setPositiveButton("Accept") { _, _ ->
                    disarmCallTimeout()
                    stopRingtone()
                    incomingCallDialog = null
                    acceptIncomingCall()
                }
                .setNegativeButton("Decline") { _, _ ->
                    disarmCallTimeout()
                    stopRingtone()
                    incomingCallDialog = null
                    incomingCallFrom = null
                    service?.declineCall()
                }
                .setOnCancelListener {
                    disarmCallTimeout()
                    stopRingtone()
                    incomingCallDialog = null
                    incomingCallFrom = null
                    service?.declineCall()
                }
                .show()
        }
    }

    /** They picked up: close the calling dialog, show the bar. */
    fun onCallAccepted(peer: String) {
        disarmCallTimeout()
        runOnUiThread {
            outgoingCallDialog?.dismiss()
            outgoingCallDialog = null
            showCallBar(peer)
        }
    }

    /** They declined, or were busy. */
    fun onCallDeclined(peer: String) {
        disarmCallTimeout()
        runOnUiThread {
            outgoingCallDialog?.dismiss()
            outgoingCallDialog = null
            hideCallBar()
            // No toast over the lock screen: the lock screen
            // shows call state itself.
            if (!AppLock.shouldLock(this)) {
                Toast.makeText(this,
                    "${Ghost.display(peer)} declined the call",
                    Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** The call ended (they hung up, or the peer went away). */
    fun onCallEnded(peer: String) {
        disarmCallTimeout()
        runOnUiThread {
            outgoingCallDialog?.dismiss()
            outgoingCallDialog = null
            incomingCallDialog?.dismiss()
            incomingCallDialog = null
            stopRingtone()
            incomingCallFrom = null
            hideCallBar()
            if (callEndedByTimeout) {
                // This call already ended locally (timeout) and
                // was toasted as "No answer" / "Missed call" —
                // do not toast "Call ended" as well.
                callEndedByTimeout = false
            } else if (!AppLock.shouldLock(this)) {
                // No toast over the lock screen either.
                Toast.makeText(this, "Call ended", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onDestroy() {
        if (Build.VERSION.SDK_INT >= 33 && backCallback != null) {
            try {
                onBackInvokedDispatcher
                    .unregisterOnBackInvokedCallback(backCallback!!)
            } catch (_: Exception) {}
            backCallback = null
        }
        handler?.removeCallbacksAndMessages(null)
        handler = null
        callTimerHandler.removeCallbacks(callTimeoutRunnable)
        callTimerHandler.removeCallbacks(callTimerRunnable)
        // Detach from the service so no callback lands on a
        // destroyed activity, and take the call UI down.
        service?.activityNodeListener = null
        service?.activityServerListener = null
        service?.onPromotedToHost = null
        incomingCallDialog?.dismiss(); incomingCallDialog = null
        outgoingCallDialog?.dismiss(); outgoingCallDialog = null
        stopRingtone()
        photoCache.evictAll()
        // Unbind whenever a bind was requested, even if the
        // connection never completed — otherwise the pending
        // bind leaks.
        try { if (bindRequested) unbindService(conn) }
        catch (_: Exception) {}
        bindRequested = false
        super.onDestroy()
    }

    companion object {
        private const val AUTO_SCROLL_THRESHOLD_PX = 120
        private const val BACK_HINT_DEBOUNCE_MS = 2000L
        private const val BACK_EXIT_WINDOW_MS = 2000L
        private const val FEED_MAX_POSTS = 200
        private const val FEED_MAX_COMMENTS = 200
        private const val EXPIRY_TICK_MS = 3000L
        private const val POLL_FAST_MS = 1000L
        private const val POLL_SLOW_MS = 10000L
        // Polls (0.5.3+): a poll closes 24h after it is posted.
        private const val POLL_DURATION_MS = 24L * 3_600_000L
        private const val GROUP_WINDOW_MS = 60000L
        private const val UNSTABLE_AGE_MS = 30000L
        private const val TYPING_TTL_MS = 3500L

        private const val BUBBLE_ENTER_MS = 200L
        private const val CHIP_POP_MS = 180L

        /** Fix 1: a ring unanswered for this long is ended
         *  (outgoing, "No answer") or auto-declined (incoming,
         *  "Missed call"). */
        private const val CALL_RING_TIMEOUT_MS = 30_000L

        private const val REQ_PHOTO = 1003
        private const val REQ_POST_PHOTO = 1006
        private const val REQ_MIC = 1004
        private const val REQ_CITY = 1007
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
        private const val COLOR_TICK_PARTIAL = 0xFF8B98A5.toInt()
        private const val COLOR_TICK_DELIVERED = 0xFF1877F2.toInt()
        private const val COLOR_TICK_FAILED = 0xFFFF5252.toInt()
        private const val COLOR_TICK_READ = 0xFF42A5F5.toInt()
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