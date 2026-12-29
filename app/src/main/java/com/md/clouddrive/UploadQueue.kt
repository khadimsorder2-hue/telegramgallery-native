package com.md.clouddrive

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.util.Log
import org.drinkless.tdlib.TdApi
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Persistent upload queue with real-time byte-level telemetry:
 * live speed (EMA), ETA, uploaded file count, per-file progress, pause/resume,
 * per-file retry/remove, optional caption, and Original-Quality (Document) mode.
 */
object UploadQueue {

    const val STATE_PENDING = 0
    const val STATE_UPLOADING = 1
    const val STATE_DONE = 2
    const val STATE_FAILED = 3

    data class Entry(
        val uri: String,
        val chatId: Long,       // 0 = Saved Messages
        val name: String,
        val mime: String,
        val size: Long,
        val fromSync: Boolean,
        val state: Int,         // 0 pending, 1 uploading, 2 done, 3 failed
        val progress: Int = 0,  // 0..100
        val asDocument: Boolean = false,
        val caption: String = "",
        val error: String = "",
        val destFolderName: String = ""
    )

    data class TransferStats(
        val isRunning: Boolean = false,
        val isPaused: Boolean = false,
        val isSync: Boolean = false,
        val completedFiles: Int = 0,
        val failedFiles: Int = 0,
        val totalFiles: Int = 0,
        val currentFileName: String = "",
        val currentFileProgress: Int = 0,
        val currentBytesDone: Long = 0L,
        val currentBytesTotal: Long = 0L,
        val totalBytesDone: Long = 0L,
        val totalBytesAll: Long = 0L,
        val speedBytesPerSec: Double = 0.0,
        val etaSeconds: Long = 0L,
        val lastError: String? = null,
        val blockedReason: String? = null,
        val destFolderName: String = ""
    ) {
        val overallPercent: Int
            get() = when {
                totalBytesAll > 0L -> ((totalBytesDone * 100L) / totalBytesAll).toInt().coerceIn(0, 100)
                totalFiles > 0 -> ((completedFiles * 100) / totalFiles).coerceIn(0, 100)
                else -> 0
            }
    }

    private const val K_QUEUE = "upload_queue_v4"
    private val running = AtomicBoolean(false)
    private val paused = AtomicBoolean(false)
    private val cancelled = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<(TransferStats) -> Unit>()

    @Volatile var currentStats: TransferStats = TransferStats()
        private set

    fun addListener(l: (TransferStats) -> Unit) {
        listeners.addIfAbsent(l)
        mainHandler.post { l(currentStats) }
    }

    fun removeListener(l: (TransferStats) -> Unit) {
        listeners.remove(l)
    }

    private fun emitStats(stats: TransferStats) {
        currentStats = stats
        mainHandler.post {
            for (l in listeners) {
                try { l(stats) } catch (_: Exception) {}
            }
        }
    }

    // ------------------------------------------------------------------
    // persistence
    // ------------------------------------------------------------------

    @Synchronized
    private fun load(ctx: Context): MutableList<Entry> {
        val s = ctx.getSharedPreferences("telecloud_prefs", Context.MODE_PRIVATE)
            .getString(K_QUEUE, null) ?: return mutableListOf()
        return try {
            val a = JSONArray(s)
            MutableList(a.length()) { i ->
                val o = a.getJSONObject(i)
                Entry(
                    uri = o.getString("uri"),
                    chatId = o.optLong("chatId", 0L),
                    name = o.optString("name", "file"),
                    mime = o.optString("mime", "*/*"),
                    size = o.optLong("size", 0L),
                    fromSync = o.optBoolean("sync", false),
                    state = o.optInt("state", STATE_PENDING),
                    progress = o.optInt("progress", 0),
                    asDocument = o.optBoolean("asDoc", false),
                    caption = o.optString("caption", ""),
                    error = o.optString("error", ""),
                    destFolderName = o.optString("destFolder", "")
                )
            }
        } catch (_: Exception) { mutableListOf() }
    }

    @Synchronized
    private fun save(ctx: Context, list: List<Entry>) {
        val a = JSONArray()
        for (e in list) {
            val o = JSONObject()
            o.put("uri", e.uri)
            o.put("chatId", e.chatId)
            o.put("name", e.name)
            o.put("mime", e.mime)
            o.put("size", e.size)
            o.put("sync", e.fromSync)
            o.put("state", e.state)
            o.put("progress", e.progress)
            o.put("asDoc", e.asDocument)
            o.put("caption", e.caption)
            o.put("error", e.error)
            o.put("destFolder", e.destFolderName)
            a.put(o)
        }
        ctx.getSharedPreferences("telecloud_prefs", Context.MODE_PRIVATE)
            .edit().putString(K_QUEUE, a.toString()).apply()
    }

