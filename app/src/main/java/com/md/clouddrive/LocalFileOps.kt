package com.md.clouddrive

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Environment
import android.widget.Toast
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.json.JSONArray
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale

/**
 * Power Local File Operations Engine (v30.0):
 * - Copy / Cut (Move) clipboard with conflict-safe Paste
 * - Single & Batch Rename
 * - ZIP Compression (standard & password-protected via zip4j) + Extract Here
 * - Streaming MD5 / SHA-1 / SHA-256 Checksums (low-RAM 64 KB buffer)
 * - Persistent Pinned Local Folder Bookmarks
 * - Installed User Apps APK Backup (Save Locally or Upload Directly to Cloud)
 */
object LocalFileOps {

    data class Clipboard(
        val paths: List<String>,
        val isCut: Boolean
    )

    @Volatile
    var clipboard: Clipboard? = null

    fun setClipboard(paths: List<String>, isCut: Boolean) {
        clipboard = if (paths.isEmpty()) null else Clipboard(paths.toList(), isCut)
    }

    fun clearClipboard() {
        clipboard = null
    }

    fun uniqueTarget(destDir: File, name: String): File {
        var candidate = File(destDir, name)
        if (!candidate.exists()) return candidate
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 1
        while (candidate.exists()) {
            candidate = File(destDir, "$stem ($i)$ext")
            i++
        }
        return candidate
    }

