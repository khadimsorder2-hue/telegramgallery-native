package com.md.clouddrive

import android.content.Context
import org.drinkless.tdlib.TdApi
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Shared media models + category definitions + formatting helpers.
 */
object Media {

    enum class Category {
        ALL_MEDIA,   // photo + video combined
        PHOTOS,
        VIDEOS,
        AUDIO,
        ARCHIVE,     // zip/rar/7z...
        DOCS;        // pdf, apk, txt, other documents

        fun title(): Int = when (this) {
            ALL_MEDIA -> R.string.cat_media
            PHOTOS -> R.string.cat_photos
            VIDEOS -> R.string.cat_videos
            AUDIO -> R.string.cat_audio
            ARCHIVE -> R.string.cat_archive
            DOCS -> R.string.cat_docs
        }

        fun icon(): Int = when (this) {
            ALL_MEDIA -> R.drawable.ic_photo
            PHOTOS -> R.drawable.ic_photo
            VIDEOS -> R.drawable.ic_video
            AUDIO -> R.drawable.ic_audio
            ARCHIVE -> R.drawable.ic_zip
            DOCS -> R.drawable.ic_attachment
        }

        fun color(): Int = when (this) {
            ALL_MEDIA -> R.color.cat_media
            PHOTOS -> R.color.cat_album
            VIDEOS -> R.color.cat_video
            AUDIO -> R.color.cat_audio
            ARCHIVE -> R.color.cat_zip
            DOCS -> R.color.cat_doc
        }
    }

