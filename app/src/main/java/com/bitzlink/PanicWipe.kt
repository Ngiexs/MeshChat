package com.bitzlink

import android.app.Activity
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import java.io.File
import java.lang.ref.WeakReference

/**
 * Panic button (Feature 5): wipe everything MeshChat stored on
 * this phone — messages, keys, photos, settings, Tor data — and
 * then ask Android to uninstall the app.
 *
 * Honest limit: Android will not let an app uninstall itself
 * silently without root. The system shows its own uninstall
 * confirmation and the user must tap it. The wipe happens FIRST,
 * on a background thread, before that dialog appears — so the
 * data is gone even if the user cancels the uninstall.
 *
 * The LIVE app is stopped first (MeshService.stopAll through
 * the service instance, watchdog/restart alarms cancelled):
 * stopService() alone does not destroy a bound service, and a
 * still-running node/server would re-save session state and
 * re-render history while the traces dialog is up — the wipe
 * would resurrect itself. State is cleared synchronously in
 * stopAll, so nothing can come back during the dialog.
 *
 * Activity recreation (rotation) must not strand the flow: the
 * current activity is tracked weakly and re-noted on every
 * ChatActivity.onCreate, dialogs are only shown on a live
 * activity, and the uninstall can fire from the application
 * context if no activity survives.
 *
 * No new permissions: ACTION_DELETE needs none. Works the same
 * however the app was installed (sideloaded APK, Play, or
 * anything else) — the uninstall intent is the same.
 *
 * What is NOT wiped here: the traces on shared storage — the
 * extracted project folder (which holds the full source, including
 * PublicRoomSecrets.kt), the project zip in Downloads, and any
 * sideloaded APK. Those are handled by TracesWipe, which prompts
 * the user about them AFTER this wipe and BEFORE the uninstall
 * intent fires. The wipe still happens first and is gone even if
 * the user skips the traces step or cancels the uninstall.
 */
object PanicWipe {

    private const val TAG = "PanicWipe"

    // The latest ChatActivity, re-noted on every onCreate so a
    // rotation during the wipe/traces flow rebinds to the new
    // activity instead of showing dialogs on a destroyed one.
    private var currentActivity = WeakReference<Activity>(null)

    fun noteActivity(activity: Activity) {
        currentActivity = WeakReference(activity)
    }

    private fun liveActivity(): Activity? =
        currentActivity.get()?.takeIf {
            !it.isFinishing && !it.isDestroyed
        }

    // Fires the uninstall intent once per panic. Reset at the
    // start of every wipeAndUninstall: if the user cancels the
    // system uninstall and panics again in the same process,
    // the second panic must still fire it.
    private var uninstallFired = false

    fun wipeAndUninstall(activity: Activity) {
        uninstallFired = false
        noteActivity(activity)
        val appCtx = activity.applicationContext
        Thread({
            try {
                wipeAll(appCtx)
            } catch (e: Exception) {
                Log.w(TAG, "panic wipe failed: ${e.message}")
            }
            // Back on the main thread: ask about traces left on
            // shared storage first (project folder, zip, APKs),
            // then fire the uninstall intent. The traces step
            // never blocks the uninstall — Skip, dismiss, or a
            // failed delete all still end with the uninstall
            // firing. If the activity died meanwhile (rotation),
            // TracesWipe holds the prompt for the next activity;
            // if none ever comes, the uninstall still fires
            // from the application context.
            val act = liveActivity()
            val ui = act ?: activity
            ui.runOnUiThread {
                val chat = liveActivity() as? ChatActivity
                if (chat != null) {
                    TracesWipe.promptAndDelete(chat) {
                        fireUninstall(appCtx)
                    }
                } else {
                    fireUninstall(appCtx)
                }
            }
        }, "meshchat-panic-wipe").start()
    }

