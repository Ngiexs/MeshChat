package com.bitzlink

import android.app.Activity
import android.app.AlertDialog
import android.content.DialogInterface
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.text.InputType
import android.util.Log
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.zxing.integration.android.IntentIntegrator

class MainActivity : Activity() {

    private var session: SessionStore? = null
    private lateinit var registry: GroupRegistry

    // Ghost numbers: identity is just 2 digits, e.g. 73. The same
    // number is used in the public room and every private room.
    private lateinit var numberIn: EditText
    private var welcome: TextView? = null
    private lateinit var roomList: LinearLayout
    private lateinit var startBtn: Button

    // Room chosen on this screen. Public room is the default and
    // its flow is unchanged; private rooms sit alongside it.
    private var selectedGroupId: String = AppConfig.PUBLIC_GROUP
    private var creatingRoom = false

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        // App lock gate: cold entry while locked goes to the
        // lock screen before the room list (or auto-reconnect
        // into chat) renders anything. Unlocking replays
        // this intent. No PIN set = no-op.
        if (AppLock.gate(this)) return
        // Screenshots: blocked when the menu toggle is on, and
        // always while an app-lock PIN is set (Recents
        // thumbnail must not show the room list while locked).
        if (SessionStore(this).isScreenshotBlockEnabled() ||
            AppLock.isPinSet(this)) {
            window.setFlags(
                android.view.WindowManager.LayoutParams.FLAG_SECURE,
                android.view.WindowManager.LayoutParams.FLAG_SECURE)
        }
        registry = GroupRegistry(this)

        // Make sure the built-in public room exists, WITHOUT
        // stealing the active-room selection from a saved private
        // room. A stored session that is neither the public room
        // nor a saved private room (an old QR group) is abandoned.
        ensurePublicRoomSession(forceActive = false)
        val active = registry.getActiveGroup()
        val activeRoom = PrivateRoomStore(this).getByGroupId(active)
        if (active != AppConfig.PUBLIC_GROUP && activeRoom == null) {
            registry.setActiveGroup(AppConfig.PUBLIC_GROUP)
        }
        selectedGroupId = registry.getActiveGroup()
            .ifEmpty { AppConfig.PUBLIC_GROUP }

        // Auto-connect only for a ghost number, and not when the
        // user explicitly came here to switch rooms. A legacy
        // stored name must NOT auto-connect.
        val showPicker =
            intent?.getBooleanExtra("showRoomPicker", false) == true
        val s0 = SessionStore(this)
        if (!showPicker && s0.hasSession() && s0.shouldAutoConnect() &&
            Ghost.isGhostNumber(s0.getName())) {
            autoReconnect()
            return
        }

        val firstLaunch = !SessionStore(this).hasSeenChecklist()
        if (firstLaunch) SessionStore(this).setChecklistSeen(true)

        setContentView(R.layout.activity_main)