    /** One media item inside a folder (message). */
    data class Item(
        val messageId: Long,
        val albumId: Long,
        val date: Int,
        val caption: String = "",
        val photo: TdApi.Photo? = null,
        val video: TdApi.Video? = null,
        val videoNote: TdApi.VideoNote? = null,
        val animation: TdApi.Animation? = null,
        val audio: TdApi.Audio? = null,
        val voice: TdApi.VoiceNote? = null,
        val document: TdApi.Document? = null,
        val chatId: Long = 0L
    ) {
        val isVideo: Boolean get() = video != null || animation != null || videoNote != null
        val isGif: Boolean get() = animation != null
        val isPhoto: Boolean get() = photo != null
        val isAudio: Boolean get() = audio != null || voice != null
        val isDocument: Boolean get() = document != null
        val isArchive: Boolean get() = document != null && isArchiveName(document.fileName)

        /** Document that is really an image (raw/original-quality uploads). */
        val isImageDocument: Boolean get() = document != null && (
            document.mimeType.startsWith("image/") ||
                fileName().substringAfterLast('.', "").lowercase(Locale.US) in IMG_DOC_EXTS
            )

        /** Document that is really a video (raw/original-quality uploads). */
        val isVideoDocument: Boolean get() = document != null && (
            document.mimeType.startsWith("video/") ||
                fileName().substringAfterLast('.', "").lowercase(Locale.US) in VID_DOC_EXTS
            )

        fun fileName(): String = when {
            photo != null -> if (caption.isNotBlank() && caption.length <= 48) "${caption.trim()}.jpg" else "IMG_$messageId.jpg"
            video != null -> video.fileName.ifBlank { "VID_$messageId.mp4" }
            videoNote != null -> "VNOTE_$messageId.mp4"
            animation != null -> animation.fileName.ifBlank { "GIF_$messageId.mp4" }
            audio != null -> audio.fileName.ifBlank { (audio.title.ifBlank { "AUDIO_$messageId" }) + ".mp3" }
            voice != null -> "VOICE_$messageId.ogg"
            document != null -> document.fileName.ifBlank { "FILE_$messageId" }
            else -> "FILE_$messageId"
        }

        /** Uppercase short extension pill (e.g. PDF, APK, ZIP, MP3) for docs/audio. */
        fun fileExtension(): String {
            val name = fileName()
            val dot = name.lastIndexOf('.')
            if (dot <= 0 || dot >= name.length - 1) return ""
            return name.substring(dot + 1).uppercase(Locale.US).take(5)
        }

        /** True when full file is already cached locally by TDLib for instant offline access. */
        fun isCachedLocally(): Boolean {
            val loc = mainFile()?.local ?: return false
            return loc.isDownloadingCompleted && !loc.path.isNullOrEmpty()
        }

        fun mimeType(): String = when {
            photo != null -> "image/jpeg"
            video != null -> video.mimeType.ifBlank { "video/mp4" }
            videoNote != null -> "video/mp4"
            animation != null -> animation.mimeType.ifBlank { "video/mp4" }
            audio != null -> audio.mimeType.ifBlank { "audio/mpeg" }
            voice != null -> voice.mimeType.ifBlank { "audio/ogg" }
            document != null -> document.mimeType.ifBlank { "application/octet-stream" }
            else -> "application/octet-stream"
        }

        fun durationSec(): Int = when {
            video != null -> video.duration
            videoNote != null -> videoNote.duration
            animation != null -> animation.duration
            audio != null -> audio.duration
            voice != null -> voice.duration
            else -> 0
        }

        fun dimensions(): Pair<Int, Int>? = when {
            photo != null -> photo.sizes.lastOrNull()?.let { it.width to it.height }
            video != null -> video.width to video.height
            videoNote != null -> videoNote.length to videoNote.length
            animation != null -> animation.width to animation.height
            else -> null
        }

        fun sizeBytes(): Long = when {
            photo != null -> (bestPhotoSize(photo.sizes)?.expectedSize ?: bestPhotoSize(photo.sizes)?.size ?: 0L).toLong()
            video != null -> (video.video.expectedSize.takeIf { it > 0 } ?: video.video.size).toLong()
            videoNote != null -> (videoNote.video.expectedSize.takeIf { it > 0 } ?: videoNote.video.size).toLong()
            animation != null -> (animation.animation.expectedSize.takeIf { it > 0 } ?: animation.animation.size).toLong()
            audio != null -> (audio.audio.expectedSize.takeIf { it > 0 } ?: audio.audio.size).toLong()
            voice != null -> (voice.voice.expectedSize.takeIf { it > 0 } ?: voice.voice.size).toLong()
            document != null -> (document.document.expectedSize.takeIf { it > 0 } ?: document.document.size).toLong()
            else -> 0L
        }

        /** The full-quality TDLib file for this item. */
        fun mainFile(): TdApi.File? = when {
            photo != null -> bestPhotoSize(photo.sizes)
            video != null -> video.video
            videoNote != null -> videoNote.video
            animation != null -> animation.animation
            audio != null -> audio.audio
            voice != null -> voice.voice
            document != null -> document.document
            else -> null
        }

        /** Small thumbnail file for grids. */
        fun thumbFile(): TdApi.File? {
            if (photo != null) {
                var best: TdApi.File? = null
                var bestW = Int.MAX_VALUE
                for (s in photo.sizes) {
                    if (s.photo != null && s.width >= 160 && s.width < bestW) {
                        bestW = s.width; best = s.photo
                    }
                }
                if (best == null) best = photo.sizes.lastOrNull()?.photo
                return best
            }
            if (video != null) return video.thumbnail?.file
            if (videoNote != null) return videoNote.thumbnail?.file
            if (animation != null) return animation.thumbnail?.file
            if (audio != null) return audio.albumCoverThumbnail?.file
            if (document != null) return document.thumbnail?.file
            return null
        }

        fun miniBytes(): ByteArray? = when {
            photo != null -> photo.minithumbnail?.data
            video != null -> video.minithumbnail?.data
            videoNote != null -> videoNote.minithumbnail?.data
            animation != null -> animation.minithumbnail?.data
            audio != null -> audio.albumCoverMinithumbnail?.data
            document != null -> document.minithumbnail?.data
            else -> null
        }

        fun dayKey(): String = formatDayKey(date)

        companion object {
            val IMG_DOC_EXTS = setOf("jpg", "jpeg", "png", "webp", "gif", "heic", "bmp", "avif", "jfif")
            val VID_DOC_EXTS = setOf("mp4", "mkv", "webm", "mov", "avi", "3gp", "ts", "m4v", "flv", "wmv")

            fun bestPhotoSize(sizes: Array<TdApi.PhotoSize>): TdApi.File? {
                var largest: TdApi.PhotoSize? = null
                for (s in sizes) {
                    if (largest == null || (s.width * s.height) >= (largest.width * largest.height)) {
                        largest = s
                    }
                }
                return largest?.photo ?: sizes.lastOrNull()?.photo
            }

            fun isArchiveName(name: String?): Boolean {
                val n = (name ?: "").lowercase(Locale.ROOT)
                return n.endsWith(".zip") || n.endsWith(".rar") || n.endsWith(".7z") ||
                    n.endsWith(".tar") || n.endsWith(".gz") || n.endsWith(".tgz") ||
                    n.endsWith(".bz2") || n.endsWith(".xz")
            }

            fun fromMessage(m: TdApi.Message): Item? {
                return when (val c = m.content) {
                    is TdApi.MessagePhoto -> Item(
                        m.id, m.mediaAlbumId, m.date, c.caption?.text ?: "",
                        photo = c.photo
                    )
                    is TdApi.MessageVideo -> Item(
                        m.id, m.mediaAlbumId, m.date, c.caption?.text ?: "",
                        video = c.video
                    )
                    is TdApi.MessageVideoNote -> Item(
                        m.id, m.mediaAlbumId, m.date, "",
                        videoNote = c.videoNote
                    )
                    is TdApi.MessageAnimation -> Item(
                        m.id, m.mediaAlbumId, m.date, c.caption?.text ?: "",
                        animation = c.animation
                    )
                    is TdApi.MessageAudio -> Item(
                        m.id, m.mediaAlbumId, m.date, c.caption?.text ?: "",
                        audio = c.audio
                    )
                    is TdApi.MessageVoiceNote -> Item(
                        m.id, m.mediaAlbumId, m.date, c.caption?.text ?: "",
                        voice = c.voiceNote
                    )
                    is TdApi.MessageDocument -> Item(
                        m.id, m.mediaAlbumId, m.date, c.caption?.text ?: "",
                        document = c.document
                    )
                    else -> null
                }?.copy(chatId = m.chatId)
            }
        }
    }

