package com.bitzlink

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView

class LaunchActivity : Activity() {

    private val splashHandler = Handler(Looper.getMainLooper())

    override fun onDestroy() {
        splashHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        // App lock: locked cold start goes straight to the
        // lock screen — no splash first. Unlocking lands on
        // MainActivity (which auto-reconnects as usual); the
        // lock screen carries the logo, so nothing is lost.
        if (AppLock.shouldLock(this)) {
            val lock = Intent(this, LockActivity::class.java)
            lock.putExtra(AppLock.EXTRA_RETURN_INTENT,
                Intent(this, MainActivity::class.java))
            startActivity(lock)
            finish()
            return
        }
        setContentView(R.layout.activity_launch)

        var hasActiveSession = false
        try {
            val reg = GroupRegistry(this)
            if (reg.getActiveGroup().isNotEmpty()) {
                val s = SessionStore(this)
                hasActiveSession = s.hasSession() && s.shouldAutoConnect()
            }
        } catch (e: Exception) {
            Log.w(TRACE, "LaunchActivity: session check failed: ${e.message}")
        }

        if (hasActiveSession) {
            // Do NOT skip the splash: Dylon's logo lives on this
            // screen, and skipping it meant he never saw the new
            // loading page at all (warm relaunch went straight to
            // chat in 150 ms). Show it briefly instead — logo and
            // title visible at once, no staggered fade, then hand
            // off. Short on purpose so warm launches stay fast.
            Log.i(TRACE, "LaunchActivity: active session, brief splash")
            val icon = findViewById<ImageView>(R.id.launchIcon)
            val title = findViewById<TextView>(R.id.launchTitle)
            val sub = findViewById<TextView>(R.id.launchSub)
            val spinner = findViewById<ProgressBar>(R.id.launchSpinner)
            val version = findViewById<TextView>(R.id.versionText)
            val launches = bumpLaunchCount()
            version?.text = "Version ${AppConfig.VERSION_LABEL} ·  Launch #$launches"
            icon?.alpha = 1f
            title?.alpha = 1f
            sub?.alpha = 1f
            spinner?.alpha = 1f
            // splashHandler, so onDestroy actually removes this
            // callback (a fresh Handler's callbacks survive).
            splashHandler.postDelayed({
                handoff()
            }, FAST_HANDOFF_MS)
            return
        }

        val icon = findViewById<ImageView>(R.id.launchIcon)
        val title = findViewById<TextView>(R.id.launchTitle)
        val sub = findViewById<TextView>(R.id.launchSub)
        val spinner = findViewById<ProgressBar>(R.id.launchSpinner)
        val version = findViewById<TextView>(R.id.versionText)

        // Title is plain white now: the loading screen is
        // monochrome (the logo artwork keeps its colours).
        // The layout already sets the text to "MeshChat".

        val launches = bumpLaunchCount()
        version?.text = "Version ${AppConfig.VERSION_LABEL} ·  Launch #$launches"

        val h = splashHandler
        h.postDelayed({ icon.animate().alpha(1f).setDuration(700).start() },
            INTRO_DELAY_MS)
        h.postDelayed({ title.animate().alpha(1f).setDuration(700).start() },
            INTRO_DELAY_MS + STEP_GAP_MS)
        h.postDelayed({
            sub.animate().alpha(1f).setDuration(700).start()
            spinner.animate().alpha(1f).setDuration(700).start()
        }, INTRO_DELAY_MS + STEP_GAP_MS * 2)
        h.postDelayed({ handoff() }, TOTAL_MS)
    }

    private fun handoff() {
        if (isFinishing || isDestroyed) return
        startActivity(Intent(this, MainActivity::class.java))
        @Suppress("DEPRECATION")
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
        finish()
    }

    private fun bumpLaunchCount(): Int {
        val p = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val n = p.getInt(KEY_COUNT, 0) + 1
        p.edit().putInt(KEY_COUNT, n).apply()
        return n
    }

    companion object {
        private const val TRACE = "MeshTrace"
        private const val PREFS = "bitzlink_launch"
        private const val KEY_COUNT = "launch_count"
        private const val INTRO_DELAY_MS = 600L
        private const val STEP_GAP_MS = 400L
        // Splash is short on purpose: the fade-in steps finish by
        // ~2100 ms, so 2400 ms leaves a beat to settle and nothing
        // more — the old 3200 ms was ~1 s of dead staring at the
        // logo before the app could even open.
        private const val TOTAL_MS = 2400L
        // Brief splash on warm relaunch: long enough to actually
        // see the logo (was 150 ms, which skipped the screen
        // entirely), short enough that warm launches stay fast.
        private const val FAST_HANDOFF_MS = 1200L
    }
}