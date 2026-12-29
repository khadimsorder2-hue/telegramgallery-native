package com.md.clouddrive

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import org.drinkless.tdlib.TdApi
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * High-Speed Telegram-Native Chunked Progressive Streaming DataSource (v26.0):
 * - Fixes partial-cache stall bug: when a video was partially streamed offline (e.g. 1 min of 10 min),
 *   automatically resumes streaming right from the end of the cached prefix all the way to 100%.
 * - 10 MB sliding prefetch window (3 MB lookahead) at max TDLib priority (32) for maximum stream speed.
 * - Periodic GetFile poll fallback while waiting so TDLib never hangs on coalesced UpdateFile events.
 */
@UnstableApi
class TdLibDataSource : BaseDataSource(/* isNetwork= */ true) {

    class Factory : DataSource.Factory {
        override fun createDataSource(): DataSource = TdLibDataSource()
    }

    private var uri: Uri? = null
    @Volatile private var fileId: Int = 0
    private var chatId: Long = 0L
    private var msgId: Long = 0L
    private var totalSize: Long = 0L
    private var readPosition: Long = 0L
    private var bytesRemaining: Long = C.LENGTH_UNSET.toLong()
    private var raf: RandomAccessFile? = null
    private var rafPath: String = ""
    private var opened = false

    @Volatile private var localPath: String = ""
    @Volatile private var downloadedPrefix: Long = 0L
    @Volatile private var downloadOffset: Long = 0L
    @Volatile private var downloadCompleted: Boolean = false
    @Volatile private var lastRequestedWindowEnd: Long = 0L
    @Volatile private var closed: Boolean = false
    @Volatile private var refreshedRef: Boolean = false

    private val lock = ReentrantLock()
    private val dataAvailable = lock.newCondition()

    private val fileListener: (TdApi.File) -> Unit = { f ->
        if (f.id == fileId) {
            lock.withLock {
                updateFromTdFile(f)
                dataAvailable.signalAll()
            }
        }
    }

    private fun updateFromTdFile(f: TdApi.File) {
        val loc = f.local ?: return
        val sz = f.expectedSize.toLong().takeIf { it > 0L } ?: f.size.toLong()
        if (sz > 0L) totalSize = sz

        val p = loc.path
        val fileObj = if (!p.isNullOrEmpty()) File(p) else null
        if (fileObj != null && fileObj.exists()) {
            localPath = p
        } else {
            localPath = ""
        }
        downloadOffset = loc.downloadOffset.toLong()
        downloadedPrefix = loc.downloadedPrefixSize.toLong()
        // Only treat as truly completed if the physical file on disk matches full expected size
        val diskLen = fileObj?.takeIf { it.exists() }?.length() ?: 0L
        downloadCompleted = loc.isDownloadingCompleted &&
            localPath.isNotEmpty() &&
            (totalSize <= 0L || diskLen >= totalSize - 1024L)
    }

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        fileId = dataSpec.uri.lastPathSegment?.toIntOrNull()
            ?: throw IOException("Invalid tdlib file uri: ${dataSpec.uri}")
        totalSize = dataSpec.uri.getQueryParameter("size")?.toLongOrNull() ?: 0L
        chatId = dataSpec.uri.getQueryParameter("chatId")?.toLongOrNull() ?: 0L
        msgId = dataSpec.uri.getQueryParameter("msgId")?.toLongOrNull() ?: 0L
        readPosition = dataSpec.position
        closed = false
        refreshedRef = false
        lastRequestedWindowEnd = 0L

        transferInitializing(dataSpec)
        Td.addFileListener(fileListener)