    fun all(ctx: Context): List<Entry> = load(ctx)
    fun pending(ctx: Context): List<Entry> = load(ctx).filter { it.state == STATE_PENDING || it.state == STATE_UPLOADING }

    fun contains(ctx: Context, uri: String, chatId: Long): Boolean =
        load(ctx).any { it.uri == uri && it.chatId == chatId && it.state != STATE_FAILED }

    fun clearDone(ctx: Context) {
        save(ctx, load(ctx).filter { it.state != STATE_DONE })
        emitStats(currentStats)
    }

    fun clearAll(ctx: Context) {
        cancelled.set(true)
        paused.set(false)
        save(ctx, emptyList())
        TransferNotificationHelper.clearUploadProgress(ctx)
        emitStats(TransferStats())
    }

    fun pause() {
        paused.set(true)
        emitStats(currentStats.copy(isPaused = true, speedBytesPerSec = 0.0))
    }

    fun resume(ctx: Context) {
        paused.set(false)
        emitStats(currentStats.copy(isPaused = false))
        if (!running.get()) runAll(ctx)
    }

    fun retryFailed(ctx: Context) {
        val list = load(ctx).map {
            if (it.state == STATE_FAILED) it.copy(state = STATE_PENDING, progress = 0, error = "") else it
        }
        save(ctx, list)
        runAll(ctx)
    }

    fun retryEntry(ctx: Context, uri: String, chatId: Long) {
        val list = load(ctx).map {
            if (it.uri == uri && it.chatId == chatId && it.state == STATE_FAILED) {
                it.copy(state = STATE_PENDING, progress = 0, error = "")
            } else it
        }
        save(ctx, list)
        if (!running.get()) runAll(ctx) else emitStats(currentStats)
    }

    fun removeEntry(ctx: Context, uri: String, chatId: Long) {
        val list = load(ctx).filterNot { it.uri == uri && it.chatId == chatId && it.state != STATE_UPLOADING }
        save(ctx, list)
        emitStats(currentStats)
    }

    /** Re-write one entry's state (and optional error) in the persisted queue. */
    private fun markState(ctx: Context, uri: String, chatId: Long, state: Int, error: String = "") {
        val list = load(ctx)
        val idx = list.indexOfFirst { it.uri == uri && it.chatId == chatId }
        if (idx >= 0) {
            list[idx] = list[idx].copy(state = state, error = error)
            save(ctx, list)
        }
    }

    // ------------------------------------------------------------------
    // enqueue + run
    // ------------------------------------------------------------------

