package com.bitzlink

import android.app.Activity
import android.app.Application
import android.os.Bundle

/**
 * Application entry point. Exists for one job: counting
 * started activities so the app lock knows when MeshChat
 * has gone to the background (and for how long). Counting
 * every activity — including library ones like the QR
 * scanner — means moving around inside the app never looks
 * like backgrounding, while Home / Recents / screen-off do.
 *
 * With no PIN set this is inert: AppLock checks are no-ops
 * and nothing else changes.
 */
class MeshChatApp : Application() {

    private var startedCount = 0

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(
            object : ActivityLifecycleCallbacks {
                override fun onActivityStarted(a: Activity) {
                    if (startedCount == 0) {
                        AppLock.noteAppForeground()
                    }
                    startedCount++
                }

                override fun onActivityStopped(a: Activity) {
                    startedCount--
                    if (startedCount <= 0) {
                        startedCount = 0
                        AppLock.noteAppBackground()
                        // The persistent notification's tap target
                        // must point at the lock screen once a
                        // PIN exists, or tapping it could clear
                        // the lock activity off the stack and
                        // flash chat. Refresh it on the way out.
                        if (AppLock.isPinSet(this@MeshChatApp)) {
                            try {
                                MeshService.instance
                                    ?.refreshForegroundNotification()
                            } catch (_: Exception) {}
                        }
                    }
                }

                override fun onActivityCreated(
                    a: Activity, b: Bundle?) {}
                override fun onActivityResumed(a: Activity) {}
                override fun onActivityPaused(a: Activity) {}
                override fun onActivitySaveInstanceState(
                    a: Activity, b: Bundle) {}
                override fun onActivityDestroyed(a: Activity) {}
            })
    }
}
