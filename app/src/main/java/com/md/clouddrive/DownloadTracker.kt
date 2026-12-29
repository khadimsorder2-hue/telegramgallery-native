package com.md.clouddrive

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.drinkless.tdlib.TdApi
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Live Download telemetry tracker (speed, ETA, percentage, file count)
 * backed by TDLib UpdateFile events + live Android system notifications.
 */
object DownloadTracker {

    data class DownloadStats(
        val isActive: Boolean = false,
        val fileId: Int = 0,
        val fileName: String = "",
        val completedFiles: Int = 0,
        val totalFiles: Int = 0,
        val bytesDone: Long = 0L,
        val bytesTotal: Long = 0L,
        val speedBytesPerSec: Double = 0.0,
        val etaSeconds: Long = 0L
    ) {
        val percent: Int
            get() = if (bytesTotal > 0L) ((bytesDone * 100L) / bytesTotal).toInt().coerceIn(0, 100) else 0
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<(DownloadStats) -> Unit>()
    private val activeFileIds = ConcurrentHashMap.newKeySet<Int>()

    @Volatile var currentStats: DownloadStats = DownloadStats()
        private set

    @Volatile private var appCtx: Context? = null
    @Volatile private var lastBytes = 0L
    @Volatile private var lastTimeMs = 0L
    @Volatile private var emaSpeed = 0.0
    @Volatile private var hookRegistered = false

    fun isActiveFile(fileId: Int): Boolean = activeFileIds.contains(fileId)

    fun addListener(l: (DownloadStats) -> Unit) {
        listeners.addIfAbsent(l)
        mainHandler.post { l(currentStats) }
    }

    fun removeListener(l: (DownloadStats) -> Unit) {
        listeners.remove(l)
    }

    private fun emit(stats: DownloadStats, notify: Boolean = true) {
        currentStats = stats
        mainHandler.post {
            for (l in listeners) {
                try { l(stats) } catch (_: Exception) {}
            }
        }
        val ctx = appCtx ?: return
        if (notify && stats.isActive) {
            TransferNotificationHelper.showDownloadProgress(ctx, stats)
        }
    }

    private val tdFileListener: (TdApi.File) -> Unit = { f ->
        if (activeFileIds.contains(f.id)) {
            val loc = f.local
            val total = f.expectedSize.toLong().takeIf { it > 0L } ?: f.size.toLong().coerceAtLeast(1L)
            val done = loc?.downloadedSize?.toLong()?.coerceAtMost(total) ?: 0L
            val now = System.currentTimeMillis()
            val dt = (now - lastTimeMs).coerceAtLeast(1L)
            if (dt >= 350L || done >= total) {
                val delta = (done - lastBytes).coerceAtLeast(0L)
                val inst = (delta * 1000.0) / dt
                emaSpeed = if (emaSpeed <= 1.0) inst else (emaSpeed * 0.65 + inst * 0.35)
                lastBytes = done
                lastTimeMs = now
                val rem = (total - done).coerceAtLeast(0L)
                val eta = if (emaSpeed > 512.0) (rem / emaSpeed).toLong() else 0L
                emit(
                    currentStats.copy(
                        isActive = true,
                        fileId = f.id,
                        bytesDone = done,
                        bytesTotal = total,
                        speedBytesPerSec = emaSpeed,
                        etaSeconds = eta
                    )
                )
            }
        }
    }

    fun begin(ctx: Context, fileId: Int, fileName: String, totalBytes: Long, completedFiles: Int = 0, totalFiles: Int = 1) {
        appCtx = ctx.applicationContext
        if (!hookRegistered) {
            hookRegistered = true
            Td.addFileListener(tdFileListener)
        }
        activeFileIds.add(fileId)
        lastBytes = 0L
        lastTimeMs = System.currentTimeMillis()
        emaSpeed = 0.0
        val stats = DownloadStats(
            isActive = true,
            fileId = fileId,
            fileName = fileName,
            completedFiles = completedFiles,
            totalFiles = totalFiles,
            bytesDone = 0L,
            bytesTotal = totalBytes.coerceAtLeast(1L),
            speedBytesPerSec = 0.0,
            etaSeconds = 0L
        )
        emit(stats, notify = false)
        TransferNotificationHelper.showDownloadProgress(ctx.applicationContext, stats, force = true)
    }

    fun finish(ctx: Context, fileId: Int, success: Boolean, label: String, count: Int = 1, showDoneNotif: Boolean = true) {
        activeFileIds.remove(fileId)
        if (activeFileIds.isEmpty()) {
            emit(DownloadStats(isActive = false), notify = false)
            if (success && showDoneNotif) {
                TransferNotificationHelper.showDownloadDone(ctx.applicationContext, label, count)
            } else {
                TransferNotificationHelper.clearDownloadProgress(ctx.applicationContext)
            }
        }
    }
}
