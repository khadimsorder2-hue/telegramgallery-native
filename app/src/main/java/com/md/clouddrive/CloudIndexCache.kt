package com.md.clouddrive

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Lightweight Offline Metadata Index (v35.7):
 * Stores per-channel message metadata (name, size, date, mime, caption, [dir:/...] subPath)
 * locally in filesDir/cloud_index/ so search, subfolder discovery, and storage analytics
 * work instantaneously even when offline.
 */
object CloudIndexCache {

    data class Entry(
        val chatId: Long,
        val messageId: Long,
        val fileName: String,
        val sizeBytes: Long,
        val dateSec: Int,
        val mimeType: String,
        val caption: String,
        val subPath: String
    )

    private fun indexDir(ctx: Context): File =
        File(ctx.applicationContext.filesDir, "cloud_index").apply { mkdirs() }

    private fun fileFor(ctx: Context, chatId: Long): File =
        File(indexDir(ctx), "chat_$chatId.json")

    fun saveChannelItems(ctx: Context, chatId: Long, items: List<Media.Item>) {
        if (items.isEmpty()) return
        try {
            val arr = JSONArray()
            for (it in items.take(5000)) {
                arr.put(JSONObject().apply {
                    put("m", it.messageId)
                    put("n", it.fileName())
                    put("s", it.sizeBytes())
                    put("d", it.date)
                    put("t", it.mimeType())
                    put("c", it.caption)
                    put("p", CloudSubfolderHelper.extractPath(it.caption).orEmpty())
                })
            }
            fileFor(ctx, chatId).writeText(arr.toString(), Charsets.UTF_8)
        } catch (_: Exception) {}
    }

    fun loadChannelEntries(ctx: Context, chatId: Long): List<Entry> {
        val f = fileFor(ctx, chatId)
        if (!f.exists()) return emptyList()
        return try {
            val arr = JSONArray(f.readText(Charsets.UTF_8))
            val out = ArrayList<Entry>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(
                    Entry(
                        chatId = chatId,
                        messageId = o.optLong("m"),
                        fileName = o.optString("n"),
                        sizeBytes = o.optLong("s"),
                        dateSec = o.optInt("d"),
                        mimeType = o.optString("t"),
                        caption = o.optString("c"),
                        subPath = o.optString("p")
                    )
                )
            }
            out
        } catch (_: Exception) { emptyList() }
    }

    fun loadAllEntries(ctx: Context): List<Entry> {
        val dir = indexDir(ctx)
        val files = dir.listFiles { _, name -> name.startsWith("chat_") && name.endsWith(".json") } ?: return emptyList()
        val out = mutableListOf<Entry>()
        for (f in files) {
            val cid = f.name.removePrefix("chat_").removeSuffix(".json").toLongOrNull() ?: continue
            out.addAll(loadChannelEntries(ctx, cid))
        }
        return out
    }

    fun searchOffline(ctx: Context, query: String): List<Entry> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        return loadAllEntries(ctx).filter {
            it.fileName.lowercase().contains(q) ||
                it.caption.lowercase().contains(q) ||
                it.subPath.lowercase().contains(q)
        }.sortedByDescending { it.dateSec }
    }
}
