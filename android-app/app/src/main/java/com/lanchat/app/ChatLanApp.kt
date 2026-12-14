package com.lanchat.app

import android.app.Application
import com.lanchat.app.ui.AppStrings

class ChatLanApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppStrings.applySavedTheme(this)
    }
}
