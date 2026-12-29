package com.md.clouddrive

import android.content.Context
import org.drinkless.tdlib.TdApi
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Bulletproof local file resolver for uploaded & cloud media (v26.1):
 * - Fixes false "no internet" errors on uploaded photos/videos whose temp upload path was deleted:
 *   1. Never invokes onResult(null) when cancelled by a newer page/prepareItem call
 *   2. When TDLib reports a dead InputFileLocal path (canBeDeleted=false), recovers via
 *      TdApi.DeleteFile -> TdApi.GetRemoteFile(remote.id) -> synchronous DownloadFile -> PhotoSize fallback
 */
object FileResolver {

    /** Validated local path: live TDLib cache path, or preserved original. Null = must download. */
    fun validLocalPath(ctx: Context, chatId: Long, item: Media.Item): String? {
        val f = item.mainFile()
        if (f != null) {
            val p = f.local?.path
            val expected = (f.expectedSize.takeIf { it > 0 } ?: f.size).toLong()
            if (!p.isNullOrEmpty()) {
                val disk = File(p)
                if (disk.exists() && disk.length() > 0L) {
                    if (f.local?.isDownloadingCompleted == true || expected <= 0L || disk.length() >= expected - 1024L) {
                        return p
                    }
                }
            }
        }
        return Prefs.originalPath(ctx, chatId, item.messageId)?.takeIf {
            val file = File(it)
            file.exists() && file.length() > 0L
        }
    }

    /**
     * Resolves a fresh downloadable TDLib file ID when an uploaded temp file was deleted from disk
     * (TDLib marks InputFileLocal uploads as canBeDeleted=false so DeleteFile alone cannot clear them).
     */
    private fun recoverDownloadableFileId(file: TdApi.File, fileType: TdApi.FileType?): Int {
        var fid = file.id
        val cur = Td.cast<TdApi.File>(Td.sendSync(TdApi.GetFile(fid), 10)) ?: file
        val p = cur.local?.path
        val isDead = !p.isNullOrEmpty() && !File(p).exists()
        if (!isDead) return fid

        // 1. Try DeleteFile first (succeeds for cached downloads)
        try { Td.sendSync(TdApi.DeleteFile(fid), 5) } catch (_: Exception) {}
        val afterDel = Td.cast<TdApi.File>(Td.sendSync(TdApi.GetFile(fid), 8))
        val stillDead = afterDel?.local?.path?.let { it.isNotEmpty() && !File(it).exists() } == true

        // 2. If TDLib kept the dead InputFileLocal path (canBeDeleted=false), re-bind via GetRemoteFile(remote.id)
        val remoteId = afterDel?.remote?.id?.takeIf { it.isNotBlank() } ?: cur.remote?.id?.takeIf { it.isNotBlank() }
        if (stillDead && !remoteId.isNullOrBlank()) {
            val remoteObj = Td.cast<TdApi.File>(
                Td.sendSync(TdApi.GetRemoteFile().apply {
                    this.remoteFileId = remoteId
                    this.fileType = fileType
                }, 12)
            )
            if (remoteObj != null && remoteObj.id != 0) {
                fid = remoteObj.id
            }
        }
        return fid
    }

    private fun guessFileType(item: Media.Item): TdApi.FileType? = when {
        item.photo != null -> TdApi.FileTypePhoto()
        item.video != null -> TdApi.FileTypeVideo()
        item.animation != null -> TdApi.FileTypeAnimation()
        item.audio != null -> TdApi.FileTypeAudio()
        item.voice != null -> TdApi.FileTypeVoiceNote()
        item.videoNote != null -> TdApi.FileTypeVideoNote()
        item.document != null -> TdApi.FileTypeDocument()
        else -> null
    }

