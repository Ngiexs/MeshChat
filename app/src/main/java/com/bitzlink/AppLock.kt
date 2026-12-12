package com.bitzlink

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Base64
import android.util.Log
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * App lock: PIN + fingerprint gate over the whole app.
 *
 * Off by default — with no PIN set, every check here is a
 * no-op and the app behaves exactly as before. Setting a PIN
 * (drawer, APP LOCK section) turns it on.
 *
 * The PIN is never stored. What is stored is a salted
 * PBKDF2-HMAC-SHA256 hash of it, and that hash itself is
 * wrapped with the AndroidKeyStore master key via
 * KeyStoreHelper, in its own app-wide prefs file (the lock
 * is per-phone, not per-room, so it must not live in the
 * per-group SessionStore). If wrapping fails the PIN is
 * refused rather than stored in plain text.
 *
 * Locking: cold start always locks. After unlocking, the
 * app may go to the background for GRACE_MS before it locks
 * again (MeshChatApp counts started activities to spot
 * backgrounding). The lock is a UI gate only — the service,
 * Tor, message arrival and the watchdog keep running.
 *
 * Wrong PINs back off with an increasing delay, persisted
 * so killing the app does not reset it. There is NO
 * wipe-on-failed-attempts: the panic button covers that.
 *
 * Panic wipe clears this too: it deletes every shared_prefs
 * file and the KeyStore master key, and calls clearAll()
 * for the in-memory state.
 */
object AppLock {

    private const val TAG = "AppLock"
    private const val PREFS = "bitzlink_applock"
    private const val KEY_PIN_HASH = "pin_hash"
    private const val KEY_FINGERPRINT = "fingerprint_enabled"
    private const val KEY_FAIL_COUNT = "fail_count"
    private const val KEY_LOCKOUT_UNTIL = "lockout_until_ms"

    const val MIN_PIN_LENGTH = 4
    const val MAX_PIN_LENGTH = 8

    /** How long the app may sit in the background after an
     *  unlock before it locks again. */
    const val GRACE_MS = 60_000L

    // PBKDF2 cost for the PIN hash. The stored hash is also
    // KeyStore-wrapped, so this is defence in depth against
    // offline guessing if the wrapped value ever leaks; it
    // still has to feel instant on the lock screen.
    private const val PBKDF2_ITERATIONS = 120_000
    private const val SALT_BYTES = 16
    private const val HASH_BITS = 256

    /** Intent extra: where LockActivity goes after a
     *  successful unlock (gate mode). Absent in cover mode,
     *  where unlocking just finishes the lock screen. */
    const val EXTRA_RETURN_INTENT = "com.bitzlink.EXTRA_RETURN_INTENT"

    // In-memory lock state. A fresh process starts locked
    // (when a PIN is set); unlocking flips this until the
    // app has been backgrounded past the grace period.
    @Volatile private var unlockedThisProcess = false
    @Volatile private var backgroundedAtMs = 0L

    private fun prefs(ctx: Context) =
        ctx.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isPinSet(ctx: Context): Boolean =
        !prefs(ctx).getString(KEY_PIN_HASH, "").isNullOrEmpty()

    /** True when the UI must be gated right now. */
    fun shouldLock(ctx: Context): Boolean =
        isPinSet(ctx) && !unlockedThisProcess

    /** Called by MeshChatApp when the last activity stops. */
    fun noteAppBackground() {
        backgroundedAtMs = System.currentTimeMillis()
    }

    /** Called by MeshChatApp when the first activity starts.
     *  Returning within the grace period keeps the unlock;
     *  returning after it re-locks. */
    fun noteAppForeground() {
        if (unlockedThisProcess && backgroundedAtMs > 0L &&
            System.currentTimeMillis() - backgroundedAtMs > GRACE_MS) {
            unlockedThisProcess = false
        }
        backgroundedAtMs = 0L
    }

