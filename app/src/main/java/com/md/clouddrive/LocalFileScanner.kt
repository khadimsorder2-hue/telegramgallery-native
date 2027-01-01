package com.md.clouddrive

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import java.io.File
import java.util.Locale

/**
 * High-speed Local Storage Scanner (v29.0):
 * - Supports full directory tree browsing (/storage/emulated/0 + SD cards)
 * - Supports smart category views (All Files, Photos, Videos, Audio, Docs, APKs, Archives, Downloads, Uploaded)
 * - Uses MediaStore for instant Photos/Videos/Audio queries even before All Files Access is granted
 */
object LocalFileScanner {

    enum class FilterMode(val key: String, val label: String) {
        BROWSE("browse", "Folders"),
        ALL_FILES("all", "All Files"),
        PHOTOS("photos", "Photos"),
        VIDEOS("videos", "Videos"),
        AUDIO("audio", "Audio"),
        DOCS("docs", "Docs"),
        APKS("apks", "APKs"),
        ARCHIVES("archives", "Archives"),
        DOWNLOADS("downloads", "Downloads"),
        NOT_UPLOADED("not_uploaded", "Not Uploaded"),
        UPLOADED("uploaded", "Uploaded")
    }

    data class LocalEntry(
        val file: File,
        val name: String,
        val path: String,
        val isDir: Boolean,
        val size: Long,
        val lastModified: Long,
        val ext: String,
        val mime: String,
        val category: String, // "folder", "image", "video", "audio", "pdf", "apk", "archive", "doc", "other"
        val childCount: Int = 0
    )

