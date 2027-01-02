package com.md.clouddrive

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.work.*
import org.drinkless.tdlib.TdApi
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Smart Folder Sync & Instant Auto-Upload Engine (v10.0):
 * - Per-folder Auto-Upload ON/OFF toggle
 * - Real-time MediaStore ContentObserver (debounced 3s) + WorkManager ContentUriTrigger
 *   so newly created/downloaded files in any enabled folder auto-upload immediately
 * - Periodic WorkManager fallback with Wi-Fi / Charging constraints
 */
object SyncEngine {

    const val WORK_TAG = "telecloud_sync"
    const val WORK_TAG_INSTANT = "telecloud_sync_instant"

    data class FolderStats(
        val totalFiles: Int,
        val totalBytes: Long,
        val photoCount: Int,
        val videoCount: Int,
        val audioCount: Int,
        val docCount: Int,
        val syncedFiles: Int,
        val syncedBytes: Long,
        val remainingFiles: Int,
        val remainingBytes: Long
    ) {
        val percent: Int get() = if (totalFiles <= 0) 100 else ((syncedFiles * 100L) / totalFiles).toInt().coerceIn(0, 100)
    }


    private data class TreeFile(val uri: Uri, val mod: Long, val mime: String, val name: String, val size: Long, val relSub: String)