    fun copyRecursive(src: File, dst: File): Boolean {
        return try {
            if (src.isDirectory) {
                if (!dst.exists() && !dst.mkdirs()) return false
                src.listFiles()?.forEach { child ->
                    if (!copyRecursive(child, File(dst, child.name))) return false
                }
                true
            } else {
                dst.parentFile?.mkdirs()
                FileInputStream(src).use { inp ->
                    FileOutputStream(dst).use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = inp.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                        }
                    }
                }
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    fun executePaste(destDir: File, onDone: (okCount: Int, failCount: Int) -> Unit) {
        val cb = clipboard ?: run { onDone(0, 0); return }
        Thread {
            var ok = 0
            var fail = 0
            for (p in cb.paths) {
                val src = File(p)
                if (!src.exists()) { fail++; continue }
                if (destDir.absolutePath == src.parentFile?.absolutePath && cb.isCut) {
                    ok++
                    continue
                }
                // Prevent pasting a folder inside itself
                if (src.isDirectory && (destDir.canonicalPath + File.separator).startsWith(src.canonicalPath + File.separator)) {
                    fail++
                    continue
                }
                val dst = uniqueTarget(destDir, src.name)
                val success = if (cb.isCut) {
                    if (src.renameTo(dst)) true
                    else if (copyRecursive(src, dst)) { src.deleteRecursively(); true } else false
                } else {
                    copyRecursive(src, dst)
                }
                if (success) ok++ else fail++
            }
            if (cb.isCut) clearClipboard()
            onDone(ok, fail)
        }.start()
    }

    fun compressToZip(
        files: List<File>,
        destZip: File,
        password: String? = null,
        onDone: (ok: Boolean, error: String?) -> Unit
    ) {
        Thread {
            try {
                val zf = if (!password.isNullOrEmpty()) {
                    ZipFile(destZip, password.toCharArray())
                } else {
                    ZipFile(destZip)
                }
                val params = ZipParameters().apply {
                    if (!password.isNullOrEmpty()) {
                        isEncryptFiles = true
                        encryptionMethod = EncryptionMethod.AES
                    }
                }
                for (f in files) {
                    if (!f.exists()) continue
                    if (f.isDirectory) zf.addFolder(f, params) else zf.addFile(f, params)
                }
                onDone(true, null)
            } catch (e: Exception) {
                onDone(false, e.message ?: "Compression failed")
            }
        }.start()
    }

    fun extractZipHere(
        zipFile: File,
        password: String? = null,
        onDone: (ok: Boolean, outDir: File?, error: String?) -> Unit
    ) {
        Thread {
            try {
                val parent = zipFile.parentFile ?: LocalFileScanner.primaryRoot()
                val outDir = uniqueTarget(parent, zipFile.nameWithoutExtension.ifBlank { "extracted" })
                outDir.mkdirs()
                val zf = if (!password.isNullOrEmpty()) {
                    ZipFile(zipFile, password.toCharArray())
                } else {
                    ZipFile(zipFile)
                }
                zf.extractAll(outDir.absolutePath)
                onDone(true, outDir, null)
            } catch (e: Exception) {
                onDone(false, null, e.message ?: "Extraction failed")
            }
        }.start()
    }

    fun batchRename(files: List<File>, prefix: String): Int {
        var renamed = 0
        val cleanPrefix = prefix.trim().replace("/", "_")
        if (cleanPrefix.isEmpty()) return 0
        val pad = files.size.toString().length.coerceAtLeast(2)
        files.sortedBy { it.name.lowercase(Locale.US) }.forEachIndexed { idx, f ->
            if (!f.exists()) return@forEachIndexed
            val parent = f.parentFile ?: return@forEachIndexed
            val ext = if (f.isFile && f.extension.isNotEmpty()) ".${f.extension}" else ""
            val num = (idx + 1).toString().padStart(pad, '0')
            val target = uniqueTarget(parent, "${cleanPrefix}_${num}$ext")
            if (f.renameTo(target)) renamed++
        }
        return renamed
    }

    /** Compute streaming MD5, SHA-1, SHA-256 checksums without loading file into RAM. */
    fun computeChecksums(file: File): Triple<String, String, String>? {
        return try {
            val md5 = MessageDigest.getInstance("MD5")
            val sha1 = MessageDigest.getInstance("SHA-1")
            val sha256 = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).use { inp ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = inp.read(buf)
                    if (n <= 0) break
                    md5.update(buf, 0, n)
                    sha1.update(buf, 0, n)
                    sha256.update(buf, 0, n)
                }
            }
            fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
            Triple(hex(md5.digest()), hex(sha1.digest()), hex(sha256.digest()))
        } catch (_: Exception) {
            null
        }
    }

    fun showChecksumSheet(activity: Activity, file: File) {
        PremiumToast.make(activity, "Computing checksums…", Toast.LENGTH_SHORT).show()
        Thread {
            val hashes = computeChecksums(file)
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                if (hashes == null) {
                    PremiumToast.make(activity, "Could not compute checksums", Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                val (m5, s1, s256) = hashes
                val body = "File: ${file.name}\nSize: ${Media.formatBytes(file.length())}\n\n" +
                    "MD5:\n$m5\n\nSHA-1:\n$s1\n\nSHA-256:\n$s256"
                PremiumSheet.showConfirm(
                    activity,
                    "File Checksums",
                    body,
                    "🔐",
                    "Copy SHA-256",
                    isDanger = false
                ) {
                    val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("SHA-256", s256))
                    PremiumToast.make(activity, "SHA-256 copied to clipboard", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    // ---- Pinned Local Bookmarks ----
    private const val K_BOOKMARKS = "local_bookmarks_v30"

    fun bookmarks(ctx: Context): MutableList<String> {
        val raw = ctx.getSharedPreferences("telecloud_prefs", Context.MODE_PRIVATE)
            .getString(K_BOOKMARKS, null)
        val list = mutableListOf<String>()
        if (!raw.isNullOrBlank()) {
            try {
                val a = JSONArray(raw)
                for (i in 0 until a.length()) {
                    val p = a.optString(i)
                    if (p.isNotBlank() && File(p).exists()) list.add(p)
                }
            } catch (_: Exception) {}
        }
        return list
    }

    fun toggleBookmark(ctx: Context, dir: File): Boolean {
        val list = bookmarks(ctx)
        val p = dir.absolutePath
        val added = if (list.contains(p)) { list.remove(p); false } else { list.add(0, p); true }
        val a = JSONArray()
        list.forEach { a.put(it) }
        ctx.getSharedPreferences("telecloud_prefs", Context.MODE_PRIVATE)
            .edit().putString(K_BOOKMARKS, a.toString()).apply()
        return added
    }

    fun isBookmarked(ctx: Context, dir: File): Boolean = bookmarks(ctx).contains(dir.absolutePath)

    // ---- Installed User Apps APK Backup ----
    data class InstalledApp(
        val label: String,
        val packageName: String,
        val apkPath: String,
        val sizeBytes: Long
    )

    fun listInstalledUserApps(ctx: Context): List<InstalledApp> {
        val pm = ctx.packageManager
        val out = mutableListOf<InstalledApp>()
        try {
            val apps = pm.getInstalledApplications(PackageManager.GET_META_DATA)
            for (ai in apps) {
                if ((ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0) continue
                val src = ai.sourceDir ?: continue
                val f = File(src)
                if (!f.exists()) continue
                val label = pm.getApplicationLabel(ai)?.toString() ?: ai.packageName
                out.add(InstalledApp(label, ai.packageName, src, f.length()))
            }
        } catch (_: Exception) {}
        out.sortBy { it.label.lowercase(Locale.US) }
        return out
    }

    fun backupApkToDownloads(app: InstalledApp): File? {
        return try {
            val outDir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "TeleCloud_APKs"
            ).apply { mkdirs() }
            val safe = app.label.replace(Regex("[^a-zA-Z0-9._\\- ]"), "_").take(50)
            val dst = uniqueTarget(outDir, "${safe}_${app.packageName}.apk")
            if (copyRecursive(File(app.apkPath), dst)) dst else null
        } catch (_: Exception) {
            null
        }
    }

    val EDITABLE_TEXT_EXTS = setOf(
        "txt", "md", "markdown", "json", "xml", "yaml", "yml", "kt", "java", "py",
        "js", "ts", "html", "htm", "css", "sql", "sh", "csv", "tsv", "log",
        "ini", "cfg", "conf", "properties", "gradle", "env", "c", "cpp", "h"
    )

    fun isEditableText(file: File): Boolean =
        file.isFile && file.length() <= 2L * 1024L * 1024L &&
            file.extension.lowercase(Locale.US) in EDITABLE_TEXT_EXTS
}
