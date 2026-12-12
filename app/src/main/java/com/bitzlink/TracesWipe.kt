package com.bitzlink

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentUris
import android.content.ContentResolver
import android.content.Intent
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import android.widget.Toast
import java.io.File

/**
 * "Delete traces?" step for the panic flow (Feature 5 follow-up).
 *
 * The in-app wipe (PanicWipe) deletes everything inside the app's
 * own directories, but the app leaves traces on shared storage:
 * the extracted project folder (which contains the full source,
 * INCLUDING PublicRoomSecrets.kt — the real group passphrase and
 * onion identity), the project zip in Downloads, and any sideloaded
 * MeshChat/Bitzlink APK in Downloads. This step finds those traces
 * and asks the user whether to delete them too, AFTER the in-app
 * wipe and BEFORE the uninstall intent fires.
 *
 * Honest Android limits (scoped storage, no root, and deliberately
 * NO MANAGE_EXTERNAL_STORAGE / All Files Access permission):
 *  - Direct File.delete() only works on files this app owns. On
 *    Android 11+ it will normally FAIL for the project folder
 *    (created by Code On The Go) and for the zip/APK (downloaded
 *    by the browser). It is still tried first because it costs
 *    nothing and works on older Android.
 *  - Downloads files: MediaStore delete. On Android 10+ deleting
 *    another app's file shows the system's own confirmation
 *    dialog — that IS the prompt for those files. On Android 13+
 *    the MediaStore query may not even see another app's Downloads
 *    files, so this step can silently find nothing; that is why
 *    the manual fallback below exists.
 *  - Project folder: Storage Access Framework folder pick
 *    (ACTION_OPEN_DOCUMENT_TREE). The user grants the folder once
 *    and the app deletes it through DocumentsContract. No new
 *    permission is needed for this.
 *  - If all else fails, the exact paths are shown so the user can
 *    delete them by hand in a file manager, with an "Open folder"
 *    button that opens the folder in the system Files app.
 *
 * The traces step NEVER blocks the uninstall: Skip, dismissing
 * the dialog, cancelling a system picker, or a failed delete all
 * still end with the uninstall intent firing (via onFinished).
 * Nothing is deleted without the user tapping "Delete all" in
 * the traces dialog — the in-app wipe itself was already
 * confirmed by the separate panic confirm dialog.
 */
object TracesWipe {

    private const val TAG = "TracesWipe"

    const val REQ_SAF_FOLDER = 1011
    const val REQ_MEDIASTORE_DELETE = 1012

    private enum class Kind { PROJECT_FOLDER, ZIP, APK }

    private data class TraceItem(
        val label: String,
        val file: File,
        val kind: Kind
    )

    // One panic flow at a time: the live session, so
    // ChatActivity.onActivityResult can route results back to it.
    private var session: Session? = null

    // A prompt waiting for a live activity (rotation destroyed
    // the old one mid-flow). Re-shown by noteActivity().
    private var pendingPrompt: ((ChatActivity) -> Unit)? = null

    /** Rebind to the current activity after recreation, and
     *  show any traces prompt that was waiting for one. Called
     *  from ChatActivity.onCreate. Without this, rotating
     *  during the traces dialog stranded the flow on a
     *  destroyed activity and the uninstall never fired. */
    fun noteActivity(activity: ChatActivity) {
        session?.activity = activity
        val pending = pendingPrompt
        if (pending != null) {
            pendingPrompt = null
            activity.runOnUiThread {
                if (!activity.isFinishing && !activity.isDestroyed)
                    pending(activity)
            }
        }
    }

