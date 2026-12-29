package com.md.clouddrive

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.nio.ByteBuffer
import java.util.Locale

/**
 * Lossless Fast Video Trimmer (v15.0):
 * - Uses native Android MediaExtractor + MediaMuxer (zero re-encode, instant cut!)
 * - Live VideoView preview + Start/End sliders
 * - Save trimmed MP4 to Downloads/TeleCloud OR Save & Upload directly to a folder
 */
class VideoTrimmerActivity : AppCompatActivity() {

    companion object {
        private const val X_PATH = "path"
        private const val X_NAME = "name"
        private const val X_CHAT_ID = "chatId"

        fun open(ctx: Context, filePath: String, fileName: String, chatId: Long = 0L) {
            ctx.startActivity(Intent(ctx, VideoTrimmerActivity::class.java).apply {
                putExtra(X_PATH, filePath)
                putExtra(X_NAME, fileName)
                putExtra(X_CHAT_ID, chatId)
            })
        }
    }

    private lateinit var videoView: VideoView
    private lateinit var summary: TextView
    private lateinit var startLabel: TextView
    private lateinit var endLabel: TextView
    private lateinit var startSeek: SeekBar
    private lateinit var endSeek: SeekBar

    private var filePath = ""
    private var fileName = "video.mp4"
    private var chatId = 0L
    private var durationMs = 0L
    private var startMs = 0L
    private var endMs = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        setContentView(R.layout.activity_video_trimmer)
        window.decorView.post { UiPolish.polishTree(window.decorView) }
        window.statusBarColor = Color.parseColor("#0E1723")
        window.navigationBarColor = Color.parseColor("#080E16")

        filePath = intent.getStringExtra(X_PATH) ?: ""
        fileName = intent.getStringExtra(X_NAME) ?: "video.mp4"
        chatId = intent.getLongExtra(X_CHAT_ID, 0L)

        videoView = findViewById(R.id.vtVideoView)
        summary = findViewById(R.id.vtSummary)
        startLabel = findViewById(R.id.vtStartLabel)
        endLabel = findViewById(R.id.vtEndLabel)
        startSeek = findViewById(R.id.vtStartSeek)
        endSeek = findViewById(R.id.vtEndSeek)

        findViewById<ImageButton>(R.id.vtBack).setOnClickListener { finish() }

