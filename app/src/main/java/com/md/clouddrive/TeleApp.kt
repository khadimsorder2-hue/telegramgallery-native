package com.md.clouddrive

import android.app.Application

/** Applies the saved theme and installs the app-lock gate before any activity inflates. */
class TeleApp : Application() {
    override fun onCreate() {
        super.onCreate()
        ThemeKit.apply(this)
        AppLock.install(this)
    }
}