    /**
     * Scan shared storage for MeshChat traces. Only items that
     * actually exist are returned — never phantom paths.
     */
    private fun scanTraces(): List<TraceItem> {
        val found = ArrayList<TraceItem>()
        val seen = HashSet<String>()
        fun add(label: String, file: File, kind: Kind) {
            // Match the real trace only: the project trace must
            // be a directory, zip/APK traces regular files. A
            // stray file named "meshchat" (or a folder named
            // meshchat.zip) is not the trace and must not be
            // offered for deletion.
            val ok = if (kind == Kind.PROJECT_FOLDER)
                file.isDirectory else file.isFile
            if (!ok) return
            val key = try { file.canonicalPath } catch (_: Exception) {
                file.absolutePath
            }
            if (!seen.add(key)) return
            found.add(TraceItem(label, file, kind))
        }

        val ext = Environment.getExternalStorageDirectory()
        // The big one: full project source, including the real
        // PublicRoomSecrets.kt (group passphrase + onion identity).
        add("Project folder — full source, incl. secrets",
            File(ext, "CodeOnTheGoProjects/meshchat"),
            Kind.PROJECT_FOLDER)

        @Suppress("DEPRECATION")
        val downloads = Environment.getExternalStoragePublicDirectory(
            Environment.DIRECTORY_DOWNLOADS)
        if (downloads.isDirectory) {
            val files = try { downloads.listFiles() } catch (_: Exception) {
                null
            } ?: emptyArray()
            for (f in files) {
                val name = f.name.lowercase()
                when {
                    name.startsWith("meshchat") && name.endsWith(".zip") ->
                        add("Project zip", f, Kind.ZIP)
                    (name.startsWith("meshchat") ||
                        name.startsWith("bitzlink")) &&
                        name.endsWith(".apk") ->
                        add("App installer (APK)", f, Kind.APK)
                }
            }
        }
        return found
    }

    /**
     * Show the "Delete traces?" dialog after the in-app wipe.
     * Calls [onFinished] exactly once when the traces step is
     * over — deleted, skipped, dismissed, or failed — so the
     * caller can then fire the uninstall intent.
     */
    fun promptAndDelete(activity: ChatActivity, onFinished: () -> Unit) {
        if (activity.isFinishing || activity.isDestroyed) {
            // No live activity to show the dialog on (rotation):
            // hold the prompt for the next activity instead of
            // crashing or silently skipping to uninstall.
            pendingPrompt = { a -> promptAndDelete(a, onFinished) }
            return
        }
        val traces = scanTraces()
        if (traces.isEmpty()) {
            onFinished()
            return
        }
        val sb = StringBuilder()
        sb.append("MeshChat also left these files outside the app. ")
        sb.append("The project folder has the full source, ")
        sb.append("including the secret keys. Delete them too?\n\n")
        for (t in traces) {
            sb.append("• ").append(t.label).append("\n  ")
                .append(t.file.absolutePath).append("\n")
        }
        sb.append("\nAndroid won't let the app delete the project ")
        sb.append("folder on its own — if you tap Delete all, it ")
        sb.append("will ask you to pick the folder once so it can ")
        sb.append("delete it.")
        var done = false
        fun finishOnce() {
            if (!done) {
                done = true
                onFinished()
            }
        }
        // The dismiss listener must not fire when a button was
        // tapped: "Delete all" dismisses the dialog too, and the
        // uninstall must wait until the deletion actually finishes
        // (the Session calls onFinished itself when it is done).
        var buttonTapped = false
        AlertDialog.Builder(activity)
            .setTitle("Delete traces too?")
            .setMessage(sb.toString())
            .setPositiveButton("Delete all") { _, _ ->
                buttonTapped = true
                session = Session(activity, traces, ::finishOnce)
                session?.startDeletion()
            }
            .setNegativeButton("Skip") { _, _ ->
                buttonTapped = true
                finishOnce()
            }
            .setOnDismissListener { if (!buttonTapped) finishOnce() }
            .show()
    }

    /**
     * Route activity results back to the live session.
     * Returns true when the result belonged to the traces flow.
     */
    fun onActivityResult(activity: ChatActivity, requestCode: Int,
                         resultCode: Int, data: Intent?): Boolean {
        val s = session ?: return false
        if (requestCode != REQ_SAF_FOLDER &&
            requestCode != REQ_MEDIASTORE_DELETE) return false
        s.activity = activity
        s.onActivityResult(requestCode, resultCode, data)
        return true
    }

