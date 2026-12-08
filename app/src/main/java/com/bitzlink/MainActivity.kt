package com.bitzlink

import android.app.Activity
import android.app.AlertDialog
import android.content.DialogInterface
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private var session: SessionStore? = null
    private lateinit var registry: GroupRegistry

    // Ghost numbers (0.5.3): identity is just 2 digits, e.g. 73.
    // No real names, no group making — there is one shared group.
    private lateinit var numberIn: EditText
    private var welcome: TextView? = null
    private lateinit var deleteGroupBtn: Button

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        // The join screen shows no credential of any kind any more
        // (public room — no QR, no paste), but block screenshots
        // and the recent-apps preview here too.
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE)
        registry = GroupRegistry(this)

        // Public room first: any stored session from an old QR
        // group is abandoned and reset here, BEFORE the
        // auto-reconnect check below could use it.
        ensurePublicRoomSession()

        // Auto-connect only for a ghost number. A legacy stored
        // name (e.g. "dkb") must NOT auto-connect — show the number
        // screen so the user picks a number first.
        val s0 = SessionStore(this)
        if (s0.hasSession() && s0.shouldAutoConnect() &&
            Ghost.isGhostNumber(s0.getName())) {
            autoReconnect()
            return
        }

        val firstLaunch = !SessionStore(this).hasSeenChecklist()
        if (firstLaunch) SessionStore(this).setChecklistSeen(true)

        setContentView(R.layout.activity_main)

        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(
                    arrayOf("android.permission.POST_NOTIFICATIONS"), 1001)
            }
        }

        // Mic for the live voice room (asked here so joining voice
        // later doesn't stall on a permission prompt).
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
            != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                arrayOf(android.Manifest.permission.RECORD_AUDIO), 1003)
        }

        requestBatteryExemption()

        numberIn = findViewById(R.id.ghostNumberInput)
        welcome = findViewById(R.id.welcomeText)
        deleteGroupBtn = findViewById(R.id.deleteGroupBtn)

        val startBtn: Button = findViewById(R.id.startBtn)

        startBtn.setOnClickListener { onConnectClicked() }
        deleteGroupBtn.setOnClickListener { confirmDeleteGroup() }

        welcome?.setOnLongClickListener {
            showKeepAliveDialog()
            true
        }

        deleteGroupBtn.visibility =
            if (registry.getActiveGroup().isNotEmpty()) View.VISIBLE
            else View.GONE

        // Prefill from the active session, if there is one.
        val s = SessionStore(this)
        session = s
        if (Ghost.isGhostNumber(s.getName())) numberIn.setText(s.getName())
        // No backup flag is read here: backup-ready is derived at
        // Connect time from whether this phone holds the group's
        // hidden-service identity (see onConnectClicked).
    }

    /** Public room (0.5.3): one fixed group, one fixed onion, one
     *  fixed passphrase — all from PublicRoomSecrets.kt (a plain
     *  gitignored file that ships inside the zip — never a literal
     *  anywhere else in source, never on GitHub). Any stored session that isn't
     *  the public room (an old QR group, e.g. "inala", or the old
     *  random-passphrase default group) is abandoned and reset:
     *  the old group does not carry over. The group key is derived
     *  fresh from the passphrase with an EMPTY stored salt, so the
     *  legacy group-name salt is used and every phone derives the
     *  identical key. Also installs the public hidden-service
     *  identity on disk, so this phone publishes the shared onion.
     *  Returns the public-room session. */
    private fun ensurePublicRoomSession(): SessionStore {
        val group = AppConfig.PUBLIC_GROUP
        registry.addGroup(group)
        registry.setActiveGroup(group)
        val gs = SessionStore(this, group)
        if (gs.getGroupName() != group ||
            gs.getGroupPassphrase() != PublicRoomSecrets.PUBLIC_PASSPHRASE ||
            gs.getGroupSalt().isNotEmpty()) {
            Log.i("MeshTrace", "Public room: abandoning old session " +
                "for group='${gs.getGroupName()}'")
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
        }
        TorManager.get(this).installPublicHsIdentity()
        return gs
    }

    private fun confirmDeleteGroup() {
        val active = registry.getActiveGroup()
        if (active.isEmpty()) return
        AlertDialog.Builder(this)
            .setTitle("Delete group '$active'?")
            .setMessage("Removes the group from this device, " +
                "including its message history and any onion " +
                "keys stored locally. Other devices in the " +
                "group are unaffected.")
            .setPositiveButton("Delete") { _, _ -> doDeleteGroup(active) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun doDeleteGroup(groupName: String) {
        registry.removeGroup(groupName)
        SessionStore(this, groupName).clear()
        registry.setActiveGroup("")
        Toast.makeText(this, "Deleted $groupName", Toast.LENGTH_SHORT).show()
        // Back to the number screen; the public room session is
        // recreated if there is no active group left.
        recreate()
    }

    private fun showKeepAliveDialog() {
        AlertDialog.Builder(this)
            .setTitle("Keeping MeshChat running")
            .setMessage(KEEP_ALIVE_TEXT)
            .setPositiveButton("OK", null)
            .setNeutralButton("Battery settings") { _, _ -> openBatterySettings() }
            .show()
    }

    private fun openBatterySettings() {
        try {
            startActivity(Intent(
                android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        } catch (_: Exception) {
            try {
                startActivity(Intent(android.provider.Settings.ACTION_SETTINGS))
            } catch (_: Exception) {}
        }
    }

    private fun autoReconnect() {
        val store = SessionStore(this)
        val name = store.getName()
        // Legacy names never auto-connect — the user must pick a
        // ghost number first.
        if (!Ghost.isGhostNumber(name)) {
            store.setAutoConnect(false)
            return
        }
        val isHost = store.isHost()
        val peer = store.getPeer().ifEmpty { "" }

        val svc = Intent(this, MeshService::class.java)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(svc)
        else startService(svc)

        startActivity(Intent(this, ChatActivity::class.java).apply {
            putExtra("name", name)
            putExtra("peer", peer)
            putExtra("isHost", isHost)
            putExtra("isBackup", store.isBackup())
        })
        finish()
    }

    private fun onConnectClicked() {
        val number = Ghost.normalizeNumber(numberIn.text.toString())
        if (number == null) {
            Toast.makeText(this, "Pick a 2-digit number, e.g. 73",
                Toast.LENGTH_SHORT).show()
            return
        }

        // Public room: no QR, no paste, no typed onion. The onion
        // and the passphrase come from PublicRoomSecrets.kt.
        val gs = ensurePublicRoomSession()
        val groupName = AppConfig.PUBLIC_GROUP
        val isHost = gs.isHost()
        val onion = PublicRoomSecrets.PUBLIC_ONION

        gs.setGroupName(groupName)
        // Salt stays empty on purpose: an empty stored salt falls
        // back to the legacy group-name salt, so every phone
        // derives the identical group key from the fixed
        // passphrase. Never store a random salt here — a phone
        // with a different salt would derive a different key and
        // could never talk to the room.
        gs.setGroupEstablished(true)
        gs.setAutoConnect(true)
        // Every phone is a backup: the public hidden-service
        // identity is installed on every phone (see
        // ensurePublicRoomSession), so any phone can publish the
        // shared onion and take over as host. The host itself is
        // never a backup.
        val isBackup = !isHost &&
            TorManager.get(this).hasExistingHsIdentity(groupName)
        gs.save(number, if (isHost) "" else onion, isHost, isBackup)

        val svc = Intent(this, MeshService::class.java)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(svc)
        else startService(svc)

        startActivity(Intent(this, ChatActivity::class.java).apply {
            putExtra("name", number)
            putExtra("peer", if (isHost) "" else onion)
            putExtra("isHost", isHost)
            putExtra("isBackup", isBackup)
        })
    }

    private fun requestBatteryExemption() {
        if (Build.VERSION.SDK_INT < 23) return
        try {
            val pm = getSystemService(POWER_SERVICE) as? PowerManager ?: return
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
                .setPositiveButton("Open battery settings") { _: DialogInterface?, _: Int ->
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
