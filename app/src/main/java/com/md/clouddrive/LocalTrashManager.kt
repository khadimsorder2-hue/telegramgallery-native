package com.md.clouddrive

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.media.MediaScannerConnection
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/**
 * Local Recycle Bin / Trash Manager (v31.0) — inspired by Fossify File Manager & Nextcloud.
 * - O(1) same-volume rename into <volumeRoot>/.TeleCloudTrash/<id>
 * - Persists original path, size, and deletion timestamp in SharedPreferences JSON manifest
 * - 30-day auto-purge + 1-tap restore with parent recreation & collision handling
 * - Also provides PrivacyShareHelper (1-tap EXIF-stripped clean JPEG sharing)
 */
object LocalTrashManager {

    private const val PREFS_NAME = "telecloud_local_trash"
    private const val KEY_ITEMS = "trash_items_json"
    const val TRASH_DIR_NAME = ".TeleCloudTrash"
    private const val RETENTION_MS = 30L * 24L * 60L * 60L * 1000L

    data class TrashItem(
        val id: String,
        val originalPath: String,
        val trashPath: String,
        val displayName: String,
        val sizeBytes: Long,
        val isDir: Boolean,
        val deletedAtMs: Long
    ) {
        fun daysRemaining(): Int {
            val left = (deletedAtMs + RETENTION_MS) - System.currentTimeMillis()
            return (left / (24L * 60L * 60L * 1000L)).toInt().coerceIn(0, 30)
        }
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun listItems(ctx: Context): List<TrashItem> {
        purgeExpired(ctx)
        return loadRaw(ctx).filter { File(it.trashPath).exists() }
            .sortedByDescending { it.deletedAtMs }
    }

    @Synchronized
    fun moveToTrash(ctx: Context, file: File): Boolean {
        if (!file.exists()) return false
        val volRoot = findVolumeRoot(ctx, file)
        val trashDir = File(volRoot, TRASH_DIR_NAME)
        if (!trashDir.exists()) trashDir.mkdirs()
        // Add .nomedia so Android Gallery doesn't index trashed files
        val nomedia = File(trashDir, ".nomedia")
        if (!nomedia.exists()) try { nomedia.createNewFile() } catch (_: Exception) {}

        val id = UUID.randomUUID().toString().substring(0, 12)
        val safeName = file.name.replace("/", "_")
        val dest = File(trashDir, "${id}_$safeName")
        val size = if (file.isDirectory) dirSize(file) else file.length()
        val isDir = file.isDirectory

        val moved = file.renameTo(dest) || try {
            if (isDir) file.copyRecursively(dest, overwrite = true) else file.copyTo(dest, overwrite = true)
            if (isDir) file.deleteRecursively() else file.delete()
        } catch (_: Exception) {
            false
        }
        if (!moved) return false

        val items = loadRaw(ctx).toMutableList()
        items.add(
            TrashItem(
                id = id,
                originalPath = file.absolutePath,
                trashPath = dest.absolutePath,
                displayName = file.name,
                sizeBytes = size,
                isDir = isDir,
                deletedAtMs = System.currentTimeMillis()
            )
        )
        saveRaw(ctx, items)
        try {
            MediaScannerConnection.scanFile(ctx, arrayOf(file.absolutePath), null, null)
        } catch (_: Exception) {}
        return true
    }

    @Synchronized
    fun restore(ctx: Context, item: TrashItem): File? {
        val src = File(item.trashPath)
        if (!src.exists()) {
            removeRecord(ctx, item.id)
            return null
        }
        val orig = File(item.originalPath)
        orig.parentFile?.let { if (!it.exists()) it.mkdirs() }
        val target = if (orig.exists()) {
            LocalFileOps.uniqueTarget(orig.parentFile ?: src.parentFile!!, orig.name)
        } else orig

        val ok = src.renameTo(target) || try {
            if (item.isDir) src.copyRecursively(target, overwrite = false) else src.copyTo(target, overwrite = false)
            if (item.isDir) src.deleteRecursively() else src.delete()
        } catch (_: Exception) {
            false
        }
        if (!ok) return null

        removeRecord(ctx, item.id)
        try {
            MediaScannerConnection.scanFile(ctx, arrayOf(target.absolutePath), null, null)
        } catch (_: Exception) {}
        return target
    }

    @Synchronized
    fun deletePermanently(ctx: Context, item: TrashItem): Boolean {
        val f = File(item.trashPath)
        val ok = !f.exists() || if (f.isDirectory) f.deleteRecursively() else f.delete()
        removeRecord(ctx, item.id)
        return ok
    }

    @Synchronized
    fun emptyTrash(ctx: Context): Int {
        val items = loadRaw(ctx)
        var count = 0
        for (it in items) {
            val f = File(it.trashPath)
            if (f.exists()) {
                if (f.isDirectory) f.deleteRecursively() else f.delete()
                count++
            }
        }
        saveRaw(ctx, emptyList())
        return count
    }

    @Synchronized
    fun purgeExpired(ctx: Context) {
        val now = System.currentTimeMillis()
        val items = loadRaw(ctx)
        val kept = mutableListOf<TrashItem>()
        var changed = false
        for (it in items) {
            val f = File(it.trashPath)
            if (!f.exists()) {
                changed = true
                continue
            }
            if (now - it.deletedAtMs > RETENTION_MS) {
                if (f.isDirectory) f.deleteRecursively() else f.delete()
                changed = true
            } else {
                kept.add(it)
            }
        }
        if (changed) saveRaw(ctx, kept)
    }

    private fun removeRecord(ctx: Context, id: String) {
        val kept = loadRaw(ctx).filterNot { it.id == id }
        saveRaw(ctx, kept)
    }

    private fun findVolumeRoot(ctx: Context, file: File): File {
        val path = file.absolutePath
        val vols = LocalFileScanner.storageVolumes(ctx)
        val match = vols.map { it.second }.firstOrNull { path.startsWith(it.absolutePath) }
        return match ?: LocalFileScanner.primaryRoot()
    }

    private fun dirSize(dir: File): Long {
        var total = 0L
        dir.walkTopDown().maxDepth(6).forEach { if (it.isFile) total += it.length() }
        return total
    }

    private fun loadRaw(ctx: Context): List<TrashItem> {
        val raw = prefs(ctx).getString(KEY_ITEMS, null) ?: return emptyList()
        val out = mutableListOf<TrashItem>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(
                    TrashItem(
                        id = o.optString("id"),
                        originalPath = o.optString("orig"),
                        trashPath = o.optString("trash"),
                        displayName = o.optString("name"),
                        sizeBytes = o.optLong("size"),
                        isDir = o.optBoolean("dir"),
                        deletedAtMs = o.optLong("ts")
                    )
                )
            }
        } catch (_: Exception) {}
        return out
    }

    private fun saveRaw(ctx: Context, items: List<TrashItem>) {
        val arr = JSONArray()
        for (it in items) {
            arr.put(JSONObject().apply {
                put("id", it.id)
                put("orig", it.originalPath)
                put("trash", it.trashPath)
                put("name", it.displayName)
                put("size", it.sizeBytes)
                put("dir", it.isDir)
                put("ts", it.deletedAtMs)
            })
        }
        prefs(ctx).edit().putString(KEY_ITEMS, arr.toString()).apply()
    }
}