    private class Session(
        // Rebindable: rotation replaces the activity mid-flow.
        var activity: ChatActivity,
        traces: List<TraceItem>,
        private val onFinished: () -> Unit
    ) {
        private val remaining = traces.toMutableList()
        private var finished = false
        private var mediaStorePromptShown = false
        private var safPromptShown = false

        fun startDeletion() {
            Thread({
                // Step (a): direct delete first. Usually fails on
                // Android 11+ for files another app created, but
                // it costs nothing and works on older Android.
                val it = remaining.iterator()
                while (it.hasNext()) {
                    val item = it.next()
                    try {
                        val ok = if (item.file.isDirectory)
                            item.file.deleteRecursively()
                        else item.file.delete()
                        if (ok && !item.file.exists()) it.remove()
                    } catch (_: Exception) {}
                }
                activity.runOnUiThread { tryMediaStoreStep() }
            }, "meshchat-traces-delete").start()
        }

        fun onActivityResult(requestCode: Int, resultCode: Int,
                             data: Intent?) {
            if (finished) return
            when (requestCode) {
                REQ_MEDIASTORE_DELETE -> {
                    // The system delete dialog was answered (or
                    // dismissed). Re-check what is actually gone,
                    // then move on to the folder step.
                    pruneGone()
                    tryMediaStoreStep()
                }
                REQ_SAF_FOLDER -> {
                    val treeUri = if (resultCode == Activity.RESULT_OK)
                        data?.data else null
                    if (treeUri == null) {
                        pruneGone()
                        finish()
                    } else {
                        // Deleting a whole project tree through
                        // DocumentsContract is slow IPC: background
                        // thread, never the UI thread.
                        Thread({
                            deleteProjectFolderViaSaf(treeUri)
                            pruneGone()
                            finish()
                        }, "meshchat-traces-saf").start()
                    }
                }
            }
        }

        private fun pruneGone() {
            val it = remaining.iterator()
            while (it.hasNext()) {
                if (!it.next().file.exists()) it.remove()
            }
        }

        // Step (b): Downloads files via MediaStore. On Android 10+
        // deleting another app's file shows the system's own
        // confirmation dialog — that IS the prompt for those files.
        // On Android 13+ the query may not see another app's
        // Downloads files at all, so this step can find nothing
        // and the leftovers fall through to the manual dialog.
        private fun tryMediaStoreStep() {
            if (finished) return
            pruneGone()
            // MediaStore.Downloads is API 29+. On API 26-28 the
            // direct delete already had its chance; fall through
            // to the folder step and the manual fallback instead
            // of crashing on a missing class.
            if (Build.VERSION.SDK_INT < 29) {
                safStep()
                return
            }
            val files = remaining.filter { it.kind != Kind.PROJECT_FOLDER }
            if (files.isEmpty()) {
                safStep()
                return
            }
            Thread({
                val uris = ArrayList<Uri>()
                for (item in files) {
                    findDownloadUri(item.file)?.let { uris.add(it) }
                }
                activity.runOnUiThread {
                    if (finished) return@runOnUiThread
                    if (uris.isEmpty()) {
                        // MediaStore cannot see these files (likely
                        // Android 13+ scoped storage). Do not loop
                        // forever — fall through to the folder step
                        // and the manual fallback.
                        safStep()
                        return@runOnUiThread
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                        !mediaStorePromptShown) {
                        mediaStorePromptShown = true
                        try {
                            val req = MediaStore.createDeleteRequest(
                                activity.contentResolver, uris)
                            activity.startIntentSenderForResult(
                                req.intentSender, REQ_MEDIASTORE_DELETE,
                                null, 0, 0, 0, null)
                            return@runOnUiThread
                        } catch (e: Exception) {
                            Log.w(TAG, "delete request failed: ${e.message}")
                        }
                    } else if (!mediaStorePromptShown) {
                        // Android 10: per-file delete; a
                        // RecoverableSecurityException carries the
                        // system's confirmation dialog. That class
                        // is API 29, so it is reached reflectively
                        // — naming it in a catch clause would crash
                        // API 26-28 when the class is resolved.
                        mediaStorePromptShown = true
                        for (uri in uris) {
                            try {
                                activity.contentResolver.delete(uri, null, null)
                            } catch (e: Exception) {
                                val sender = recoverableSender(e)
                                if (sender != null) {
                                    try {
                                        activity.startIntentSenderForResult(
                                            sender,
                                            REQ_MEDIASTORE_DELETE,
                                            null, 0, 0, 0, null)
                                        return@runOnUiThread
                                    } catch (_: Exception) {}
                                }
                            }
                        }
                    }
                    pruneGone()
                    safStep()
                }
            }, "meshchat-traces-mediastore").start()
        }

        // Step (c): the project folder via the Storage Access
        // Framework. The user picks the folder once and the app
        // deletes it through DocumentsContract. No new permission.
        private fun safStep() {
            if (finished) return
            pruneGone()
            if (remaining.none { it.kind == Kind.PROJECT_FOLDER }) {
                finish()
                return
            }
            if (safPromptShown) {
                finish()
                return
            }
            safPromptShown = true
            if (activity.isFinishing || activity.isDestroyed) {
                finish()
                return
            }
            try {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                try {
                    val initial = DocumentsContract.buildDocumentUri(
                        "com.android.externalstorage.documents",
                        "primary:CodeOnTheGoProjects")
                    intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI, initial)
                } catch (_: Exception) {}
                activity.startActivityForResult(intent, REQ_SAF_FOLDER)
            } catch (e: Exception) {
                Log.w(TAG, "SAF picker failed: ${e.message}")
                finish()
            }
        }