    private fun walkTreeFiles(
        ctx: Context,
        treeUri: Uri,
        parentDocId: String,
        relSub: String,
        out: MutableList<TreeFile>,
        depth: Int = 0
    ) {
        if (depth > 6 || out.size >= 5000) return
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        try {
            ctx.contentResolver.query(
                childrenUri,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_SIZE
                ), null, null, null
            )?.use { c ->
                while (c.moveToNext() && out.size < 5000) {
                    val docId = c.getString(0) ?: continue
                    val mod = c.getLong(1)
                    val mime = (c.getString(2) ?: "").lowercase(Locale.US)
                    val name = c.getString(3) ?: ""
                    val sz = c.getLong(4).coerceAtLeast(0L)
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR.lowercase(Locale.US)) {
                        val nextRel = if (relSub.isEmpty()) name else "$relSub/$name"
                        walkTreeFiles(ctx, treeUri, docId, nextRel, out, depth + 1)
                    } else {
                        val fileUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                        out.add(TreeFile(fileUri, mod, mime, name, sz, relSub))
                    }
                }
            }
        } catch (_: Exception) {}
    }

    /** Computes exact per-folder file counts, total size, synced vs remaining breakdown. */
    fun computeFolderStats(ctx: Context, cfg: Prefs.SyncFolder): FolderStats {
        val destId = if (cfg.destChatId == 0L) Td.savedChatId() else cfg.destChatId
        var totalFiles = 0; var totalBytes = 0L
        var photos = 0; var videos = 0; var audios = 0; var docs = 0
        var syncedFiles = 0; var syncedBytes = 0L
        try {
            val treeUri = Uri.parse(cfg.treeUri)
            val root = DocumentsContract.buildChildDocumentsUriUsingTree(
                treeUri, DocumentsContract.getTreeDocumentId(treeUri)
            )
            ctx.contentResolver.query(
                root,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_SIZE
                ), null, null, null
            )?.use { c ->
                while (c.moveToNext()) {
                    val mod = c.getLong(1)
                    val mime = (c.getString(2) ?: "").lowercase(Locale.US)
                    val name = c.getString(3) ?: ""
                    val sz = c.getLong(4).coerceAtLeast(0L)
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR.lowercase(Locale.US)) continue
                    totalFiles++
                    totalBytes += sz
                    when {
                        mime.startsWith("image/") -> photos++
                        mime.startsWith("video/") -> videos++
                        mime.startsWith("audio/") -> audios++
                        else -> docs++
                    }
                    // "Synced" = actually uploaded (signature) — or, for new-files-only
                    // folders, anything modified before the enable baseline.
                    val alreadySynced = (destId != 0L && name.isNotEmpty() && sz > 0 && Prefs.hasUploadSignature(ctx, destId, name, sz)) ||
                        (!cfg.uploadExisting && cfg.lastSync > 0L && mod in 1 until cfg.lastSync)
                    if (alreadySynced) {
                        syncedFiles++
                        syncedBytes += sz
                    }
                }
            }
        } catch (_: Exception) {}
        val remFiles = (totalFiles - syncedFiles).coerceAtLeast(0)
        val remBytes = (totalBytes - syncedBytes).coerceAtLeast(0L)
        return FolderStats(totalFiles, totalBytes, photos, videos, audios, docs, syncedFiles, syncedBytes, remFiles, remBytes)
    }

    /** Posts a bold, unmistakable folder header divider in Saved Messages before syncing a batch. */
    fun postFolderHeaderBanner(destChatId: Long, folderLabel: String, batchCount: Int, batchBytes: Long) {
        try {
            val cleanName = folderLabel.substringAfterLast('/').ifBlank { folderLabel }
            val tag = cleanName.replace(Regex("[^a-zA-Z0-9_]"), "_").take(28).ifBlank { "Folder" }
            val headerLine = "📂 ━━━  ${cleanName.uppercase(Locale.US)}  ━━━"
            val body = "$headerLine\n📁 Folder: /$folderLabel\n📦 Syncing: $batchCount new file(s) (${Media.formatBytes(batchBytes)})\n🏷 #TC_$tag #TeleCloudSync"
            val boldEntity = TdApi.TextEntity(0, headerLine.length, TdApi.TextEntityTypeBold())
            val msg = TdApi.SendMessage().apply {
                chatId = destChatId
                inputMessageContent = TdApi.InputMessageText(
                    TdApi.FormattedText(body, arrayOf(boldEntity)),
                    null,
                    true
                )
            }
            Td.sendSync(msg, 15)
        } catch (_: Exception) {}
    }

    @Volatile private var observerRegistered = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingDebounce: Runnable? = null

    fun addFolder(ctx: Context, treeUri: Uri, destChatId: Long, autoUpload: Boolean = true, uploadExisting: Boolean = true, subFolder: String = "") {
        val list = Prefs.syncFolders(ctx)
        val uriStr = treeUri.toString()
        list.removeAll { it.treeUri == uriStr }
        val label = try {
            Uri.parse(uriStr).lastPathSegment?.substringAfterLast(':') ?: "Folder"
        } catch (_: Exception) { "Folder" }
        // uploadExisting=true -> lastSync=0 so every file (existing + new) is scanned;
        // uploadExisting=false -> baseline at now, only files added after this are synced.
        val baseline = if (uploadExisting) 0L else System.currentTimeMillis()
        val normSub = CloudSubfolderHelper.normalizePath(subFolder.ifBlank { label.substringAfterLast("/") })
        if (normSub.isNotBlank()) Prefs.addSubFolder(ctx, destChatId, normSub)
        list.add(Prefs.SyncFolder(uriStr, normSub.ifBlank { label }, destChatId, baseline, 0, autoUpload, uploadExisting, normSub))
        Prefs.saveSyncFolders(ctx, list)
        if (autoUpload) {
            Prefs.setSyncOn(ctx, true)
            schedule(ctx)
            startRealtimeWatcher(ctx)
        }
    }

    fun setFolderAutoUpload(ctx: Context, treeUri: String, enabled: Boolean) {
        val list = Prefs.syncFolders(ctx)
        val idx = list.indexOfFirst { it.treeUri == treeUri }
        if (idx >= 0) {
            val cur = list[idx]
            list[idx] = cur.copy(
                autoUpload = enabled,
                lastSync = if (enabled && cur.lastSync == 0L) System.currentTimeMillis() else cur.lastSync
            )
            Prefs.saveSyncFolders(ctx, list)
        }
        val anyEnabled = list.any { it.autoUpload }
        if (anyEnabled) {
            if (Prefs.syncOn(ctx)) {
                schedule(ctx)
                startRealtimeWatcher(ctx)
            }
            if (enabled) syncNow(ctx)
        } else {
            WorkManager.getInstance(ctx).cancelUniqueWork(WORK_TAG_INSTANT)
        }
    }

    fun removeFolder(ctx: Context, treeUri: String) {
        val list = Prefs.syncFolders(ctx)
        list.removeAll { it.treeUri == treeUri }
        Prefs.saveSyncFolders(ctx, list)
        if (list.none { it.autoUpload }) {
            WorkManager.getInstance(ctx).cancelUniqueWork(WORK_TAG_INSTANT)
        }
    }

    fun folders(ctx: Context) = Prefs.syncFolders(ctx)

    fun schedule(ctx: Context) {
        val wm = WorkManager.getInstance(ctx)
        if (!Prefs.syncOn(ctx) || Prefs.syncFolders(ctx).none { it.autoUpload }) {
            wm.cancelUniqueWork(WORK_TAG)
            wm.cancelUniqueWork(WORK_TAG_INSTANT)
            return
        }
        val interval = Prefs.syncInterval(ctx).toLong().coerceAtLeast(15L)
        val constraints = buildConstraints(ctx)
        val req = PeriodicWorkRequestBuilder<SyncWorker>(interval, TimeUnit.MINUTES)
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.LINEAR, 5, TimeUnit.MINUTES)
            .build()
        wm.enqueueUniquePeriodicWork(WORK_TAG, ExistingPeriodicWorkPolicy.UPDATE, req)
        scheduleContentTrigger(ctx)
    }

    /** Background WorkManager trigger that wakes up when new media/files appear on device. */
    fun scheduleContentTrigger(ctx: Context) {
        if (!Prefs.syncOn(ctx) || Prefs.syncFolders(ctx).none { it.autoUpload }) return
        try {
            val c = Constraints.Builder()
                .setRequiredNetworkType(
                    if (Prefs.syncWifiOnly(ctx)) NetworkType.UNMETERED else NetworkType.CONNECTED
                )
                .setRequiresCharging(Prefs.syncCharging(ctx))
                .addContentUriTrigger(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true)
                .addContentUriTrigger(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true)
                .addContentUriTrigger(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, true)
                .addContentUriTrigger(MediaStore.Files.getContentUri("external"), true)
                .setTriggerContentUpdateDelay(3, TimeUnit.SECONDS)
                .setTriggerContentMaxDelay(15, TimeUnit.SECONDS)
                .build()
            val req = OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(c)
                .build()
            WorkManager.getInstance(ctx).enqueueUniqueWork(
                WORK_TAG_INSTANT,
                ExistingWorkPolicy.REPLACE,
                req
            )
        } catch (_: Exception) {}
    }

    /** Live foreground ContentObserver for instant detection while app is alive. */
    fun startRealtimeWatcher(ctx: Context) {
        val app = ctx.applicationContext
        if (!Prefs.syncOn(app) || Prefs.syncFolders(app).none { it.autoUpload }) return
        scheduleContentTrigger(app)
        if (observerRegistered) return
        observerRegistered = true
        val obs = object : ContentObserver(mainHandler) {
            override fun onChange(selfChange: Boolean) {
                if (!Prefs.syncOn(app) || Prefs.syncFolders(app).none { it.autoUpload }) return
                pendingDebounce?.let { mainHandler.removeCallbacks(it) }
                val r = Runnable { syncNow(app) }
                pendingDebounce = r
                mainHandler.postDelayed(r, 3000L)
            }
        }
        try {
            val cr = app.contentResolver
            cr.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, obs)
            cr.registerContentObserver(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, obs)
            cr.registerContentObserver(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, true, obs)
            cr.registerContentObserver(MediaStore.Files.getContentUri("external"), true, obs)
        } catch (_: Exception) {}
    }

    private fun buildConstraints(ctx: Context): Constraints = Constraints.Builder()
        .setRequiredNetworkType(
            if (Prefs.syncWifiOnly(ctx)) NetworkType.UNMETERED else NetworkType.CONNECTED
        )
        .setRequiresCharging(Prefs.syncCharging(ctx))
        .build()

    /** Run one sync pass immediately. forceAll=true re-scans existing files too (manual "upload remaining"). */
    fun syncNow(ctx: Context, forceAll: Boolean = false) {
        val wm = WorkManager.getInstance(ctx)
        val req = OneTimeWorkRequestBuilder<SyncWorker>()
            .setInputData(workDataOf("forceAll" to forceAll))
            .build()
        wm.enqueueUniqueWork("${WORK_TAG}_now", ExistingWorkPolicy.REPLACE, req)
    }

    class SyncWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

        override suspend fun doWork(): Result {
            val ctx = applicationContext
            Td.init(ctx)
            val savedId = Td.ensureSavedMessagesChat()
            if (savedId == 0L) return Result.retry()

            val activeFolders = Prefs.syncFolders(ctx).filter { it.autoUpload }
            if (activeFolders.isEmpty()) return Result.success()

            val forceAll = inputData.getBoolean("forceAll", false)
            var enqueuedTotal = 0
            for (f in activeFolders) {
                enqueuedTotal += scanAndEnqueue(ctx, f, savedId, forceAll)
            }

            if (enqueuedTotal > 0 || UploadQueue.pending(ctx).isNotEmpty()) {
                val uploaded = UploadQueue.runAllBlocking(ctx, isSync = true)
                if (uploaded > 0) notifyDone(uploaded)
            }
            // Re-arm background content trigger for the next new file
            scheduleContentTrigger(ctx)
            return Result.success()
        }

        private fun notifyDone(count: Int) {
            try {
                val nm = applicationContext.getSystemService(NotificationManager::class.java)
                if (android.os.Build.VERSION.SDK_INT >= 26) {
                    nm.createNotificationChannel(
                        NotificationChannel("sync", "TeleCloud Sync", NotificationManager.IMPORTANCE_LOW)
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

        private fun scanAndEnqueue(ctx: Context, cfg: Prefs.SyncFolder, savedId: Long, forceAll: Boolean = false): Int {
            val destId = if (cfg.destChatId == 0L) savedId else cfg.destChatId
            if (destId == 0L) return 0

            val treeFiles = mutableListOf<TreeFile>()
            try {
                val treeUri = Uri.parse(cfg.treeUri)
                walkTreeFiles(ctx, treeUri, DocumentsContract.getTreeDocumentId(treeUri), "", treeFiles, 0)
            } catch (_: Exception) {
                return 0
            }
            val files = treeFiles.map { Triple(it.uri, it.mod, Pair(it.name, it.size)) }
            val relByUri = treeFiles.associate { it.uri.toString() to it.relSub }

            val (safeOk, _) = TelegramSafetyGuard.canSendNow(ctx, isAutoSync = true)
            if (!safeOk) return 0

            val toQueue = mutableListOf<Triple<Uri, String, Long>>()
            // The mod-baseline filter only applies to "new files only" folders. For
            // uploadExisting folders (and force-all runs) every un-uploaded file is
            // re-considered: signature + queue dedup decide what actually uploads.
            val useBaseline = !cfg.uploadExisting && !forceAll
            for ((uri, mod, meta) in files) {
                if (useBaseline && cfg.lastSync > 0L && mod in 1 until cfg.lastSync) continue
                if (UploadQueue.contains(ctx, uri.toString(), destId)) continue
                if (meta.first.isNotEmpty() && meta.second > 0 && Prefs.hasUploadSignature(ctx, destId, meta.first, meta.second)) {
                    continue
                }
                toQueue.add(Triple(uri, meta.first, meta.second))
            }

            if (toQueue.isNotEmpty()) {
                val batchBytes = toQueue.sumOf { it.third.coerceAtLeast(0L) }
                postFolderHeaderBanner(destId, cfg.label, toQueue.size, batchBytes)
            }

            val targetSub = CloudSubfolderHelper.normalizePath(cfg.subFolder.ifBlank { cfg.label.substringAfterLast("/") })
            if (targetSub.isNotBlank()) Prefs.addSubFolder(ctx, destId, targetSub)
            val dirTag = CloudSubfolderHelper.buildDirTag(targetSub)
            val folderTag = targetSub.replace(Regex("[^a-zA-Z0-9_]"), "_").take(28).ifBlank { "Folder" }
            val syncCaption = if (dirTag.isNotBlank()) "$dirTag\n#TC_$folderTag" else "#TC_$folderTag · /${cfg.label}"
            var queuedCount = 0
            for ((uri, _, _) in toQueue) {
                val rel = relByUri[uri.toString()].orEmpty()
                val fullSub = CloudSubfolderHelper.normalizePath(
                    listOf(targetSub, rel).filter { it.isNotBlank() }.joinToString("/")
                )
                if (fullSub.isNotBlank()) Prefs.addSubFolder(ctx, destId, fullSub)
                val fullDirTag = CloudSubfolderHelper.buildDirTag(fullSub)
                val fileCap = if (fullDirTag.isNotBlank()) "$fullDirTag\n#TC_$folderTag" else syncCaption
                UploadQueue.enqueue(ctx, uri, destId, fromSync = true, caption = fileCap)
                queuedCount++
            }

            val list = Prefs.syncFolders(ctx)
            val idx = list.indexOfFirst { it.treeUri == cfg.treeUri }
            if (idx >= 0) {
                list[idx] = list[idx].copy(
                    lastSync = System.currentTimeMillis(),
                    lastCount = list[idx].lastCount + queuedCount
                )
                Prefs.saveSyncFolders(ctx, list)
            }
            return queuedCount
        }
    }
}
