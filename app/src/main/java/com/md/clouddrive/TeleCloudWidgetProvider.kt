package com.md.clouddrive

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews

/**
 * Home Screen Quick Actions Widget (v15.0):
 * 1-tap Upload, Scan to PDF, AI Gallery, and Offline Hub directly from the Android Home Screen.
 */
class TeleCloudWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        for (id in appWidgetIds) {
            val views = RemoteViews(context.packageName, R.layout.widget_telecloud)

            fun pi(cls: Class<*>, reqCode: Int): PendingIntent {
                val i = Intent(context, cls).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                }
                return PendingIntent.getActivity(
                    context, reqCode, i,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            }

            views.setOnClickPendingIntent(R.id.wBtnHome, pi(SplashActivity::class.java, 501))
            views.setOnClickPendingIntent(R.id.wBtnScan, pi(DocScannerActivity::class.java, 502))
            views.setOnClickPendingIntent(R.id.wBtnAi, pi(AiGalleryActivity::class.java, 503))
            views.setOnClickPendingIntent(R.id.wBtnOffline, pi(OfflineHubActivity::class.java, 504))
            appWidgetManager.updateAppWidget(id, views)
        }
    }
}