        private fun deleteProjectFolderViaSaf(treeUri: Uri) {
            try {
                val cr = activity.contentResolver
                // No persistable grant: the temporary picker grant
                // is enough for this delete, and a persisted grant
                // would leave the app holding access to the
                // folder after the panic.
                val treeId = DocumentsContract.getTreeDocumentId(treeUri)
                val rootUri = DocumentsContract.buildDocumentUriUsingTree(
                    treeUri, treeId)
                // The user may have picked CodeOnTheGoProjects (find
                // the "meshchat" child) or the meshchat folder itself.
                var target: Uri? = findChildUri(cr, treeUri, rootUri, "meshchat")
                if (target == null &&
                    queryDisplayName(cr, rootUri) == "meshchat") {
                    target = rootUri
                }
                // Verify before deleting: a folder merely NAMED
                // meshchat is not necessarily the project. The
                // real project contains app/ and build.gradle.kts.
                if (target != null && isProjectFolder(cr, treeUri, target)) {
                    deleteDocumentRecursive(cr, treeUri, target, 0)
                } else if (target != null) {
                    Log.w(TAG, "SAF target is not the project folder; " +
                        "not deleting")
                }
            } catch (e: Exception) {
                Log.w(TAG, "SAF delete failed: ${e.message}")
            }
        }

        private fun isProjectFolder(cr: ContentResolver, treeUri: Uri,
                                    dirUri: Uri): Boolean {
            return findChildUri(cr, treeUri, dirUri, "app") != null &&
                findChildUri(cr, treeUri, dirUri,
                    "build.gradle.kts") != null
        }

