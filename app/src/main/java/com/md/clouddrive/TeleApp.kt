package com.md.clouddrive

import android.app.Application

/** Applies the saved theme before any activity inflates. */
class TeleApp : Application() {
    override fun onCreate() {
        super.onCreate()
        ThemeKit.apply(this)
    }
}
