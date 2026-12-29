package com.md.clouddrive

import org.drinkless.tdlib.TdApi
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Shared media models + category definitions.
 */
object Media {

    enum class Category {
        ALL_MEDIA,   // photo + video combined
        PHOTOS,
        VIDEOS,
        AUDIO,
        ARCHIVE,     // zip/rar/7z...
        DOCS,        // everything else: pdf, apk, txt...

        ;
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
        val photo: TdApi.Photo?,
        val video: TdApi.Video?,
        val animation: TdApi.Animation?,
        val audio: TdApi.Audio?,
        val voice: TdApi.VoiceNote?,
        val document: TdApi.Document?
    ) {
        val isVideo: Boolean get() = video != null || animation != null
        val isPhoto: Boolean get() = photo != null
        val isAudio: Boolean get() = audio != null || voice != null
        val isDocument: Boolean get() = document != null
        val isArchive: Boolean get() = document != null && isArchiveName(document.fileName)

        fun fileName(): String? = when {
            photo != null -> "photo_$messageId.jpg"
            video != null -> video.fileName
            animation != null -> animation.fileName
            audio != null -> audio.fileName
            voice != null -> "voice_$messageId.ogg"
            document != null -> document.fileName
            else -> null
        }

        fun sizeBytes(): Long = when {
            photo != null -> photo.sizes.lastOrNull()?.photo?.size ?: 0
            video != null -> video.video.size
            animation != null -> animation.animation.size
            audio != null -> audio.audio.size
            voice != null -> voice.voice.size
            document != null -> document.document.size
            else -> 0
        }

        /** The full-quality TDLib file for this item. */
        fun mainFile(): TdApi.File? = when {
            photo != null -> bestPhotoSize(photo.sizes)
            video != null -> video.video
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
                    if (s.photo != null && s.width >= 90 && s.width < bestW) {
                        bestW = s.width; best = s.photo
                    }
                }
                if (best == null) best = photo.sizes.lastOrNull()?.photo
                return best
            }
            if (video != null) return video.thumbnail?.file
            if (animation != null) return animation.thumbnail?.file
            if (audio != null) return audio.albumCoverThumbnail?.file
            if (document != null) return document.thumbnail?.file
            return null
        }

        companion object {
            fun bestPhotoSize(sizes: Array<TdApi.PhotoSize>): TdApi.File? {
                var best: TdApi.PhotoSize? = null
                for (s in sizes) if (s.type == "x") best = s
                return best?.photo ?: sizes.lastOrNull()?.photo
            }

            fun isArchiveName(name: String?): Boolean {
                val n = (name ?: "").lowercase(Locale.ROOT)
                return n.endsWith(".zip") || n.endsWith(".rar") || n.endsWith(".7z") ||
                    n.endsWith(".tar") || n.endsWith(".gz") || n.endsWith(".tgz") ||
                    n.endsWith(".bz2") || n.endsWith(".xz")
            }

            fun fromMessage(m: TdApi.Message): Item? {
                val i = when (val c = m.content) {
                    is TdApi.MessagePhoto -> Item(m.id, m.mediaAlbumId, m.date, c.photo, null, null, null, null, null)
                    is TdApi.MessageVideo -> Item(m.id, m.mediaAlbumId, m.date, null, c.video, null, null, null, null)
                    is TdApi.MessageAnimation -> Item(m.id, m.mediaAlbumId, m.date, null, null, c.animation, null, null, null)
                    is TdApi.MessageAudio -> Item(m.id, m.mediaAlbumId, m.date, null, null, null, c.audio, null, null)
                    is TdApi.MessageVoiceNote -> Item(m.id, m.mediaAlbumId, m.date, null, null, null, null, c.voiceNote, null)
                    is TdApi.MessageDocument -> Item(m.id, m.mediaAlbumId, m.date, null, null, null, null, null, c.document)
                    else -> null
                }
                return i
            }
        }
    }

    /** Simple album grouping by mediaAlbumId. */
    data class Album(
        val albumId: Long,
        val items: MutableList<Item>
    ) {
        val firstDate: Int get() = items.firstOrNull()?.date ?: 0
    }

    fun groupAlbums(items: List<Item>): List<Album> {
        val albums = mutableListOf<Album>()
        val map = HashMap<Long, Album>()
        for (it in items) {
            if (it.albumId != 0L) {
                val a = map.getOrPut(it.albumId) {
                    Album(it.albumId, mutableListOf()).also { al -> albums.add(al) }
                }
                a.items.add(it)
            } else {
                albums.add(Album(0L, mutableListOf(it)))
            }
        }
        return albums
    }

    fun formatDate(sec: Int): String {
        val df = SimpleDateFormat("d MMM yyyy", Locale.getDefault())
        return df.format(Date(sec * 1000L))
    }

    fun formatDuration(sec: Int): String {
        val m = sec / 60; val s = sec % 60
        return String.format(Locale.US, "%d:%02d", m, s)
    }

    fun formatBytes(b: Long): String {
        if (b < 1024) return "$b B"
        if (b < 1024 * 1024) return String.format(Locale.US, "%.1f KB", b / 1024.0)
        if (b < 1024L * 1024 * 1024) return String.format(Locale.US, "%.1f MB", b / 1048576.0)
        return String.format(Locale.US, "%.2f GB", b / 1073741824.0)
    }
}
