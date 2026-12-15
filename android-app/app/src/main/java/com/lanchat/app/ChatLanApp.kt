package com.lanchat.app

import android.app.Application
import android.os.Looper
import com.lanchat.app.ui.AppStrings

class ChatLanApp : Application() {
    override fun onCreate() {
        super.onCreate()
        runCatching { AppStrings.applySavedTheme(this) }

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
