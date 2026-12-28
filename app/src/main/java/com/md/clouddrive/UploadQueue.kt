package com.md.clouddrive

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.util.Log
import org.drinkless.tdlib.TdApi
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Persistent upload queue. Both manual uploads and sync pass through here.
 * Queue survives app restarts (stored in SharedPreferences as JSON).
 */
object UploadQueue {

    data class Entry(
        val uri: String,
        val chatId: Long,       // 0 = Saved Messages (resolved at upload)
        val name: String,
        val mime: String,
        val size: Long,
        val fromSync: Boolean,
        val state: Int          // 0 pending, 1 done, 2 failed
    )

    private const val K_QUEUE = "upload_queue"
    private val running = AtomicBoolean(false)

    // ------------------------------------------------------------------
    // persistence
    // ------------------------------------------------------------------

    private fun load(ctx: Context): MutableList<Entry> {
        val s = ctx.getSharedPreferences("telecloud_prefs", Context.MODE_PRIVATE)
            .getString(K_QUEUE, null) ?: return mutableListOf()
        return try {
            val a = JSONArray(s)
            MutableList(a.length()) { i ->
                val o = a.getJSONObject(i)
                Entry(
                    o.getString("uri"), o.optLong("chatId", 0L), o.optString("name"),
                    o.optString("mime", "*/*"), o.optLong("size", 0L),
                    o.optBoolean("sync", false), o.optInt("state", 0)
                )
            }
        } catch (_: Exception) { mutableListOf() }
    }

    private fun save(ctx: Context, list: List<Entry>) {
        val a = JSONArray()
        for (e in list) {
            val o = JSONObject()
            o.put("uri", e.uri); o.put("chatId", e.chatId); o.put("name", e.name)
            o.put("mime", e.mime); o.put("size", e.size); o.put("sync", e.fromSync)
            o.put("state", e.state)
            a.put(o)
        }
        ctx.getSharedPreferences("telecloud_prefs", Context.MODE_PRIVATE)
            .edit().putString(K_QUEUE, a.toString()).apply()
    }

    fun pending(ctx: Context): List<Entry> = load(ctx).filter { it.state == 0 }

    fun all(ctx: Context): List<Entry> = load(ctx)

    fun contains(ctx: Context, uri: String, chatId: Long): Boolean =
        load(ctx).any { it.uri == uri && it.chatId == chatId && it.state != 2 }

    fun clearDone(ctx: Context) {
        save(ctx, load(ctx).filter { it.state != 1 })
    }

    // ------------------------------------------------------------------
    // enqueue + run
    // ------------------------------------------------------------------

    fun enqueue(ctx: Context, uri: Uri, chatId: Long, fromSync: Boolean = false) {
        val list = load(ctx)
        if (list.any { it.uri == uri.toString() && it.chatId == chatId && it.state == 0 }) return
        var name = "file"
        var size = 0L
        var mime = "*/*"
        try {
            ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val n = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (n >= 0) name = c.getString(n) ?: name
                    val s = c.getColumnIndex(OpenableColumns.SIZE)
                    if (s >= 0 && !c.isNull(s)) size = c.getLong(s)
                    val m = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    if (m >= 0) mime = c.getString(m) ?: mime
                }
            }
            if (mime == "*/*" || mime.isEmpty()) mime = ctx.contentResolver.getType(uri) ?: "*/*"
        } catch (_: Exception) {}
        list.add(Entry(uri.toString(), chatId, name, mime, size, fromSync, 0))
        save(ctx, list)
    }

    /** Upload everything pending. Safe to call repeatedly; single worker thread. */
    fun runAll(ctx: Context, onProgress: ((done: Int, total: Int, name: String) -> Unit)? = null) {
        if (!running.compareAndSet(false, true)) return
        Thread {
            try {
                while (true) {
                    val entry = load(ctx).firstOrNull { it.state == 0 } ?: break
                    val destId = if (entry.chatId == 0L) Td.myUserId else entry.chatId
                    if (destId == 0L) break
                    val ok = uploadOne(ctx, entry, destId)
                    val list = load(ctx)
                    val idx = list.indexOfFirst { it.uri == entry.uri && it.chatId == entry.chatId }
                    if (idx >= 0) {
                        list[idx] = list[idx].copy(state = if (ok) 1 else 2)
                        save(ctx, list)
                    }
                    if (ok) Prefs.addUploadStat(ctx, entry.size)
                    onProgress?.let { cb ->
                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                            cb(0, 0, entry.name)
                        }
                    }
                }
            } finally {
                running.set(false)
            }
            // purge completed entries to keep prefs small
            clearDone(ctx)
        }.start()
    }

    /** Upload a single entry. Returns success. */
    private fun uploadOne(ctx: Context, e: Entry, destId: Long): Boolean {
        return try {
            val uri = Uri.parse(e.uri)
            val resolver = ctx.contentResolver
            val name = if (e.name != "file") e.name else queryName(resolver, uri)
                ?: "file_${System.currentTimeMillis()}"
            val mime = if (e.mime != "*/*") e.mime
                else resolver.getType(uri) ?: "application/octet-stream"

            // stream to a temp file (SAF URIs can't be read by TDLib directly)
            val tmp = File(ctx.cacheDir, "up_${System.currentTimeMillis()}_$name")
            resolver.openInputStream(uri)?.use { input ->
                FileOutputStream(tmp).use { output -> input.copyTo(output) }
            } ?: return false

            val content = buildContent(tmp, mime, name)
            tmp.delete()
            if (content == null) return false

            val send = TdApi.SendMessage()
            send.chatId = destId
            send.inputMessageContent = content
            val res = Td.sendSync(send, 300)
            if (res is TdApi.Error) {
                Log.e("UploadQueue", "upload failed: ${res.message}")
                false
            } else true
        } catch (ex: Exception) {
            Log.e("UploadQueue", "upload error", ex)
            false
        }
    }

    /** Build the right TDLib message content for the file type. */
    private fun buildContent(tmp: File, mime: String, name: String): TdApi.InputMessageContent? {
        return when {
            mime.startsWith("image/") && !name.endsWith(".gif", true) && !name.endsWith(".webp", true) -> {
                val p = TdApi.InputPhoto()
                p.photo = TdApi.InputFileLocal(tmp.absolutePath)
                val c = TdApi.InputMessagePhoto()
                c.photo = p
                c
            }
            mime.startsWith("video/") -> {
                val v = TdApi.InputVideo()
                v.video = TdApi.InputFileLocal(tmp.absolutePath)
                v.supportsStreaming = true
                val c = TdApi.InputMessageVideo()
                c.video = v
                c
            }
            mime.startsWith("audio/") -> {
                val a = TdApi.InputAudio()
                a.audio = TdApi.InputFileLocal(tmp.absolutePath)
                a.performer = "TeleCloud"
                a.title = name.substringBeforeLast('.')
                val c = TdApi.InputMessageAudio()
                c.audio = a
                c
            }
            else -> {
                val d = TdApi.InputDocument()
                d.document = TdApi.InputFileLocal(tmp.absolutePath)
                val c = TdApi.InputMessageDocument()
                c.document = d
                c
            }
        }
    }

    private fun queryName(resolver: android.content.ContentResolver, uri: Uri): String? = try {
        var name: String? = null
        resolver.query(uri, null, null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) name = c.getString(idx)
                if (name == null) {
                    val oi = c.getColumnIndex("_display_name")
                    if (oi >= 0) name = c.getString(oi)
                }
            }
        }
        name ?: uri.lastPathSegment
    } catch (_: Exception) { null }
}
