package com.bitzlink

import android.app.Activity
import android.content.DialogInterface
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * App lock screen (PIN + fingerprint).
 *
 * Two modes:
 *  - Gate: cold entry (Main/Chat/RelayMap onCreate found the
 *    app locked). Carries the original intent as
 *    EXTRA_RETURN_INTENT; unlocking starts it. The gated
 *    activity finished itself before rendering anything, so
 *    no chat or room content exists behind this screen.
 *  - Cover: grace period expired while backgrounded.
 *    Unlocking just finishes this screen and reveals the
 *    activity underneath.
 *
 * Calls while locked: ringing and in-call controls are
 * shown HERE, driven by MeshService's call state. Accepting
 * never unlocks chat; hanging up returns to the PIN pad.
 * Tapping Accept on the call notification auto-accepts
 * here (the user already said yes); unlocking with the PIN
 * mid-ring hands the ring to ChatActivity as normal.
 *
 * Back never reveals what is underneath: it sends the task
 * to the background, still locked.
 *
 * FLAG_SECURE is always on here, whatever the screenshots
 * toggle says.
 */
class LockActivity : Activity() {

    private var returnIntent: Intent? = null
    private var unlockHandled = false
    private val enteredPin = StringBuilder()
    private var checking = false
    private var biometricPromptShown = false
    private var cancellationSignal: CancellationSignal? = null

    // Call UI state, refreshed by polling the service.
    private var suppressCallUi = false
    private var autoAcceptTried = false
    private var inCallSinceMs = 0L
    private var pendingMicAcceptPeer: String? = null
    private var lockoutTextShowing = false

    private lateinit var pinContainer: LinearLayout
    private lateinit var callContainer: LinearLayout
    private lateinit var dotsText: TextView
    private lateinit var errorText: TextView
    private lateinit var unlockBtn: Button
    private lateinit var fingerprintKey: Button
    private val digitKeys = ArrayList<Button>()
    private lateinit var backKey: Button

    private lateinit var callTitleText: TextView
    private lateinit var callPeerText: TextView
    private lateinit var callTimerText: TextView
    private lateinit var ringingRow: LinearLayout
    private lateinit var inCallRow: LinearLayout
    private lateinit var muteBtn: Button

    private val pollHandler = Handler(Looper.getMainLooper())
    private val pollRunnable = object : Runnable {
        override fun run() {
            refreshCallUi()
            refreshLockout()
            pollHandler.postDelayed(this, POLL_MS)
        }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE)
        returnIntent = readReturnIntent(intent)

        // PIN removed (or panic raced us): nothing to gate.
        if (!AppLock.isPinSet(this) || !AppLock.shouldLock(this)) {
            onUnlocked()
            return
        }

        setContentView(R.layout.activity_lock)
        pinContainer = findViewById(R.id.lockPinContainer)
        callContainer = findViewById(R.id.lockCallContainer)
        dotsText = findViewById(R.id.lockDotsText)
        errorText = findViewById(R.id.lockErrorText)
        unlockBtn = findViewById(R.id.lockUnlockBtn)
        fingerprintKey = findViewById(R.id.lockKeyFingerprint)
        backKey = findViewById(R.id.lockKeyBack)
        callTitleText = findViewById(R.id.lockCallTitleText)
        callPeerText = findViewById(R.id.lockCallPeerText)
        callTimerText = findViewById(R.id.lockCallTimerText)
        ringingRow = findViewById(R.id.lockRingingRow)
        inCallRow = findViewById(R.id.lockInCallRow)
        muteBtn = findViewById(R.id.lockMuteBtn)

