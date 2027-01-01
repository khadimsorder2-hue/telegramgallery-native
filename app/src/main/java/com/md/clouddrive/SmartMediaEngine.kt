package com.md.clouddrive

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfDocument
import android.os.Environment
import androidx.exifinterface.media.ExifInterface
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * On-Device Smart Media & Document Intelligence Engine (v35.7, 100% offline):
 * 1. Immich-style Smart Free Up Space (cutoff days + keep WhatsApp/favorites)
 * 2. 64-bit Perceptual dHash Burst / Near-Duplicate Photo Finder
 * 3. 1-Tap EXIF Privacy Scrubber (GPS, device model, timestamps)
 * 4. Multi-Photo -> Single PDF Creator (Android native PdfDocument)
 * 5. Offline ML Kit Receipt/Screenshot OCR Text Search
 */
object SmartMediaEngine {

    data class FreeUpScanResult(
        val candidates: List<File>,
        val totalBytes: Long
    )

    data class SimilarGroup(
        val representative: File,
        val duplicates: List<File>,
        val reclaimableBytes: Long
    )

    data class OcrHit(
        val file: File,
        val snippet: String
    )

    /** 1. Scans local media already verified as backed up in LocalUploadTracker. */
    fun scanFreeUpSpace(
        ctx: Context,
        olderThanDays: Int = 30,
        keepWhatsApp: Boolean = true
    ): FreeUpScanResult {
        val cutoffMs = if (olderThanDays <= 0) Long.MAX_VALUE
        else System.currentTimeMillis() - olderThanDays * 86_400_000L
        val dirs = listOf(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM),
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES)
        ).filter { it.exists() && it.isDirectory }

        val out = mutableListOf<File>()
        var bytes = 0L
        fun walk(d: File, depth: Int) {
            if (depth > 4) return
            val list = d.listFiles() ?: return
            for (f in list) {
                if (f.name.startsWith(".")) continue
                if (f.isDirectory) {
                    if (keepWhatsApp && f.name.contains("WhatsApp", true)) continue
                    walk(f, depth + 1)
                } else if (f.isFile && f.lastModified() <= cutoffMs) {
                    if (LocalUploadTracker.statusOf(ctx, f) is LocalUploadTracker.Status.Uploaded) {
                        out.add(f)
                        bytes += f.length()
                    }
                }
            }
        }
        for (d in dirs) walk(d, 0)
        return FreeUpScanResult(out, bytes)
    }

    /** 2. Computes a 64-bit Perceptual Difference Hash (dHash) for visually similar photo detection. */
    fun computeDHash(file: File): Long? {
        return try {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, opts)
            if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
            val sample = maxOf(1, minOf(opts.outWidth / 32, opts.outHeight / 32))
            val decOpts = BitmapFactory.Options().apply { inSampleSize = sample }
            val raw = BitmapFactory.decodeFile(file.absolutePath, decOpts) ?: return null
            val scaled = Bitmap.createScaledBitmap(raw, 9, 8, true)
            if (scaled != raw) raw.recycle()
            var hash = 0L
            var bit = 0
            for (y in 0 until 8) {
                for (x in 0 until 8) {
                    val c1 = scaled.getPixel(x, y)
                    val c2 = scaled.getPixel(x + 1, y)
                    val g1 = (Color.red(c1) * 30 + Color.green(c1) * 59 + Color.blue(c1) * 11) / 100
                    val g2 = (Color.red(c2) * 30 + Color.green(c2) * 59 + Color.blue(c2) * 11) / 100
                    if (g1 > g2) hash = hash or (1L shl bit)
                    bit++
                }
            }
            scaled.recycle()
            hash
        } catch (_: Exception) { null }
    }

    fun hammingDistance(a: Long, b: Long): Int = java.lang.Long.bitCount(a xor b)

    /** Finds visually near-duplicate burst/WhatsApp photos in DCIM & Pictures (Hamming <= 6). */
    fun findSimilarPhotos(maxFiles: Int = 400): List<SimilarGroup> {
        val dirs = listOf(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM),
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES)
        ).filter { it.exists() && it.isDirectory }
        val imgs = mutableListOf<File>()
        val exts = setOf("jpg", "jpeg", "png", "webp")
        fun walk(d: File, depth: Int) {
            if (depth > 3 || imgs.size >= maxFiles) return
            val list = d.listFiles() ?: return
            for (f in list) {
                if (imgs.size >= maxFiles) break
                if (f.name.startsWith(".")) continue
                if (f.isDirectory) walk(f, depth + 1)
                else if (f.isFile && f.extension.lowercase(Locale.US) in exts && f.length() > 12_000L) {
                    imgs.add(f)
                }
            }
        }
        for (d in dirs) walk(d, 0)

        val hashed = imgs.mapNotNull { f -> computeDHash(f)?.let { f to it } }
        val visited = BooleanArray(hashed.size)
        val groups = mutableListOf<SimilarGroup>()
        for (i in hashed.indices) {
            if (visited[i]) continue
            val (baseFile, baseHash) = hashed[i]
            val cluster = mutableListOf(baseFile)
            visited[i] = true
            for (j in i + 1 until hashed.size) {
                if (visited[j]) continue
                if (hammingDistance(baseHash, hashed[j].second) <= 6) {
                    visited[j] = true
                    cluster.add(hashed[j].first)
                }
            }
            if (cluster.size >= 2) {
                val sorted = cluster.sortedByDescending { it.length() }
                val dups = sorted.drop(1)
                groups.add(SimilarGroup(sorted.first(), dups, dups.sumOf { it.length() }))
            }
        }
        return groups.sortedByDescending { it.reclaimableBytes }
    }

    /** 3. Strips GPS, camera model, software, and date tags from a JPEG/WebP copy in Downloads/TeleCloud_Clean/. */
    fun scrubExifCopy(source: File): File? {
        return try {
            val outDir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "TeleCloud_Clean"
            ).apply { mkdirs() }
            val dst = File(outDir, "clean_${source.name}")
            source.copyTo(dst, overwrite = true)
            val exif = ExifInterface(dst.absolutePath)
            val tagsToClear = listOf(
                ExifInterface.TAG_GPS_LATITUDE,
                ExifInterface.TAG_GPS_LATITUDE_REF,
                ExifInterface.TAG_GPS_LONGITUDE,
                ExifInterface.TAG_GPS_LONGITUDE_REF,
                ExifInterface.TAG_GPS_ALTITUDE,
                ExifInterface.TAG_GPS_ALTITUDE_REF,
                ExifInterface.TAG_GPS_TIMESTAMP,
                ExifInterface.TAG_GPS_DATESTAMP,
                ExifInterface.TAG_MAKE,
                ExifInterface.TAG_MODEL,
                ExifInterface.TAG_SOFTWARE,
                ExifInterface.TAG_DATETIME,
                ExifInterface.TAG_DATETIME_ORIGINAL,
                ExifInterface.TAG_DATETIME_DIGITIZED,
                ExifInterface.TAG_USER_COMMENT
            )
            for (t in tagsToClear) exif.setAttribute(t, null)
            exif.saveAttributes()
            dst
        } catch (_: Exception) { null }
    }

    /** 4. Combines multiple local images into a crisp A4 multi-page PDF in Downloads/TeleCloud/. */
    fun createPdfFromImages(images: List<File>, titlePrefix: String = "TeleCloud_Scan"): File? {
        if (images.isEmpty()) return null
        return try {
            val outDir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "TeleCloud"
            ).apply { mkdirs() }
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val outFile = File(outDir, "${titlePrefix}_$stamp.pdf")
            val doc = PdfDocument()
            val pageW = 1240
            val pageH = 1754
            var pageNum = 1
            for (img in images) {
                val bmp = BitmapFactory.decodeFile(img.absolutePath) ?: continue
                val pageInfo = PdfDocument.PageInfo.Builder(pageW, pageH, pageNum++).create()
                val page = doc.startPage(pageInfo)
                val canvas = page.canvas
                canvas.drawColor(Color.WHITE)
                val scale = minOf((pageW - 60f) / bmp.width, (pageH - 60f) / bmp.height)
                val dw = (bmp.width * scale).toInt()
                val dh = (bmp.height * scale).toInt()
                val left = (pageW - dw) / 2f
                val top = (pageH - dh) / 2f
                val scaled = Bitmap.createScaledBitmap(bmp, dw.coerceAtLeast(1), dh.coerceAtLeast(1), true)
                canvas.drawBitmap(scaled, left, top, null)
                if (scaled != bmp) scaled.recycle()
                bmp.recycle()
                doc.finishPage(page)
            }
            FileOutputStream(outFile).use { doc.writeTo(it) }
            doc.close()
            outFile
        } catch (_: Exception) { null }
    }

    /** 5. Offline ML Kit OCR Search across Screenshots & Documents images. */
    fun searchScreenshotsOcr(ctx: Context, query: String, maxScan: Int = 80): List<OcrHit> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        val picDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES)
        val shotDirs = listOf(
            File(picDir, "Screenshots"),
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM), "Screenshots"),
            picDir
        ).filter { it.exists() && it.isDirectory }
        val candidates = mutableListOf<File>()
        val exts = setOf("jpg", "jpeg", "png", "webp")
        for (d in shotDirs) {
            val list = d.listFiles()?.sortedByDescending { it.lastModified() } ?: continue
            for (f in list) {
                if (candidates.size >= maxScan) break
                if (f.isFile && f.extension.lowercase(Locale.US) in exts && candidates.none { it.absolutePath == f.absolutePath }) {
                    candidates.add(f)
                }
            }
        }
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        val hits = mutableListOf<OcrHit>()
        try {
            for (f in candidates) {
                val bmp = BitmapFactory.decodeFile(f.absolutePath) ?: continue
                val latch = CountDownLatch(1)
                var textOut = ""
                recognizer.process(InputImage.fromBitmap(bmp, 0))
                    .addOnSuccessListener { res -> textOut = res.text.orEmpty(); latch.countDown() }
                    .addOnFailureListener { latch.countDown() }
                latch.await(4, TimeUnit.SECONDS)
                bmp.recycle()
                if (textOut.lowercase().contains(q)) {
                    val idx = textOut.lowercase().indexOf(q)
                    val start = maxOf(0, idx - 24)
                    val end = minOf(textOut.length, idx + q.length + 40)
                    hits.add(OcrHit(f, textOut.substring(start, end).replace('\n', ' ').trim()))
                }
            }
        } finally {
            runCatching { recognizer.close() }
        }
        return hits
    }
}