/**
 * 1-Tap EXIF-Stripped Privacy Share (v31.0) — inspired by Fossify Gallery & ImageToolbox.
 * Re-encodes image into cacheDir without GPS, camera model, timestamps, or serial metadata,
 * while preserving proper EXIF orientation so portrait photos never rotate sideways.
 */
object PrivacyShareHelper {

    fun shareWithoutExif(ctx: Context, sourceFile: File) {
        if (!sourceFile.exists()) return
        Thread {
            try {
                // Clean old temp files
                ctx.cacheDir.listFiles { f -> f.name.startsWith("clean_share_") }
                    ?.forEach { if (System.currentTimeMillis() - it.lastModified() > 3600_000L) it.delete() }

                val orientation = try {
                    ExifInterface(sourceFile.absolutePath).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL
                    )
                } catch (_: Exception) {
                    ExifInterface.ORIENTATION_NORMAL
                }

                val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
                var bmp = BitmapFactory.decodeFile(sourceFile.absolutePath, opts)
                    ?: throw IllegalStateException("Could not decode image")

                val matrix = Matrix()
                when (orientation) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
                    ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
                    ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
                    ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
                    ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f)
                }
                if (!matrix.isIdentity) {
                    val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, matrix, true)
                    if (rotated !== bmp) bmp.recycle()
                    bmp = rotated
                }

                val isPng = sourceFile.extension.equals("png", ignoreCase = true)
                val ext = if (isPng) "png" else "jpg"
                val outFile = File(ctx.cacheDir, "clean_share_${System.currentTimeMillis()}.$ext")
                FileOutputStream(outFile).use { fos ->
                    if (isPng) bmp.compress(Bitmap.CompressFormat.PNG, 100, fos)
                    else bmp.compress(Bitmap.CompressFormat.JPEG, 94, fos)
                }
                bmp.recycle()

                val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", outFile)
                val share = Intent(Intent.ACTION_SEND).apply {
                    type = if (isPng) "image/png" else "image/jpeg"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    PremiumToast.make(ctx, "EXIF & GPS stripped — sharing safely", Toast.LENGTH_SHORT).show()
                    ctx.startActivity(Intent.createChooser(share, "Share without Metadata"))
                }
            } catch (e: Exception) {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    PremiumToast.make(ctx, "Privacy share failed: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }
}
