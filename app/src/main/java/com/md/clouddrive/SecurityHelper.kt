package com.md.clouddrive

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.view.WindowManager

/**
 * Lightweight native security helper:
 * - Enforces FLAG_SECURE (incognito / block screenshots) from Settings
 * - Enforces device PIN/Pattern/Biometric App Lock using Android KeyguardManager (zero third-party bloat)
 */
object SecurityHelper {

    const val REQ_APP_LOCK = 9045
    private const val GRACE_MS = 5 * 60 * 1000L // 5 min active session window
    private var lastUnlockedAt = 0L

    fun applyScreenSecurity(activity: Activity) {
        if (Prefs.incognito(activity)) {
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    fun markUnlocked() {
        lastUnlockedAt = System.currentTimeMillis()
    }

    /**
     * Prompts device credential unlock if App Lock is enabled and session grace window expired.
     * Returns true if a lock prompt was launched.
     */
    @Suppress("DEPRECATION")
    fun requireUnlockIfNeeded(activity: Activity): Boolean {
        if (!Prefs.appLock(activity)) return false
        val graceMs = Prefs.lockTimeoutSec(activity) * 1000L
        if (graceMs > 0L && System.currentTimeMillis() - lastUnlockedAt < graceMs) return false
        val km = activity.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager ?: return false
        if (!km.isKeyguardSecure) return false
        val intent = km.createConfirmDeviceCredentialIntent(
            activity.getString(R.string.app_lock_title),
            activity.getString(R.string.app_lock_desc_prompt)
        ) ?: return false
        activity.startActivityForResult(intent, REQ_APP_LOCK)
        return true
    }
}
