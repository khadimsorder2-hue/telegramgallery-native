package com.md.clouddrive

import android.app.Activity
import android.app.Application
import android.os.Bundle
import java.util.WeakHashMap

/**
 * Application entry point: applies saved Light (Material 3 Colorful) / Dark / AMOLED Black theme
 * globally and automatically recreates any back-stack Activity if the user changed theme or accent.
 */
class TeleCloudApp : Application() {

    private val activityThemeVersion = WeakHashMap<Activity, Int>()

    override fun onCreate() {
        super.onCreate()
        ThemeHelper.applyNightMode(this)

        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                activityThemeVersion[activity] = Prefs.themeVersion(activity)
                if (!ThemeHelper.isAlwaysDarkActivity(activity)) {
                    when {
                        ThemeHelper.isAmoled(activity) -> activity.setTheme(R.style.Theme_TeleCloud_Black)
                        ThemeHelper.isLight(activity) -> activity.setTheme(R.style.Theme_TeleCloud_Light)
                        else -> activity.setTheme(R.style.Theme_TeleCloud)
                    }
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
                if (!ThemeHelper.isAlwaysDarkActivity(activity)) {
                    val savedVer = activityThemeVersion[activity]
                    val currentVer = Prefs.themeVersion(activity)
                    if (savedVer != null && savedVer != currentVer) {
                        activityThemeVersion[activity] = currentVer
                        activity.recreate()
                        return
                    }
                }
                ThemeHelper.applySystemBars(activity)
                activity.window?.decorView?.post {
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        ThemeHelper.applyActivitySkin(activity)
                    }
                }
            }

            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {
                activityThemeVersion.remove(activity)
            }
        })
    }
}
