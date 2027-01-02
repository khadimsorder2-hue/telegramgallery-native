package com.md.clouddrive

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import java.util.concurrent.Executors

/**
 * Ad-Free Native TeraBox Video Player (v36.4).
 *
 * Streams direct TeraBox `dlink` MP4/MKV files through Jetpack Media3 ExoPlayer
 * with Real Android Chrome User-Agent, Cookie (`ndus; PANWEB=1`), and Referer headers.
 * Includes a 1-tap "Save to Telegram" button right in the top bar.
 */
@OptIn(UnstableApi::class)
class TeraBoxVideoPlayerActivity : AppCompatActivity() {

    companion object {
        fun open(
            ctx: Context,
            fsId: Long,
            name: String,
            path: String,
            size: Long,
            dlink: String = ""
        ) {
            ctx.startActivity(Intent(ctx, TeraBoxVideoPlayerActivity::class.java).apply {
                putExtra("fs_id", fsId)
                putExtra("name", name)
                putExtra("path", path)
                putExtra("size", size)
                putExtra("dlink", dlink)
            })
        }
    }

    private var player: ExoPlayer? = null
    private lateinit var playerView: PlayerView
    private lateinit var spinner: ProgressBar
    private lateinit var statusTv: TextView
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var retryBtn: TextView
    private var retriedFreshLink = false
    private var activeFsId = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK

        val fsId = intent.getLongExtra("fs_id", 0L)
        activeFsId = fsId
        val fileName = intent.getStringExtra("name").orEmpty().ifBlank { "TeraBox Video" }
        val remotePath = intent.getStringExtra("path").orEmpty()
        val fileSize = intent.getLongExtra("size", 0L)
        val providedDlink = intent.getStringExtra("dlink").orEmpty()