        val keyIds = intArrayOf(
            R.id.lockKey1, R.id.lockKey2, R.id.lockKey3,
            R.id.lockKey4, R.id.lockKey5, R.id.lockKey6,
            R.id.lockKey7, R.id.lockKey8, R.id.lockKey9,
            R.id.lockKey0)
        val digits = intArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 0)
        for (i in keyIds.indices) {
            val btn = findViewById<Button>(keyIds[i])
            val d = digits[i]
            btn.setOnClickListener { onDigit(d) }
            digitKeys.add(btn)
        }
        backKey.setOnClickListener { onBackspace() }
        unlockBtn.setOnClickListener { submitPin() }
        fingerprintKey.setOnClickListener {
            biometricPromptShown = true
            showBiometricPrompt()
        }
        findViewById<Button>(R.id.lockAcceptBtn)
            .setOnClickListener { acceptCallFromLock() }
        findViewById<Button>(R.id.lockDeclineBtn)
            .setOnClickListener {
                MeshService.instance?.declineCall()
                refreshCallUi()
            }
        findViewById<Button>(R.id.lockEndBtn)
            .setOnClickListener {
                MeshService.instance?.endCall()
                refreshCallUi()
            }
        muteBtn.setOnClickListener {
            val svc = MeshService.instance ?: return@setOnClickListener
            svc.setCallMuted(!svc.isCallMuted())
            refreshCallUi()
        }
        findViewById<Button>(R.id.lockUsePinBtn)
            .setOnClickListener {
                // Unlock during a call: PIN pad over the call,
                // which keeps running underneath.
                suppressCallUi = true
                refreshCallUi()
                maybeShowBiometricPrompt()
            }

        updateDots()
        updatePadEnabled()
        refreshCallUi()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent == null) return
        setIntent(intent)
        // A notification tap while the lock screen is already
        // up carries a fresh return intent (and possibly the
        // call Accept extra): adopt it and re-check the call.
        readReturnIntent(intent)?.let { returnIntent = it }
        autoAcceptTried = false
        suppressCallUi = false
        refreshCallUi()
    }

    override fun onResume() {
        super.onResume()
        // PIN gone, or already unlocked (onCreate may have
        // finished us before setContentView): nothing to gate.
        if (!AppLock.isPinSet(this) || !AppLock.shouldLock(this)) {
            onUnlocked()
            return
        }
        pollHandler.removeCallbacks(pollRunnable)
        pollHandler.post(pollRunnable)
        refreshCallUi()
        maybeShowBiometricPrompt()
    }

    override fun onPause() {
        pollHandler.removeCallbacks(pollRunnable)
        super.onPause()
    }

    override fun onStop() {
        // Cancel a showing fingerprint prompt when we leave;
        // returning re-prompts (see onResume).
        try { cancellationSignal?.cancel() } catch (_: Exception) {}
        cancellationSignal = null
        biometricPromptShown = false
        super.onStop()
    }

    @Deprecated("Deprecated in API 33")
    override fun onBackPressed() {
        // Never reveal what is underneath: background the
        // whole task, still locked.
        moveTaskToBack(true)
    }

    private fun readReturnIntent(from: Intent?): Intent? {
        if (from == null) return null
        @Suppress("DEPRECATION")
        return from.getParcelableExtra(AppLock.EXTRA_RETURN_INTENT)
            as? Intent
    }

    private fun onUnlocked() {
        if (unlockHandled) return
        unlockHandled = true
        AppLock.markUnlocked(this)
        try {
            MeshService.instance?.refreshForegroundNotification()
        } catch (_: Exception) {}
        val ret = returnIntent
        if (ret != null) {
            try { startActivity(ret) } catch (_: Exception) {}
        }
        finish()
    }

    // ── PIN pad ─────────────────────────────────────────────

    private fun onDigit(d: Int) {
        if (checking) return
        if (AppLock.lockoutRemainingMs(this) > 0L) return
        if (enteredPin.length >= AppLock.MAX_PIN_LENGTH) return
        enteredPin.append(d)
        clearError()
        updateDots()
        updatePadEnabled()
        if (enteredPin.length >= AppLock.MAX_PIN_LENGTH) {
            submitPin()
        }
    }

    private fun onBackspace() {
        if (checking) return
        if (enteredPin.isNotEmpty()) {
            enteredPin.deleteCharAt(enteredPin.length - 1)
        }
        clearError()
        updateDots()
        updatePadEnabled()
    }

    private fun updateDots() {
        val filled = enteredPin.length
        val total = maxOf(AppLock.MIN_PIN_LENGTH, filled)
        val sb = StringBuilder()
        for (i in 0 until total) {
            sb.append(if (i < filled) "●" else "○")
        }
        dotsText.text = sb.toString()
    }

    private fun updatePadEnabled() {
        val lockedOut = AppLock.lockoutRemainingMs(this) > 0L
        val enabled = !checking && !lockedOut
        for (btn in digitKeys) btn.isEnabled = enabled
        backKey.isEnabled = enabled
        unlockBtn.isEnabled = enabled &&
            enteredPin.length >= AppLock.MIN_PIN_LENGTH
        val fp = AppLock.isFingerprintEnabled(this) &&
            AppLock.biometricAvailable(this)
        fingerprintKey.visibility =
            if (fp) View.VISIBLE else View.INVISIBLE
        fingerprintKey.isEnabled = enabled
    }

    private fun showError(msg: String) {
        errorText.text = msg
        errorText.visibility = View.VISIBLE
    }

    private fun clearError() {
        if (lockoutTextShowing) return
        errorText.visibility = View.GONE
        errorText.text = ""
    }

    /** Backoff countdown, driven by the poll loop. */
    private fun refreshLockout() {
        val remaining = AppLock.lockoutRemainingMs(this)
        if (remaining > 0L) {
            lockoutTextShowing = true
            val secs = (remaining + 999L) / 1000L
            showError("Too many wrong tries. " +
                "Try again in ${secs}s.")
            updatePadEnabled()
        } else if (lockoutTextShowing) {
            lockoutTextShowing = false
            errorText.visibility = View.GONE
            errorText.text = ""
            updatePadEnabled()
        }
    }

    private fun submitPin() {
        if (checking) return
        val pin = enteredPin.toString()
        if (pin.length < AppLock.MIN_PIN_LENGTH) return
        checking = true
        updatePadEnabled()
        // PBKDF2 is deliberately slow: never on the UI thread.
        Thread({
            val result = AppLock.verifyPin(this, pin)
            runOnUiThread {
                checking = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                when (result) {
                    AppLock.VerifyResult.OK -> onUnlocked()
                    AppLock.VerifyResult.WRONG -> {
                        enteredPin.setLength(0)
                        updateDots()
                        if (AppLock.lockoutRemainingMs(this) > 0L) {
                            refreshLockout()
                        } else {
                            showError("Wrong PIN")
                        }
                        updatePadEnabled()
                    }
                    AppLock.VerifyResult.LOCKED_OUT -> {
                        enteredPin.setLength(0)
                        updateDots()
                        refreshLockout()
                        updatePadEnabled()
                    }
                    AppLock.VerifyResult.DAMAGED -> {
                        enteredPin.setLength(0)
                        updateDots()
                        showError("Lock data is damaged. Clear " +
                            "the app's data or reinstall to " +
                            "get back in.")
                        updatePadEnabled()
                    }
                }
            }
        }, "applock-verify").start()
    }

    // ── Fingerprint ─────────────────────────────────────────

    private fun maybeShowBiometricPrompt() {
        if (biometricPromptShown) return
        if (!::pinContainer.isInitialized) return
        if (pinContainer.visibility != View.VISIBLE) return
        if (!AppLock.isFingerprintEnabled(this)) return
        if (!AppLock.biometricAvailable(this)) return
        biometricPromptShown = true
        showBiometricPrompt()
    }

    /** Framework BiometricPrompt (API 28+). The negative
     *  button drops straight to the PIN pad, which is
     *  already on screen behind the prompt. */
    private fun showBiometricPrompt() {
        if (Build.VERSION.SDK_INT < 28) return
        try {
            val prompt = android.hardware.biometrics
                .BiometricPrompt.Builder(this)
                .setTitle("Unlock MeshChat")
                .setSubtitle("Use your fingerprint, or tap Use PIN")
                .setNegativeButton("Use PIN", mainExecutor,
                    DialogInterface.OnClickListener { _, _ -> })
                .build()
            val signal = CancellationSignal()
            cancellationSignal = signal
            prompt.authenticate(signal, mainExecutor,
                object : android.hardware.biometrics
                    .BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(
                        result: android.hardware.biometrics
                            .BiometricPrompt
                            .AuthenticationResult?) {
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed) {
                                onUnlocked()
                            }
                        }
                    }

                    override fun onAuthenticationError(
                        errorCode: Int, errString: CharSequence?) {
                        // Deliberate exits (Use PIN, cancel)
                        // need no message: the PIN pad is
                        // right there. Real errors (lockout,
                        // no enrolment any more) get one line.
                        // ERROR_* are compile-time constants,
                        // inlined — safe to reference here.
                        val quiet = errorCode ==
                            android.hardware.biometrics
                                .BiometricPrompt
                                .ERROR_NEGATIVE_BUTTON ||
                            errorCode ==
                            android.hardware.biometrics
                                .BiometricPrompt
                                .ERROR_USER_CANCELED ||
                            errorCode ==
                            android.hardware.biometrics
                                .BiometricPrompt.ERROR_CANCELED
                        if (!quiet) {
                            runOnUiThread {
                                if (!isFinishing && !isDestroyed) {
                                    showError(
                                        (errString?.toString()
                                            ?: "Fingerprint failed") +
                                            " — use your PIN")
                                }
                            }
                        }
                    }

                    override fun onAuthenticationFailed() {
                        // Prompt stays up; the system shows
                        // its own "try again" hint.
                    }
                })
        } catch (_: Exception) {
            // No prompt: PIN pad only. Never a crash on the
            // lock screen.
        }
    }

    // ── Calls while locked ──────────────────────────────────

    /** Poll MeshService call state and show ringing /
     *  in-call controls instead of the PIN pad. The service
     *  owns ringing, timeout and audio exactly as when
     *  unlocked; this screen is only the controls. */
    private fun refreshCallUi() {
        if (!::pinContainer.isInitialized) return
        val svc = MeshService.instance
        val peer = svc?.callPeer
        val ringing = svc != null && peer != null &&
            !svc.inCall && !svc.callOutgoing
        val inCall = svc?.inCall == true && peer != null

        if (!ringing && !inCall) {
            suppressCallUi = false
            autoAcceptTried = false
            inCallSinceMs = 0L
            pendingMicAcceptPeer = null
            callContainer.visibility = View.GONE
            pinContainer.visibility = View.VISIBLE
            return
        }
        if (suppressCallUi) {
            // User chose "Unlock with PIN" during the call.
            callContainer.visibility = View.GONE
            pinContainer.visibility = View.VISIBLE
            return
        }

        pinContainer.visibility = View.GONE
        callContainer.visibility = View.VISIBLE
        callPeerText.text = Ghost.display(peer)
        if (ringing) {
            callTitleText.text = "Incoming call"
            callTimerText.visibility = View.GONE
            ringingRow.visibility = View.VISIBLE
            inCallRow.visibility = View.GONE
            // Tapped Accept on the notification: they already
            // said yes, answer without a second tap.
            val acceptExtra = returnIntent?.getBooleanExtra(
                MeshService.EXTRA_CALL_ACCEPT, false) == true
            if (acceptExtra && !autoAcceptTried) {
                autoAcceptTried = true
                acceptCallFromLock()
            }
        } else {
            callTitleText.text = "In call"
            callTimerText.visibility = View.VISIBLE
            ringingRow.visibility = View.GONE
            inCallRow.visibility = View.VISIBLE
            if (inCallSinceMs == 0L) {
                inCallSinceMs = System.currentTimeMillis()
            }
            val secs = (System.currentTimeMillis() -
                inCallSinceMs) / 1000L
            callTimerText.text = "%02d:%02d"
                .format(secs / 60, secs % 60)
            muteBtn.text = if (svc?.isCallMuted() == true)
                "🔊 Unmute" else "🔇 Mute"
        }
    }

    private fun acceptCallFromLock() {
        val svc = MeshService.instance ?: return
        val peer = svc.callPeer ?: return
        if (svc.inCall) return
        if (checkSelfPermission(
                android.Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED) {
            pendingMicAcceptPeer = peer
            requestPermissions(
                arrayOf(android.Manifest.permission.RECORD_AUDIO),
                REQ_MIC)
            return
        }
        svc.acceptCall()
        refreshCallUi()
    }

    override fun onRequestPermissionsResult(requestCode: Int,
            permissions: Array<out String>,
            results: IntArray) {
        super.onRequestPermissionsResult(requestCode,
            permissions, results)
        if (requestCode != REQ_MIC) return
        val pending = pendingMicAcceptPeer
        pendingMicAcceptPeer = null
        if (results.isNotEmpty() &&
            results[0] == PackageManager.PERMISSION_GRANTED) {
            // Only complete the accept if that peer is still
            // the one ringing.
            val svc = MeshService.instance
            if (pending != null && svc != null &&
                svc.callPeer == pending && !svc.inCall) {
                svc.acceptCall()
            }
        } else {
            Toast.makeText(this, "Microphone needed to call",
                Toast.LENGTH_SHORT).show()
        }
        refreshCallUi()
    }

    companion object {
        private const val POLL_MS = 500L
        private const val REQ_MIC = 2001
    }
}
