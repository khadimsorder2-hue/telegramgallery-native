package com.md.clouddrive

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import org.drinkless.tdlib.TdApi

/**
 * Dedicated premium icons for every file type shown in the file view.
 * Maps a file name -> vector icon + accent color (used as tint).
 */
object FileTypeIcons {

    fun extOf(name: String?): String {
        if (name == null) return ""
        val e = name.substringAfterLast('.', "").lowercase()
        return if (e.length > 8) "" else e
    }

    fun iconFor(name: String?): Int = when (extOf(name)) {
        "pdf" -> R.drawable.ic_file_pdf
        "zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz" -> R.drawable.ic_zip
        "apk", "xapk", "apks" -> R.drawable.ic_file_apk
        "doc", "docx", "rtf", "odt" -> R.drawable.ic_file_word
        "xls", "xlsx", "csv", "ods" -> R.drawable.ic_file_sheet
        "ppt", "pptx", "odp" -> R.drawable.ic_file_slide
        "txt", "md", "log" -> R.drawable.ic_file_text
        "html", "htm", "js", "ts", "kt", "java", "py", "c", "cpp", "h", "cs",
        "go", "rs", "php", "rb", "swift", "xml", "json", "yml", "yaml", "sh", "bat" ->
            R.drawable.ic_file_code
        "exe", "msi", "dll", "bin", "deb", "rpm", "dmg" -> R.drawable.ic_file_exe
        "iso", "img", "vhd", "vmdk" -> R.drawable.ic_file_disc
        "mp3", "m4a", "wav", "flac", "aac", "ogg", "opus", "wma" -> R.drawable.ic_audio
        "mp4", "mkv", "avi", "mov", "webm", "3gp", "flv", "wmv", "m4v", "ts" -> R.drawable.ic_video
        "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "svg" -> R.drawable.ic_photo
        else -> R.drawable.ic_attachment
    }

    fun colorFor(name: String?): Int = when (extOf(name)) {
        "pdf" -> R.color.filePdf
        "zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz" -> R.color.fileZip
        "apk", "xapk", "apks" -> R.color.fileApk
        "doc", "docx", "rtf", "odt" -> R.color.fileWord
        "xls", "xlsx", "csv", "ods" -> R.color.fileSheet
        "ppt", "pptx", "odp" -> R.color.fileSlide
        "txt", "md", "log" -> R.color.fileText
        "html", "htm", "js", "ts", "kt", "java", "py", "c", "cpp", "h", "cs",
        "go", "rs", "php", "rb", "swift", "xml", "json", "yml", "yaml", "sh", "bat" ->
            R.color.fileCode
        "exe", "msi", "dll", "bin", "deb", "rpm", "dmg" -> R.color.fileExe
        "iso", "img", "vhd", "vmdk" -> R.color.fileDisc
        "mp3", "m4a", "wav", "flac", "aac", "ogg", "opus", "wma" -> R.color.fileAudio
        "mp4", "mkv", "avi", "mov", "webm", "3gp", "flv", "wmv", "m4v", "ts" -> R.color.cat_video
        "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "svg" -> R.color.cat_all
        else -> R.color.fileGeneric
    }

    /** Resolved ARGB tint for an icon over a dark glass surface. */
    fun tintFor(ctx: android.content.Context, name: String?): Int =
        androidx.core.content.ContextCompat.getColor(ctx, colorFor(name))

    /** Round gradient background behind a doc icon (viewer card / sheets). */
    fun iconBackground(ctx: android.content.Context, name: String?): GradientDrawable {
        val color = androidx.core.content.ContextCompat.getColor(ctx, colorFor(name))
        val gd = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(withAlpha(color, 0x59), withAlpha(color, 0x21))
        )
        gd.cornerRadius = (16 * ctx.resources.displayMetrics.density)
        return gd
    }

    fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))

    fun isAudio(name: String?): Boolean = when (extOf(name)) {
        "mp3", "m4a", "wav", "flac", "aac", "ogg", "opus", "wma" -> true
        else -> false
    }

    fun isVideo(name: String?): Boolean = when (extOf(name)) {
        "mp4", "mkv", "avi", "mov", "webm", "3gp", "flv", "wmv", "m4v", "ts" -> true
        else -> false
    }

    fun mimeFor(name: String?): String = when (extOf(name)) {
        "pdf" -> "application/pdf"
        "zip" -> "application/zip"
        "rar" -> "application/x-rar-compressed"
        "7z" -> "application/x-7z-compressed"
        "apk", "xapk", "apks" -> "application/vnd.android.package-archive"
        "doc", "docx", "rtf", "odt" -> "application/msword"
        "xls", "xlsx", "csv" -> "application/vnd.ms-excel"
        "ppt", "pptx", "odp" -> "application/vnd.ms-powerpoint"
        "txt", "md", "log" -> "text/plain"
        "html", "htm" -> "text/html"
        "json", "xml", "yml", "yaml" -> "text/plain"
        "mp3", "m4a", "wav", "flac", "aac", "ogg", "opus", "wma" -> "audio/*"
        "mp4", "mkv", "avi", "mov", "webm", "3gp", "flv", "wmv", "m4v" -> "video/*"
        "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif" -> "image/*"
        else -> "*/*"
    }

    /** MIME type of a Media.Item based on TDLib metadata, with extension fallback. */
    fun mimeOf(item: Media.Item): String {
        val declared = item.document?.mimeType?.takeIf { it.isNotBlank() && it != "application/octet-stream" }
            ?: item.video?.mimeType?.takeIf { it.isNotBlank() && it != "application/octet-stream" }
            ?: item.audio?.mimeType?.takeIf { it.isNotBlank() && it != "application/octet-stream" }
            ?: item.animation?.mimeType?.takeIf { it.isNotBlank() && it != "application/octet-stream" }
        if (declared != null) return declared
        return mimeFor(item.fileName())
    }

    fun mimeOfTdFile(f: TdApi.File?, name: String?): String {
        return mimeFor(name)
    }
}