        val dp = resources.displayMetrics.density
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }

        playerView = PlayerView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
        }
        root.addView(playerView)

        // Top translucent bar
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#88000000"))
            setPadding((10 * dp).toInt(), (14 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt())
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            )
        }
        val backBtn = TextView(this).apply {
            text = "←"
            textSize = 22f
            setTextColor(Color.WHITE)
            setPadding((8 * dp).toInt(), (2 * dp).toInt(), (12 * dp).toInt(), (2 * dp).toInt())
            setOnClickListener { finish() }
        }
        val titleTv = TextView(this).apply {
            text = fileName
            textSize = 14.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val saveTgBtn = TextView(this).apply {
            text = "✈️ Save to TG"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#38BDF8"))
            setPadding((10 * dp).toInt(), (6 * dp).toInt(), (10 * dp).toInt(), (6 * dp).toInt())
            setBackgroundColor(Color.parseColor("#3338BDF8"))
            setOnClickListener {
                val tbItem = TeraBoxClient.TbItem(fsId, remotePath, fileName, fileSize, isDir = false, modifiedSec = 0L, dlink = providedDlink)
                TeraBoxClient.TransferEngine.startTeraBoxItemsToTelegram(
                    this@TeraBoxVideoPlayerActivity,
                    listOf(tbItem),
                    targetChatId = 0L,
                    baseSubfolder = "TeraBox_Saved",
                    moveMode = false
                )
                PremiumToast.make(this@TeraBoxVideoPlayerActivity, "Saving to Telegram Saved Messages…", Toast.LENGTH_SHORT).show()
            }
        }
        topBar.addView(backBtn)
        topBar.addView(titleTv)
        topBar.addView(saveTgBtn)
        root.addView(topBar)

        // Center loading & status overlay
        val centerBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        }
        spinner = ProgressBar(this)
        statusTv = TextView(this).apply {
            text = "Resolving ad-free stream…"
            textSize = 12.5f
            setTextColor(Color.parseColor("#CBD5E1"))
            setPadding((16 * dp).toInt(), (8 * dp).toInt(), (16 * dp).toInt(), 0)
            gravity = Gravity.CENTER
        }
        retryBtn = TextView(this).apply {
            text = "↻ Retry Fresh Link"
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            setBackgroundResource(R.drawable.bg_tb_pill_active)
            setPadding((16 * dp).toInt(), (8 * dp).toInt(), (16 * dp).toInt(), (8 * dp).toInt())
            visibility = View.GONE
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.topMargin = (12 * dp).toInt()
            layoutParams = lp
            setOnClickListener {
                retriedFreshLink = true
                visibility = View.GONE
                spinner.visibility = View.VISIBLE
                statusTv.text = "Refreshing stream link…"
                io.execute {
                    val fresh = TeraBoxClient.fetchDownloadLink(this@TeraBoxVideoPlayerActivity, activeFsId).orEmpty()
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        if (fresh.isBlank()) {
                            spinner.visibility = View.GONE
                            statusTv.text = "⚠️ Stream link expired. Re-login to TeraBox."
                            retryBtn.visibility = View.VISIBLE
                        } else {
                            player?.release()
                            startExoPlayer(fresh)
                        }
                    }
                }
            }
        }
        centerBox.addView(spinner)
        centerBox.addView(statusTv)
        centerBox.addView(retryBtn)
        root.addView(centerBox)

        setContentView(root)

        io.execute {
            val streamUrl = providedDlink.ifBlank { TeraBoxClient.fetchDownloadLink(this, fsId).orEmpty() }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (streamUrl.isBlank()) {
                    spinner.visibility = View.GONE
                    statusTv.text = "⚠️ Could not resolve stream link.\nTry re-signing in to TeraBox."
                } else {
                    startExoPlayer(streamUrl)
                }
            }
        }
    }

    private fun startExoPlayer(streamUrl: String) {
        val cookie = TeraBoxClient.savedCookieHeader(this)
        val host = TeraBoxClient.activeHost(this)
        val headers = HashMap<String, String>().apply {
            put("Referer", "$host/")
            put("Origin", host)
            if (cookie.isNotBlank()) put("Cookie", cookie)
        }
        val dataSourceFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(TeraBoxClient.REAL_ANDROID_UA)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(25000)
            .setReadTimeoutMs(45000)
            .setDefaultRequestProperties(headers)

        val mediaSourceFactory = DefaultMediaSourceFactory(dataSourceFactory)
        val exo = ExoPlayer.Builder(this)
            .setMediaSourceFactory(mediaSourceFactory)
            .build()
        player = exo
        playerView.player = exo

        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                when (state) {
                    Player.STATE_READY -> {
                        spinner.visibility = View.GONE
                        statusTv.visibility = View.GONE
                    }
                    Player.STATE_BUFFERING -> {
                        spinner.visibility = View.VISIBLE
                        statusTv.visibility = View.GONE
                    }
                    else -> {}
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                if (!retriedFreshLink && activeFsId != 0L) {
                    retriedFreshLink = true
                    statusTv.visibility = View.VISIBLE
                    statusTv.text = "Refreshing expired link…"
                    io.execute {
                        val fresh = TeraBoxClient.fetchDownloadLink(this@TeraBoxVideoPlayerActivity, activeFsId).orEmpty()
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            if (fresh.isNotBlank() && fresh != streamUrl) {
                                player?.release()
                                startExoPlayer(fresh)
                            } else {
                                spinner.visibility = View.GONE
                                statusTv.text = "⚠️ Stream error: ${error.localizedMessage ?: "Unsupported codec or expired link"}"
                                retryBtn.visibility = View.VISIBLE
                            }
                        }
                    }
                    return
                }
                spinner.visibility = View.GONE
                statusTv.visibility = View.VISIBLE
                retryBtn.visibility = View.VISIBLE
                statusTv.text = "⚠️ Stream error: ${error.localizedMessage ?: "Unsupported codec or expired link"}"
            }
        })

        exo.setMediaItem(MediaItem.fromUri(Uri.parse(streamUrl)))
        exo.prepare()
        exo.playWhenReady = true
    }

    override fun onPause() {
        super.onPause()
        player?.pause()
    }

    override fun onDestroy() {
        player?.release()
        player = null
        super.onDestroy()
    }
}
