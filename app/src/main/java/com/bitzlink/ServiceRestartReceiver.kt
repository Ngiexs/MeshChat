package com.bitzlink

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log

/**
 * Restarts MeshService after the system kills it.
 *
 * Why this exists: swiping the app away (or Samsung's memory
 * killer) kills the whole app process — and Tor is a child process
 * of it, so Tor dies too. A plain startForegroundService() call
 * from onTaskRemoved() often never runs, because the process is
 * already dying. An AlarmManager alarm, on the other hand, fires
 * even after the process is gone, and an alarm-triggered receiver
 * is allowed to start a foreground service again.
 *
 * Two alarms:
 *  - ACTION_RESTART: one shot, 1 second after a swipe-kill / crash.
 *  - ACTION_WATCHDOG: requested every 10 seconds, a safety net —
 *    if the service is dead for any other reason, this brings it
 *    back. Android throttles exact alarms to about every minute
 *    while the phone is awake, up to about 15 minutes in deep
 *    Doze, so treat it as a ~1-minute backstop, not a 10-second one.
 * Both are gated on "the user has a session and auto-connect is
 * on", so leaving a group never resurrects it.
 */
class ServiceRestartReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_RESTART = "com.bitzlink.RESTART_SERVICE"
        const val ACTION_WATCHDOG = "com.bitzlink.WATCHDOG_SERVICE"
        const val WATCHDOG_INTERVAL_MS = 10_000L
        private const val TAG = "ServiceRestart"
    }

    override fun onReceive(ctx: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != ACTION_RESTART && action != ACTION_WATCHDOG) return
        try {
            val session = SessionStore(ctx)
            if (!session.hasSession() || !session.shouldAutoConnect()) return
            Log.i(TAG, "restarting MeshService ($action)")
            val svc = Intent(ctx, MeshService::class.java)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(svc)
            else ctx.startService(svc)
            if (action == ACTION_WATCHDOG) {
                MeshService.scheduleWatchdog(ctx)
            }
        } catch (e: Exception) {
            Log.w(TAG, "restart failed: ${e.message}")
        }
    }
}
