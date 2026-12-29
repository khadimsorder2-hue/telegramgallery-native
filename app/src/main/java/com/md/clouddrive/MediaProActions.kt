package com.md.clouddrive

import android.app.Activity
import android.app.WallpaperManager
import android.content.Intent
import android.graphics.BitmapFactory
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.os.Build
import android.os.Environment
import android.widget.Toast
import androidx.core.content.FileProvider
import org.drinkless.tdlib.TdApi
import java.io.File
import java.nio.ByteBuffer

/**
 * Premium Media Action Helpers (v28.0):
 * 1. One-Tap Set as Wallpaper (Home / Lock / Both)
 * 2. Smart Hashtag & Color-Tag Picker (#Travel, #NID, #Bills, #Work, #Family, #Important, custom)
 * 3. Instant Short Clip Exporter (5s / 10s / 15s from current playback position, lossless MP4)
 */
object MediaProActions {

    val PRESET_TAGS = listOf(
        "#Travel" to "✈️ Travel",
        "#NID" to "🪪 NID / IDs",
        "#Bills" to "🧾 Bills",
        "#Work" to "💼 Work",
        "#Family" to "👨‍👩‍👧 Family",
        "#Important" to "⭐ Important"
    )

    /** One-tap Wallpaper Setter with Home / Lock / Both choice sheet. */
    fun showWallpaperSheet(activity: Activity, localPath: String) {
        val opts = listOf(
            PremiumSheet.OptionItem("Home Screen", "Set photo as your Home Screen wallpaper", "🏠"),
            PremiumSheet.OptionItem("Lock Screen", "Set photo as your Lock Screen wallpaper", "🔒"),
            PremiumSheet.OptionItem("Home & Lock Screen", "Apply to both screens in HD", "✨")
        )
        PremiumSheet.showOptions(activity, "Set as Wallpaper", "Choose where to apply this HD photo", "🖼️", opts) { which ->
            PremiumToast.make(activity, "Applying wallpaper…", Toast.LENGTH_SHORT).show()
            Thread {
                try {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(localPath, bounds)
                    var sample = 1
                    val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
                    while (maxDim / (sample * 2) >= 2560) sample *= 2
                    var bmp = BitmapFactory.decodeFile(localPath, BitmapFactory.Options().apply { inSampleSize = sample })
                        ?: throw IllegalStateException("Could not decode image")
                    try {
                        val rot = try {
                            when (androidx.exifinterface.media.ExifInterface(localPath).getAttributeInt(
                                androidx.exifinterface.media.ExifInterface.TAG_ORIENTATION,
                                androidx.exifinterface.media.ExifInterface.ORIENTATION_NORMAL
                            )) {
                                androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                                androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                                androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                                else -> 0f
                            }
                        } catch (_: Exception) { 0f }
                        if (rot != 0f) {
                            val m = android.graphics.Matrix().apply { postRotate(rot) }
                            val rotated = android.graphics.Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
                            if (rotated !== bmp) bmp.recycle()
                            bmp = rotated
                        }
                        val wm = WallpaperManager.getInstance(activity.applicationContext)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                            val flag = when (which) {
                                0 -> WallpaperManager.FLAG_SYSTEM
                                1 -> WallpaperManager.FLAG_LOCK
                                else -> WallpaperManager.FLAG_SYSTEM or WallpaperManager.FLAG_LOCK
                            }
                            wm.setBitmap(bmp, null, true, flag)
                        } else {
                            wm.setBitmap(bmp)
                        }
                    } finally {
                        if (!bmp.isRecycled) bmp.recycle()
                    }
                    activity.runOnUiThread {
                        if (!activity.isFinishing && !activity.isDestroyed) {
                            PremiumToast.make(activity, "Wallpaper updated ✨", Toast.LENGTH_SHORT).show()
                        }
                    }
                } catch (e: Exception) {
                    activity.runOnUiThread {
                        if (!activity.isFinishing && !activity.isDestroyed) {
                            PremiumToast.make(activity, "Wallpaper failed: ${e.message}", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }.start()
        }
    }

    /** Smart Hashtag Picker — appends/toggles a clean #Tag into the Telegram message caption. */
    fun showSmartTagSheet(
        activity: Activity,
        chatId: Long,
        item: Media.Item,
        onUpdated: (newCaption: String) -> Unit
    ) {
        val currentCap = item.caption.trim()
        val opts = PRESET_TAGS.map { (tag, label) ->
            val has = currentCap.contains(tag, ignoreCase = true)
            PremiumSheet.OptionItem(
                if (has) "$label  ✓" else label,
                if (has) "Tap to remove $tag" else "Tag this file with $tag",
                "🏷️"
            )
        } + PremiumSheet.OptionItem("Custom #Tag…", "Create your own tag (e.g. #Receipts)", "➕")

        PremiumSheet.showOptions(activity, "Smart Tags", "Organize with searchable #hashtags", "🏷️", opts) { which ->
            if (which == PRESET_TAGS.size) {
                PremiumSheet.showInput(
                    activity,
                    "Add Custom Tag",
                    "Enter a tag word (without spaces)",
                    "e.g. Receipts",
                    "",
                    "Apply Tag"
                ) { raw ->
                    val cleaned = raw.trim().replace(" ", "").removePrefix("#")
                    if (cleaned.isNotEmpty()) {
                        applyTagToCaption(activity, chatId, item, "#$cleaned", onUpdated)
                    }
                }
            } else if (which in PRESET_TAGS.indices) {
                applyTagToCaption(activity, chatId, item, PRESET_TAGS[which].first, onUpdated)
            }
        }
    }

    private fun applyTagToCaption(
        activity: Activity,
        chatId: Long,
        item: Media.Item,
        tag: String,
        onUpdated: (String) -> Unit
    ) {
        val cur = item.caption.trim()
        val next = if (cur.contains(tag, ignoreCase = true)) {
            cur.replace(Regex("(?i)${Regex.escape(tag)}\\b"), "").replace(Regex("\\s{2,}"), " ").trim()
        } else {
            if (cur.isEmpty()) tag else "$cur $tag"
        }
        Thread {
            val res = Td.sendSync(TdApi.EditMessageCaption().apply {
                this.chatId = chatId
                this.messageId = item.messageId
                this.caption = TdApi.FormattedText(next, emptyArray())
            }, 15)
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                if (res is TdApi.Error) {
                    PremiumToast.make(activity, res.message ?: "Tag update failed", Toast.LENGTH_SHORT).show()
                } else {
                    PremiumToast.make(activity, "Updated tag $tag ✨", Toast.LENGTH_SHORT).show()
                    onUpdated(next)
                }
            }
        }.start()
    }

    /** Instant Short Clip Exporter (5s / 10s / 15s lossless MP4 from current playback position). */
    fun showShortClipSheet(activity: Activity, localVideoPath: String, startMs: Long) {
        val opts = listOf(
            PremiumSheet.OptionItem("5-Second Short Clip", "Fast highlight from ${Media.formatDurationMs(startMs)}", "🎞️"),
            PremiumSheet.OptionItem("10-Second Short Clip", "Great for WhatsApp / Telegram Status", "🎬"),
            PremiumSheet.OptionItem("15-Second Short Clip", "Extended HD clip from current moment", "⚡")
        )
        PremiumSheet.showOptions(activity, "Export Short Clip", "Lossless instant clip from current position", "🎞️", opts) { which ->
            val durMs = when (which) {
                0 -> 5_000L
                1 -> 10_000L
                else -> 15_000L
            }
            exportShortClip(activity, localVideoPath, startMs, durMs)
        }
    }

    private fun exportShortClip(activity: Activity, srcPath: String, startMs: Long, durMs: Long) {
        PremiumToast.make(activity, "Exporting ${durMs / 1000}s HD clip…", Toast.LENGTH_SHORT).show()
        Thread {
            val extractor = MediaExtractor()
            var muxer: MediaMuxer? = null
            try {
                extractor.setDataSource(srcPath)
                val outDir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    "TeleCloud"
                ).apply { mkdirs() }
                val outFile = File(outDir, "TeleCloud_Clip_${durMs / 1000}s_${System.currentTimeMillis()}.mp4")
                muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

                val indexMap = HashMap<Int, Int>()
                var maxBuf = 1024 * 1024
                for (i in 0 until extractor.trackCount) {
                    val fmt = extractor.getTrackFormat(i)
                    val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                    if (mime.startsWith("video/") || mime.startsWith("audio/")) {
                        try {
                            val outIdx = muxer.addTrack(fmt)
                            extractor.selectTrack(i)
                            indexMap[i] = outIdx
                            if (fmt.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                                maxBuf = maxOf(maxBuf, fmt.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                            }
                        } catch (_: Exception) {}
                    }
                }
                if (indexMap.isEmpty()) throw IllegalStateException("Unsupported video format")

                val mmr = MediaMetadataRetriever()
                try {
                    mmr.setDataSource(srcPath)
                    mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                        ?.toIntOrNull()?.let { muxer.setOrientationHint(it) }
                } catch (_: Exception) {
                } finally {
                    try { mmr.release() } catch (_: Exception) {}
                }

                muxer.start()
                val startUs = startMs.coerceAtLeast(0L) * 1000L
                val endUs = (startMs + durMs) * 1000L
                val buf = ByteBuffer.allocate(maxBuf)
                val info = MediaCodec.BufferInfo()
                extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                var basePts = -1L
                var wrote = false
                while (true) {
                    info.offset = 0
                    info.size = extractor.readSampleData(buf, 0)
                    if (info.size < 0) break
                    val pts = extractor.sampleTime
                    if (pts > endUs) break
                    val outTrack = indexMap[extractor.sampleTrackIndex]
                    if (outTrack != null) {
                        if (basePts < 0L) basePts = pts
                        info.presentationTimeUs = (pts - basePts).coerceAtLeast(0L)
                        @Suppress("DEPRECATION")
                        info.flags = extractor.sampleFlags
                        muxer.writeSampleData(outTrack, buf, info)
                        wrote = true
                    }
                    extractor.advance()
                }
                if (wrote) muxer.stop()

                activity.runOnUiThread {
                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    PremiumSheet.showConfirm(
                        activity,
                        "Short Clip Ready 🎞️",
                        "Saved to Downloads/TeleCloud/${outFile.name} (${Media.formatBytes(outFile.length())}). Share it now?",
                        "🎬",
                        "Share Clip",
                        isDanger = false
                    ) {
                        try {
                            val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", outFile)
                            val share = Intent(Intent.ACTION_SEND).apply {
                                type = "video/mp4"
                                putExtra(Intent.EXTRA_STREAM, uri)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            activity.startActivity(Intent.createChooser(share, "Share Short Clip"))
                        } catch (_: Exception) {}
                    }
                }
            } catch (e: Exception) {
                activity.runOnUiThread {
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        PremiumToast.make(activity, "Clip export failed: ${e.message}", Toast.LENGTH_SHORT).show()
                    }
                }
            } finally {
                try { extractor.release() } catch (_: Exception) {}
                try { muxer?.release() } catch (_: Exception) {}
            }
        }.start()
    }


    fun exportVideoFrame(activity: Activity, videoPath: String, timeMs: Long) {
        Thread {
            try {
                val mmr = android.media.MediaMetadataRetriever()
                mmr.setDataSource(videoPath)
                val bmp = if (android.os.Build.VERSION.SDK_INT >= 27) {
                    mmr.getFrameAtTime(timeMs * 1000, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                } else {
                    @Suppress("DEPRECATION")
                    mmr.getFrameAtTime(timeMs * 1000)
                }
                mmr.release()
                if (bmp == null) {
                    activity.runOnUiThread {
                        PremiumToast.make(activity, "Could not grab frame", android.widget.Toast.LENGTH_SHORT).show()
                    }
                    return@Thread
                }
                val dir = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_PICTURES)
                val outDir = java.io.File(dir, "TeleCloud").apply { mkdirs() }
                val out = java.io.File(outDir, "frame_${System.currentTimeMillis()}.jpg")
                java.io.FileOutputStream(out).use { fos ->
                    bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, fos)
                }
                bmp.recycle()
                activity.runOnUiThread {
                    PremiumToast.make(activity, "Saved ${out.name}", android.widget.Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                activity.runOnUiThread {
                    PremiumToast.make(activity, "Frame export failed: ${e.message}", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }
}