        private fun findChildUri(cr: ContentResolver, treeUri: Uri,
                                 parentUri: Uri, name: String): Uri? {
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
                treeUri, DocumentsContract.getDocumentId(parentUri))
            return try {
                cr.query(childrenUri,
                    arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                    null, null, null)?.use { c ->
                    while (c.moveToNext()) {
                        if (c.getString(1) == name) {
                            return DocumentsContract.buildDocumentUriUsingTree(
                                treeUri, c.getString(0))
                        }
                    }
                    null
                }
            } catch (_: Exception) { null }
        }

        private fun queryDisplayName(cr: ContentResolver, uri: Uri): String? {
            return try {
                cr.query(uri,
                    arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                    null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            } catch (_: Exception) { null }
        }

        private fun deleteDocumentRecursive(cr: ContentResolver,
                                            treeUri: Uri, docUri: Uri,
                                            depth: Int) {
            if (depth > 32) return
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
                treeUri, DocumentsContract.getDocumentId(docUri))
            // Collect child URIs first, THEN delete: deleting
            // while iterating a live cursor over the same
            // provider can skip entries or crash.
            val children = ArrayList<Pair<Uri, Boolean>>()
            try {
                cr.query(childrenUri,
                    arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        DocumentsContract.Document.COLUMN_MIME_TYPE),
                    null, null, null)?.use { c ->
                    while (c.moveToNext()) {
                        val childUri =
                            DocumentsContract.buildDocumentUriUsingTree(
                                treeUri, c.getString(0))
                        val isDir = c.getString(1) ==
                            DocumentsContract.Document.MIME_TYPE_DIR
                        children.add(Pair(childUri, isDir))
                    }
                }
            } catch (_: Exception) {}
            for ((childUri, isDir) in children) {
                if (isDir) {
                    deleteDocumentRecursive(cr, treeUri, childUri,
                        depth + 1)
                } else {
                    try {
                        DocumentsContract.deleteDocument(cr, childUri)
                    } catch (_: Exception) {}
                }
            }
            try { DocumentsContract.deleteDocument(cr, docUri) }
            catch (_: Exception) {}
        }

        /** The IntentSender from a RecoverableSecurityException
         *  (API 29+), via reflection so API 26-28 never resolve
         *  the class. Null for any other exception. */
        private fun recoverableSender(e: Exception): IntentSender? {
            return try {
                if (e.javaClass.name !=
                    "android.app.RecoverableSecurityException")
                    return null
                val action = e.javaClass
                    .getMethod("getUserAction").invoke(e)
                val intent = action.javaClass
                    .getMethod("getActionIntent").invoke(action)
                    as android.app.PendingIntent
                intent.intentSender
            } catch (_: Exception) { null }
        }

        private fun findDownloadUri(file: File): Uri? {
            // Caller gates this behind SDK >= 29 (Downloads
            // collection + RELATIVE_PATH are API 29).
            if (Build.VERSION.SDK_INT < 29) return null
            val uri = MediaStore.Downloads.EXTERNAL_CONTENT_URI
            return try {
                activity.contentResolver.query(uri,
                    arrayOf(MediaStore.MediaColumns._ID,
                        MediaStore.MediaColumns.RELATIVE_PATH),
                    "${MediaStore.MediaColumns.DISPLAY_NAME} = ?",
                    arrayOf(file.name), null)?.use { c ->
                    // Match by relative path + name: another
                    // meshchat.zip in a different folder is not
                    // the trace and must not be deleted.
                    while (c.moveToNext()) {
                        val rel = c.getString(1) ?: ""
                        if (rel.startsWith("Download")) {
                            return ContentUris.withAppendedId(
                                uri, c.getLong(0))
                        }
                    }
                    null
                }
            } catch (_: Exception) { null }
        }

        // Step (d): whatever is left gets shown with exact paths
        // so it can be deleted by hand, plus a button that opens
        // the folder in the system Files app. Uninstall still
        // proceeds from here, whatever the user taps.
        private fun finish() {
            if (finished) return
            finished = true
            session = null
            activity.runOnUiThread {
                pruneGone()
                if (activity.isFinishing || activity.isDestroyed) {
                    // No live activity for the manual dialog:
                    // the uninstall must still fire.
                    onFinished()
                    return@runOnUiThread
                }
                if (remaining.isEmpty()) {
                    Toast.makeText(activity, "All traces deleted",
                        Toast.LENGTH_SHORT).show()
                    onFinished()
                    return@runOnUiThread
                }
                val sb = StringBuilder()
                sb.append("Android wouldn't let the app delete these. ")
                sb.append("Open the folder and delete them by hand:\n\n")
                for (t in remaining) {
                    sb.append("• ").append(t.label).append("\n  ")
                        .append(t.file.absolutePath).append("\n")
                }
                val first = remaining.first()
                // "Open folder" must NOT dismiss this dialog: the
                // user goes to Files, deletes by hand, comes back
                // and taps "Uninstall anyway". A stock dialog button
                // dismisses on tap, so the neutral button gets a
                // custom click listener that leaves the dialog up.
                val dialog = AlertDialog.Builder(activity)
                    .setTitle("Couldn't delete these")
                    .setMessage(sb.toString())
                    .setPositiveButton("Uninstall anyway") { _, _ ->
                        onFinished()
                    }
                    .setNeutralButton("Open folder", null)
                    .setOnDismissListener { onFinished() }
                    .create()
                dialog.setOnShowListener {
                    dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
                        .setOnClickListener {
                            openFolderInFiles(first.file.parentFile
                                ?: first.file)
                        }
                }
                dialog.show()
            }
        }

        private fun openFolderInFiles(dir: File) {
            try {
                val ext = Environment.getExternalStorageDirectory()
                val rel = dir.absolutePath
                    .removePrefix(ext.absolutePath + "/")
                val docId = "primary:$rel"
                val uri = DocumentsContract.buildDocumentUri(
                    "com.android.externalstorage.documents", docId)
                activity.startActivity(Intent(Intent.ACTION_VIEW, uri))
            } catch (e: Exception) {
                Log.w(TAG, "open folder failed: ${e.message}")
                Toast.makeText(activity,
                    "Open ${dir.absolutePath} in your file manager",
                    Toast.LENGTH_LONG).show()
            }
        }
    }
}