    fun formatDayKey(sec: Int): String {
        val df = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        return df.format(Date(sec * 1000L))
    }

    fun formatDateHeader(ctx: Context, sec: Int): String {
        val cal = Calendar.getInstance().apply { timeInMillis = sec * 1000L }
        val now = Calendar.getInstance()
        val sameYear = cal.get(Calendar.YEAR) == now.get(Calendar.YEAR)
        val dayDiff = now.get(Calendar.DAY_OF_YEAR) - cal.get(Calendar.DAY_OF_YEAR)
        return when {
            sameYear && dayDiff == 0 -> ctx.getString(R.string.today)
            sameYear && dayDiff == 1 -> ctx.getString(R.string.yesterday)
            sameYear -> SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(sec * 1000L))
            else -> SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(Date(sec * 1000L))
        }
    }

    fun formatDate(sec: Int): String {
        val df = SimpleDateFormat("d MMM yyyy", Locale.getDefault())
        return df.format(Date(sec * 1000L))
    }

    fun formatDateTime(sec: Int): String {
        val df = SimpleDateFormat("d MMM yyyy, h:mm a", Locale.getDefault())
        return df.format(Date(sec * 1000L))
    }

    fun formatDuration(sec: Int): String {
        val s = sec.coerceAtLeast(0)
        val h = s / 3600
        val m = (s % 3600) / 60
        val rem = s % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, rem)
        else String.format(Locale.US, "%d:%02d", m, rem)
    }

    fun formatDurationMs(ms: Long): String = formatDuration((ms / 1000L).toInt())

    fun formatBytes(b: Long): String {
        val v = b.coerceAtLeast(0L)
        if (v < 1024) return "$v B"
        if (v < 1024 * 1024) return String.format(Locale.US, "%.1f KB", v / 1024.0)
        if (v < 1024L * 1024 * 1024) return String.format(Locale.US, "%.1f MB", v / 1048576.0)
        return String.format(Locale.US, "%.2f GB", v / 1073741824.0)
    }

    fun formatSpeed(bytesPerSec: Double): String {
        if (bytesPerSec <= 1.0) return "0 KB/s"
        return "${formatBytes(bytesPerSec.toLong())}/s"
    }

    fun formatEta(seconds: Long): String {
        if (seconds <= 0L) return "—"
        if (seconds < 60L) return "${seconds}s"
        val m = seconds / 60L
        val s = seconds % 60L
        if (m < 60L) return "${m}m ${s}s"
        val h = m / 60L
        val remM = m % 60L
        return "${h}h ${remM}m"
    }
}