        // One prompt at a time: notifications now, battery
        // guidance after that prompt is answered. Camera is only
        // asked when scanning an invite QR; mic at call time.
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                arrayOf("android.permission.POST_NOTIFICATIONS"), 1001)
        } else {
            requestBatteryExemption()
        }

        numberIn = findViewById(R.id.ghostNumberInput)
        welcome = findViewById(R.id.welcomeText)
        roomList = findViewById(R.id.roomList)
        startBtn = findViewById(R.id.startBtn)
        startBtn.setOnClickListener { onConnectClicked() }
        findViewById<Button>(R.id.createRoomBtn)
            .setOnClickListener { showCreateRoomDialog() }
        findViewById<Button>(R.id.joinInviteBtn)
            .setOnClickListener { showJoinInviteDialog() }

        welcome?.setOnLongClickListener {
            showKeepAliveDialog()
            true
        }

        // Prefill the ghost number from whichever room was last
        // used; fall back to the public session's number.
        val s = SessionStore(this)
        session = s
        val savedNumber = s.getName().takeIf {
            Ghost.isGhostNumber(it)
        } ?: SessionStore(this, AppConfig.PUBLIC_GROUP).getName()
            .takeIf { Ghost.isGhostNumber(it) }
        if (savedNumber != null) numberIn.setText(savedNumber)

        renderRoomList()
    }

    override fun onResume() {
        super.onResume()
        // Grace period expired while backgrounded: cover with
        // the lock screen before refreshing the room list.
        if (AppLock.coverIfLocked(this)) return
        if (::roomList.isInitialized && !creatingRoom) {
            // A room may have been deleted/added while away.
            if (selectedGroupId != AppConfig.PUBLIC_GROUP &&
                PrivateRoomStore(this)
                    .getByGroupId(selectedGroupId) == null) {
                selectedGroupId = AppConfig.PUBLIC_GROUP
            }
            renderRoomList()
        }
    }

    /** Public room: one fixed group, one fixed onion, one fixed
     *  passphrase — all from PublicRoomSecrets.kt. Unchanged from
     *  before private rooms, except it no longer forces itself
     *  active over a saved private room. The group key is derived
     *  with an EMPTY stored salt (legacy group-name salt), so
     *  every phone derives the identical key. Returns the
     *  public-room session. */
    private fun ensurePublicRoomSession(
        forceActive: Boolean
    ): SessionStore {
        val group = AppConfig.PUBLIC_GROUP
        registry.addGroup(group)
        if (forceActive || registry.getActiveGroup().isEmpty()) {
            registry.setActiveGroup(group)
        }
        val gs = SessionStore(this, group)
        if (gs.getGroupName() != group ||
            gs.getGroupPassphrase() != PublicRoomSecrets.PUBLIC_PASSPHRASE ||
            gs.getGroupSalt().isNotEmpty()) {
            Log.i("MeshTrace", "Public room: resetting session " +
                "for group='${gs.getGroupName()}'")
            val oldName = gs.getName()
            gs.clear()
            gs.setGroupName(group)
            gs.setGroupPassphrase(PublicRoomSecrets.PUBLIC_PASSPHRASE)
            gs.setGroupSalt("")
            gs.setGroupKey("")
            gs.setPeer(PublicRoomSecrets.PUBLIC_ONION)
            // First phone to open the room hosts it; a phone that
            // finds a host already live is demoted to client by
            // the probe in MeshService.startAsServer.
            gs.setHost(true)
            gs.setBackup(false)
            gs.setGroupEstablished(true)
            gs.setAutoConnect(false)
            if (Ghost.isGhostNumber(oldName)) gs.setName(oldName)
        }
        TorManager.get(this).installPublicHsIdentity()
        return gs
    }

    // ── Room list ───────────────────────────────────────────────

    private fun renderRoomList() {
        roomList.removeAllViews()
        roomList.addView(roomRow(
            title = "Public room",
            subtitle = "Anyone with the app can join",
            groupId = AppConfig.PUBLIC_GROUP,
            room = null))
        for (room in PrivateRoomStore(this).list()) {
            roomList.addView(roomRow(
                title = room.displayName,
                subtitle = if (room.createdByMe)
                    "Private room • you created it"
                else "Private room • invite only",
                groupId = room.groupId,
                room = room))
        }
        updateConnectButton()
    }

    private fun roomRow(
        title: String,
        subtitle: String,
        groupId: String,
        room: PrivateRoom?
    ): LinearLayout {
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val selected = selectedGroupId == groupId
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_card)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            }
            isClickable = true
            setOnClickListener {
                selectedGroupId = groupId
                renderRoomList()
            }
        }
        row.addView(TextView(this).apply {
            text = (if (selected) "● " else "○ ") + title
            textSize = 16f
            setTextColor(if (selected)
                Color.parseColor("#1877F2") else Color.WHITE)
        })
        row.addView(TextView(this).apply {
            text = subtitle
            textSize = 12f
            setTextColor(Color.parseColor("#8B98A5"))
        })
        if (room != null) {
            val actions = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
            }
            actions.addView(Button(this).apply {
                text = "Invite"
                setOnClickListener {
                    PrivateRooms.showInviteDialog(
                        this@MainActivity, room)
                }
            })
            actions.addView(Button(this).apply {
                text = "Delete"
                setOnClickListener { confirmDeleteRoom(room) }
            })
            row.addView(actions)
        }
        return row
    }

    private fun updateConnectButton() {
        startBtn.text = if (selectedGroupId == AppConfig.PUBLIC_GROUP) {
            "CONNECT TO PUBLIC ROOM"
        } else {
            val room = PrivateRoomStore(this)
                .getByGroupId(selectedGroupId)
            if (room != null) "CONNECT TO ${room.displayName.uppercase()}"
            else "CONNECT"
        }
    }

    private fun confirmDeleteRoom(room: PrivateRoom) {
        AlertDialog.Builder(this)
            .setTitle("Delete \"${room.displayName}\" from this phone?")
            .setMessage("This deletes the saved room, its key and " +
                "its hosting identity from THIS phone only. The " +
                "room still exists for everyone else. Without a " +
                "new invite you cannot get back in.")
            .setPositiveButton("Delete") { _, _ ->
                stopCurrentSession()
                val ok = PrivateRooms.deleteRoom(this, room)
                if (selectedGroupId == room.groupId) {
                    selectedGroupId = AppConfig.PUBLIC_GROUP
                }
                renderRoomList()
                Toast.makeText(this,
                    if (ok) "Room deleted from this phone"
                    else "Room deleted, but some files could not be removed",
                    Toast.LENGTH_LONG).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ── Create / join private rooms ─────────────────────────────

    private fun ghostNumberOrToast(): String? {
        val number = Ghost.normalizeNumber(numberIn.text.toString())
        if (number == null) {
            Toast.makeText(this, "Pick a 2-digit number first, " +
                "00 to 99", Toast.LENGTH_SHORT).show()
        }
        return number
    }

    private fun showCreateRoomDialog() {
        if (creatingRoom) return
        val number = ghostNumberOrToast() ?: return
        val input = EditText(this).apply {
            hint = "Room name, e.g. Family"
            inputType = InputType.TYPE_CLASS_TEXT
            maxLines = 1
        }
        AlertDialog.Builder(this)
            .setTitle("Create private room")
            .setMessage("Only people with the invite can find or " +
                "read this room. You host it first; anyone you " +
                "invite can take over hosting if you go offline.")
            .setView(input)
            .setPositiveButton("Create") { _, _ ->
                val name = PrivateRooms.cleanDisplayName(
                    input.text.toString())
                if (name == null) {
                    Toast.makeText(this,
                        "Give the room a name (up to 40 characters)",
                        Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                createPrivateRoom(name, number)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun createPrivateRoom(name: String, number: String) {
        if (creatingRoom) return
        creatingRoom = true
        // Tor is a single process: stop the current room cleanly
        // before Tor generates the new room's identity.
        stopCurrentSession()
        val roomId = PrivateRooms.newRoomId()
        val groupId = PrivateRooms.GROUP_PREFIX + roomId
        val progress = AlertDialog.Builder(this)
            .setTitle("Creating \"$name\"")
            .setMessage("Tor is making the room's hidden address…")
            .setCancelable(false)
            .create()
        progress.show()
        TorManager.get(this).generateHsIdentity(groupId,
            onProgress = { percent ->
                runOnUiThread {
                    if (!isFinishing && progress.isShowing) {
                        progress.setMessage(
                            "Tor is making the room's hidden " +
                                "address… $percent%")
                    }
                }
            },
            onDone = { identity, error ->
                runOnUiThread {
                    creatingRoom = false
                    try { progress.dismiss() } catch (_: Exception) {}
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (identity == null) {
                        // No half-created room is saved.
                        TorManager.get(this).deleteHsIdentity(groupId)
                        AlertDialog.Builder(this)
                            .setTitle("Could not create room")
                            .setMessage(error ?: "Tor failed. Try again.")
                            .setPositiveButton("OK", null)
                            .show()
                        renderRoomList()
                        return@runOnUiThread
                    }
                    val room = PrivateRoom(
                        id = roomId,
                        displayName = name,
                        onion = identity.onion,
                        passphrase = PrivateRooms.newPassphrase(),
                        saltB64 = CryptoUtils.randomSaltB64(),
                        hsSecretB64 = identity.secretB64,
                        hsPublicB64 = identity.publicB64,
                        createdByMe = true,
                        createdAtMs = System.currentTimeMillis())
                    if (!PrivateRoomStore(this).upsert(room)) {
                        TorManager.get(this).deleteHsIdentity(groupId)
                        Toast.makeText(this,
                            "Could not save the room securely",
                            Toast.LENGTH_LONG).show()
                        renderRoomList()
                        return@runOnUiThread
                    }
                    selectedGroupId = room.groupId
                    renderRoomList()
                    PrivateRooms.showInviteDialog(
                        this, room, connectLabel = "Connect now") {
                        connectToPrivateRoom(room, number,
                            hostPreferred = true)
                    }
                }
            })
    }

    private fun showJoinInviteDialog() {
        val number = ghostNumberOrToast() ?: return
        val input = EditText(this).apply {
            hint = "Paste the invite here"
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 4
            gravity = Gravity.TOP
        }
        AlertDialog.Builder(this)
            .setTitle("Join with invite")
            .setMessage("Paste the invite, or scan its QR code.")
            .setView(input)
            .setPositiveButton("Join") { _, _ ->
                joinWithInviteText(input.text.toString(), number)
            }
            .setNeutralButton("Scan QR") { _, _ ->
                startInviteScan()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun joinWithInviteText(text: String, number: String) {
        when (val result = PrivateRooms.decodeInvite(text)) {
            is PrivateRooms.InviteResult.Bad -> {
                AlertDialog.Builder(this)
                    .setTitle("That invite won't work")
                    .setMessage(result.message)
                    .setPositiveButton("OK", null)
                    .show()
            }
            is PrivateRooms.InviteResult.Ok -> {
                val existing = PrivateRoomStore(this)
                    .getById(result.room.id)
                // Keep the original created-by-me flag/timestamp
                // if this phone already had the room saved.
                val room = if (existing != null) result.room.copy(
                    createdByMe = existing.createdByMe,
                    createdAtMs = existing.createdAtMs)
                else result.room
                if (!PrivateRoomStore(this).upsert(room)) {
                    Toast.makeText(this,
                        "Could not save the room securely",
                        Toast.LENGTH_LONG).show()
                    return
                }
                selectedGroupId = room.groupId
                renderRoomList()
                connectToPrivateRoom(room, number,
                    hostPreferred = false)
            }
        }
    }

    private fun startInviteScan() {
        if (checkSelfPermission("android.permission.CAMERA") !=
            PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                arrayOf("android.permission.CAMERA"), 1002)
            return
        }
        try {
            IntentIntegrator(this)
                .setDesiredBarcodeFormats(IntentIntegrator.QR_CODE)
                .setPrompt("Scan the private room invite")
                .setBeepEnabled(false)
                .setOrientationLocked(false)
                .initiateScan()
        } catch (_: Exception) {
            Toast.makeText(this,
                "QR scanner could not start — paste the invite instead",
                Toast.LENGTH_LONG).show()
        }
    }

    @Deprecated("Activity result is how the zxing scanner returns")
    override fun onActivityResult(requestCode: Int, resultCode: Int,
                                  data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val result = try {
            IntentIntegrator.parseActivityResult(
                requestCode, resultCode, data)
        } catch (_: Exception) { null }
        val contents = result?.contents ?: return
        val number = ghostNumberOrToast() ?: return
        joinWithInviteText(contents, number)
    }

    // ── Connecting ──────────────────────────────────────────────

    /** Stop whatever room is live so no node/server/Tor identity
     *  from the old room crosses into the next one. Replica and
     *  in-memory keys are cleared by MeshService.stopAll. */
    private fun stopCurrentSession() {
        try {
            val svc = MeshService.instance
            if (svc != null && svc.amHost() &&
                svc.getServer() != null) {
                // Graceful host leave: backups rejoin in ~10 s
                // instead of waiting for host-dead detection.
                svc.getServer()?.announceLeaderGone(
                    SessionStore(this).getName())
            }
        } catch (_: Exception) {}
        try {
            MeshService.instance?.stopAll(cancelAlarms = true)
        } catch (_: Exception) {}
        try { stopService(Intent(this, MeshService::class.java)) }
        catch (_: Exception) {}
    }

    private fun openChat(number: String, peer: String,
                         isHost: Boolean, isBackup: Boolean) {
        val svc = Intent(this, MeshService::class.java)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(svc)
        else startService(svc)
        startActivity(Intent(this, ChatActivity::class.java).apply {
            putExtra("name", number)
            putExtra("peer", peer)
            putExtra("isHost", isHost)
            putExtra("isBackup", isBackup)
            // The old session was stopped before connecting, so
            // an existing ChatActivity must restart fresh rather
            // than keep showing the previous room/identity.
            putExtra("forceRestart", true)
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP)
        })
    }

    private fun connectToPrivateRoom(room: PrivateRoom,
                                     number: String,
                                     hostPreferred: Boolean?) {
        stopCurrentSession()
        val prepared = PrivateRooms.prepareSession(
            this, room, number, hostPreferred)
        if (prepared == null) {
            AlertDialog.Builder(this)
                .setTitle("Could not open \"${room.displayName}\"")
                .setMessage("The room identity could not be " +
                    "installed on this phone. Join again with " +
                    "the invite.")
                .setPositiveButton("OK", null)
                .show()
            return
        }
        session = prepared
        openChat(number,
            if (prepared.isHost()) "" else room.onion,
            prepared.isHost(), prepared.isBackup())
    }

    private fun autoReconnect() {
        val store = SessionStore(this)
        val name = store.getName()
        if (!Ghost.isGhostNumber(name)) {
            store.setAutoConnect(false)
            return
        }
        // Private room: re-install its identity before Tor starts
        // (MeshService also checks; this catches a deleted room).
        val group = store.getGroupName()
        if (PrivateRooms.isPrivateGroup(group)) {
            val room = PrivateRoomStore(this).getByGroupId(group)
            if (room == null ||
                PrivateRooms.prepareSession(
                    this, room, name, null) == null) {
                registry.setActiveGroup(AppConfig.PUBLIC_GROUP)
                SessionStore(this).setAutoConnect(false)
                recreate()
                return
            }
        }
        openChat(name, store.getPeer(), store.isHost(),
            store.isBackup())
        finish()
    }

    private fun onConnectClicked() {
        val number = ghostNumberOrToast() ?: return
        if (selectedGroupId != AppConfig.PUBLIC_GROUP) {
            val room = PrivateRoomStore(this)
                .getByGroupId(selectedGroupId)
            if (room == null) {
                selectedGroupId = AppConfig.PUBLIC_GROUP
                renderRoomList()
                Toast.makeText(this,
                    "That room is no longer saved on this phone",
                    Toast.LENGTH_LONG).show()
                return
            }
            connectToPrivateRoom(room, number, hostPreferred = null)
            return
        }

        // Public room, exactly as before: no QR, no paste, no
        // typed onion. Onion + passphrase from PublicRoomSecrets.
        stopCurrentSession()
        val gs = ensurePublicRoomSession(forceActive = true)
        val groupName = AppConfig.PUBLIC_GROUP
        val isHost = gs.isHost()
        val onion = PublicRoomSecrets.PUBLIC_ONION

        gs.setGroupName(groupName)
        // Salt stays empty on purpose: an empty stored salt falls
        // back to the legacy group-name salt, so every phone
        // derives the identical group key from the fixed
        // passphrase.
        gs.setGroupEstablished(true)
        gs.setAutoConnect(true)
        // Every phone is a backup: the public hidden-service
        // identity is installed on every phone, so any phone can
        // publish the shared onion and take over as host.
        val isBackup = !isHost &&
            TorManager.get(this).hasExistingHsIdentity(groupName)
        gs.save(number, if (isHost) "" else onion, isHost, isBackup)
        session = gs

        openChat(number, if (isHost) "" else onion, isHost, isBackup)
    }

    override fun onRequestPermissionsResult(requestCode: Int,
            permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions,
            grantResults)
        when (requestCode) {
            1001 -> requestBatteryExemption()
            1002 -> {
                if (grantResults.firstOrNull() ==
                    PackageManager.PERMISSION_GRANTED) {
                    startInviteScan()
                } else {
                    Toast.makeText(this,
                        "Camera denied — paste the invite instead",
                        Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun showKeepAliveDialog() {
        AlertDialog.Builder(this)
            .setTitle("Keeping MeshChat running")
            .setMessage(KEEP_ALIVE_TEXT)
            .setPositiveButton("OK", null)
            .setNeutralButton("Battery settings") { _, _ ->
                openBatterySettings()
            }
            .show()
    }

    private fun openBatterySettings() {
        try {
            startActivity(Intent(
                android.provider.Settings
                    .ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        } catch (_: Exception) {
            try {
                startActivity(Intent(
                    android.provider.Settings.ACTION_SETTINGS))
            } catch (_: Exception) {}
        }
    }

    private fun requestBatteryExemption() {
        if (Build.VERSION.SDK_INT < 23) return
        try {
            val pm = getSystemService(POWER_SERVICE)
                as? PowerManager ?: return
            if (pm.isIgnoringBatteryOptimizations(packageName)) return

            AlertDialog.Builder(this)
                .setTitle("Allow MeshChat to run in the background")
                .setMessage("MeshChat is a foreground service, so it " +
                    "keeps running while your screen is off.\n\n" +
                    "For reliable message delivery, set " +
                    "MeshChat to 'Don't optimize' or 'Unrestricted' " +
                    "in your phone's battery settings.\n\n" +
                    "You can also find this later by long-pressing " +
                    "the MeshChat title on this screen.")
                .setPositiveButton("Open battery settings") {
                        _: DialogInterface?, _: Int ->
                    openBatterySettings()
                }
                .setNegativeButton("Not now", null)
                .show()
        } catch (_: Exception) {}
    }

    companion object {
        private val KEEP_ALIVE_TEXT = """
            MeshChat runs as a foreground service, so it survives screen-off, memory pressure, swipe from Recents, and reboot.

            It cannot survive a Force stop from Settings.

            For reliable operation on Samsung, Xiaomi, OnePlus, Huawei and similar devices, also allow MeshChat to run in the background in your phone's battery settings.
        """.trimIndent()
    }
}