    /**
     * Background full-quality download with progress callbacks.
     * Never calls onResult(null) when cancelled!
     */
    fun download(
        ctx: Context,
        chatId: Long,
        item: Media.Item,
        cancelled: AtomicBoolean? = null,
        onProgress: (pct: Int, done: Long, total: Long) -> Unit = { _, _, _ -> },
        onResult: (String?) -> Unit
    ) {
        Thread {
            fun isCancelled() = cancelled?.get() == true
            try {
                val file = item.mainFile()
                if (file == null) {
                    val orig = Prefs.originalPath(ctx, chatId, item.messageId)
                    if (isCancelled()) return@Thread
                    if (!orig.isNullOrEmpty() && File(orig).exists() && File(orig).length() > 0L) {
                        val sz = File(orig).length()
                        onProgress(100, sz, sz)
                        onResult(orig)
                    } else {
                        onResult(null)
                    }
                    return@Thread
                }

                // Fast-path: already valid on disk
                validLocalPath(ctx, chatId, item)?.let { existing ->
                    if (isCancelled()) return@Thread
                    val sz = File(existing).length()
                    onProgress(100, sz, sz)
                    onResult(existing)
                    return@Thread
                }

                var activeFile = file
                val targetChat = if (item.chatId != 0L) item.chatId else chatId

                // Refresh file handle from Telegram message (important for newly uploaded/synced files)
                if (targetChat != 0L && item.messageId > 0L) {
                    try {
                        val msg = Td.cast<TdApi.Message>(
                            Td.sendSync(TdApi.GetMessage(targetChat, item.messageId), 12)
                        )
                        val refreshed = msg?.let { Media.Item.fromMessage(it)?.mainFile() }
                        if (refreshed != null) {
                            activeFile = refreshed
                            val rp = refreshed.local?.path
                            if (!rp.isNullOrEmpty() && File(rp).exists() && File(rp).length() > 0L) {
                                val expected = (refreshed.expectedSize.takeIf { it > 0 } ?: refreshed.size).toLong()
                                if (refreshed.local?.isDownloadingCompleted == true || expected <= 0L || File(rp).length() >= expected - 1024L) {
                                    if (isCancelled()) return@Thread
                                    onProgress(100, File(rp).length(), File(rp).length())
                                    onResult(rp)
                                    return@Thread
                                }
                            }
                        }
                    } catch (_: Exception) {}
                }

                if (isCancelled()) return@Thread

                // Build candidate file IDs: primary recovered ID + server-generated PhotoSize fallbacks (for photos)
                val candidates = LinkedHashSet<Int>()
                candidates.add(recoverDownloadableFileId(activeFile ?: return@Thread, guessFileType(item)))
                item.photo?.sizes?.reversed()?.forEach { ps ->
                    if (ps.photo != null && ps.photo.id != 0) {
                        candidates.add(ps.photo.id)
                    }
                }

                for (candidateId in candidates) {
                    if (isCancelled()) return@Thread
                    val resultPath = downloadSingleFileId(ctx, targetChat, item, candidateId, cancelled, onProgress)
                    if (isCancelled()) return@Thread
                    if (!resultPath.isNullOrEmpty() && File(resultPath).exists() && File(resultPath).length() > 0L) {
                        onResult(resultPath)
                        return@Thread
                    }
                }

                if (isCancelled()) return@Thread
                onResult(validLocalPath(ctx, targetChat, item))
            } catch (_: Exception) {
                if (!isCancelled()) onResult(validLocalPath(ctx, chatId, item))
            }
        }.start()
    }

    private fun downloadSingleFileId(
        ctx: Context,
        chatId: Long,
        item: Media.Item,
        fid: Int,
        cancelled: AtomicBoolean?,
        onProgress: (pct: Int, done: Long, total: Long) -> Unit
    ): String? {
        fun isCancelled() = cancelled?.get() == true

        val initial = Td.cast<TdApi.File>(Td.sendSync(TdApi.GetFile(fid), 8))
        val total = (initial?.expectedSize?.takeIf { it > 0 } ?: initial?.size ?: 0).toLong().coerceAtLeast(0L)

        fun kickDownload() {
            try {
                Td.send(
                    TdApi.DownloadFile().apply {
                        fileId = fid
                        priority = 32
                        offset = 0
                        limit = 0
                        synchronous = false
                    }, null
                )
            } catch (_: Exception) {}
        }
        kickDownload()

        // Wait up to 90s per candidate (or 20 min for large >20MB files)
        val timeoutMs = if (total > 20L * 1024L * 1024L) 20 * 60_000L else 60_000L
        val deadline = System.currentTimeMillis() + timeoutMs
        var lastPct = -1
        var stallTicks = 0
        var lastDone = -1L

        while (!isCancelled() && System.currentTimeMillis() < deadline) {
            try { Thread.sleep(180) } catch (_: InterruptedException) { return null }

            Prefs.originalPath(ctx, chatId, item.messageId)?.let { op ->
                if (File(op).exists() && File(op).length() > 0L) {
                    val sz = File(op).length()
                    onProgress(100, sz, sz)
                    return op
                }
            }

            val cur = Td.cast<TdApi.File>(Td.sendSync(TdApi.GetFile(fid), 8)) ?: continue
            val loc = cur.local
            val done = (loc?.downloadedSize?.toLong() ?: 0L).coerceAtLeast(0L)
            val tot = (cur.expectedSize.takeIf { it > 0 } ?: cur.size).toLong().takeIf { it > 0 } ?: total
            val pct = if (tot > 0) ((done * 100L) / tot).toInt().coerceIn(0, 100) else 0
            if (pct != lastPct) {
                lastPct = pct
                onProgress(pct, done.coerceAtMost(tot), tot)
            }

            if (loc != null && !loc.path.isNullOrEmpty()) {
                val p = loc.path!!
                val fObj = File(p)
                if (fObj.exists() && fObj.length() > 0L) {
                    if (loc.isDownloadingCompleted || (tot > 0L && fObj.length() >= tot - 1024L)) {
                        val finalSz = maxOf(tot, fObj.length())
                        onProgress(100, finalSz, finalSz)
                        return p
                    }
                } else {
                    // Dead local path still reported by TDLib -> break out to try next candidate (e.g. PhotoSize or RemoteFile)
                    stallTicks += 5
                    if (stallTicks >= 15) return null
                }
            }

            if (done == lastDone && loc?.isDownloadingActive != true) {
                stallTicks++
                if (stallTicks == 5 || stallTicks == 12) kickDownload()
                if (stallTicks >= 22) return null
            } else {
                lastDone = done
                stallTicks = 0
            }
        }
        return null
    }
}
