package com.md.clouddrive

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Build
import android.os.Bundle

/**
 * App lock gate. Enforces the "App lock" Settings toggle with a
 * biometric / device-credential unlock screen:
 *  - on cold start, and
 *  - every time the app returns to the foreground,
 * until the user unlocks (per process life).
 */
object AppLock {

    /** Unlocked for this process run. */
    @Volatile
    var unlocked = false

    private var started = 0          // activity started count
    private var locking = false      // LockActivity currently on screen

    /** Register the global lifecycle hook. Call once from TeleApp. */
    fun install(app: Application) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: Activity) {
                started++
                if (started == 1) onForeground(a)
            }

            override fun onActivityStopped(a: Activity) {
                started--
                if (started <= 0) started = 0
            }

            override fun onActivityResumed(a: Activity) {
                if (a is LockActivity) locking = true
            }

            override fun onActivityPaused(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, out: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {
                if (a is LockActivity) locking = false
            }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
        })
    }

    private fun onForeground(a: Activity) {
        if (!Prefs.appLock(a)) return
        if (AppLock.unlocked) return
        if (locking || a is LockActivity) return
        locking = true
        a.startActivity(Intent(a, LockActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        })
        a.overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
    }

    fun markUnlocked() {
        unlocked = true
        locking = false
    }

    /** Forget the unlock (Settings turns the lock off, logout...). */
    fun reset() {
        unlocked = false
        locking = false
    }

    /** Device has fingerprint / face or a screen lock to fall back on. */
    fun hardwareAvailable(a: Activity): Boolean {
        val bm = androidx.biometric.BiometricManager.from(a)
        val res = if (Build.VERSION.SDK_INT >= 30)
            bm.canAuthenticate(
                androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
                        or androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
            )
        else
            @Suppress("DEPRECATION") bm.canAuthenticate()
        return res == androidx.biometric.BiometricManager.BIOMETRIC_SUCCESS ||
            res == androidx.biometric.BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED
    }
}
