package com.md.clouddrive

import android.app.Activity
import android.app.Application
import android.os.Bundle

/**
 * Application entry point: applies saved Dark/Light theme globally
 * and skins every Activity automatically via ActivityLifecycleCallbacks.
 */
class TeleCloudApp : Application() {

    override fun onCreate() {
        super.onCreate()
        ThemeHelper.applyNightMode(this)

        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                if (!ThemeHelper.isAlwaysDarkActivity(activity) && ThemeHelper.isLight(activity)) {
                    activity.setTheme(R.style.Theme_TeleCloud_Light)
                }
            }

            override fun onActivityStarted(activity: Activity) {
                activity.window?.decorView?.post {
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        ThemeHelper.applyActivitySkin(activity)
                    }
                }
            }

            override fun onActivityResumed(activity: Activity) {
                ThemeHelper.applySystemBars(activity)
            }

            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }
}
