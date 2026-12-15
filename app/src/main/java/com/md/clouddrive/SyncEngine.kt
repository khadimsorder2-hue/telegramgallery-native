package com.md.clouddrive

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.work.*
import org.drinkless.tdlib.TdApi
import java.util.concurrent.TimeUnit

/**
 * Folder sync engine:
 *  - user picks a device folder (SAF tree)
 *  - TeleCloud uploads every file inside it to the chosen destination
 *    (Saved Messages or a cloud folder)
 *  - optional periodic re-sync keeps the cloud copy up to date
 *  - master on/off toggle lives in Settings
 *
 * Low-RAM friendly: scans run sequentially on one background thread,
 * files are streamed through a small temp file, deleted right after upload.
 */
object SyncEngine {

    const val WORK_TAG = "telecloud_sync"

    /** Register a new synced folder (dedupe by treeUri). */
    fun addFolder(ctx: Context, treeUri: Uri, destChatId: Long) {
        val list = Prefs.syncFolders(ctx)
        val uriStr = treeUri.toString()
        list.removeAll { it.treeUri == uriStr }
        val label = try {
            Uri.parse(uriStr).lastPathSegment?.substringAfterLast(':') ?: "Folder"
        } catch (_: Exception) { "Folder" }
        list.add(Prefs.SyncFolder(uriStr, label, destChatId, 0L, 0))
        Prefs.saveSyncFolders(ctx, list)
    }

    fun removeFolder(ctx: Context, treeUri: String) {
        val list = Prefs.syncFolders(ctx)
        list.removeAll { it.treeUri == treeUri }
        Prefs.saveSyncFolders(ctx, list)
    }

    fun folders(ctx: Context) = Prefs.syncFolders(ctx)

    /** Start periodic background work according to settings. */
    fun schedule(ctx: Context) {
        val wm = WorkManager.getInstance(ctx)
        if (!Prefs.syncOn(ctx)) {
            wm.cancelUniqueWork(WORK_TAG)
            return
        }
        val interval = Prefs.syncInterval(ctx).toLong().coerceAtLeast(15L)
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(
                if (Prefs.syncWifiOnly(ctx)) NetworkType.UNMETERED else NetworkType.CONNECTED
            )
            .setRequiresCharging(Prefs.syncCharging(ctx))
            .build()
        val req = PeriodicWorkRequestBuilder<SyncWorker>(interval, TimeUnit.MINUTES)
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.LINEAR, 5, TimeUnit.MINUTES)
            .build()
        wm.enqueueUniquePeriodicWork(
            WORK_TAG,
            ExistingPeriodicWorkPolicy.UPDATE,
            req
        )
    }

    /** Run one sync pass immediately (foreground from UI). */
    fun syncNow(ctx: Context) {
        val wm = WorkManager.getInstance(ctx)
        val req = OneTimeWorkRequestBuilder<SyncWorker>().build()
        wm.enqueueUniqueWork("${WORK_TAG}_now", ExistingWorkPolicy.REPLACE, req)
    }

    // ------------------------------------------------------------------
    // Worker
    // ------------------------------------------------------------------

    class SyncWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

        override suspend fun doWork(): Result {
            if (!Prefs.syncOn(applicationContext)) return Result.success()
            val folders = Prefs.syncFolders(applicationContext)
            var uploaded = 0
            for (f in folders) {
                uploaded += syncOneFolder(f)
            }
            if (uploaded > 0) notifyDone(uploaded)
            return Result.success()
        }

        private fun notifyDone(count: Int) {
            try {
                val nm = applicationContext.getSystemService(NotificationManager::class.java)
                if (android.os.Build.VERSION.SDK_INT >= 26) {
                    nm.createNotificationChannel(
                        NotificationChannel("sync", "Sync", NotificationManager.IMPORTANCE_LOW)
                    )
                }
                val n = android.app.Notification.Builder(applicationContext, "sync")
                    .setSmallIcon(R.drawable.ic_sync)
                    .setContentTitle(applicationContext.getString(R.string.sync_done_title))
                    .setContentText(applicationContext.getString(R.string.sync_done_text, count))
                    .setAutoCancel(true)
                    .build()
                if (Prefs.notif(applicationContext)) nm.notify(20, n)
            } catch (_: Exception) {}
        }

        /** Returns number of files uploaded this pass. */
        private fun syncOneFolder(cfg: Prefs.SyncFolder): Int {
            val ctx = applicationContext
            val destId = if (cfg.destChatId == 0L) Td.myUserId else cfg.destChatId
            if (destId == 0L) return 0
            var uploaded = 0
            val files = mutableListOf<Pair<Uri, Long>>()
            try {
                val root = DocumentsContract.buildChildDocumentsUriUsingTree(
                    Uri.parse(cfg.treeUri), DocumentsContract.getTreeDocumentId(Uri.parse(cfg.treeUri))
                )
                ctx.contentResolver.query(
                    root,
                    arrayOf(
                        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        DocumentsContract.Document.COLUMN_LAST_MODIFIED,
                        DocumentsContract.Document.COLUMN_MIME_TYPE
                    ), null, null, null
                )?.use { c ->
                    while (c.moveToNext()) {
                        val id = c.getString(0)
                        val mod = c.getLong(1)
                        val mime = c.getString(2)
                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) continue
                        val fileUri = DocumentsContract.buildDocumentUriUsingTree(
                            Uri.parse(cfg.treeUri), id
                        )
                        files.add(Pair(fileUri, mod))
                    }
                }
            } catch (e: Exception) { return 0 }

            var lastCount = 0
            for ((uri, mod) in files) {
                // only upload files newer than last sync (first pass: all)
                if (cfg.lastSync > 0 && mod in 1 until cfg.lastSync) continue
                if (UploadQueue.contains(applicationContext, uri.toString(), destId)) continue
                UploadQueue.enqueue(applicationContext, uri, destId, fromSync = true)
                lastCount++
            }
            uploaded = lastCount

            // mark sync time
            val list = Prefs.syncFolders(ctx)
            for (f in list) {
                if (f.treeUri == cfg.treeUri) {
                    val idx = list.indexOf(f)
                    list[idx] = f.copy(lastSync = System.currentTimeMillis(), lastCount = lastCount)
                }
            }
            Prefs.saveSyncFolders(ctx, list)
            return uploaded
        }
    }
}
