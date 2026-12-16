package com.lanchat.app

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Looper
import com.lanchat.app.network.ChatClientManager
import com.lanchat.app.ui.AppStrings

class ChatLanApp : Application() {
    private var startedActivities = 0

    override fun onCreate() {
        super.onCreate()
        runCatching { AppStrings.applySavedTheme(this) }

        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                startedActivities++
            }
            override fun onActivityStopped(activity: Activity) {
                startedActivities = (startedActivities - 1).coerceAtLeast(0)
                if (startedActivities == 0) {
                    ChatClientManager.isAppUnlocked = false
                }
            }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityResumed(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })

        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            if (thread != Looper.getMainLooper().thread) {
                // Prevent transient background socket/IO errors from crashing the app
                throwable.printStackTrace()
            } else {
                defaultHandler?.uncaughtException(thread, throwable)
            }
        }
    }
}
