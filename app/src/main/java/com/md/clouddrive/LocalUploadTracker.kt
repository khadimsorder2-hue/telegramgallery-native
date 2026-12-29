package com.md.clouddrive

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Persistent local-to-cloud upload state tracker (v29.0):
 * - Matches local files by exact (path|size|lastModified) AND (lowercaseName|size)
 * - Cross-checks legacy Prefs upload signatures and live UploadQueue entries
 * - Notifies open grids & viewers immediately when a file finishes uploading
 */
object LocalUploadTracker {

    private const val PREF_FILE = "telecloud_local_uploads_v29"
    private const val K_BY_PATH = "by_path_json"
    private const val K_BY_SIG = "by_sig_json"
    private const val MAX_ENTRIES = 3000

    sealed class Status {
        object LocalOnly : Status()
        object Queued : Status()
        data class Uploading(val percent: Int) : Status()
        data class Uploaded(val folderName: String, val chatId: Long) : Status()
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    @Volatile private var pathMapCache: MutableMap<String, String>? = null
    @Volatile private var sigMapCache: MutableMap<String, String>? = null

    fun addListener(l: () -> Unit) {
        listeners.addIfAbsent(l)
    }

    fun removeListener(l: () -> Unit) {
        listeners.remove(l)
    }

    private fun notifyListeners() {
        mainHandler.post {
            for (l in listeners) {
                try { l() } catch (_: Exception) {}
            }
        }
    }

    @Synchronized
    private fun ensureLoaded(ctx: Context) {
        if (pathMapCache != null && sigMapCache != null) return
        val sp = ctx.applicationContext.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
        pathMapCache = parseMap(sp.getString(K_BY_PATH, null))
        sigMapCache = parseMap(sp.getString(K_BY_SIG, null))
    }

    private fun parseMap(raw: String?): MutableMap<String, String> {
        val out = LinkedHashMap<String, String>()
        if (raw.isNullOrBlank()) return out
        try {
            val obj = JSONObject(raw)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                out[k] = obj.optString(k, "")
            }
        } catch (_: Exception) {}
        return out
    }

    private fun persist(ctx: Context) {
        val sp = ctx.applicationContext.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
        val pMap = pathMapCache ?: return
        val sMap = sigMapCache ?: return
        trimMap(pMap)
        trimMap(sMap)
        sp.edit()
            .putString(K_BY_PATH, JSONObject(pMap as Map<*, *>).toString())
            .putString(K_BY_SIG, JSONObject(sMap as Map<*, *>).toString())
            .apply()
    }

    private fun trimMap(map: MutableMap<String, String>) {
        if (map.size <= MAX_ENTRIES) return
        val toRemove = map.size - (MAX_ENTRIES - 400)
        val it = map.keys.iterator()
        var removed = 0
        while (it.hasNext() && removed < toRemove) {
            it.next()
            it.remove()
            removed++
        }
    }

    private fun pathKey(file: File): String =
        "${file.absolutePath}|${file.length()}|${file.lastModified()}"

    private fun sigKey(name: String, size: Long): String =
        "${name.lowercase(Locale.US)}|$size"

    private fun encodeRecord(chatId: Long, folderName: String): String {
        val clean = folderName.ifBlank { "Saved Messages" }.replace("|", " ")
        return "$chatId|$clean"
    }

    private fun decodeRecord(encoded: String): Pair<Long, String> {
        val sep = encoded.indexOf('|')
        if (sep < 0) return Pair(0L, encoded.ifBlank { "Saved Messages" })
        val cid = encoded.substring(0, sep).toLongOrNull() ?: 0L
        val name = encoded.substring(sep + 1).ifBlank { "Saved Messages" }
        return Pair(cid, name)
    }

    /** Record a completed upload (called automatically by UploadQueue when any upload succeeds). */
    @Synchronized
    fun markUploaded(
        ctx: Context,
        uriStr: String,
        fileName: String,
        fileSize: Long,
        chatId: Long,
        folderName: String
    ) {
        ensureLoaded(ctx)
        val resolvedFolder = folderName.ifBlank { resolveFolderName(ctx, chatId) }
        val encoded = encodeRecord(chatId, resolvedFolder)

        try {
            val u = Uri.parse(uriStr)
            if (u.scheme == "file" && !u.path.isNullOrBlank()) {
                val f = File(u.path!!)
                if (f.exists()) {
                    pathMapCache?.put(pathKey(f), encoded)
                }
            }
        } catch (_: Exception) {}

        if (fileName.isNotBlank() && fileSize > 0L) {
            sigMapCache?.put(sigKey(fileName, fileSize), encoded)
        }
        persist(ctx)
        notifyListeners()
    }

    fun resolveFolderName(ctx: Context, chatId: Long): String {
        if (chatId == 0L) return ctx.getString(R.string.saved_messages)
        return Prefs.folders(ctx).firstOrNull { it.chatId == chatId }?.title ?: "Cloud Folder"
    }

    /** Fast lookup for a single local file's upload status. */
    fun statusOf(ctx: Context, file: File): Status {
        if (file.isDirectory) return Status.LocalOnly
        val fileUriStr = Uri.fromFile(file).toString()
        val fName = file.name
        val fSize = file.length()

        // 1. Check live UploadQueue for active/pending transfers
        try {
            val queue = UploadQueue.all(ctx)
            for (e in queue) {
                val same = e.uri == fileUriStr ||
                    (e.size == fSize && fSize > 0L && e.name.equals(fName, ignoreCase = true))
                if (same) {
                    when (e.state) {
                        UploadQueue.STATE_UPLOADING -> return Status.Uploading(e.progress)
                        UploadQueue.STATE_PENDING -> return Status.Queued
                        UploadQueue.STATE_DONE -> {
                            val folder = e.destFolderName.ifBlank { resolveFolderName(ctx, e.chatId) }
                            return Status.Uploaded(folder, e.chatId)
                        }
                    }
                }
            }
        } catch (_: Exception) {}

        // 2. Check persistent v29 path + signature index
        ensureLoaded(ctx)
        val byPath = pathMapCache?.get(pathKey(file))
        if (!byPath.isNullOrBlank()) {
            val (cid, folder) = decodeRecord(byPath)
            return Status.Uploaded(folder, cid)
        }
        if (fSize > 0L) {
            val bySig = sigMapCache?.get(sigKey(fName, fSize))
            if (!bySig.isNullOrBlank()) {
                val (cid, folder) = decodeRecord(bySig)
                return Status.Uploaded(folder, cid)
            }
        }

        // 3. Fallback to legacy Prefs upload signatures (uploads done in earlier TeleCloud versions)
        if (fSize > 0L && Prefs.hasUploadSignatureAnywhere(ctx, fName, fSize)) {
            return Status.Uploaded(ctx.getString(R.string.saved_messages), 0L)
        }

        return Status.LocalOnly
    }

    fun isUploaded(ctx: Context, file: File): Boolean = statusOf(ctx, file) is Status.Uploaded
}