    private val IMG_EXTS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "avif")
    private val VID_EXTS = setOf("mp4", "mkv", "webm", "mov", "avi", "3gp", "m4v", "flv", "ts")
    private val AUD_EXTS = setOf("mp3", "m4a", "flac", "wav", "ogg", "aac", "opus", "wma", "amr")
    private val ARCH_EXTS = setOf("zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz")
    private val DOC_EXTS = setOf(
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp",
        "txt", "md", "markdown", "csv", "tsv", "epub", "html", "htm", "json", "xml",
        "kt", "java", "py", "js", "ts", "css", "sql", "log", "rtf"
    )

    fun hasAllFilesAccess(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            true
        }
    }

    fun primaryRoot(): File = Environment.getExternalStorageDirectory()

    fun storageVolumes(ctx: Context): List<Pair<String, File>> {
        val list = mutableListOf<Pair<String, File>>()
        val primary = primaryRoot()
        list.add("Internal Storage" to primary)
        try {
            val extDirs = ctx.getExternalFilesDirs(null)
            for (d in extDirs) {
                if (d == null) continue
                val p = d.absolutePath
                val androidIdx = p.indexOf("/Android/")
                if (androidIdx > 0) {
                    val volRoot = File(p.substring(0, androidIdx))
                    if (volRoot.exists() && volRoot.absolutePath != primary.absolutePath &&
                        list.none { it.second.absolutePath == volRoot.absolutePath }
                    ) {
                        list.add("SD Card (${volRoot.name})" to volRoot)
                    }
                }
            }
        } catch (_: Exception) {}
        return list
    }

    fun freeSpaceSummary(root: File = primaryRoot()): String {
        return try {
            val st = StatFs(root.absolutePath)
            val free = st.availableBytes
            val total = st.totalBytes
            "${Media.formatBytes(free)} free of ${Media.formatBytes(total)}"
        } catch (_: Exception) {
            "Local device storage"
        }
    }

    fun classifyExt(extLower: String): String = when {
        extLower in IMG_EXTS -> "image"
        extLower in VID_EXTS -> "video"
        extLower in AUD_EXTS -> "audio"
        extLower == "pdf" -> "pdf"
        extLower in setOf("apk", "apks", "xapk", "apkm") -> "apk"
        extLower in ARCH_EXTS -> "archive"
        extLower in DOC_EXTS -> "doc"
        else -> "other"
    }

    fun mimeFor(file: File): String {
        val ext = file.extension.lowercase(Locale.US)
        if (ext.isEmpty()) return "application/octet-stream"
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: when (ext) {
            "mkv" -> "video/x-matroska"
            "webp" -> "image/webp"
            "heic", "heif" -> "image/heic"
            "apk" -> "application/vnd.android.package-archive"
            "7z" -> "application/x-7z-compressed"
            "rar" -> "application/vnd.rar"
            else -> "application/octet-stream"
        }
    }

    fun toEntry(file: File): LocalEntry {
        val isDir = file.isDirectory
        val ext = if (isDir) "" else file.extension.lowercase(Locale.US)
        val cat = if (isDir) "folder" else classifyExt(ext)
        val children = if (isDir) {
            try { file.list()?.size ?: 0 } catch (_: Exception) { 0 }
        } else 0
        return LocalEntry(
            file = file,
            name = file.name.ifBlank { file.absolutePath },
            path = file.absolutePath,
            isDir = isDir,
            size = if (isDir) 0L else file.length(),
            lastModified = file.lastModified(),
            ext = ext,
            mime = if (isDir) "" else mimeFor(file),
            category = cat,
            childCount = children
        )
    }

    /** List a specific directory for Browse mode. */
    fun listDirectory(dir: File, showHidden: Boolean): List<LocalEntry> {
        val raw = try { dir.listFiles() } catch (_: Exception) { null } ?: return emptyList()
        val out = ArrayList<LocalEntry>(raw.size)
        for (f in raw) {
            if (f.name == LocalTrashManager.TRASH_DIR_NAME) continue
            if (!showHidden && f.name.startsWith(".")) continue
            out.add(toEntry(f))
        }
        return out
    }

    /** Scan files for a smart category filter (MediaStore + filesystem walk). */
    fun scanCategory(
        ctx: Context,
        mode: FilterMode,
        rootDir: File,
        showHidden: Boolean
    ): List<LocalEntry> {
        return when (mode) {
            FilterMode.BROWSE -> listDirectory(rootDir, showHidden)
            FilterMode.PHOTOS -> queryMediaStore(ctx, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "image")
                .ifEmpty { walkFiles(rootDir, showHidden, 1500) { it == "image" } }
            FilterMode.VIDEOS -> queryMediaStore(ctx, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "video")
                .ifEmpty { walkFiles(rootDir, showHidden, 1500) { it == "video" } }
            FilterMode.AUDIO -> queryMediaStore(ctx, MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, "audio")
                .ifEmpty { walkFiles(rootDir, showHidden, 1500) { it == "audio" } }
            FilterMode.DOWNLOADS -> {
                val dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                if (dl != null && dl.exists()) listDirectory(dl, showHidden) else emptyList()
            }
            FilterMode.DOCS -> walkFiles(rootDir, showHidden, 1500) { it == "pdf" || it == "doc" }
            FilterMode.APKS -> walkFiles(rootDir, showHidden, 800) { it == "apk" }
            FilterMode.ARCHIVES -> walkFiles(rootDir, showHidden, 800) { it == "archive" }
            FilterMode.ALL_FILES -> {
                val collected = walkFiles(rootDir, showHidden, 2000) { true }
                if (collected.isNotEmpty()) collected
                else {
                    // Fallback to MediaStore when All Files Access isn't granted yet
                    val m = mutableListOf<LocalEntry>()
                    m.addAll(queryMediaStore(ctx, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "image"))
                    m.addAll(queryMediaStore(ctx, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "video"))
                    m.addAll(queryMediaStore(ctx, MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, "audio"))
                    m
                }
            }
            FilterMode.NOT_UPLOADED -> {
                val all = scanCategory(ctx, FilterMode.ALL_FILES, rootDir, showHidden)
                all.filter { !it.isDir && !LocalUploadTracker.isUploaded(ctx, it.file) }
            }
            FilterMode.UPLOADED -> {
                val all = scanCategory(ctx, FilterMode.ALL_FILES, rootDir, showHidden)
                all.filter { !it.isDir && LocalUploadTracker.isUploaded(ctx, it.file) }
            }
        }
    }

    private fun queryMediaStore(
        ctx: Context,
        uri: android.net.Uri,
        forcedCat: String
    ): List<LocalEntry> {
        val out = ArrayList<LocalEntry>()
        val projection = arrayOf(
            MediaStore.MediaColumns.DATA,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.MIME_TYPE
        )
        try {
            ctx.contentResolver.query(
                uri,
                projection,
                null,
                null,
                "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
            )?.use { c ->
                val dataIdx = c.getColumnIndex(MediaStore.MediaColumns.DATA)
                val nameIdx = c.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                val sizeIdx = c.getColumnIndex(MediaStore.MediaColumns.SIZE)
                val modIdx = c.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
                val mimeIdx = c.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE)
                var count = 0
                while (c.moveToNext() && count < 2000) {
                    val path = if (dataIdx >= 0) c.getString(dataIdx) else null
                    if (path.isNullOrBlank()) continue
                    val f = File(path)
                    if (!f.exists() || !f.isFile) continue
                    val name = (if (nameIdx >= 0) c.getString(nameIdx) else null) ?: f.name
                    val size = if (sizeIdx >= 0) c.getLong(sizeIdx).takeIf { it > 0L } ?: f.length() else f.length()
                    val mod = if (modIdx >= 0) c.getLong(modIdx) * 1000L else f.lastModified()
                    val mime = (if (mimeIdx >= 0) c.getString(mimeIdx) else null) ?: mimeFor(f)
                    val ext = f.extension.lowercase(Locale.US)
                    out.add(
                        LocalEntry(
                            file = f,
                            name = name,
                            path = path,
                            isDir = false,
                            size = size,
                            lastModified = if (mod > 0L) mod else f.lastModified(),
                            ext = ext,
                            mime = mime,
                            category = forcedCat
                        )
                    )
                    count++
                }
            }
        } catch (_: Exception) {}
        return out
    }

    private fun walkFiles(
        rootDir: File,
        showHidden: Boolean,
        maxCount: Int,
        catPredicate: (String) -> Boolean
    ): List<LocalEntry> {
        val out = ArrayList<LocalEntry>()
        val stack = ArrayDeque<File>()
        stack.add(rootDir)
        while (stack.isNotEmpty() && out.size < maxCount) {
            val cur = stack.removeFirst()
            val children = try { cur.listFiles() } catch (_: Exception) { null } ?: continue
            for (child in children) {
                val nm = child.name
                if (nm == LocalTrashManager.TRASH_DIR_NAME) continue
                if (!showHidden && nm.startsWith(".")) continue
                if (child.isDirectory) {
                    // Skip Android/data & Android/obb restricted trees for fast scanning
                    val p = child.absolutePath
                    if (p.endsWith("/Android/data") || p.endsWith("/Android/obb")) continue
                    stack.addLast(child)
                } else {
                    val ext = child.extension.lowercase(Locale.US)
                    val cat = classifyExt(ext)
                    if (catPredicate(cat)) {
                        out.add(
                            LocalEntry(
                                file = child,
                                name = nm,
                                path = child.absolutePath,
                                isDir = false,
                                size = child.length(),
                                lastModified = child.lastModified(),
                                ext = ext,
                                mime = mimeFor(child),
                                category = cat
                            )
                        )
                        if (out.size >= maxCount) break
                    }
                }
            }
        }
        return out
    }
}