    private fun fireUninstall(appCtx: Context) {
        if (uninstallFired) return
        uninstallFired = true
        try {
            val intent = Intent(
                Intent.ACTION_DELETE,
                Uri.parse("package:" + appCtx.packageName)
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appCtx.startActivity(intent)
        } catch (e: Exception) {
            Log.w(TAG, "uninstall intent failed: ${e.message}")
        }
        try { liveActivity()?.finishAffinity() } catch (_: Exception) {}
    }

    private fun wipeAll(ctx: Context) {
        // 0. Posted notifications first, before anything else,
        //    so nothing readable survives the wipe in the shade.
        try {
            val nm = ctx.getSystemService(
                Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.cancelAll()
        } catch (_: Exception) {}

        // 1. Stop the LIVE app. stopAll clears replica, pending
        //    sends, held DMs, cities, listeners and identity
        //    synchronously, stops node/server/Tor, and cancels
        //    the watchdog/restart alarms so nothing resurrects
        //    during the traces dialog. stopService alone would
        //    not destroy the bound service.
        try {
            MeshService.instance?.stopAll(cancelAlarms = true)
        } catch (_: Exception) {}
        try { MeshService.cancelAlarms(ctx) } catch (_: Exception) {}

        // 1b. Saved private rooms: passphrases + hidden-service
        //     identities. The prefs/files wipe below would get
        //     them anyway; clear the store explicitly first so
        //     nothing can re-save a room during teardown.
        try { PrivateRoomStore(ctx).clearAll() } catch (_: Exception) {}

        // 1c. App lock: PIN hash + fingerprint setting. The
        //     prefs wipe (step 5) and master-key deletion
        //     (step 6) destroy the stored hash anyway; clear
        //     explicitly so the in-memory unlocked state and
        //     lockout counters die with the wipe too.
        try { AppLock.clearAll(ctx) } catch (_: Exception) {}

        // 1d. Bridge settings + pasted bridge lines. Same
        //     reasoning: the prefs/master-key wipe destroys
        //     them, but clear explicitly so nothing re-saves
        //     them during teardown.
        try { TorBridges.clearAll(ctx) } catch (_: Exception) {}

        // 2. Clear the session, so onDestroy / the service
        //    cannot schedule a restart or re-save anything
        //    after the wipe.
        try { SessionStore(ctx).clearSession() } catch (_: Exception) {}
        try {
            ctx.stopService(Intent(ctx, MeshService::class.java))
        } catch (_: Exception) {}
        try { TorManager.get(ctx).stop() } catch (_: Exception) {}

        // 3. In-memory keys: forget them now, not at process death.
        try { IdentityKeys.clear() } catch (_: Exception) {}
        try { SenderKeys.clear() } catch (_: Exception) {}

        // 4. Clipboard: a copied message/share text must not
        //    survive the wipe.
        try {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE)
                as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("", ""))
        } catch (_: Exception) {}

        // 5. Shared preferences: clear through the editors first
        //    (so in-memory state cannot resurrect them), then
        //    delete the files outright.
        try {
            val prefsDir = File(ctx.applicationInfo.dataDir,
                "shared_prefs")
            if (prefsDir.isDirectory) {
                for (f in prefsDir.listFiles() ?: emptyArray()) {
                    val name = f.name.removeSuffix(".xml")
                    try {
                        ctx.getSharedPreferences(name, 0)
                            .edit().clear().commit()
                    } catch (_: Exception) {}
                    try { f.delete() } catch (_: Exception) {}
                }
            }
        } catch (_: Exception) {}

        // 6. The wrapped master key in the Android KeyStore.
        try { KeyStoreHelper(ctx).deleteMasterKey() }
        catch (_: Exception) {}

        // 7. Everything under filesDir: Tor data (tor_data),
        //    hidden-service keys (tor_hs, tor_hs/<group>), torrc,
        //    and anything else the app saved there. Plus the
        //    no-backup dir and the WebView data dir (Relay Map
        //    cookies/cache/storage live in app_webview).
        deleteRecursively(ctx.filesDir)
        deleteRecursively(ctx.noBackupFilesDir)
        try {
            deleteRecursively(
                File(ctx.applicationInfo.dataDir, "app_webview"))
        } catch (_: Exception) {}

        // 8. Caches, code cache, and external dirs (app-saved
        //    photos land in getExternalFilesDir; media/OBB dirs
        //    are app-owned shared-storage folders).
        deleteRecursively(ctx.cacheDir)
        deleteRecursively(ctx.codeCacheDir)
        try {
            for (dir in ctx.getExternalFilesDirs(null)) {
                if (dir != null) deleteRecursively(dir)
            }
        } catch (_: Exception) {}
        try {
            for (dir in ctx.getExternalCacheDirs()) {
                if (dir != null) deleteRecursively(dir)
            }
        } catch (_: Exception) {}
        try {
            for (dir in ctx.getExternalMediaDirs()) {
                if (dir != null) deleteRecursively(dir)
            }
        } catch (_: Exception) {}
        try { deleteRecursively(ctx.obbDir) } catch (_: Exception) {}

        // 9. Databases, if any were created.
        try {
            for (name in ctx.databaseList()) {
                try { ctx.deleteDatabase(name) } catch (_: Exception) {}
            }
        } catch (_: Exception) {}

        // 10. The filesDir itself may have been recreated by the
        //     system in the meantime; sweep it once more.
        deleteRecursively(ctx.filesDir)
    }

    private fun deleteRecursively(file: File?) {
        if (file == null || !file.exists()) return
        try {
            if (file.isDirectory) {
                for (child in file.listFiles() ?: emptyArray()) {
                    deleteRecursively(child)
                }
            }
            file.delete()
        } catch (_: Exception) {}
    }
}