    fun markUnlocked(ctx: Context) {
        unlockedThisProcess = true
        backgroundedAtMs = 0L
        resetFailures(ctx)
    }

    /** Lock immediately (drawer "Lock now"). */
    fun lockNow() {
        unlockedThisProcess = false
        backgroundedAtMs = 0L
    }

    // ── PIN storage ─────────────────────────────────────────

    private fun hashPin(pin: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt,
            PBKDF2_ITERATIONS, HASH_BITS)
        return SecretKeyFactory
            .getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(spec).encoded
    }

    fun isValidPinFormat(pin: String): Boolean =
        pin.length in MIN_PIN_LENGTH..MAX_PIN_LENGTH &&
            pin.all { it.isDigit() }

    /** Set (or replace) the PIN. Returns false when the hash
     *  could not be KeyStore-wrapped — the PIN is then NOT
     *  stored, never in plain text. Hashing is deliberately
     *  slow: call off the main thread. */
    fun setPin(ctx: Context, pin: String): Boolean {
        if (!isValidPinFormat(pin)) return false
        val salt = ByteArray(SALT_BYTES)
        SecureRandom().nextBytes(salt)
        val hash = hashPin(pin, salt)
        val stored = Base64.encodeToString(salt, Base64.NO_WRAP) +
            ":" + Base64.encodeToString(hash, Base64.NO_WRAP)
        val wrapped = KeyStoreHelper(ctx.applicationContext)
            .encrypt(stored) ?: return false
        prefs(ctx).edit().putString(KEY_PIN_HASH, wrapped).apply()
        resetFailures(ctx)
        // Setting a PIN happens from inside the unlocked app;
        // do not lock the user out the moment they set it.
        unlockedThisProcess = true
        backgroundedAtMs = 0L
        return true
    }

    fun removePin(ctx: Context) {
        prefs(ctx).edit()
            .remove(KEY_PIN_HASH)
            .putBoolean(KEY_FINGERPRINT, false)
            .apply()
        resetFailures(ctx)
        unlockedThisProcess = true
        backgroundedAtMs = 0L
    }

    enum class VerifyResult { OK, WRONG, LOCKED_OUT, DAMAGED }

    /** Milliseconds left in the current backoff, 0 if none. */
    fun lockoutRemainingMs(ctx: Context): Long {
        val until = prefs(ctx).getLong(KEY_LOCKOUT_UNTIL, 0L)
        return (until - System.currentTimeMillis()).coerceAtLeast(0L)
    }

    /** Check a PIN attempt. Applies the backoff on failure.
     *  Slow (PBKDF2): call off the main thread. DAMAGED means
     *  a PIN is stored but cannot be unwrapped (KeyStore key
     *  gone) — the lock stays on rather than silently
     *  opening; panic wipe deletes both together, so this
     *  should never happen in normal use. */
    fun verifyPin(ctx: Context, pin: String): VerifyResult {
        if (lockoutRemainingMs(ctx) > 0L) {
            return VerifyResult.LOCKED_OUT
        }
        val wrapped = prefs(ctx).getString(KEY_PIN_HASH, "")
        if (wrapped.isNullOrEmpty()) return VerifyResult.DAMAGED
        val stored = KeyStoreHelper(ctx.applicationContext)
            .decrypt(wrapped)
        val parts = stored.split(":")
        if (parts.size != 2) {
            Log.w(TAG, "stored PIN hash unreadable")
            return VerifyResult.DAMAGED
        }
        val salt: ByteArray
        val expected: ByteArray
        try {
            salt = Base64.decode(parts[0], Base64.NO_WRAP)
            expected = Base64.decode(parts[1], Base64.NO_WRAP)
        } catch (_: Exception) {
            return VerifyResult.DAMAGED
        }
        val actual = hashPin(pin, salt)
        return if (MessageDigest.isEqual(actual, expected)) {
            resetFailures(ctx)
            VerifyResult.OK
        } else {
            registerFailure(ctx)
            VerifyResult.WRONG
        }
    }

    private fun registerFailure(ctx: Context) {
        val p = prefs(ctx)
        val count = p.getInt(KEY_FAIL_COUNT, 0) + 1
        // First 4 misses are free (fat fingers happen), then
        // 30 s, doubling to a 15-minute cap. Persisted, so
        // force-stopping the app does not reset the wait.
        val delayMs = if (count < 5) 0L else
            minOf(30_000L shl (count - 5).coerceAtMost(10),
                900_000L)
        p.edit()
            .putInt(KEY_FAIL_COUNT, count)
            .putLong(KEY_LOCKOUT_UNTIL,
                System.currentTimeMillis() + delayMs)
            .apply()
    }

    private fun resetFailures(ctx: Context) {
        prefs(ctx).edit()
            .putInt(KEY_FAIL_COUNT, 0)
            .putLong(KEY_LOCKOUT_UNTIL, 0L)
            .apply()
    }

    // ── Fingerprint ─────────────────────────────────────────

    fun isFingerprintEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean(KEY_FINGERPRINT, false)

    fun setFingerprintEnabled(ctx: Context, v: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_FINGERPRINT, v).apply()
    }

    /** True when this phone can actually do a biometric
     *  unlock right now: framework BiometricPrompt needs
     *  API 28+, hardware present, and a fingerprint (or
     *  face) enrolled. PIN is the fallback everywhere else. */
    fun biometricAvailable(ctx: Context): Boolean {
        return try {
            when {
                Build.VERSION.SDK_INT >= 29 -> {
                    val bm = ctx.getSystemService(
                        android.hardware.biometrics
                            .BiometricManager::class.java)
                    bm?.canAuthenticate() ==
                        android.hardware.biometrics
                            .BiometricManager.BIOMETRIC_SUCCESS
                }
                Build.VERSION.SDK_INT == 28 -> {
                    @Suppress("DEPRECATION")
                    val fm = ctx.getSystemService(
                        android.hardware.fingerprint
                            .FingerprintManager::class.java)
                    fm != null && fm.isHardwareDetected &&
                        fm.hasEnrolledFingerprints()
                }
                else -> false
            }
        } catch (_: Exception) {
            false
        }
    }

    // ── Gating ──────────────────────────────────────────────

    /** Cold-entry gate: call first thing in onCreate. When
     *  locked, opens the lock screen carrying this
     *  activity's intent as the return intent and finishes
     *  this activity, so no chat/room content is ever
     *  rendered behind the lock. Returns true when gated
     *  (caller must return immediately). */
    fun gate(activity: Activity): Boolean {
        if (!shouldLock(activity)) return false
        val returnIntent = activity.intent?.let { Intent(it) }
            ?: Intent()
        returnIntent.setClass(activity, activity.javaClass)
        val lock = Intent(activity, LockActivity::class.java)
        lock.putExtra(EXTRA_RETURN_INTENT, returnIntent)
        activity.startActivity(lock)
        activity.finish()
        return true
    }

    /** Re-lock cover: call first thing in onResume. When the
     *  grace period expired while backgrounded, puts the
     *  lock screen over this activity; unlocking finishes
     *  the lock screen and reveals this one. Returns true
     *  when the cover was launched (caller should skip the
     *  rest of onResume). */
    fun coverIfLocked(activity: Activity): Boolean {
        if (activity is LockActivity) return false
        if (!shouldLock(activity)) return false
        activity.startActivity(
            Intent(activity, LockActivity::class.java))
        return true
    }

    /** Panic wipe: forget the PIN, settings and in-memory
     *  state. The wipe also deletes every prefs file and
     *  the KeyStore master key; this makes the in-memory
     *  side explicit so nothing resurrects. */
    fun clearAll(ctx: Context) {
        try { prefs(ctx).edit().clear().commit() }
        catch (_: Exception) {}
        unlockedThisProcess = false
        backgroundedAtMs = 0L
    }
}
