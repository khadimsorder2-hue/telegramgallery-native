package com.md.clouddrive

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.ImageButton
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView

/**
 * Next Player-inspired Direct Video URL & External Intent Stream Player (v35.4):
 * - Streams HTTP/HTTPS/MP4/MKV/M3U8 URLs with TeleCloud's clean gesture UI
 * - Sensor auto-rotation (Portrait Fit / Landscape Fill) + Seekbar timestamp tooltip
 */
@OptIn(UnstableApi::class)
class StreamUrlPlayerActivity : AppCompatActivity() {

    companion object {
        const val X_URL = "stream_url"
        const val X_TITLE = "stream_title"

        fun open(ctx: Context, url: String, title: String = "Network Stream") {
            ctx.startActivity(Intent(ctx, StreamUrlPlayerActivity::class.java).apply {
                putExtra(X_URL, url)
                putExtra(X_TITLE, title)
            })
        }
    }

    private lateinit var playerView: PlayerView
    private lateinit var touchLayer: View
    private lateinit var bufferBar: ProgressBar
    private lateinit var hudView: TextView
    private lateinit var topBar: View
    private lateinit var bottomBar: View
    private lateinit var titleView: TextView
    private lateinit var speedBtn: TextView
    private lateinit var curTime: TextView
    private lateinit var totalTime: TextView
    private lateinit var seekBar: SeekBar
    private lateinit var playPauseBtn: ImageButton

    private var player: ExoPlayer? = null
    private var chromeVisible = true
    private val speeds = floatArrayOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
    private var speedIdx = 2
    private val uiHandler = Handler(Looper.getMainLooper())
    private val hideHudRunnable = Runnable { hudView.visibility = View.GONE }
    private val tickRunnable = object : Runnable {
        override fun run() {
            val p = player
            if (p != null) {
                val dur = p.duration
                val pos = p.currentPosition
                if (dur > 0L) {
                    curTime.text = VideoPlaybackStore.formatMs(pos)
                    totalTime.text = VideoPlaybackStore.formatMs(dur)
                    seekBar.progress = ((pos * 1000L) / dur).toInt().coerceIn(0, 1000)
                }
                playPauseBtn.setImageResource(if (p.isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
            }
            uiHandler.postDelayed(this, 450L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        setContentView(R.layout.activity_stream_url_player)

        val streamUrl = intent.getStringExtra(X_URL)
            ?: (if (intent.action == Intent.ACTION_VIEW) intent.dataString else null)
        if (streamUrl.isNullOrBlank()) {
            PremiumToast.make(this, "Invalid video URL", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        val title = intent.getStringExtra(X_TITLE)?.takeIf { it.isNotBlank() }
            ?: Uri.parse(streamUrl).lastPathSegment?.takeIf { it.isNotBlank() }
            ?: "Video Stream"

        playerView = findViewById(R.id.supPlayerView)
        touchLayer = findViewById(R.id.supTouchLayer)
        bufferBar = findViewById(R.id.supBuffer)
        hudView = findViewById(R.id.supHud)
        topBar = findViewById(R.id.supTopBar)
        bottomBar = findViewById(R.id.supBottomBar)
        titleView = findViewById(R.id.supTitle)
        speedBtn = findViewById(R.id.supSpeedBtn)
        curTime = findViewById(R.id.supCurTime)
        totalTime = findViewById(R.id.supTotalTime)
        seekBar = findViewById(R.id.supSeek)
        playPauseBtn = findViewById(R.id.supPlayPause)

        titleView.text = title
        findViewById<View>(R.id.supBackBtn).setOnClickListener { finish() }
        findViewById<View>(R.id.supRotateBtn).setOnClickListener {
            val isLand = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            requestedOrientation = if (isLand) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        speedBtn.setOnClickListener {
            speedIdx = (speedIdx + 1) % speeds.size
            val spd = speeds[speedIdx]
            player?.playbackParameters = PlaybackParameters(spd)
            speedBtn.text = "${spd}×"
            showHud("Speed ${spd}×")
        }
        playPauseBtn.setOnClickListener {
            val p = player ?: return@setOnClickListener
            if (p.isPlaying) p.pause() else p.play()
        }

        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            private var scrubStartMs = 0L
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    val p = player ?: return
                    val dur = p.duration
                    if (dur > 0L) {
                        val target = (dur * progress) / 1000L
                        p.seekTo(target)
                        val deltaSec = (target - scrubStartMs) / 1000L
                        val sign = if (deltaSec >= 0L) "+" else "-"
                        showHud("${VideoPlaybackStore.formatMs(target)} / ${VideoPlaybackStore.formatMs(dur)}  (${sign}${kotlin.math.abs(deltaSec)}s)")
                    }
                }
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {
                scrubStartMs = player?.currentPosition ?: 0L
            }
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        touchLayer.setOnTouchListener(
            VideoGestureTouchHelper(
                activity = this,
                targetView = touchLayer,
                playerProvider = { player },
                playerViewProvider = { playerView },
                isLockedProvider = { false },
                onSingleTap = {
                    chromeVisible = !chromeVisible
                    topBar.visibility = if (chromeVisible) View.VISIBLE else View.GONE
                    bottomBar.visibility = if (chromeVisible) View.VISIBLE else View.GONE
                },
                onShowHud = { showHud(it) },
                onHideHudDelayed = { ms ->
                    uiHandler.removeCallbacks(hideHudRunnable)
                    uiHandler.postDelayed(hideHudRunnable, ms)
                }
            )
        )

        val exo = ExoPlayer.Builder(this).build().also { p ->
            p.setMediaItem(MediaItem.fromUri(Uri.parse(streamUrl)))
            p.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) {
                    bufferBar.visibility = if (state == Player.STATE_BUFFERING) View.VISIBLE else View.GONE
                }
            })
            p.prepare()
            p.playWhenReady = true
        }
        player = exo
        playerView.player = exo
        applyOrientationResize()
        uiHandler.post(tickRunnable)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyOrientationResize()
    }

    private fun applyOrientationResize() {
        val isLand = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        playerView.resizeMode = if (isLand) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
    }

    private fun showHud(text: String) {
        hudView.text = text
        hudView.visibility = View.VISIBLE
        uiHandler.removeCallbacks(hideHudRunnable)
        uiHandler.postDelayed(hideHudRunnable, 950L)
    }

    override fun onDestroy() {
        super.onDestroy()
        uiHandler.removeCallbacksAndMessages(null)
        player?.release()
        player = null
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            try {
                enterPictureInPictureMode(android.app.PictureInPictureParams.Builder().build())
            } catch (_: Exception) {}
        }
    }
}