        val cur = Td.cast<TdApi.File>(Td.sendSync(TdApi.GetFile(fileId), 15))
        if (cur != null) {
            val deadLocal = cur.local != null && !cur.local.path.isNullOrEmpty() && !File(cur.local.path).exists()
            if (deadLocal) {
                try { Td.sendSync(TdApi.DeleteFile(fileId), 5) } catch (_: Exception) {}
                var refreshed = Td.cast<TdApi.File>(Td.sendSync(TdApi.GetFile(fileId), 10))
                val stillDead = refreshed?.local?.path?.let { it.isNotEmpty() && !File(it).exists() } == true
                val remoteId = refreshed?.remote?.id?.takeIf { it.isNotBlank() } ?: cur.remote?.id?.takeIf { it.isNotBlank() }
                if (stillDead && !remoteId.isNullOrBlank()) {
                    val remoteObj = Td.cast<TdApi.File>(
                        Td.sendSync(TdApi.GetRemoteFile().apply {
                            this.remoteFileId = remoteId
                            this.fileType = null
                        }, 12)
                    )
                    if (remoteObj != null && remoteObj.id != 0) {
                        fileId = remoteObj.id
                        refreshed = remoteObj
                    }
                }
                lock.withLock { updateFromTdFile(refreshed ?: cur) }
            } else {
                lock.withLock { updateFromTdFile(cur) }
            }
        }

        if (totalSize <= 0L) {
            tryRefreshFileReference()
        }
        if (totalSize <= 0L) {
            throw IOException("Unknown file size for TDLib file $fileId")
        }

        if (!downloadCompleted) {
            // If readPosition is already inside an offline cached prefix (e.g. first 1 min cached),
            // start streaming immediately from the END of that prefix so playback never stops at 1 min!
            val cachedEnd = downloadOffset + downloadedPrefix
            val nextFetchOffset = if (localPath.isNotEmpty() && readPosition >= downloadOffset && readPosition < cachedEnd && cachedEnd < totalSize) {
                cachedEnd
            } else {
                readPosition
            }
            requestStreamWindow(nextFetchOffset)
        }

        bytesRemaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
            dataSpec.length
        } else {
            (totalSize - readPosition).coerceAtLeast(0L)
        }

        opened = true
        transferStarted(dataSpec)
        return bytesRemaining
    }

    /** Request a 10 MB high-priority sliding window for maximum Telegram stream speed. */
    private fun requestStreamWindow(offset: Long) {
        if (totalSize <= 0L) return
        val clampedOffset = offset.coerceIn(0L, (totalSize - 1L).coerceAtLeast(0L))
        val windowLimit = minOf(STREAM_WINDOW_BYTES, (totalSize - clampedOffset).coerceAtLeast(1L))
        val windowEnd = clampedOffset + windowLimit
        if (windowEnd > lastRequestedWindowEnd || clampedOffset < downloadOffset) {
            lastRequestedWindowEnd = windowEnd
        }
        val dl = TdApi.DownloadFile().apply {
            this.fileId = this@TdLibDataSource.fileId
            this.priority = 32
            this.offset = clampedOffset
            this.limit = windowLimit
            this.synchronous = false
        }
        Td.send(dl, null)
    }

    private fun tryRefreshFileReference() {
        if (refreshedRef || chatId == 0L || msgId == 0L) return
        refreshedRef = true
        try {
            val freshMsg = Td.cast<TdApi.Message>(Td.sendSync(TdApi.GetMessage(chatId, msgId), 12))
            val freshFile = freshMsg?.let { Media.Item.fromMessage(it)?.mainFile() }
            if (freshFile != null && freshFile.id != 0) {
                lock.withLock {
                    fileId = freshFile.id
                    updateFromTdFile(freshFile)
                }
                requestStreamWindow(readPosition)
            }
        } catch (_: Exception) {}
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
        if (closed) return C.RESULT_END_OF_INPUT

        val toRead = if (bytesRemaining == C.LENGTH_UNSET.toLong()) {
            length
        } else {
            minOf(bytesRemaining, length.toLong()).toInt()
        }

        // Proactively slide the 10 MB streaming window forward 3 MB before hitting the end of cached bytes
        if (!downloadCompleted) {
            val cachedEnd = downloadOffset + downloadedPrefix
            val effectiveFrontier = maxOf(lastRequestedWindowEnd, cachedEnd)
            if (effectiveFrontier < totalSize && readPosition + PREFETCH_THRESHOLD_BYTES >= effectiveFrontier) {
                requestStreamWindow(effectiveFrontier)
            }
        }

        var availableBytes: Long
        val startWait = System.currentTimeMillis()
        val deadline = startWait + 30_000L
        var lastReRequestMs = 0L
        var lastPollMs = startWait

        while (true) {
            if (closed) return C.RESULT_END_OF_INPUT
            lock.withLock {
                val hasPath = localPath.isNotEmpty()
                if (hasPath && downloadCompleted) {
                    availableBytes = (totalSize - readPosition).coerceAtLeast(0L)
                } else if (hasPath && readPosition >= downloadOffset && readPosition < downloadOffset + downloadedPrefix) {
                    availableBytes = (downloadOffset + downloadedPrefix - readPosition).coerceAtLeast(0L)
                } else {
                    availableBytes = 0L
                }

                if (availableBytes <= 0L) {
                    val now = System.currentTimeMillis()
                    // Issue immediate download request at exact readPosition, and retry every 1.0s if stalled
                    if (lastReRequestMs == 0L || now - lastReRequestMs > 1_000L) {
                        lastReRequestMs = now
                        requestStreamWindow(readPosition)
                    }
                    // Fast 220ms GetFile poll fallback in case TDLib coalesced an UpdateFile event
                    if (now - lastPollMs > 220L) {
                        lastPollMs = now
                        lock.unlock()
                        try {
                            val polled = Td.cast<TdApi.File>(Td.sendSync(TdApi.GetFile(fileId), 3))
                            if (polled != null) {
                                lock.withLock { updateFromTdFile(polled) }
                            }
                        } catch (_: Exception) {
                        } finally {
                            lock.lock()
                        }
                        // Re-check immediately after poll
                        val pHas = localPath.isNotEmpty()
                        if (pHas && downloadCompleted) {
                            availableBytes = (totalSize - readPosition).coerceAtLeast(0L)
                        } else if (pHas && readPosition >= downloadOffset && readPosition < downloadOffset + downloadedPrefix) {
                            availableBytes = (downloadOffset + downloadedPrefix - readPosition).coerceAtLeast(0L)
                        }
                    }

                    if (availableBytes <= 0L) {
                        if (!refreshedRef && now - startWait > 4_500L) {
                            lock.unlock()
                            try { tryRefreshFileReference() } finally { lock.lock() }
                        }
                        val remainingWait = deadline - System.currentTimeMillis()
                        if (remainingWait <= 0L) {
                            throw IOException("Timed out waiting for Telegram video stream")
                        }
                        try {
                            dataAvailable.awaitNanos(minOf(remainingWait, 120L) * 1_000_000L)
                        } catch (_: InterruptedException) {
                            return C.RESULT_END_OF_INPUT
                        }
                    }
                }
            }
            if (availableBytes > 0L) break
        }

        val currentPath = localPath
        if (raf == null || rafPath != currentPath) {
            try { raf?.close() } catch (_: Exception) {}
            raf = RandomAccessFile(currentPath, "r")
            rafPath = currentPath
        }
        val fileHandle = raf ?: throw IOException("Failed to open TDLib cache file")
        val chunk = minOf(toRead.toLong(), availableBytes).toInt()
        fileHandle.seek(readPosition)
        val n = fileHandle.read(buffer, offset, chunk)
        if (n == -1) return C.RESULT_END_OF_INPUT

        readPosition += n
        if (bytesRemaining != C.LENGTH_UNSET.toLong()) {
            bytesRemaining -= n
        }
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        closed = true
        Td.removeFileListener(fileListener)
        lock.withLock { dataAvailable.signalAll() }
        try { raf?.close() } catch (_: Exception) {}
        raf = null
        rafPath = ""
        // Use onlyIfPending=true on DataSource.close() so ExoPlayer seeks never cancel the new seek window
        if (!downloadCompleted && fileId != 0 && !DownloadTracker.isActiveFile(fileId)) {
            Td.send(TdApi.CancelDownloadFile(fileId, true), null)
        }
        if (opened) {
            opened = false
            transferEnded()
        }
    }

    companion object {
        private const val STREAM_WINDOW_BYTES = 12L * 1024L * 1024L     // 12 MB turbo streaming window
        private const val PREFETCH_THRESHOLD_BYTES = 4L * 1024L * 1024L // Slide window 4 MB ahead

        fun buildUri(fileId: Int, sizeBytes: Long, chatId: Long = 0L, msgId: Long = 0L): Uri =
            Uri.parse("tdlib://file/$fileId?size=$sizeBytes&chatId=$chatId&msgId=$msgId")
    }
}