    fun enqueue(
        ctx: Context,
        uri: Uri,
        chatId: Long,
        fromSync: Boolean = false,
        asDocument: Boolean = false,
        caption: String = ""
    ) {
        try {
            ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) {}

        val list = load(ctx)
        val existingIdx = list.indexOfFirst {
            it.uri == uri.toString() && it.chatId == chatId && (it.state == STATE_PENDING || it.state == STATE_UPLOADING)
        }
        if (existingIdx >= 0) return

        var name = "file_${System.currentTimeMillis()}"
        var size = 0L
        var mime = "*/*"
        try {
            ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val n = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (n >= 0) c.getString(n)?.takeIf { it.isNotBlank() }?.let { name = it }
                    val s = c.getColumnIndex(OpenableColumns.SIZE)
                    if (s >= 0 && !c.isNull(s)) size = c.getLong(s)
                    val m = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    if (m >= 0) c.getString(m)?.takeIf { it.isNotBlank() }?.let { mime = it }
                }
            }
            if (mime == "*/*" || mime.isEmpty()) mime = ctx.contentResolver.getType(uri) ?: "application/octet-stream"
        } catch (_: Exception) {}

        list.removeAll { it.uri == uri.toString() && it.chatId == chatId && it.state == STATE_FAILED }
        list.add(Entry(uri.toString(), chatId, name, mime, size, fromSync, STATE_PENDING, 0, asDocument, caption.trim(), "", LocalUploadTracker.resolveFolderName(ctx, chatId)))
        save(ctx, list)
    }

    /** Direct enqueue for local storage files without SAF content-provider overhead. */
    fun enqueueLocalFile(
        ctx: Context,
        file: File,
        chatId: Long,
        asDocument: Boolean = false,
        caption: String = "",
        destFolderName: String = ""
    ) {
        if (!file.exists() || !file.isFile) return
        val uriStr = Uri.fromFile(file).toString()
        val list = load(ctx)
        val existingIdx = list.indexOfFirst {
            it.uri == uriStr && it.chatId == chatId && (it.state == STATE_PENDING || it.state == STATE_UPLOADING)
        }
        if (existingIdx >= 0) return

        val resolvedDest = destFolderName.ifBlank { LocalUploadTracker.resolveFolderName(ctx, chatId) }
        val mime = LocalFileScanner.mimeFor(file)
        list.removeAll { it.uri == uriStr && it.chatId == chatId && it.state == STATE_FAILED }
        list.add(
            Entry(
                uri = uriStr,
                chatId = chatId,
                name = file.name,
                mime = mime,
                size = file.length(),
                fromSync = false,
                state = STATE_PENDING,
                progress = 0,
                asDocument = asDocument,
                caption = caption.trim(),
                error = "",
                destFolderName = resolvedDest
            )
        )
        save(ctx, list)
    }

    /** Start async upload worker. */
    fun runAll(ctx: Context, isSync: Boolean = false) {
        val appCtx = ctx.applicationContext
        if (!running.compareAndSet(false, true)) return
        Thread {
            processLoop(appCtx, isSync)
        }.start()
    }

    /** Blocking version for WorkManager SyncWorker. Returns number of uploaded files. */
    fun runAllBlocking(ctx: Context, isSync: Boolean = true): Int {
        val appCtx = ctx.applicationContext
        if (!running.compareAndSet(false, true)) return 0
        return processLoop(appCtx, isSync)
    }

    private fun computeQueueTotals(ctx: Context, runStartCompleted: Int, runStartBytes: Long): Pair<Int, Long> {
        val list = load(ctx)
        val activeOrDoneCount = list.count { it.state != STATE_DONE }.coerceAtLeast(0)
        val totalFiles = (runStartCompleted + activeOrDoneCount).coerceAtLeast(1)
        val pendingOrFailedBytes = list.filter { it.state != STATE_DONE }.sumOf { it.size.coerceAtLeast(1L) }
        val totalBytesAll = (runStartBytes + pendingOrFailedBytes).coerceAtLeast(1L)
        return Pair(totalFiles, totalBytesAll)
    }

    private fun processLoop(ctx: Context, isSync: Boolean): Int {
        cancelled.set(false)
        // A paused manual queue must never freeze background sync silently.
        if (isSync) paused.set(false)
        var uploadedThisRun = 0
        try {
            Td.init(ctx)
            val savedId = Td.ensureSavedMessagesChat()
            if (savedId == 0L) {
                emitStats(TransferStats(isRunning = false, lastError = "Not connected to Telegram"))
                return 0
            }

            // Reset any previously interrupted STATE_UPLOADING back to STATE_PENDING
            val initList = load(ctx).map {
                if (it.state == STATE_UPLOADING) it.copy(state = STATE_PENDING, progress = 0, error = "") else it
            }
            save(ctx, initList)

            var completedFiles = 0
            var failedFiles = 0
            var completedBytes = 0L
            var emaSpeed = 0.0

            val (initTotalFiles, initTotalBytes) = computeQueueTotals(ctx, 0, 0L)
            emitStats(
                TransferStats(
                    isRunning = true,
                    isPaused = paused.get(),
                    isSync = isSync,
                    completedFiles = 0,
                    failedFiles = 0,
                    totalFiles = initTotalFiles,
                    totalBytesDone = 0L,
                    totalBytesAll = initTotalBytes
                )
            )

            while (!cancelled.get()) {
                while (paused.get() && !cancelled.get()) {
                    try { Thread.sleep(250) } catch (_: InterruptedException) { break }
                }
                if (cancelled.get()) break

                val list = load(ctx)
                val idx = list.indexOfFirst { it.state == STATE_PENDING }
                if (idx < 0) break

                val entry = list[idx]
                val destId = if (entry.chatId == 0L) savedId else entry.chatId
                val entryDestLabel = entry.destFolderName.ifBlank { LocalUploadTracker.resolveFolderName(ctx, entry.chatId) }
                list[idx] = entry.copy(state = STATE_UPLOADING, progress = 0, error = "")
                save(ctx, list)

                val fileSize = entry.size.coerceAtLeast(1L)
                var lastSampleBytes = 0L
                var lastSampleTime = System.currentTimeMillis()
                val (dynTotalFiles, dynTotalBytes) = computeQueueTotals(ctx, completedFiles, completedBytes)

                emitStats(
                    currentStats.copy(
                        isRunning = true,
                        isPaused = false,
                        isSync = isSync || entry.fromSync,
                        completedFiles = completedFiles,
                        failedFiles = failedFiles,
                        totalFiles = dynTotalFiles.coerceAtLeast(completedFiles + failedFiles + 1),
                        currentFileName = entry.name,
                        currentFileProgress = 0,
                        currentBytesDone = 0L,
                        currentBytesTotal = fileSize,
                        totalBytesDone = completedBytes,
                        totalBytesAll = dynTotalBytes.coerceAtLeast(completedBytes + fileSize),
                        destFolderName = entryDestLabel
                    )
                )

                val failReason = StringBuilder()
                val (safeOk, safeReason) = TelegramSafetyGuard.canSendNow(ctx, isSync)
                if (!safeOk) {
                    markState(ctx, entry.uri, entry.chatId, STATE_PENDING, error = safeReason)
                    // Surface the block reason so the UI shows WHY sync is waiting
                    emitStats(
                        currentStats.copy(
                            isRunning = false,
                            isPaused = false,
                            isSync = isSync,
                            completedFiles = completedFiles,
                            failedFiles = failedFiles,
                            totalFiles = dynTotalFiles.coerceAtLeast(completedFiles + failedFiles),
                            totalBytesDone = completedBytes,
                            totalBytesAll = dynTotalBytes.coerceAtLeast(completedBytes),
                            lastError = null,
                            blockedReason = safeReason
                        )
                    )
                    break
                }
                val albumHandled = try {
                    tryUploadAsAlbum(ctx, entry, destId, failReason) { d, tot ->
                        emitStats(currentStats.copy(
                            currentFileName = "Gallery album",
                            currentBytesDone = d,
                            currentBytesTotal = tot,
                            currentFileProgress = if (tot > 0L) ((d * 100) / tot).toInt() else 0
                        ))
                    }
                } catch (ex: Exception) {
                    Log.e("UploadQueue", "album", ex); false
                }
                val ok = if (albumHandled) {
                    failReason.isEmpty() && load(ctx).none { it.uri == entry.uri && it.chatId == entry.chatId && it.state != STATE_DONE && it.state != STATE_FAILED }
                } else uploadOne(ctx, entry, destId, failReason) { doneBytes, totalBytes ->
                    val now = System.currentTimeMillis()
                    val dtMs = (now - lastSampleTime).coerceAtLeast(1L)
                    if (dtMs >= 300 || doneBytes >= totalBytes) {
                        val deltaBytes = (doneBytes - lastSampleBytes).coerceAtLeast(0L)
                        val instantSpeed = (deltaBytes * 1000.0) / dtMs
                        emaSpeed = if (emaSpeed <= 1.0) instantSpeed else (emaSpeed * 0.65 + instantSpeed * 0.35)
                        lastSampleBytes = doneBytes
                        lastSampleTime = now

                        val effectiveTotal = totalBytes.coerceAtLeast(fileSize)
                        val pct = ((doneBytes * 100L) / effectiveTotal).toInt().coerceIn(0, 100)
                        val overallDone = completedBytes + doneBytes
                        val (_, liveTotalBytes) = computeQueueTotals(ctx, completedFiles, completedBytes)
                        val overallAll = liveTotalBytes.coerceAtLeast(overallDone)
                        val remaining = (overallAll - overallDone).coerceAtLeast(0L)
                        val eta = if (emaSpeed > 512.0) (remaining / emaSpeed).toLong() else 0L

                        updateEntryProgress(ctx, entry.uri, entry.chatId, pct)
                        val (liveTotalFiles, _) = computeQueueTotals(ctx, completedFiles, completedBytes)
                        val liveStats = TransferStats(
                            isRunning = true,
                            isPaused = paused.get(),
                            isSync = isSync || entry.fromSync,
                            completedFiles = completedFiles,
                            failedFiles = failedFiles,
                            totalFiles = liveTotalFiles.coerceAtLeast(completedFiles + failedFiles + 1),
                            currentFileName = entry.name,
                            currentFileProgress = pct,
                            currentBytesDone = doneBytes,
                            currentBytesTotal = effectiveTotal,
                            totalBytesDone = overallDone,
                            totalBytesAll = overallAll,
                            speedBytesPerSec = emaSpeed,
                            etaSeconds = eta,
                            destFolderName = entryDestLabel
                        )
                        emitStats(liveStats)
                        TransferNotificationHelper.showUploadProgress(ctx, liveStats)
                    }
                }

                val updated = load(ctx)
                val curIdx = updated.indexOfFirst { it.uri == entry.uri && it.chatId == entry.chatId }
                if (curIdx >= 0) {
                    updated[curIdx] = updated[curIdx].copy(
                        state = if (ok) STATE_DONE else STATE_FAILED,
                        progress = if (ok) 100 else 0,
                        error = if (ok) "" else failReason.toString().ifBlank { "Upload failed" }
                    )
                    save(ctx, updated)
                }

                if (ok) {
                    completedFiles++
                    uploadedThisRun++
                    TelegramSafetyGuard.recordAndPaceUpload(ctx)
                    completedBytes += fileSize
                    Prefs.addUploadStat(ctx, entry.size)
                    Prefs.addUploadSignature(ctx, entry.chatId, entry.name, entry.size)
                    LocalUploadTracker.markUploaded(ctx, entry.uri, entry.name, entry.size, entry.chatId, entryDestLabel)
                } else {
                    failedFiles++
                }

                val (postTotalFiles, postTotalBytes) = computeQueueTotals(ctx, completedFiles, completedBytes)
                val remainingBytes = (postTotalBytes - completedBytes).coerceAtLeast(0L)
                val eta = if (emaSpeed > 512.0) (remainingBytes / emaSpeed).toLong() else 0L
                emitStats(
                    TransferStats(
                        isRunning = true,
                        isPaused = paused.get(),
                        isSync = isSync || entry.fromSync,
                        completedFiles = completedFiles,
                        failedFiles = failedFiles,
                        totalFiles = postTotalFiles.coerceAtLeast(completedFiles + failedFiles),
                        currentFileName = entry.name,
                        currentFileProgress = if (ok) 100 else 0,
                        currentBytesDone = if (ok) fileSize else 0L,
                        currentBytesTotal = fileSize,
                        totalBytesDone = completedBytes,
                        totalBytesAll = postTotalBytes.coerceAtLeast(completedBytes),
                        speedBytesPerSec = emaSpeed,
                        etaSeconds = eta,
                        lastError = if (ok) null else failReason.toString().ifBlank { null }
                    )
                )
            }

            if (completedFiles > 0 || failedFiles > 0) {
                TransferNotificationHelper.showUploadDone(ctx, completedFiles, failedFiles, isSync)
            } else {
                TransferNotificationHelper.clearUploadProgress(ctx)
            }
            emitStats(
                currentStats.copy(
                    isRunning = false,
                    isPaused = false,
                    speedBytesPerSec = 0.0,
                    etaSeconds = 0L
                )
            )
        } finally {
            running.set(false)
        }
        return uploadedThisRun
    }

    @Synchronized
    private fun updateEntryProgress(ctx: Context, uri: String, chatId: Long, pct: Int) {
        val list = load(ctx)
        val idx = list.indexOfFirst { it.uri == uri && it.chatId == chatId && it.state == STATE_UPLOADING }
        if (idx >= 0) {
            list[idx] = list[idx].copy(progress = pct)
            save(ctx, list)
        }
    }

    /**
     * Uploads a single file to Telegram via TDLib and waits for UpdateMessageSendSucceeded
     * while reporting live upload progress from UpdateFile.
     */


    private fun materializeToTemp(ctx: Context, e: Entry): java.io.File? {
        return try {
            val uri = android.net.Uri.parse(e.uri)
            val resolver = ctx.contentResolver
            val rawName = if (e.name.isNotBlank() && e.name != "file") e.name
            else queryName(resolver, uri) ?: "file_${System.currentTimeMillis()}"
            val safeName = rawName.replace(Regex("[^a-zA-Z0-9._\\- ]"), "_").takeLast(90)
            val cacheSub = java.io.File(ctx.cacheDir, "tc_uploads").apply { mkdirs() }
            val tmp = java.io.File(cacheSub, "${System.currentTimeMillis()}_$safeName")
            val opened = if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
                val src = java.io.File(uri.path!!)
                if (src.exists() && src.canRead()) java.io.FileInputStream(src) else null
            } else {
                resolver.openInputStream(uri)
            } ?: return null
            opened.use { input ->
                java.io.FileOutputStream(tmp).use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                    }
                }
            }
            tmp
        } catch (_: Exception) { null }
    }

    private fun isAlbumMedia(e: Entry): Boolean {
        if (e.asDocument) return false
        val m = e.mime.lowercase()
        val n = e.name.lowercase()
        if (m.startsWith("image/") && !n.endsWith(".gif") && !n.endsWith(".svg")) return true
        if (m.startsWith("video/")) return true
        if (n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png") || n.endsWith(".heic") || n.endsWith(".webp")) return true
        if (n.endsWith(".mp4") || n.endsWith(".mov") || n.endsWith(".mkv") || n.endsWith(".webm")) return true
        return false
    }

    /**
     * Telegram-native gallery upload: 2–10 photos/videos in one media album.
     * Returns true if a batch was attempted (success or fail handled for those entries).
     */
    private fun tryUploadAsAlbum(
        ctx: Context,
        primary: Entry,
        destId: Long,
        failReason: StringBuilder,
        onBytes: (Long, Long) -> Unit
    ): Boolean {
        if (!isAlbumMedia(primary)) return false
        val pending = load(ctx).filter {
            it.state == STATE_PENDING && it.chatId == primary.chatId && isAlbumMedia(it)
        }
        // Ensure primary is first
        val batch = (listOf(primary) + pending.filter { it.uri != primary.uri }).take(10)
        if (batch.size < 2) return false

        val contents = ArrayList<TdApi.InputMessageContent>()
        val prepared = ArrayList<Pair<Entry, java.io.File>>()
        var totalBytes = 0L
        for (e in batch) {
            try {
                val tmp = materializeToTemp(ctx, e) ?: continue
                val compressImg = !e.asDocument && Prefs.compressImages(ctx)
                val content = buildContent(tmp, e.mime, e.name, e.size.coerceAtLeast(1L), compressImg, false, e.caption)
                // Only photo/video content types belong in albums
                if (content !is TdApi.InputMessagePhoto && content !is TdApi.InputMessageVideo) {
                    try { tmp.delete() } catch (_: Exception) {}
                    continue
                }
                contents.add(content)
                prepared.add(e to tmp)
                totalBytes += e.size.coerceAtLeast(1L)
            } catch (_: Exception) {}
        }
        if (contents.size < 2) {
            for ((_, f) in prepared) try { f.delete() } catch (_: Exception) {}
            return false
        }

        for ((e, _) in prepared) {
            markState(ctx, e.uri, e.chatId, STATE_UPLOADING)
        }
        onBytes(0L, totalBytes)

        val latch = java.util.concurrent.CountDownLatch(1)
        val succeeded = java.util.concurrent.atomic.AtomicBoolean(false)
        val waiter = SendWaiter { ok, error ->
            succeeded.set(ok)
            if (!ok && error != null) {
                TelegramSafetyGuard.inspectError(ctx, error)
                if (failReason.isEmpty()) failReason.append(error.message ?: "Album send failed")
            }
            latch.countDown()
        }
        Td.addRawUpdateHandler(waiter)
        try {
            val send = TdApi.SendMessageAlbum()
            send.chatId = destId
            send.inputMessageContents = contents.toTypedArray()
            val res = Td.sendSync(send, 90)
            if (res is TdApi.Error) {
                failReason.append(res.message ?: "Album error ${res.code}")
                for ((e, f) in prepared) {
                    markState(ctx, e.uri, e.chatId, STATE_FAILED, error = failReason.toString())
                    try { f.delete() } catch (_: Exception) {}
                }
                return true
            }
            // Messages album response
            val msgs = res as? TdApi.Messages
            if (msgs != null && msgs.messages.isNotEmpty()) {
                waiter.bind(msgs.messages[0].id)
            }
            try { latch.await(180, java.util.concurrent.TimeUnit.SECONDS) } catch (_: Exception) {}
            if (succeeded.get()) {
                onBytes(totalBytes, totalBytes)
                for ((e, f) in prepared) {
                    markState(ctx, e.uri, e.chatId, STATE_DONE)
                    try { f.delete() } catch (_: Exception) {}
                    try {
                        LocalUploadTracker.markUploaded(ctx, e.uri, e.name, e.size, destId, e.destFolderName)
                    } catch (_: Exception) {}
                }
            } else {
                for ((e, f) in prepared) {
                    markState(ctx, e.uri, e.chatId, STATE_FAILED, error = failReason.toString().ifBlank { "Album failed" })
                    try { f.delete() } catch (_: Exception) {}
                }
            }
        } finally {
            Td.removeRawUpdateHandler(waiter)
        }
        return true
    }

    private fun uploadOne(
        ctx: Context,
        e: Entry,
        destId: Long,
        failReason: StringBuilder,
        onBytes: (done: Long, total: Long) -> Unit
    ): Boolean {
        var tmp: File? = null
        var rawHandler: ((TdApi.Object) -> Unit)? = null
        var fileListener: ((TdApi.File) -> Unit)? = null
        var sentMsgId = 0L
        var uploadOk = false
        return try {
            val uri = Uri.parse(e.uri)
            val resolver = ctx.contentResolver
            val rawName = if (e.name.isNotBlank() && e.name != "file") e.name
            else queryName(resolver, uri) ?: "file_${System.currentTimeMillis()}"
            val safeName = rawName.replace(Regex("[^a-zA-Z0-9._\\- ]"), "_").takeLast(90)
            val mime = if (e.mime.isNotBlank() && e.mime != "*/*") e.mime
            else resolver.getType(uri) ?: "application/octet-stream"

            // Copy SAF content URI or local file URI to a private temp file (TDLib reads local paths)
            val cacheSub = File(ctx.cacheDir, "tc_uploads").apply { mkdirs() }
            tmp = File(cacheSub, "${System.currentTimeMillis()}_$safeName")
            val opened = if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
                val src = File(uri.path!!)
                if (src.exists() && src.canRead()) java.io.FileInputStream(src) else null
            } else {
                resolver.openInputStream(uri)
            }
            if (opened == null) {
                failReason.append("File permission expired or unreadable")
                return false
            }
            opened.use { input ->
                FileOutputStream(tmp).use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                    }
                }
            }

            val actualSize = tmp.length().coerceAtLeast(1L)
            if (LargeFileSplitter.needsSplit(actualSize)) {
                val parts = LargeFileSplitter.splitFile(ctx, tmp, rawName)
                var allOk = true
                var doneAcross = 0L
                for (part in parts) {
                    val partCap = "#TeleCloudSplit $rawName [${part.partIndex}/${part.totalParts}]" +
                        if (e.caption.isNotBlank()) " — ${e.caption}" else ""
                    val partContent = buildContent(
                        part.file, "application/octet-stream", part.displayName,
                        part.file.length(), compressImg = false, forceDocument = true, captionText = partCap
                    )
                    val pLatch = CountDownLatch(1)
                    val pOk = java.util.concurrent.atomic.AtomicBoolean(false)
                    val pHandler = SendWaiter { ok, _ -> pOk.set(ok); pLatch.countDown() }
                    Td.addRawUpdateHandler(pHandler)
                    try {
                        val sendRes = Td.sendSync(TdApi.SendMessage().apply {
                            chatId = destId
                            inputMessageContent = partContent
                        }, 30)
                        if (sendRes is TdApi.Message) {
                            pHandler.bind(sendRes.id)
                            pLatch.await(45, java.util.concurrent.TimeUnit.MINUTES)
                        }
                    } finally {
                        Td.removeRawUpdateHandler(pHandler)
                        try { part.file.delete() } catch (_: Exception) {}
                    }
                    if (!pOk.get()) { allOk = false; break }
                    doneAcross += part.file.length()
                    onBytes(doneAcross.coerceAtMost(actualSize), actualSize)
                }
                if (allOk) onBytes(actualSize, actualSize)
                return allOk
            }
            val compressImg = !e.asDocument && Prefs.compressImages(ctx)
            val content = buildContent(tmp, mime, rawName, actualSize, compressImg, e.asDocument, e.caption)

            // Prepare completion latch BEFORE sending so we never miss fast updates
            val latch = CountDownLatch(1)
            val trackedFileId = java.util.concurrent.atomic.AtomicInteger(0)
            val succeeded = java.util.concurrent.atomic.AtomicBoolean(false)
            val tmpAbsPath = tmp.absolutePath

            val waiter = SendWaiter { ok, error ->
                succeeded.set(ok)
                if (ok) {
                    onBytes(actualSize, actualSize)
                } else {
                    if (error != null) TelegramSafetyGuard.inspectError(ctx, error)
                    if (failReason.isEmpty()) failReason.append(error?.message ?: "Send failed")
                }
                latch.countDown()
            }
            rawHandler = waiter

            fileListener = { f ->
                val matchesId = trackedFileId.get() != 0 && f.id == trackedFileId.get()
                val matchesPath = f.local?.path == tmpAbsPath
                if (matchesId || matchesPath) {
                    if (trackedFileId.get() == 0) trackedFileId.set(f.id)
                    val total = f.expectedSize.toLong().takeIf { it > 0L }
                        ?: f.size.toLong().takeIf { it > 0L }
                        ?: actualSize
                    val done = f.remote?.uploadedSize?.toLong() ?: 0L
                    onBytes(done.coerceAtMost(total), total)
                }
            }

            Td.addRawUpdateHandler(rawHandler)
            Td.addFileListener(fileListener)

            val send = TdApi.SendMessage()
            send.chatId = destId
            send.inputMessageContent = content
            val res = Td.sendSync(send, 60)
            if (res is TdApi.Error) {
                Log.e("UploadQueue", "SendMessage error ${res.code}: ${res.message}")
                failReason.append(res.message ?: "Error ${res.code}")
                return false
            }

            val msg = res as? TdApi.Message ?: return false
            waiter.bind(msg.id)
            sentMsgId = msg.id
            trackedFileId.set(extractFileId(msg) ?: trackedFileId.get())

            if (msg.sendingState == null) {
                onBytes(actualSize, actualSize)
                uploadOk = true
                return true
            }

            // Wait for TDLib to finish uploading & confirming message (up to 30 min for huge videos)
            val waited = latch.await(30, TimeUnit.MINUTES)
            if (!waited && failReason.isEmpty()) failReason.append("Upload timed out")
            uploadOk = waited && succeeded.get()
            uploadOk
        } catch (ex: Exception) {
            Log.e("UploadQueue", "upload error", ex)
            if (failReason.isEmpty()) failReason.append(ex.message ?: "Upload error")
            false
        } finally {
            rawHandler?.let { Td.removeRawUpdateHandler(it) }
            fileListener?.let { Td.removeFileListener(it) }
            // Preserve the original locally for instant full-quality in-app viewing
            val t = tmp
            if (t != null) {
                val preserved = if (uploadOk && sentMsgId > 0L) {
                    preserveOriginal(ctx, e.uri, t, destId, sentMsgId)
                } else false
                if (!preserved) try { t.delete() } catch (_: Exception) {}
            }
        }
    }

    /**
     * Keep the original bytes available locally so the viewer can open uploads instantly
     * at full quality. file:// sources (sync folders) are referenced in place; content://
     * temp copies are moved into filesDir/originals.
     */
    private fun preserveOriginal(ctx: Context, uriStr: String, tmp: File, destId: Long, msgId: Long): Boolean {
        return try {
            val uri = Uri.parse(uriStr)
            val srcPath = if (uri.scheme == "file") uri.path else null
            val keep = if (!srcPath.isNullOrEmpty() && File(srcPath).exists() && srcPath != tmp.absolutePath) {
                srcPath
            } else {
                val dir = File(ctx.filesDir, "originals").apply { mkdirs() }
                val dst = File(dir, "${destId}_${msgId}_${tmp.name.substringAfter('_')}")
                if (tmp.renameTo(dst)) {
                    dst.absolutePath
                } else {
                    tmp.inputStream().use { inp -> FileOutputStream(dst).use { out -> inp.copyTo(out) } }
                    dst.absolutePath
                }
            }
            Prefs.saveOriginalPath(ctx, destId, msgId, keep)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun extractFileId(msg: TdApi.Message): Int? = when (val c = msg.content) {
        is TdApi.MessagePhoto -> c.photo.sizes.lastOrNull()?.photo?.id
        is TdApi.MessageVideo -> c.video.video.id
        is TdApi.MessageAudio -> c.audio.audio.id
        is TdApi.MessageDocument -> c.document.document.id
        is TdApi.MessageAnimation -> c.animation.animation.id
        else -> null
    }

    /** Build valid TDLib InputMessageContent using TdApi.InputFileLocal directly. */
    private fun buildContent(
        tmp: File,
        mime: String,
        name: String,
        sizeBytes: Long,
        compressImg: Boolean,
        forceDocument: Boolean,
        captionText: String
    ): TdApi.InputMessageContent {
        val localFile = TdApi.InputFileLocal(tmp.absolutePath)
        val formattedCaption = if (captionText.isNotBlank()) TdApi.FormattedText(captionText, emptyArray()) else null

        if (forceDocument) {
            val d = TdApi.InputDocument()
            d.document = localFile
            return TdApi.InputMessageDocument().apply {
                document = d
                if (formattedCaption != null) caption = formattedCaption
            }
        }

        val isPhotoCandidate = compressImg &&
            mime.startsWith("image/") &&
            !name.endsWith(".gif", true) &&
            !name.endsWith(".webp", true) &&
            !name.endsWith(".svg", true) &&
            sizeBytes <= 9_500_000L

        return when {
            isPhotoCandidate -> {
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(tmp.absolutePath, opts)
                val p = TdApi.InputPhoto()
                p.photo = localFile
                p.width = opts.outWidth.coerceAtLeast(0)
                p.height = opts.outHeight.coerceAtLeast(0)
                TdApi.InputMessagePhoto().apply {
                    photo = p
                    if (formattedCaption != null) caption = formattedCaption
                }
            }
            mime.startsWith("video/") -> {
                var dur = 0
                var w = 0
                var h = 0
                try {
                    val mmr = MediaMetadataRetriever()
                    mmr.setDataSource(tmp.absolutePath)
                    dur = ((mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) / 1000L).toInt()
                    w = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                    h = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                    mmr.release()
                } catch (_: Exception) {}
                val v = TdApi.InputVideo()
                v.video = localFile
                v.supportsStreaming = true
                v.duration = dur
                v.width = w
                v.height = h
                TdApi.InputMessageVideo().apply {
                    video = v
                    if (formattedCaption != null) caption = formattedCaption
                }
            }
            mime.startsWith("audio/") -> {
                var dur = 0
                try {
                    val mmr = MediaMetadataRetriever()
                    mmr.setDataSource(tmp.absolutePath)
                    dur = ((mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) / 1000L).toInt()
                    mmr.release()
                } catch (_: Exception) {}
                val a = TdApi.InputAudio()
                a.audio = localFile
                a.duration = dur
                a.performer = "TeleCloud"
                a.title = name.substringBeforeLast('.')
                TdApi.InputMessageAudio().apply {
                    audio = a
                    if (formattedCaption != null) caption = formattedCaption
                }
            }
            else -> {
                val d = TdApi.InputDocument()
                d.document = localFile
                TdApi.InputMessageDocument().apply {
                    document = d
                    if (formattedCaption != null) caption = formattedCaption
                }
            }
        }
    }

    private fun queryName(resolver: android.content.ContentResolver, uri: Uri): String? = try {
        var name: String? = null
        resolver.query(uri, null, null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) name = c.getString(idx)
            }
        }
        name ?: uri.lastPathSegment
    } catch (_: Exception) { null }
}