        val f = File(filePath)
        if (!f.exists()) {
            PremiumToast.make(this, "Download or cache video first to trim", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(filePath)
            durationMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (_: Exception) {
        } finally {
            try { mmr.release() } catch (_: Exception) {}
        }

        if (durationMs <= 1000L) {
            PremiumToast.make(this, "Video too short to trim", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        startMs = 0L
        endMs = durationMs
        val maxSec = (durationMs / 1000L).toInt().coerceAtLeast(1)
        startSeek.max = maxSec
        endSeek.max = maxSec
        startSeek.progress = 0
        endSeek.progress = maxSec

        videoView.setVideoPath(filePath)
        videoView.setOnPreparedListener { mp ->
            mp.isLooping = true
            videoView.start()
        }

        startSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                startMs = (p * 1000L).coerceAtMost(endMs - 1000L).coerceAtLeast(0L)
                updateLabels()
                if (fromUser) videoView.seekTo(startMs.toInt())
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        endSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                endMs = (p * 1000L).coerceAtLeast(startMs + 1000L).coerceAtMost(durationMs)
                updateLabels()
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        updateLabels()
        findViewById<Button>(R.id.vtTrimBtn).setOnClickListener { promptTrimAction() }
    }

    private fun fmt(ms: Long): String {
        val s = (ms / 1000L).coerceAtLeast(0L)
        return String.format(Locale.US, "%d:%02d", s / 60, s % 60)
    }

    private fun updateLabels() {
        startLabel.text = "Start ${fmt(startMs)}"
        endLabel.text = "End ${fmt(endMs)}"
        summary.text = "Clip: ${fmt(endMs - startMs)}  (${fmt(startMs)} → ${fmt(endMs)})"
    }

    private fun promptTrimAction() {
        val opts = arrayOf(
            getString(R.string.photo_save_downloads),
            getString(R.string.photo_save_upload)
        )
        PremiumSheet.showOptions(
            this,
            getString(R.string.video_trimmer_title),
            "Lossless MP4 cut (instant, zero quality loss)",
            "✂️",
            listOf(
                PremiumSheet.OptionItem(opts[0], "Save to Downloads/TeleCloud", "💾"),
                PremiumSheet.OptionItem(opts[1], "Save & upload to Telegram", "☁️")
            )
        ) { which -> runTrim(uploadAfter = which == 1) }
    }

    private fun runTrim(uploadAfter: Boolean) {
        PremiumToast.make(this, "Trimming video (lossless)…", Toast.LENGTH_SHORT).show()
        Thread {
            try {
                val outDir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    "TeleCloud"
                ).apply { mkdirs() }
                val base = fileName.substringBeforeLast('.')
                val outFile = File(outDir, "${base}_trim_${System.currentTimeMillis() % 10000}.mp4")

                trimLossless(filePath, outFile.absolutePath, startMs * 1000L, endMs * 1000L)

                if (intent.getBooleanExtra("returnResult", false)) {
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        setResult(RESULT_OK, Intent().putExtra("editedPath", outFile.absolutePath))
                        PremiumToast.make(this, "Video trimmed for upload", Toast.LENGTH_SHORT).show()
                        finish()
                    }
                } else if (uploadAfter) {
                    val dest = if (chatId != 0L) chatId else Td.ensureSavedMessagesChat()
                    UploadQueue.enqueue(this, Uri.fromFile(outFile), dest, fromSync = false)
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        PremiumToast.make(this, "Trimmed & queued for upload (${Media.formatBytes(outFile.length())})", Toast.LENGTH_LONG).show()
                        UploadActivity.openMonitor(this)
                        finish()
                    }
                } else {
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        PremiumToast.make(this, "Saved to Downloads/TeleCloud/${outFile.name} (${Media.formatBytes(outFile.length())})", Toast.LENGTH_LONG).show()
                        finish()
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    PremiumToast.make(this, "Trim failed: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    /** Fast lossless remux trim using Android MediaExtractor + MediaMuxer. */
    private fun trimLossless(srcPath: String, dstPath: String, startUs: Long, endUs: Long) {
        val extractor = MediaExtractor()
        extractor.setDataSource(srcPath)
        val muxer = MediaMuxer(dstPath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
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
                    } catch (_: Exception) {
                        // Gracefully skip unsupported audio/video codec tracks for MP4 container
                    }
                }
            }
            if (indexMap.isEmpty()) throw IllegalStateException("No MP4-compatible tracks found")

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
            val buf = ByteBuffer.allocate(maxBuf)
            val info = MediaCodec.BufferInfo()
            // Seek to previous sync keyframe so trimmed video never starts with black/corrupt P-frames
            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            var basePts = -1L
            var wroteAny = false

            while (true) {
                info.offset = 0
                info.size = extractor.readSampleData(buf, 0)
                if (info.size < 0) break
                val pts = extractor.sampleTime
                if (pts > endUs) break
                val trackIdx = extractor.sampleTrackIndex
                val outTrack = indexMap[trackIdx]
                if (outTrack != null) {
                    if (basePts < 0L) basePts = pts
                    info.presentationTimeUs = (pts - basePts).coerceAtLeast(0L)
                    @Suppress("DEPRECATION")
                    info.flags = extractor.sampleFlags
                    muxer.writeSampleData(outTrack, buf, info)
                    wroteAny = true
                }
                extractor.advance()
            }
            if (wroteAny) muxer.stop()
        } finally {
            try { extractor.release() } catch (_: Exception) {}
            try { muxer.release() } catch (_: Exception) {}
        }
    }
}
