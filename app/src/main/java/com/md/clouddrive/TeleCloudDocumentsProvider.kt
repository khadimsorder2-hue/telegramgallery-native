package com.md.clouddrive

import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import java.io.File
import java.io.FileNotFoundException

/**
 * Android System File Picker (SAF) DocumentsProvider (v35.7):
 * Exposes TeleCloud's Telegram Cloud Folders & Indexed Files directly inside
 * Android's native file picker (WhatsApp, Gmail, Chrome, Office apps, etc.).
 */
class TeleCloudDocumentsProvider : DocumentsProvider() {

    companion object {
        private const val ROOT_ID = "telecloud_root"
        private const val DOC_ROOT = "root"
        private val DEFAULT_ROOT_PROJECTION = arrayOf(
            Root.COLUMN_ROOT_ID,
            Root.COLUMN_FLAGS,
            Root.COLUMN_ICON,
            Root.COLUMN_TITLE,
            Root.COLUMN_SUMMARY,
            Root.COLUMN_DOCUMENT_ID
        )
        private val DEFAULT_DOCUMENT_PROJECTION = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_LAST_MODIFIED,
            Document.COLUMN_FLAGS,
            Document.COLUMN_SIZE
        )
    }

    override fun onCreate(): Boolean = true

    override fun queryRoots(projection: Array<out String>?): Cursor {
        val result = MatrixCursor(projection ?: DEFAULT_ROOT_PROJECTION)
        result.newRow().apply {
            add(Root.COLUMN_ROOT_ID, ROOT_ID)
            add(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_SEARCH)
            add(Root.COLUMN_ICON, R.mipmap.ic_launcher)
            add(Root.COLUMN_TITLE, "TeleCloud")
            add(Root.COLUMN_SUMMARY, "Telegram Cloud Folders")
            add(Root.COLUMN_DOCUMENT_ID, DOC_ROOT)
        }
        return result
    }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor {
        val result = MatrixCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION)
        val ctx = context ?: return result
        when {
            documentId == DOC_ROOT -> {
                result.newRow().apply {
                    add(Document.COLUMN_DOCUMENT_ID, DOC_ROOT)
                    add(Document.COLUMN_MIME_TYPE, Document.MIME_TYPE_DIR)
                    add(Document.COLUMN_DISPLAY_NAME, "TeleCloud")
                    add(Document.COLUMN_LAST_MODIFIED, System.currentTimeMillis())
                    add(Document.COLUMN_FLAGS, 0)
                    add(Document.COLUMN_SIZE, 0L)
                }
            }
            documentId.startsWith("chat:") -> {
                val cid = documentId.removePrefix("chat:").toLongOrNull() ?: 0L
                val title = if (cid == 0L) "Saved Messages"
                else Prefs.folders(ctx).firstOrNull { it.chatId == cid }?.title ?: "Cloud Folder"
                result.newRow().apply {
                    add(Document.COLUMN_DOCUMENT_ID, documentId)
                    add(Document.COLUMN_MIME_TYPE, Document.MIME_TYPE_DIR)
                    add(Document.COLUMN_DISPLAY_NAME, title)
                    add(Document.COLUMN_LAST_MODIFIED, System.currentTimeMillis())
                    add(Document.COLUMN_FLAGS, 0)
                    add(Document.COLUMN_SIZE, 0L)
                }
            }
            documentId.startsWith("msg:") -> {
                val parts = documentId.removePrefix("msg:").split(":")
                val cid = parts.getOrNull(0)?.toLongOrNull() ?: 0L
                val mid = parts.getOrNull(1)?.toLongOrNull() ?: 0L
                val entry = CloudIndexCache.loadChannelEntries(ctx, cid).firstOrNull { it.messageId == mid }
                if (entry != null) {
                    result.newRow().apply {
                        add(Document.COLUMN_DOCUMENT_ID, documentId)
                        add(Document.COLUMN_MIME_TYPE, entry.mimeType.ifBlank { "application/octet-stream" })
                        add(Document.COLUMN_DISPLAY_NAME, entry.fileName)
                        add(Document.COLUMN_LAST_MODIFIED, entry.dateSec * 1000L)
                        add(Document.COLUMN_FLAGS, 0)
                        add(Document.COLUMN_SIZE, entry.sizeBytes)
                    }
                }
            }
        }
        return result
    }

    override fun queryChildDocuments(
        parentDocumentId: String,
        projection: Array<out String>?,
        sortOrder: String?
    ): Cursor {
        val result = MatrixCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION)
        val ctx = context ?: return result
        if (parentDocumentId == DOC_ROOT) {
            result.newRow().apply {
                add(Document.COLUMN_DOCUMENT_ID, "chat:0")
                add(Document.COLUMN_MIME_TYPE, Document.MIME_TYPE_DIR)
                add(Document.COLUMN_DISPLAY_NAME, "☁️ Saved Messages")
                add(Document.COLUMN_LAST_MODIFIED, System.currentTimeMillis())
                add(Document.COLUMN_FLAGS, 0)
                add(Document.COLUMN_SIZE, 0L)
            }
            for (f in Prefs.folders(ctx)) {
                result.newRow().apply {
                    add(Document.COLUMN_DOCUMENT_ID, "chat:${f.chatId}")
                    add(Document.COLUMN_MIME_TYPE, Document.MIME_TYPE_DIR)
                    add(Document.COLUMN_DISPLAY_NAME, "${f.emoji.ifBlank { "📁" }} ${f.title}")
                    add(Document.COLUMN_LAST_MODIFIED, System.currentTimeMillis())
                    add(Document.COLUMN_FLAGS, 0)
                    add(Document.COLUMN_SIZE, 0L)
                }
            }
        } else if (parentDocumentId.startsWith("chat:")) {
            val cid = parentDocumentId.removePrefix("chat:").toLongOrNull() ?: 0L
            val entries = CloudIndexCache.loadChannelEntries(ctx, cid)
            for (e in entries) {
                result.newRow().apply {
                    add(Document.COLUMN_DOCUMENT_ID, "msg:${e.chatId}:${e.messageId}")
                    add(Document.COLUMN_MIME_TYPE, e.mimeType.ifBlank { "application/octet-stream" })
                    add(Document.COLUMN_DISPLAY_NAME, e.fileName)
                    add(Document.COLUMN_LAST_MODIFIED, e.dateSec * 1000L)
                    add(Document.COLUMN_FLAGS, 0)
                    add(Document.COLUMN_SIZE, e.sizeBytes)
                }
            }
        }
        return result
    }

    override fun openDocument(
        documentId: String,
        mode: String,
        signal: CancellationSignal?
    ): ParcelFileDescriptor {
        if (!documentId.startsWith("msg:")) throw FileNotFoundException("Not a file: $documentId")
        val ctx = context ?: throw FileNotFoundException("No context")
        Td.init(ctx.applicationContext)
        Td.ensureReady(10)
        val parts = documentId.removePrefix("msg:").split(":")
        val rawCid = parts.getOrNull(0)?.toLongOrNull() ?: 0L
        val cid = if (rawCid == 0L) Td.savedChatId() else rawCid
        val mid = parts.getOrNull(1)?.toLongOrNull() ?: throw FileNotFoundException("Invalid message")
        val msg = Td.cast<org.drinkless.tdlib.TdApi.Message>(
            Td.sendSync(org.drinkless.tdlib.TdApi.GetMessage(cid, mid), 15)
        ) ?: throw FileNotFoundException("Message not found")
        val item = Media.Item.fromMessage(msg) ?: throw FileNotFoundException("No media")
        val mf = item.mainFile() ?: throw FileNotFoundException("No file")
        val dl = Td.downloadFileBlocking(cid, mid, mf.id, 180)
        val path = dl?.local?.path
        if (path.isNullOrEmpty() || !File(path).exists()) {
            throw FileNotFoundException("Download failed")
        }
        return ParcelFileDescriptor.open(File(path), ParcelFileDescriptor.MODE_READ_ONLY)
    }
}
