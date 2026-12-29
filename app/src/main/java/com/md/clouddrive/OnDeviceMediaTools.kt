package com.md.clouddrive

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect
import android.provider.MediaStore
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Pure on-device media analysis & discovery helpers (v32.0):
 * - Full gallery image discovery via MediaStore + filesystem fallback
 * - Exact SHA-256 duplicate grouping & 64-bit perceptual dHash similar-photo grouping
 * - Laplacian sharpness blur detection
 * - Face crop + lightweight cosine-similarity embedding for on-device People clustering
 * - Smart Album folder aggregation with cover photo, item count, and total size
 */
object OnDeviceMediaTools {

    data class DupGroup(val key: String, val files: List<File>, val wastedBytes: Long, val isExact: Boolean = true)
    data class BlurHit(val file: File, val score: Double)
    data class FaceHit(val file: File, val faceCount: Int)
    data class SmartAlbum(
        val name: String,
        val path: String,
        val coverPath: String,
        val itemCount: Int,
        val totalBytes: Long,
        val files: List<File>
    )

    private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "webp", "heic", "bmp")

    /**
     * Scans the full device gallery via MediaStore (fastest & most complete),
     * falling back to direct filesystem walk if MediaStore returns empty.
     */
    fun listGalleryImages(ctx: Context, limit: Int = 2500): List<File> {
        val seen = LinkedHashSet<String>()
        val out = ArrayList<File>()
        try {
            val proj = arrayOf(MediaStore.Images.Media.DATA, MediaStore.Images.Media.DATE_MODIFIED)
            ctx.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                proj,
                null,
                null,
                "${MediaStore.Images.Media.DATE_MODIFIED} DESC"
            )?.use { cur ->
                val dataCol = cur.getColumnIndex(MediaStore.Images.Media.DATA)
                while (cur.moveToNext() && out.size < limit) {
                    if (dataCol < 0) continue
                    val p = cur.getString(dataCol) ?: continue
                    if (p.contains("/.TeleCloudTrash/") || p.contains("/.thumbnails/")) continue
                    if (seen.add(p)) {
                        val f = File(p)
                        if (f.exists() && f.isFile && f.length() > 1024L) {
                            out.add(f)
                        }
                    }
                }
            }
        } catch (_: Exception) {}

        if (out.isEmpty()) {
            return listCandidateImages(limit)
        }
        return out
    }

    fun listCandidateImages(limit: Int = 600): List<File> {
        val roots = listOf(
            File("/storage/emulated/0/DCIM"),
            File("/storage/emulated/0/Pictures"),
            File("/storage/emulated/0/Download"),
            File("/storage/emulated/0/WhatsApp/Media/WhatsApp Images"),
            File("/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images")
        )
        val out = ArrayList<File>()
        for (r in roots) {
            if (!r.exists()) continue
            r.walkTopDown().maxDepth(5).forEach { f ->
                if (f.isFile && !f.absolutePath.contains("/.TeleCloudTrash/") &&
                    !f.absolutePath.contains("/.thumbnails/") &&
                    f.extension.lowercase() in IMAGE_EXT && f.length() > 1024L
                ) {
                    out.add(f)
                    if (out.size >= limit) return out
                }
            }
        }
        return out.sortedByDescending { it.lastModified() }
    }

    /** Exact duplicates: size pre-filter + fast partial SHA-256 hash. */
    fun findExactDuplicates(files: List<File>, onProgress: ((Int, Int) -> Unit)? = null): List<DupGroup> {
        // Pre-group by exact byte length so unique-size files are never hashed!
        val bySize = HashMap<Long, MutableList<File>>()
        for (f in files) {
            val len = f.length()
            if (len < 64L) continue
            bySize.getOrPut(len) { mutableListOf() }.add(f)
        }
        val candidates = bySize.values.filter { it.size > 1 }.flatten()
        val total = candidates.size.coerceAtLeast(1)
        val map = LinkedHashMap<String, MutableList<File>>()
        candidates.forEachIndexed { i, f ->
            onProgress?.invoke(i + 1, total)
            try {
                val key = quickHash(f)
                map.getOrPut(key) { mutableListOf() }.add(f)
            } catch (_: Exception) {}
        }
        return map.values.filter { it.size > 1 }.map { group ->
            val sorted = group.sortedBy { it.lastModified() }
            val wasted = sorted.drop(1).sumOf { it.length() }
            DupGroup(quickHash(sorted.first()), sorted, wasted, isExact = true)
        }.sortedByDescending { it.wastedBytes }
    }

    /** Perceptual 64-bit difference hash (dHash) for visually similar / burst photos. */
    fun computeDHash(file: File): Long {
        val bmp = decodeScaled(file.absolutePath, 128) ?: return 0L
        return try {
            val scaled = Bitmap.createScaledBitmap(bmp, 9, 8, true)
            var hash = 0L
            for (y in 0 until 8) {
                for (x in 0 until 8) {
                    val c1 = scaled.getPixel(x, y)
                    val c2 = scaled.getPixel(x + 1, y)
                    val g1 = (Color.red(c1) * 30 + Color.green(c1) * 59 + Color.blue(c1) * 11) / 100
                    val g2 = (Color.red(c2) * 30 + Color.green(c2) * 59 + Color.blue(c2) * 11) / 100
                    if (g1 > g2) {
                        hash = hash or (1L shl (y * 8 + x))
                    }
                }
            }
            if (scaled !== bmp) scaled.recycle()
            hash
        } catch (_: Exception) {
            0L
        } finally {
            bmp.recycle()
        }
    }

    fun findSimilarPhotos(files: List<File>, maxHamming: Int = 6, onProgress: ((Int, Int) -> Unit)? = null): List<DupGroup> {
        val sample = files.take(500)
        val hashed = ArrayList<Pair<File, Long>>(sample.size)
        sample.forEachIndexed { i, f ->
            onProgress?.invoke(i + 1, sample.size)
            val h = computeDHash(f)
            if (h != 0L) hashed.add(f to h)
        }
        val used = BooleanArray(hashed.size)
        val groups = ArrayList<DupGroup>()
        for (i in hashed.indices) {
            if (used[i]) continue
            val (fi, hi) = hashed[i]
            val cluster = mutableListOf(fi)
            used[i] = true
            for (j in i + 1 until hashed.size) {
                if (used[j]) continue
                val (fj, hj) = hashed[j]
                if (java.lang.Long.bitCount(hi xor hj) <= maxHamming) {
                    cluster.add(fj)
                    used[j] = true
                }
            }
            if (cluster.size > 1) {
                val sorted = cluster.sortedByDescending { it.length() }
                val wasted = sorted.drop(1).sumOf { it.length() }
                groups.add(DupGroup("sim_${hi}", sorted, wasted, isExact = false))
            }
        }
        return groups.sortedByDescending { it.wastedBytes }
    }

    private fun quickHash(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        val size = f.length()
        md.update(size.toString().toByteArray())
        FileInputStream(f).use { ins ->
            val buf = ByteArray(64 * 1024)
            val n1 = ins.read(buf)
            if (n1 > 0) md.update(buf, 0, n1)
            if (size > buf.size * 2) {
                val skip = size - buf.size
                var left = skip - n1
                while (left > 0) {
                    val s = ins.skip(left)
                    if (s <= 0) break
                    left -= s
                }
                val n2 = ins.read(buf)
                if (n2 > 0) md.update(buf, 0, n2)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }.take(20) + "_$size"
    }

    fun decodeScaled(path: String, maxDim: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (bounds.outWidth / sample > maxDim || bounds.outHeight / sample > maxDim) sample *= 2
            BitmapFactory.decodeFile(
                path,
                BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
            )
        } catch (_: Exception) {
            null
        }
    }

    /** Crops a face bounding box with generous 28% portrait margin for clean avatar thumbnails. */
    fun cropFace(src: Bitmap, box: Rect): Bitmap? {
        return try {
            val padX = (box.width() * 0.28f).toInt()
            val padY = (box.height() * 0.30f).toInt()
            val l = (box.left - padX).coerceIn(0, src.width - 1)
            val t = (box.top - padY).coerceIn(0, src.height - 1)
            val r = (box.right + padX).coerceIn(l + 1, src.width)
            val b = (box.bottom + padY).coerceIn(t + 1, src.height)
            val w = r - l
            val h = b - t
            if (w < 16 || h < 16) return null
            Bitmap.createBitmap(src, l, t, w, h)
        } catch (_: Exception) {
            null
        }
    }

    /** Lightweight 192-dim L2-normalized face embedding (8x8 RGB grid) for fast offline face clustering. */
    fun faceEmbedding(crop: Bitmap): FloatArray {
        val small = Bitmap.createScaledBitmap(crop, 8, 8, true)
        val emb = FloatArray(192)
        var norm = 0f
        var idx = 0
        for (y in 0 until 8) {
            for (x in 0 until 8) {
                val p = small.getPixel(x, y)
                val r = Color.red(p) / 255f
                val g = Color.green(p) / 255f
                val b = Color.blue(p) / 255f
                emb[idx++] = r
                emb[idx++] = g
                emb[idx++] = b
                norm += r * r + g * g + b * b
            }
        }
        if (small !== crop) small.recycle()
        val inv = if (norm > 1e-6f) 1f / sqrt(norm) else 1f
        for (i in emb.indices) emb[i] *= inv
        return emb
    }

    fun cosineSim(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size || a.isEmpty()) return 0f
        var dot = 0f
        for (i in a.indices) dot += a[i] * b[i]
        return dot
    }

    fun saveFaceAvatar(crop: Bitmap, outFile: File): Boolean {
        return try {
            val thumb = Bitmap.createScaledBitmap(crop, 180, 180, true)
            FileOutputStream(outFile).use { out ->
                thumb.compress(Bitmap.CompressFormat.JPEG, 88, out)
            }
            if (thumb !== crop) thumb.recycle()
            true
        } catch (_: Exception) {
            false
        }
    }

    /** Laplacian variance sharpness score. Lower = blurrier. */
    fun blurScore(file: File): Double {
        val bmp = decodeScaled(file.absolutePath, 256) ?: return 0.0
        try {
            val w = bmp.width
            val h = bmp.height
            if (w < 3 || h < 3) return 0.0
            val px = IntArray(w * h)
            bmp.getPixels(px, 0, w, 0, 0, w, h)
            var sum = 0.0
            var sumSq = 0.0
            var n = 0
            fun gray(c: Int): Double = 0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)
            for (y in 1 until h - 1) {
                for (x in 1 until w - 1) {
                    val i = y * w + x
                    val lap = gray(px[i - w]) + gray(px[i + w]) + gray(px[i - 1]) + gray(px[i + 1]) - 4 * gray(px[i])
                    sum += lap
                    sumSq += lap * lap
                    n++
                }
            }
            if (n == 0) return 0.0
            val mean = sum / n
            return abs((sumSq / n) - mean * mean)
        } finally {
            bmp.recycle()
        }
    }

    fun findBlurry(files: List<File>, threshold: Double = 55.0, onProgress: ((Int, Int) -> Unit)? = null): List<BlurHit> {
        val hits = ArrayList<BlurHit>()
        val total = files.size
        files.forEachIndexed { i, f ->
            onProgress?.invoke(i + 1, total)
            try {
                val s = blurScore(f)
                if (s > 0 && s < threshold) hits.add(BlurHit(f, s))
            } catch (_: Exception) {}
        }
        return hits.sortedBy { it.score }
    }

    /** Aggregates all device image folders into Smart Albums with cover photo, count, and size. */
    fun discoverSmartAlbums(ctx: Context): List<SmartAlbum> {
        val all = listGalleryImages(ctx, 4000)
        val byFolder = LinkedHashMap<String, MutableList<File>>()
        for (f in all) {
            val parent = f.parentFile ?: continue
            byFolder.getOrPut(parent.absolutePath) { mutableListOf() }.add(f)
        }
        return byFolder.entries.mapNotNull { (dirPath, list) ->
            if (list.isEmpty()) return@mapNotNull null
            val dir = File(dirPath)
            val sorted = list.sortedByDescending { it.lastModified() }
            SmartAlbum(
                name = dir.name.ifBlank { "Storage" },
                path = dirPath,
                coverPath = sorted.first().absolutePath,
                itemCount = sorted.size,
                totalBytes = sorted.sumOf { it.length() },
                files = sorted
            )
        }.sortedByDescending { it.itemCount }
    }
}
