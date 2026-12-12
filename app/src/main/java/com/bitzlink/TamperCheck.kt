package com.bitzlink

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Debug
import android.util.Base64
import android.util.Log
import java.io.File
import java.security.MessageDigest

/** Tamper / environment checks — WARNINGS ONLY, never a block.
 *
 *  A repackaged copy, a debugger, root or Frida on the phone
 *  cannot be stopped by an app check on a phone the attacker
 *  controls; these checks only notice the easy cases and tell
 *  the user. A hard block would lock Dylon out of his own
 *  debug builds, so nothing here ever refuses to run.
 *
 *  - Signature: first run stores the signing certificate's
 *    SHA-256 (trust on first use). Later runs compare; a
 *    different certificate means the APK was re-signed by
 *    someone else.
 *  - Debugger attached, root (su binary / test-keys build),
 *    Frida (its libraries mapped into this process). */
object TamperCheck {
    private const val TAG = "TamperCheck"

    /** Returns a list of warnings, empty when nothing is odd. */
    fun runChecks(ctx: Context): List<String> {
        val warnings = ArrayList<String>()
        checkSignature(ctx)?.let { warnings.add(it) }
        if (Debug.isDebuggerConnected())
            warnings.add("A debugger is attached to MeshChat")
        if (isRooted())
            warnings.add("This phone looks rooted (su found)")
        if (isFridaPresent())
            warnings.add("Frida looks present in this process")
        for (w in warnings) Log.w(TAG, w)
        return warnings
    }

    private fun checkSignature(ctx: Context): String? {
        return try {
            val pm = ctx.packageManager
            val info = if (Build.VERSION.SDK_INT >= 28) {
                pm.getPackageInfo(ctx.packageName,
                    PackageManager.GET_SIGNING_CERTIFICATES)
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(ctx.packageName,
                    PackageManager.GET_SIGNATURES)
            }
            val signers = if (Build.VERSION.SDK_INT >= 28) {
                info.signingInfo?.apkContentsSigners
            } else {
                @Suppress("DEPRECATION")
                info.signatures
            } ?: return null
            if (signers.isEmpty()) return null
            val md = MessageDigest.getInstance("SHA-256")
            val sha = Base64.encodeToString(
                md.digest(signers[0].toByteArray()), Base64.NO_WRAP)
            val session = SessionStore(ctx.applicationContext)
            val stored = session.getSignatureSha()
            if (stored.isEmpty()) {
                session.setSignatureSha(sha)
                Log.i(TAG, "Signature recorded (first run)")
                null
            } else if (stored != sha) {
                "MeshChat's signing certificate changed — this copy may have been re-signed"
            } else null
        } catch (_: Exception) { null }
    }

    private fun isRooted(): Boolean {
        if (Build.TAGS?.contains("test-keys") == true) return true
        val paths = listOf("/system/bin/su", "/system/xbin/su",
            "/sbin/su", "/su/bin/su", "/data/local/su")
        for (p in paths) if (File(p).exists()) return true
        return false
    }

    private fun isFridaPresent(): Boolean {
        return try {
            val maps = File("/proc/self/maps").readText()
            maps.contains("frida") || maps.contains("gadget")
        } catch (_: Exception) { false }
    }
}
