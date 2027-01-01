package com.md.clouddrive

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat

/**
 * Unified system notification helper for live Upload, Sync, and Download progress & completion.
 * Throttles ongoing updates (~400ms) to avoid Android NotificationManager rate limits.
 */
object TransferNotificationHelper {

    private const val CH_PROGRESS = "telecloud_transfers_live"
    private const val CH_DONE = "telecloud_transfers_done"
    private const val ID_UPLOAD = 101
    private const val ID_UPLOAD_DONE = 102
    private const val ID_DOWNLOAD = 103
    private const val ID_DOWNLOAD_DONE = 104
    private const val ID_BG_AUDIO = 105

    @Volatile private var lastUploadNotifMs = 0L
    @Volatile private var lastDownloadNotifMs = 0L

    private fun ensureChannels(ctx: Context): NotificationManager? {
        if (!Prefs.notif(ctx)) return null
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (nm.getNotificationChannel(CH_PROGRESS) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CH_PROGRESS, "Live Transfers", NotificationManager.IMPORTANCE_LOW).apply {
                        setShowBadge(false)
                        enableVibration(false)
                        setSound(null, null)
                    }
                )
            }
            if (nm.getNotificationChannel(CH_DONE) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CH_DONE, "Transfer Alerts", NotificationManager.IMPORTANCE_DEFAULT)
                )
            }
        }
        return nm
    }

    private fun monitorPendingIntent(ctx: Context): PendingIntent {
        val intent = Intent(ctx, UploadActivity::class.java).apply {
            putExtra("monitorOnly", true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        return PendingIntent.getActivity(
            ctx, 10, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun showUploadProgress(ctx: Context, stats: UploadQueue.TransferStats, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastUploadNotifMs < 450L) return
        lastUploadNotifMs = now
        val nm = ensureChannels(ctx) ?: return

        val pct = stats.overallPercent
        val verb = if (stats.isPaused) "Paused" else if (stats.isSync) "Syncing" else "Uploading"
        val title = "$verb ${stats.completedFiles}/${stats.totalFiles}  •  $pct%"
        val speedStr = Media.formatSpeed(stats.speedBytesPerSec)
        val etaStr = Media.formatEta(stats.etaSeconds)
        val body = buildString {
            if (stats.currentFileName.isNotBlank()) append(stats.currentFileName).append("  •  ")
            append(speedStr)
            if (etaStr != "—") append("  •  ").append(etaStr).append(" left")
        }

        val notif = NotificationCompat.Builder(ctx, CH_PROGRESS)
            .setSmallIcon(if (stats.isSync) R.drawable.ic_sync else R.drawable.ic_upload)
            .setContentTitle(title)
            .setContentText(body)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setProgress(100, pct, pct == 0 && !stats.isPaused)
            .setContentIntent(monitorPendingIntent(ctx))
            .build()
        try { nm.notify(ID_UPLOAD, notif) } catch (_: SecurityException) {}
    }

    fun clearUploadProgress(ctx: Context) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        try { nm.cancel(ID_UPLOAD) } catch (_: Exception) {}
    }

    fun showUploadDone(ctx: Context, completed: Int, failed: Int, isSync: Boolean) {
        clearUploadProgress(ctx)
        val nm = ensureChannels(ctx) ?: return
        val title = if (isSync) "TeleCloud Sync Complete" else "TeleCloud Upload Complete"
        val body = if (failed > 0) {
            "$completed uploaded  •  $failed failed"
        } else {
            "$completed file${if (completed == 1) "" else "s"} safely stored in Telegram Cloud"
        }
        val notif = NotificationCompat.Builder(ctx, CH_DONE)
            .setSmallIcon(if (isSync) R.drawable.ic_sync else R.drawable.ic_check)
            .setContentTitle(title)
            .setContentText(body)
            .setAutoCancel(true)
            .setContentIntent(monitorPendingIntent(ctx))
            .build()
        try { nm.notify(ID_UPLOAD_DONE, notif) } catch (_: SecurityException) {}
    }

    fun showDownloadProgress(ctx: Context, stats: DownloadTracker.DownloadStats, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastDownloadNotifMs < 450L) return
        lastDownloadNotifMs = now
        val nm = ensureChannels(ctx) ?: return

        val pct = stats.percent
        val countPart = if (stats.totalFiles > 1) " (${stats.completedFiles}/${stats.totalFiles})" else ""
        val title = "Downloading$countPart  •  $pct%"
        val speedStr = Media.formatSpeed(stats.speedBytesPerSec)
        val etaStr = Media.formatEta(stats.etaSeconds)
        val body = buildString {
            append(stats.fileName.ifBlank { "Telegram media" })
            if (stats.speedBytesPerSec > 0) append("  •  ").append(speedStr)
            if (etaStr != "—") append("  •  ").append(etaStr).append(" left")
        }

        val notif = NotificationCompat.Builder(ctx, CH_PROGRESS)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle(title)
            .setContentText(body)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setProgress(100, pct, pct == 0)
            .build()
        try { nm.notify(ID_DOWNLOAD, notif) } catch (_: SecurityException) {}
    }

    fun clearDownloadProgress(ctx: Context) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        try { nm.cancel(ID_DOWNLOAD) } catch (_: Exception) {}
    }

    fun showDownloadDone(ctx: Context, label: String, count: Int) {
        clearDownloadProgress(ctx)
        val nm = ensureChannels(ctx) ?: return
        val title = if (count > 1) "Saved $count files to device" else "Download complete"
        val notif = NotificationCompat.Builder(ctx, CH_DONE)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle(title)
            .setContentText(label)
            .setAutoCancel(true)
            .build()
        try { nm.notify(ID_DOWNLOAD_DONE, notif) } catch (_: SecurityException) {}
    }

    fun showBgAudioNotification(ctx: Context, title: String) {
        val nm = ensureChannels(ctx) ?: return
        val intent = Intent(ctx, ViewerActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        }
        val pi = PendingIntent.getActivity(ctx, 15, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notif = NotificationCompat.Builder(ctx, CH_PROGRESS)
            .setSmallIcon(R.drawable.ic_audio)
            .setContentTitle("Playing in background")
            .setContentText(title)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(pi)
            .build()
        try { nm.notify(ID_BG_AUDIO, notif) } catch (_: SecurityException) {}
    }

    fun clearBgAudioNotification(ctx: Context) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        try { nm.cancel(ID_BG_AUDIO) } catch (_: Exception) {}
    }

    private const val ID_BRIDGE = 106
    private const val ID_BRIDGE_DONE = 107
    @Volatile private var lastBridgeNotifMs = 0L

    fun showBridgeProgress(ctx: Context, title: String, detail: String, pct: Int, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastBridgeNotifMs < 600L) return
        lastBridgeNotifMs = now
        val nm = ensureChannels(ctx) ?: return
        val pi = PendingIntent.getActivity(
            ctx, 16,
            Intent(ctx, CloudBridgeHubActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(ctx, CH_PROGRESS)
            .setSmallIcon(R.drawable.ic_upload)
            .setContentTitle(title)
            .setContentText(detail)
            .setProgress(100, pct.coerceIn(0, 100), pct < 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(pi)
            .build()
        try { nm.notify(ID_BRIDGE, notif) } catch (_: Throwable) {}
    }

    fun showBridgeDone(ctx: Context, title: String, message: String) {
        val nm = ensureChannels(ctx) ?: return
        try { nm.cancel(ID_BRIDGE) } catch (_: Throwable) {}
        val pi = PendingIntent.getActivity(
            ctx, 17,
            Intent(ctx, CloudBridgeHubActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(ctx, CH_DONE)
            .setSmallIcon(R.drawable.ic_upload)
            .setContentTitle(title)
            .setContentText(message)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        try { nm.notify(ID_BRIDGE_DONE, notif) } catch (_: Throwable) {}
    }
}
