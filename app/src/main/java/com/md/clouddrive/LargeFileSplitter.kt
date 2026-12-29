package com.md.clouddrive

import android.content.Context
import android.os.Environment
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale

/**
 * 2 GB+ Large File Auto-Split & Join engine (v11.0):
 * - Telegram free accounts cap single files at ~2 GB (2,000,000,000 bytes).
 * - Automatically splits > 1.95 GB files into 1.90 GB `.tcpart001`, `.tcpart002`, ...
 *   using 1 MB streaming buffer (low-RAM safe).
 * - Merges downloaded `.tcpartNNN` parts back into the exact original file in Downloads/TeleCloud.
 */
object LargeFileSplitter {

    const val MAX_SINGLE_BYTES = 1_950_000_000L
    const val CHUNK_SIZE = 1_900_000_000L
    private val PART_REGEX = Regex("^(.+)\\.tcpart(\\d{3})$", RegexOption.IGNORE_CASE)

    data class SplitPart(
        val file: File,
        val displayName: String,
        val partIndex: Int,
        val totalParts: Int
    )

    fun isSplitPartName(name: String): Boolean = PART_REGEX.matches(name)

    fun originalNameFromPart(name: String): String? = PART_REGEX.matchEntire(name)?.groupValues?.get(1)

    fun partNumberFromName(name: String): Int =
        PART_REGEX.matchEntire(name)?.groupValues?.get(2)?.toIntOrNull() ?: 0

    fun needsSplit(sizeBytes: Long): Boolean = sizeBytes > MAX_SINGLE_BYTES

    /** Splits a large file into sequential chunks in cacheDir/tc_splits/. */
    fun splitFile(ctx: Context, source: File, origName: String): List<SplitPart> {
        val totalSize = source.length()
        val totalParts = ((totalSize + CHUNK_SIZE - 1L) / CHUNK_SIZE).toInt().coerceAtLeast(1)
        val splitDir = File(ctx.cacheDir, "tc_splits").apply { mkdirs() }
        val parts = mutableListOf<SplitPart>()
        val buf = ByteArray(1024 * 1024) // 1 MB streaming buffer

        FileInputStream(source).use { fis ->
            for (idx in 1..totalParts) {
                val partName = String.format(Locale.US, "%s.tcpart%03d", origName, idx)
                val outFile = File(splitDir, "${System.currentTimeMillis()}_$partName")
                var remaining = CHUNK_SIZE
                FileOutputStream(outFile).use { fos ->
                    while (remaining > 0L) {
                        val toRead = minOf(buf.size.toLong(), remaining).toInt()
                        val n = fis.read(buf, 0, toRead)
                        if (n <= 0) break
                        fos.write(buf, 0, n)
                        remaining -= n
                    }
                }
                parts.add(SplitPart(outFile, partName, idx, totalParts))
            }
        }
        return parts
    }

    /** Joins sorted `.tcpartNNN` files into Downloads/TeleCloud/<originalName>. */
    fun mergePartsToDownloads(origName: String, partFiles: List<Pair<Int, File>>): File {
        val sorted = partFiles.sortedBy { it.first }
        val outDir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "TeleCloud"
        ).apply { mkdirs() }
        val outFile = File(outDir, origName)
        val buf = ByteArray(1024 * 1024)
        FileOutputStream(outFile).use { fos ->
            for ((_, pf) in sorted) {
                FileInputStream(pf).use { fis ->
                    var n: Int
                    while (fis.read(buf).also { n = it } > 0) {
                        fos.write(buf, 0, n)
                    }
                }
            }
        }
        return outFile
    }
}
