package com.md.clouddrive

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.*
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.exifinterface.media.ExifInterface
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Full-screen Pro Local Media Viewer (v32.0):
 * - Proper WindowInsets (systemBars + displayCutout) so bottom buttons & seekbar NEVER overlap system nav bar
 * - Full YouTube + MX Player Pro video gestures:
 *   Left brightness vertical bar, Right volume vertical bar, Horizontal smooth scrub/seek,
 *   Cumulative Double-tap ±10s/±20s/±30s with side ripple, Double-tap center play/pause,
 *   Long-press 2.0× speed boost, Pinch-to-zoom Fit/Zoom
 * - Integrated SeekBar + Playback Speed selector + Center transport controls (-10s / Play-Pause / +10s)
 * - Pro Video Tools: Fit/Zoom/Fill Aspect Ratio, PixelCopy Frame Snapshot, Controls Lock, Auto-Resume Position
 * - Pro Photo Tools: 1-Tap EXIF-Stripped Privacy Share, Quick 90° Rotate, Auto Slideshow, Max Brightness Toggle
 */
@OptIn(UnstableApi::class)
class LocalMediaViewerActivity : AppCompatActivity() {

    companion object {
        private const val X_SINGLE_PATH = "single_path"
        private const val X_START_INDEX = "start_index"

        @Volatile
        private var sessionPaths: List<String> = emptyList()

        fun open(ctx: Context, paths: List<String>, startIndex: Int, sourceView: View? = null) {
            sessionPaths = paths.toList()
            val intent = Intent(ctx, LocalMediaViewerActivity::class.java).apply {
                putExtra(X_START_INDEX, startIndex.coerceIn(0, (paths.size - 1).coerceAtLeast(0)))
                if (paths.isNotEmpty()) {
                    putExtra(X_SINGLE_PATH, paths[startIndex.coerceIn(0, paths.size - 1)])
                }
            }
            val opts = if (sourceView != null && sourceView.width > 0 && sourceView.height > 0) {
                android.app.ActivityOptions.makeScaleUpAnimation(sourceView, 0, 0, sourceView.width, sourceView.height).toBundle()
            } else null
            ctx.startActivity(intent, opts)
        }
    }

    private lateinit var rootView: View
    private lateinit var pager: ViewPager2
    private lateinit var topBar: View
    private lateinit var bottomWrap: View
    private lateinit var titleView: TextView
    private lateinit var subtitleView: TextView
    private lateinit var uploadedPill: View
    private lateinit var uploadedPillText: TextView
    private lateinit var uploadBtn: View
    private lateinit var uploadIcon: ImageView
    private lateinit var uploadText: TextView
    private lateinit var hudPill: TextView
    private lateinit var unlockBtn: TextView

    // Integrated Video/Audio Seek Row
    private lateinit var seekRow: View
    private lateinit var seekBar: SeekBar
    private lateinit var timeCurrent: TextView
    private lateinit var timeTotal: TextView
    private lateinit var speedBtn: TextView
    private lateinit var quickRotateBtn: ImageButton
    private lateinit var playerOptionsBtn: View
    private lateinit var proToolsScroll: View
    private lateinit var actionRow: View
    private lateinit var infoTopBtn: View
    private var isMuted = false
    private var isLoopOne = false

    // Pro Tools Pills
    private lateinit var aspectBtn: TextView
    private lateinit var snapBtn: TextView
    private lateinit var lockBtn: TextView
    private lateinit var rotateBtn: TextView
    private lateinit var slideshowBtn: TextView
    private lateinit var privacyShareBtn: TextView
    private lateinit var maxBrightBtn: TextView

    private val files = mutableListOf<File>()
    private lateinit var pagerAdapter: MediaPagerAdapter
    private var exoPlayer: ExoPlayer? = null
    private var activePlayerView: PlayerView? = null
    private var activeHolder: MediaPagerAdapter.PageVH? = null
    private var activeVideoKey: String? = null
    private var chromeVisible = true
    private var controlsLocked = false
    private var resizeModeIdx = 0 // 0=FIT, 1=ZOOM, 2=FILL
    private var immersiveMode = false
    private var videoRotationDeg = 0
    private var maxBrightOn = false
    private var slideshowRunning = false
    private var userScrubbingSeekBar = false
    private val speeds = floatArrayOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f)
    private var speedIdx = 2 // 1.0x

    private val uiHandler = Handler(Looper.getMainLooper())
    private val hideHudRunnable = Runnable {
        hudPill.animate().alpha(0f).setDuration(200L).withEndAction {
            hudPill.visibility = View.GONE
            hudPill.alpha = 1f
        }.start()
    }
    private val autoHideChromeRunnable = Runnable {
        val cat = currentFile()?.let { LocalFileScanner.classifyExt(it.extension.lowercase(Locale.US)) }
        if (chromeVisible && !controlsLocked && cat == "video" && exoPlayer?.isPlaying == true) {
            setChromeVisible(false)
        }
    }
    private val progressTicker = object : Runnable {
        override fun run() {
            val p = exoPlayer
            if (p != null && !userScrubbingSeekBar) {
                val dur = p.duration.coerceAtLeast(0L)
                val pos = p.currentPosition.coerceAtLeast(0L)
                val buf = p.bufferedPosition.coerceAtLeast(0L)
                if (dur > 0L) {
                    seekBar.progress = ((pos * 1000L) / dur).toInt().coerceIn(0, 1000)
                    seekBar.secondaryProgress = ((buf * 1000L) / dur).toInt().coerceIn(0, 1000)
                }
                timeCurrent.text = VideoPlaybackStore.formatMs(pos)
                timeTotal.text = VideoPlaybackStore.formatMs(dur)
                activeHolder?.btnPlayPause?.setImageResource(
                    if (p.isPlaying) R.drawable.ic_pause else R.drawable.ic_play
                )
            }
            uiHandler.postDelayed(this, 300L)
        }
    }
    private val slideshowRunnable = object : Runnable {
        override fun run() {
            if (!slideshowRunning || isFinishing) return
            val next = pager.currentItem + 1
            if (next < files.size) {
                pager.setCurrentItem(next, true)
                uiHandler.postDelayed(this, 3200L)
            } else {
                stopSlideshow()
                showHud("Slideshow finished", 1200L)
            }
        }
    }

    private lateinit var liveUploadController: LiveUploadBarController

    private val uploadStatusListener: () -> Unit = {
        runOnUiThread {
            if (!isFinishing && !isDestroyed) updateChromeForCurrent()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_local_media_viewer)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        val externalUri = if (intent?.action == Intent.ACTION_VIEW) intent.data else null
        if (externalUri != null) {
            resolveExternalViewUri(externalUri)?.let { files.add(it) }
        }
        if (files.isEmpty()) {
            val loaded = sessionPaths.map { File(it) }.filter { it.exists() && it.isFile }
            if (loaded.isNotEmpty()) {
                files.addAll(loaded)
            } else {
                val single = intent.getStringExtra(X_SINGLE_PATH)
                if (!single.isNullOrBlank()) {
                    val f = File(single)
                    if (f.exists() && f.isFile) files.add(f)
                }
            }
        }
        if (files.isEmpty()) {
            PremiumToast.make(this, "File not found", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        val startIdx = intent.getIntExtra(X_START_INDEX, 0).coerceIn(0, files.size - 1)

        rootView = findViewById(R.id.lmvRoot)
        pager = findViewById(R.id.lmvPager)
        topBar = findViewById(R.id.lmvTopBar)
        bottomWrap = findViewById(R.id.lmvBottomWrap)
        titleView = findViewById(R.id.lmvTitle)
        subtitleView = findViewById(R.id.lmvSubtitle)
        uploadedPill = findViewById(R.id.lmvUploadedPill)
        uploadedPillText = findViewById(R.id.lmvUploadedPillText)
        uploadBtn = findViewById(R.id.lmvUploadBtn)
        uploadIcon = findViewById(R.id.lmvUploadIcon)
        uploadText = findViewById(R.id.lmvUploadText)
        hudPill = findViewById(R.id.lmvHudPill)
        unlockBtn = findViewById(R.id.lmvUnlockBtn)

        seekRow = findViewById(R.id.lmvSeekRow)
        seekBar = findViewById(R.id.lmvSeekBar)
        timeCurrent = findViewById(R.id.lmvTimeCurrent)
        timeTotal = findViewById(R.id.lmvTimeTotal)
        speedBtn = findViewById(R.id.lmvSpeedBtn)
        quickRotateBtn = findViewById(R.id.lmvQuickRotateBtn)
        playerOptionsBtn = findViewById(R.id.lmvPlayerOptionsBtn)
        proToolsScroll = findViewById(R.id.lmvProToolsScroll)
        actionRow = findViewById(R.id.lmvActionRow)
        infoTopBtn = findViewById(R.id.lmvInfoBtn)
        quickRotateBtn.setOnClickListener {
            val isLand = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
            requestedOrientation = if (isLand) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            scheduleAutoHideChrome()
        }
        playerOptionsBtn.setOnClickListener { showLocalVideoOptionsGrid() }

        aspectBtn = findViewById(R.id.lmvAspectBtn)
        snapBtn = findViewById(R.id.lmvSnapBtn)
        lockBtn = findViewById(R.id.lmvLockBtn)
        rotateBtn = findViewById(R.id.lmvRotateBtn)
        slideshowBtn = findViewById(R.id.lmvSlideshowBtn)
        privacyShareBtn = findViewById(R.id.lmvPrivacyShareBtn)
        maxBrightBtn = findViewById(R.id.lmvMaxBrightBtn)

        // Apply exact system bar + cutout insets so bottom buttons NEVER overlap Android nav bar!
        applySystemBarInsets()

        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            private var scrubStartMs = 0L
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    val p = exoPlayer ?: return
                    val dur = p.duration
                    if (dur > 0L) {
                        val target = (dur * progress) / 1000L
                        timeCurrent.text = VideoPlaybackStore.formatMs(target)
                        p.seekTo(target)
                        val deltaSec = (target - scrubStartMs) / 1000L
                        val sign = if (deltaSec >= 0L) "+" else "-"
                        showHud("${VideoPlaybackStore.formatMs(target)} / ${VideoPlaybackStore.formatMs(dur)}  (${sign}${kotlin.math.abs(deltaSec)}s)", 900L)
                    }
                }
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {
                scrubStartMs = exoPlayer?.currentPosition ?: 0L
                userScrubbingSeekBar = true
                uiHandler.removeCallbacks(autoHideChromeRunnable)
            }
            override fun onStopTrackingTouch(sb: SeekBar?) {
                userScrubbingSeekBar = false
                scheduleAutoHideChrome()
            }
        })

        speedBtn.setOnClickListener {
            speedIdx = (speedIdx + 1) % speeds.size
            val spd = speeds[speedIdx]
            exoPlayer?.playbackParameters = PlaybackParameters(spd)
            speedBtn.text = "${spd}×"
            UiPolish.hapticTick(speedBtn)
            showHud("Speed ${spd}×", 850L)
        }

        pagerAdapter = MediaPagerAdapter()
        pager.adapter = pagerAdapter
        pager.offscreenPageLimit = 1
        pager.setCurrentItem(startIdx, false)

        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageScrollStateChanged(state: Int) {
                if (state == ViewPager2.SCROLL_STATE_DRAGGING && slideshowRunning) {
                    stopSlideshow()
                }
            }

            override fun onPageSelected(position: Int) {
                saveActiveVideoPosition()
                stopPlayback()
                controlsLocked = false
                pager.isUserInputEnabled = true
                unlockBtn.visibility = View.GONE
                updateChromeForCurrent()
                pager.post { bindMediaPlaybackForPosition(position) }
            }
        })

        findViewById<View>(R.id.lmvBackBtn).setOnClickListener { finish() }
        findViewById<View>(R.id.lmvInfoBtn).setOnClickListener { showFileInfoSheet() }
        findViewById<View>(R.id.lmvShareBtn).setOnClickListener { shareCurrent() }
        findViewById<View>(R.id.lmvOpenWithBtn).setOnClickListener { openExternalCurrent() }
        findViewById<View>(R.id.lmvDeleteBtn).setOnClickListener { confirmDeleteCurrent() }

        // Wire Pro Tool Pills
        aspectBtn.setOnClickListener { cycleAspectRatio() }
        snapBtn.setOnClickListener {
            val pv = activePlayerView ?: return@setOnClickListener
            val f = currentFile() ?: return@setOnClickListener
            VideoFrameCapturer.capture(this, pv, f.name)
        }
        lockBtn.setOnClickListener { setControlsLocked(true) }
        unlockBtn.setOnClickListener { setControlsLocked(false) }

        rotateBtn.setOnClickListener { rotateCurrentImage() }
        slideshowBtn.setOnClickListener { toggleSlideshow() }
        privacyShareBtn.setOnClickListener {
            val f = currentFile() ?: return@setOnClickListener
            UiPolish.hapticTick(privacyShareBtn)
            PrivacyShareHelper.shareWithoutExif(this, f)
        }
        maxBrightBtn.setOnClickListener { toggleMaxBrightness() }

        uploadBtn.apply {
            UiPolish.attachSpringPress(this, 0.96f)
            setOnClickListener {
                val cur = currentFile() ?: return@setOnClickListener
                CloudFolderPicker.show(this@LocalMediaViewerActivity, listOf(cur)) { _, _ ->
                    updateChromeForCurrent()
                }
            }
        }

        uploadedPill.setOnClickListener {
            val cur = currentFile() ?: return@setOnClickListener
            val st = LocalUploadTracker.statusOf(this, cur)
            if (st is LocalUploadTracker.Status.Uploaded) {
                PremiumToast.make(
                    this,
                    getString(R.string.local_uploaded_to_folder, st.folderName),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        liveUploadController = LiveUploadBarController(this) {
            updateChromeForCurrent()
        }
        liveUploadController.attach()
        LocalUploadTracker.addListener(uploadStatusListener)

        updateChromeForCurrent()
        uiHandler.post(progressTicker)
        pager.post { bindMediaPlaybackForPosition(startIdx) }
    }


    /** Resolves an external ACTION_VIEW URI (file:// or content://) into a local readable File for the viewer. */
    private fun resolveExternalViewUri(uri: Uri): File? {
        return try {
            if (uri.scheme == "file") {
                val path = uri.path ?: return null
                val f = File(path)
                if (f.exists() && f.isFile) return f
            }
            var displayName: String? = null
            try {
                contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) displayName = c.getString(0)
                }
            } catch (_: Exception) {}
            val mime = contentResolver.getType(uri) ?: intent?.type ?: ""
            val fallbackExt = when {
                mime.startsWith("video/") -> "mp4"
                mime.contains("png") -> "png"
                mime.contains("webp") -> "webp"
                mime.contains("gif") -> "gif"
                else -> "jpg"
            }
            val safeName = (displayName?.replace(Regex("[^a-zA-Z0-9._-]"), "_") ?: "media_${System.currentTimeMillis()}.$fallbackExt")
                .let { if (it.contains('.')) it else "$it.$fallbackExt" }
            val dir = File(cacheDir, "open_with").apply { mkdirs() }
            // Keep cache tidy (max 15 recent opened external files)
            dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(15)?.forEach { it.delete() }
            val out = File(dir, safeName)
            contentResolver.openInputStream(uri)?.use { input ->
                out.outputStream().use { output -> input.copyTo(output) }
            }
            if (out.exists() && out.length() > 0L) out else null
        } catch (_: Exception) {
            null
        }
    }

    private fun applySystemBarInsets() {
        val baseTopStart = dp(6)
        val baseTopEnd = dp(10)
        val baseTopPad = dp(10)
        val baseTopBottom = dp(14)
        val baseBottomPad = dp(14)
        val baseUnlockTop = dp(14)
        val baseUnlockEnd = dp(14)

        ViewCompat.setOnApplyWindowInsetsListener(rootView) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            topBar.setPadding(
                baseTopStart + bars.left,
                baseTopPad + bars.top,
                baseTopEnd + bars.right,
                baseTopBottom
            )
            bottomWrap.setPadding(
                bars.left,
                dp(14),
                bars.right,
                baseBottomPad + bars.bottom
            )
            (unlockBtn.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
                lp.topMargin = baseUnlockTop + bars.top
                lp.marginEnd = baseUnlockEnd + bars.right
                unlockBtn.layoutParams = lp
            }
            insets
        }
        ViewCompat.requestApplyInsets(rootView)
    }

    override fun onPause() {
        super.onPause()
        stopSlideshow()
        saveActiveVideoPosition()
        exoPlayer?.pause()
    }

    override fun onDestroy() {
        super.onDestroy()
        stopSlideshow()
        uiHandler.removeCallbacksAndMessages(null)
        saveActiveVideoPosition()
        liveUploadController.detach()
        LocalUploadTracker.removeListener(uploadStatusListener)
        releasePlayer()
    }

    private fun currentFile(): File? = files.getOrNull(pager.currentItem)

    private fun showHud(text: String, autoHideMs: Long = 0L) {
        uiHandler.removeCallbacks(hideHudRunnable)
        hudPill.animate().cancel()
        hudPill.alpha = 1f
        hudPill.text = text
        hudPill.visibility = View.VISIBLE
        if (autoHideMs > 0L) {
            uiHandler.postDelayed(hideHudRunnable, autoHideMs)
        }
    }

    private fun hideHudDelayed(delayMs: Long) {
        uiHandler.removeCallbacks(hideHudRunnable)
        uiHandler.postDelayed(hideHudRunnable, delayMs)
    }

    private fun setControlsLocked(locked: Boolean) {
        controlsLocked = locked
        pager.isUserInputEnabled = !locked
        UiPolish.hapticTick(window.decorView)
        if (locked) {
            setChromeVisible(false)
            unlockBtn.visibility = View.VISIBLE
            showHud("🔒 Controls Locked", 1000L)
        } else {
            unlockBtn.visibility = View.GONE
            setChromeVisible(true)
            showHud("🔓 Unlocked", 900L)
        }
    }

    /** Immersive landscape playback: rotate screen, fill the whole display, start Fill sizing. */
    private fun enterFullscreenLandscape() {
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        immersiveMode = true
        applyImmersive()
        // Fullscreen = video stretches edge-to-edge (Fill), the way online viewer plays landscape
        resizeModeIdx = 2
        val pv = activePlayerView ?: return
        pv.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FILL
        aspectBtn.text = "📐 Fill"
        setChromeVisible(false)
        showHud("⛶ Fullscreen Landscape", 900L)
    }

    private fun rotateVideoQuarter() {
        val pv = activePlayerView ?: return
        videoRotationDeg = (videoRotationDeg + 90) % 360
        if (videoRotationDeg == 0) {
            pv.rotation = 0f
        } else {
            pv.rotation = videoRotationDeg.toFloat()
            // keep the rotated surface readable inside the page
            pv.scaleX = 0.5f * (1f + java.lang.Math.abs(java.lang.Math.cos(Math.toRadians(videoRotationDeg.toDouble()))).toFloat())
            pv.scaleY = 0.5f * (1f + java.lang.Math.abs(java.lang.Math.sin(Math.toRadians(videoRotationDeg.toDouble()))).toFloat())
        }
        showHud("🔄 ${videoRotationDeg}°", 900L)
    }

    private fun applyImmersive() {
        val c = WindowInsetsControllerCompat(window, window.decorView)
        c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (immersiveMode) {
            c.hide(WindowInsetsCompat.Type.systemBars())
            window.statusBarColor = Color.TRANSPARENT
            window.navigationBarColor = Color.TRANSPARENT
        } else {
            c.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (immersiveMode) {
            immersiveMode = false
            requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            applyImmersive()
            setChromeVisible(true)
            resizeModeIdx = 0
            activePlayerView?.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            aspectBtn.text = "📐 Fit"
            return
        }
        saveActiveVideoPosition()
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    private fun cycleAspectRatio() {
        val pv = activePlayerView ?: return
        resizeModeIdx = (resizeModeIdx + 1) % 3
        val (mode, label) = when (resizeModeIdx) {
            1 -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM to "📐 Zoom"
            2 -> AspectRatioFrameLayout.RESIZE_MODE_FILL to "📐 Fill"
            else -> AspectRatioFrameLayout.RESIZE_MODE_FIT to "📐 Fit"
        }
        pv.resizeMode = mode
        aspectBtn.text = label
        UiPolish.hapticTick(aspectBtn)
        showHud(label, 900L)
    }

    private fun rotateCurrentImage() {
        val rv = pager.getChildAt(0) as? RecyclerView ?: return
        val holder = rv.findViewHolderForAdapterPosition(pager.currentItem) as? MediaPagerAdapter.PageVH ?: return
        UiPolish.hapticTick(rotateBtn)
        holder.zoomImage.rotate90()
    }

    private fun toggleSlideshow() {
        if (slideshowRunning) {
            stopSlideshow()
            showHud("Slideshow paused", 900L)
        } else {
            if (files.size <= 1) return
            slideshowRunning = true
            slideshowBtn.text = "⏸ Stop"
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            setChromeVisible(false)
            showHud("▶ Slideshow (3s)", 1100L)
            uiHandler.postDelayed(slideshowRunnable, 3200L)
        }
    }

    private fun stopSlideshow() {
        if (!slideshowRunning) return
        slideshowRunning = false
        uiHandler.removeCallbacks(slideshowRunnable)
        slideshowBtn.text = "▶ Slideshow"
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun toggleMaxBrightness() {
        maxBrightOn = !maxBrightOn
        val lp = window.attributes
        lp.screenBrightness = if (maxBrightOn) 1.0f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        window.attributes = lp
        maxBrightBtn.text = if (maxBrightOn) "☀️ Max ON" else "☀️ Max Bright"
        UiPolish.hapticTick(maxBrightBtn)
        showHud(if (maxBrightOn) "☀️ Max Brightness ON" else "☀️ Auto Brightness", 900L)
    }

    private fun scheduleAutoHideChrome() {
        uiHandler.removeCallbacks(autoHideChromeRunnable)
        val cat = currentFile()?.let { LocalFileScanner.classifyExt(it.extension.lowercase(Locale.US)) }
        if (chromeVisible && !controlsLocked && cat == "video") {
            uiHandler.postDelayed(autoHideChromeRunnable, 3800L)
        }
    }

    private fun toggleChrome() {
        if (controlsLocked) {
            unlockBtn.visibility = if (unlockBtn.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            return
        }
        setChromeVisible(!chromeVisible)
    }

    private fun setChromeVisible(visible: Boolean) {
        chromeVisible = visible
        uiHandler.removeCallbacks(autoHideChromeRunnable)
        val targetAlpha = if (chromeVisible) 1f else 0f
        if (chromeVisible) {
            topBar.visibility = View.VISIBLE
            bottomWrap.visibility = View.VISIBLE
            activeHolder?.centerControls?.visibility = View.VISIBLE
        }
        topBar.animate().cancel()
        bottomWrap.animate().cancel()
        topBar.animate().alpha(targetAlpha).setDuration(180L).withEndAction {
            if (!chromeVisible) topBar.visibility = View.GONE
        }.start()
        bottomWrap.animate().alpha(targetAlpha).setDuration(180L).withEndAction {
            if (!chromeVisible) bottomWrap.visibility = View.GONE
        }.start()
        activeHolder?.centerControls?.let { cc ->
            cc.animate().cancel()
            cc.animate().alpha(targetAlpha).setDuration(180L).withEndAction {
                if (!chromeVisible) cc.visibility = View.GONE
            }.start()
        }

        val ctrl = WindowInsetsControllerCompat(window, window.decorView)
        if (chromeVisible) {
            ctrl.show(WindowInsetsCompat.Type.systemBars())
            scheduleAutoHideChrome()
        } else {
            ctrl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            ctrl.hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun updateChromeForCurrent() {
        val f = currentFile() ?: return
        val pos = pager.currentItem
        titleView.text = f.name
        subtitleView.text = "${pos + 1} / ${files.size} • ${Media.formatBytes(f.length())}"

        val cat = LocalFileScanner.classifyExt(f.extension.lowercase(Locale.US))
        val isVideo = cat == "video"
        val isAudio = cat == "audio"
        val isImage = cat == "image"

        seekRow.visibility = if (isVideo || isAudio) View.VISIBLE else View.GONE
        quickRotateBtn.visibility = if (isVideo) View.VISIBLE else View.GONE
        playerOptionsBtn.visibility = if (isVideo) View.VISIBLE else View.GONE
        speedBtn.visibility = if (isAudio) View.VISIBLE else View.GONE

        // Ultra-clean Video Player UI: hide cluttered bottom/top strips for videos (all options in ⋮ menu)
        proToolsScroll.visibility = if (isVideo) View.GONE else View.VISIBLE
        actionRow.visibility = if (isVideo) View.GONE else View.VISIBLE
        infoTopBtn.visibility = if (isVideo) View.GONE else View.VISIBLE
        if (isVideo) {
            requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        } else {
            requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }

        aspectBtn.visibility = View.GONE
        snapBtn.visibility = View.GONE
        lockBtn.visibility = View.GONE

        rotateBtn.visibility = if (isImage) View.VISIBLE else View.GONE
        slideshowBtn.visibility = if (isImage && files.size > 1) View.VISIBLE else View.GONE
        privacyShareBtn.visibility = if (isImage) View.VISIBLE else View.GONE
        maxBrightBtn.visibility = if (isImage) View.VISIBLE else View.GONE

        when (val st = LocalUploadTracker.statusOf(this, f)) {
            is LocalUploadTracker.Status.Uploaded -> {
                uploadedPill.visibility = if (isVideo) View.GONE else View.VISIBLE
                uploadedPillText.text = getString(R.string.local_uploaded_badge)
                uploadIcon.setImageResource(R.drawable.ic_cloud_done)
                uploadText.text = getString(R.string.local_upload_again)
            }
            is LocalUploadTracker.Status.Uploading -> {
                uploadedPill.visibility = View.GONE
                uploadIcon.setImageResource(R.drawable.ic_cloud_upload)
                uploadText.text = "${getString(R.string.uploading)} ${st.percent}%"
            }
            is LocalUploadTracker.Status.Queued -> {
                uploadedPill.visibility = View.GONE
                uploadIcon.setImageResource(R.drawable.ic_cloud_upload)
                uploadText.text = getString(R.string.local_queued_badge)
            }
            else -> {
                uploadedPill.visibility = View.GONE
                uploadIcon.setImageResource(R.drawable.ic_cloud_upload)
                uploadText.text = getString(R.string.upload_to_cloud)
            }
        }
    }

    private fun applyLocalOrientationResize(pv: PlayerView?, orientation: Int = resources.configuration.orientation) {
        val view = pv ?: return
        if (orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) {
            resizeModeIdx = 1 // Landscape Fill/Zoom
            view.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        } else {
            resizeModeIdx = 0 // Portrait Fit
            view.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        val cat = currentFile()?.let { LocalFileScanner.classifyExt(it.extension.lowercase(Locale.US)) }
        if (cat == "video") {
            applyLocalOrientationResize(activePlayerView, newConfig.orientation)
        }
    }

    private fun showLocalVideoOptionsGrid() {
        val f = currentFile() ?: return
        val d = resources.displayMetrics.density
        val (dlg, body, _) = PremiumSheet.create(
            this,
            f.name,
            "Local Video  •  ${Media.formatBytes(f.length())}",
            "🎬"
        )
        val grid = GridLayout(this).apply {
            columnCount = 3
            setPadding(0, (4 * d).toInt(), 0, (6 * d).toInt())
        }
        fun addTile(emoji: String, label: String, sub: String, active: Boolean = false, onClick: () -> Unit) {
            val tile = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = android.view.Gravity.CENTER
                setPadding((6 * d).toInt(), (11 * d).toInt(), (6 * d).toInt(), (11 * d).toInt())
                background = if (active) {
                    android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = 16 * d
                        setColor(0x282AABEE)
                    }
                } else null
                layoutParams = GridLayout.LayoutParams().apply {
                    width = 0
                    height = GridLayout.LayoutParams.WRAP_CONTENT
                    columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                    setMargins((3 * d).toInt(), (3 * d).toInt(), (3 * d).toInt(), (3 * d).toInt())
                }
                setOnClickListener {
                    dlg.dismiss()
                    onClick()
                }
            }
            tile.addView(TextView(this).apply {
                text = emoji; textSize = 24f; gravity = android.view.Gravity.CENTER
            })
            tile.addView(TextView(this).apply {
                text = label; textSize = 12f; setTypeface(null, android.graphics.Typeface.BOLD)
                setTextColor(Color.WHITE); gravity = android.view.Gravity.CENTER
                setPadding(0, (5 * d).toInt(), 0, 0)
            })
            tile.addView(TextView(this).apply {
                text = sub; textSize = 10f
                setTextColor(if (active) 0xFF38BDF8.toInt() else 0xFF94A3B8.toInt())
                gravity = android.view.Gravity.CENTER
            })
            UiPolish.attachSpringPress(tile, 0.92f)
            grid.addView(tile)
        }

        val resizeNames = arrayOf("Fit", "Fill", "Stretch")
        addTile("⚡", "Speed", "${speeds[speedIdx]}x", speedIdx != 2) {
            PremiumSheet.showSingleChoice(
                this,
                getString(R.string.playback_speed),
                null,
                speeds.map { "${it}x" },
                speedIdx
            ) { which ->
                speedIdx = which
                val spd = speeds[speedIdx]
                exoPlayer?.playbackParameters = PlaybackParameters(spd)
                speedBtn.text = "${spd}×"
                showHud("Speed ${spd}x")
            }
        }
        addTile("📐", "Resize", resizeNames[resizeModeIdx % 3]) {
            resizeModeIdx = (resizeModeIdx + 1) % 3
            activePlayerView?.resizeMode = when (resizeModeIdx) {
                1 -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                2 -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
            }
            showHud("Resize: ${resizeNames[resizeModeIdx]}")
        }
        addTile("🔁", "Loop", if (isLoopOne) "ON" else "OFF", isLoopOne) {
            isLoopOne = !isLoopOne
            exoPlayer?.repeatMode = if (isLoopOne) androidx.media3.common.Player.REPEAT_MODE_ONE else androidx.media3.common.Player.REPEAT_MODE_OFF
            showHud(if (isLoopOne) "Loop ON" else "Loop OFF")
        }
        addTile(if (isMuted) "🔇" else "🔊", "Audio", if (isMuted) "Muted" else "On", isMuted) {
            isMuted = !isMuted
            exoPlayer?.volume = if (isMuted) 0f else 1f
            showHud(if (isMuted) "Muted" else "Unmuted")
        }
        addTile("🔒", "Lock", "Touch Lock") {
            lockBtn.performClick()
        }
        addTile("🔄", "Rotate", "Portrait/Land") {
            quickRotateBtn.performClick()
        }
        addTile("📸", "Snapshot", "Save Frame") {
            snapBtn.performClick()
        }
        addTile("☀️", "Bright", if (maxBrightOn) "Max" else "Auto", maxBrightOn) {
            maxBrightBtn.performClick()
        }
        addTile("☁️", "Upload", "To Cloud") {
            uploadBtn.performClick()
        }
        addTile("📤", "Share", "Send File") {
            findViewById<View>(R.id.lmvShareBtn).performClick()
        }
        addTile("↗️", "Open With", "External") {
            findViewById<View>(R.id.lmvOpenWithBtn).performClick()
        }
        addTile("ℹ️", "Info", "Details") {
            infoTopBtn.performClick()
        }
        addTile("🗑️", "Delete", "Remove") {
            findViewById<View>(R.id.lmvDeleteBtn).performClick()
        }
        body.addView(grid)
        dlg.show()
    }

    private fun ensurePlayer(): ExoPlayer {
        val existing = exoPlayer
        if (existing != null) return existing
        val loadControl = androidx.media3.exoplayer.DefaultLoadControl.Builder()
            .setBufferDurationsMs(10_000, 35_000, 250, 750)
            .build()
        return ExoPlayer.Builder(this).setLoadControl(loadControl).build().also { exoPlayer = it }
    }

    private fun saveActiveVideoPosition() {
        val key = activeVideoKey ?: return
        val p = exoPlayer ?: return
        VideoPlaybackStore.save(this, key, p.currentPosition, p.duration)
    }

    private fun stopPlayback() {
        activePlayerView?.player = null
        activePlayerView = null
        activeHolder = null
        activeVideoKey = null
        exoPlayer?.stop()
        exoPlayer?.clearMediaItems()
    }

    private fun releasePlayer() {
        stopPlayback()
        exoPlayer?.release()
        exoPlayer = null
    }

    private fun animateDoubleTapRipple(view: View, labelView: TextView, text: String) {
        labelView.text = text
        view.animate().cancel()
        view.alpha = 0f
        view.scaleX = 0.85f
        view.scaleY = 0.85f
        view.visibility = View.VISIBLE
        view.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(120L).withEndAction {
            view.animate().alpha(0f).setStartDelay(260L).setDuration(180L).withEndAction {
                view.visibility = View.GONE
            }.start()
        }.start()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun bindMediaPlaybackForPosition(position: Int) {
        val f = files.getOrNull(position) ?: return
        val cat = LocalFileScanner.classifyExt(f.extension.lowercase(Locale.US))
        if (cat != "video" && cat != "audio") return

        val rv = pager.getChildAt(0) as? RecyclerView ?: return
        val holder = rv.findViewHolderForAdapterPosition(position) as? MediaPagerAdapter.PageVH ?: return
        val player = ensurePlayer()
        activePlayerView = holder.playerView
        activeHolder = holder
        val key = "${f.absolutePath}|${f.length()}"
        activeVideoKey = key

        holder.playerView.player = player
        applyLocalOrientationResize(holder.playerView)
        holder.centerControls.visibility = if (chromeVisible && !controlsLocked) View.VISIBLE else View.GONE
        holder.centerControls.alpha = if (chromeVisible && !controlsLocked) 1f else 0f

        holder.btnPlayPause.setOnClickListener {
            val p = exoPlayer ?: return@setOnClickListener
            if (p.isPlaying) p.pause() else p.play()
            UiPolish.hapticTick(holder.btnPlayPause)
            scheduleAutoHideChrome()
        }
        holder.btnRewind.setOnClickListener {
            val p = exoPlayer ?: return@setOnClickListener
            val next = (p.currentPosition - 10_000L).coerceAtLeast(0L)
            p.seekTo(next)
            UiPolish.hapticTick(holder.btnRewind)
            animateDoubleTapRipple(holder.doubleTapLeft, holder.doubleTapLeftText, "-10s")
            showHud("⏪ -10s  •  ${VideoPlaybackStore.formatMs(next)}", 800L)
            scheduleAutoHideChrome()
        }
        holder.btnForward.setOnClickListener {
            val p = exoPlayer ?: return@setOnClickListener
            val dur = if (p.duration > 0L) p.duration else Long.MAX_VALUE
            val next = (p.currentPosition + 10_000L).coerceAtMost(dur)
            p.seekTo(next)
            UiPolish.hapticTick(holder.btnForward)
            animateDoubleTapRipple(holder.doubleTapRight, holder.doubleTapRightText, "+10s")
            showHud("⏩ +10s  •  ${VideoPlaybackStore.formatMs(next)}", 800L)
            scheduleAutoHideChrome()
        }

        if (cat == "video") {
            holder.touchLayer.setOnTouchListener(
                VideoGestureTouchHelper(
                    activity = this,
                    targetView = holder.touchLayer,
                    playerProvider = { exoPlayer },
                    playerViewProvider = { activePlayerView },
                    isLockedProvider = { controlsLocked },
                    onSingleTap = { toggleChrome() },
                    onShowHud = { txt -> showHud(txt) },
                    onHideHudDelayed = { ms -> hideHudDelayed(ms) },
                    onBrightnessVisual = { pct, vis ->
                        holder.brightnessBox.visibility = if (vis) View.VISIBLE else View.GONE
                        if (vis) holder.brightnessBar.progress = pct
                    },
                    onVolumeVisual = { pct, vis ->
                        holder.volumeBox.visibility = if (vis) View.VISIBLE else View.GONE
                        if (vis) holder.volumeBar.progress = pct
                    },
                    onDoubleTapRipple = { isRight, totalSec ->
                        if (isRight) {
                            animateDoubleTapRipple(holder.doubleTapRight, holder.doubleTapRightText, "+${totalSec}s")
                        } else {
                            animateDoubleTapRipple(holder.doubleTapLeft, holder.doubleTapLeftText, "-${totalSec}s")
                        }
                    },
                    onAspectZoomChanged = { zoomed ->
                        resizeModeIdx = if (zoomed) 1 else 0
                        aspectBtn.text = if (zoomed) "📐 Zoom" else "📐 Fit"
                    },
                    onSeekPreview = { posMs, durMs ->
                        if (durMs > 0L) {
                            seekBar.progress = ((posMs * 1000L) / durMs).toInt().coerceIn(0, 1000)
                            timeCurrent.text = VideoPlaybackStore.formatMs(posMs)
                        }
                    }
                )
            )
        }

        player.setMediaItem(MediaItem.fromUri(Uri.fromFile(f)))
        player.playbackParameters = PlaybackParameters(speeds[speedIdx])
        player.prepare()
        val savedPos = VideoPlaybackStore.get(this, key)
        if (savedPos > 5_000L) {
            player.seekTo(savedPos)
            showHud("Resumed at ${VideoPlaybackStore.formatMs(savedPos)}", 1400L)
        }
        player.playWhenReady = true
        scheduleAutoHideChrome()
    }

    private fun shareCurrent() {
        val f = currentFile() ?: return
        try {
            val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", f)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = LocalFileScanner.mimeFor(f)
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, getString(R.string.share)))
        } catch (_: Exception) {
            PremiumToast.make(this, "Could not share file", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openExternalCurrent() {
        val f = currentFile() ?: return
        OpenWithHelper.show(this, f, LocalFileScanner.mimeFor(f), f.name)
    }

    private fun confirmDeleteCurrent() {
        val f = currentFile() ?: return
        val pos = pager.currentItem
        val opts = listOf(
            PremiumSheet.OptionItem("Move to Local Trash", "Recoverable for 30 days inside Local Trash", "♻️"),
            PremiumSheet.OptionItem("Delete Permanently", "Remove immediately from device", "🗑️", isDanger = true)
        )
        PremiumSheet.showOptions(this, f.name, Media.formatBytes(f.length()), "🗑️", opts) { idx ->
            stopPlayback()
            val ok = if (idx == 0) LocalTrashManager.moveToTrash(this, f) else try { f.delete() } catch (_: Exception) { false }
            if (ok) {
                UiPolish.hapticConfirm(window.decorView)
                files.removeAt(pos)
                pagerAdapter.notifyItemRemoved(pos)
                PremiumToast.make(
                    this,
                    if (idx == 0) "Moved to Local Trash" else "Deleted from device",
                    Toast.LENGTH_SHORT
                ).show()
                if (files.isEmpty()) {
                    finish()
                } else {
                    updateChromeForCurrent()
                    pager.post { bindMediaPlaybackForPosition(pager.currentItem) }
                }
            } else {
                UiPolish.hapticReject(window.decorView)
                PremiumToast.make(this, "Could not remove file", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showFileInfoSheet() {
        val f = currentFile() ?: return
        val fmt = SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.getDefault())
        val st = LocalUploadTracker.statusOf(this, f)
        val cloudStatus = when (st) {
            is LocalUploadTracker.Status.Uploaded -> "Uploaded to ${st.folderName}"
            is LocalUploadTracker.Status.Uploading -> "Uploading (${st.percent}%)"
            is LocalUploadTracker.Status.Queued -> "Queued for upload"
            else -> "Local only (not uploaded yet)"
        }
        val cat = LocalFileScanner.classifyExt(f.extension.lowercase(Locale.US))

        val (dlg, body, _) = PremiumSheet.create(this, "File Details", f.name, "ℹ️")
        fun infoRow(label: String, value: String) {
            if (value.isBlank()) return
            val row = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(0xFF151D2A.toInt())
                    cornerRadius = 14f * resources.displayMetrics.density
                }
                setPadding(
                    PremiumSheet.dp(this@LocalMediaViewerActivity, 14),
                    PremiumSheet.dp(this@LocalMediaViewerActivity, 10),
                    PremiumSheet.dp(this@LocalMediaViewerActivity, 14),
                    PremiumSheet.dp(this@LocalMediaViewerActivity, 10)
                )
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = PremiumSheet.dp(this@LocalMediaViewerActivity, 8) }
            }
            row.addView(TextView(this).apply {
                text = label.uppercase(Locale.US)
                textSize = 10.5f
                setTextColor(0xFF64748B.toInt())
                letterSpacing = 0.06f
            })
            row.addView(TextView(this).apply {
                text = value
                textSize = 14f
                setTextColor(0xFFF1F5F9.toInt())
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setPadding(0, PremiumSheet.dp(this@LocalMediaViewerActivity, 3), 0, 0)
                setTextIsSelectable(true)
            })
            body.addView(row)
        }

        infoRow("Size", Media.formatBytes(f.length()))
        infoRow("Modified", fmt.format(Date(f.lastModified())))
        infoRow("Cloud Status", cloudStatus)
        infoRow("Path", f.absolutePath)

        PremiumSheet.addOptionCard(
            body.context, body,
            PremiumSheet.OptionItem("Open With ▸ Device Apps", "Pick any compatible app installed on this device", "📲")
        ) {
            dlg.dismiss()
            OpenWithHelper.show(this, f, LocalFileScanner.mimeFor(f), f.name)
        }

        if (cat == "image") {
            try {
                val exif = ExifInterface(f.absolutePath)
                val w = exif.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, 0)
                val h = exif.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH, 0)
                val model = exif.getAttribute(ExifInterface.TAG_MODEL)
                if (w > 0 && h > 0) infoRow("Resolution", "$w × $h")
                if (!model.isNullOrBlank()) infoRow("Camera", model)
            } catch (_: Exception) {}

            PremiumSheet.addOptionCard(
                body.context, body,
                PremiumSheet.OptionItem("Visual Search (WebView)", "Yandex, Bing, Google & TinEye — auto-attaches photo", "🔍")
            ) {
                dlg.dismiss()
                VisualSearchWebActivity.open(this, f.absolutePath, "yandex", f.name)
            }
            PremiumSheet.addOptionCard(
                body.context, body,
                PremiumSheet.OptionItem("Live Text Scan (OCR)", "Extract & copy text, links or phone numbers", "📝")
            ) {
                dlg.dismiss()
                PhotoExifSheet.showLiveOcrSheet(this, f.absolutePath)
            }
            PremiumSheet.addOptionCard(
                body.context, body,
                PremiumSheet.OptionItem("Edit Photo", "Crop, rotate, draw & filters", "🎨")
            ) {
                dlg.dismiss()
                PhotoEditorActivity.open(this, f.absolutePath, f.name, 0L)
            }
            PremiumSheet.addOptionCard(
                body.context, body,
                PremiumSheet.OptionItem("Share Without EXIF", "Strip GPS & camera metadata before sharing", "🛡️")
            ) {
                dlg.dismiss()
                PrivacyShareHelper.shareWithoutExif(this, f)
            }
        } else if (cat == "video") {
            PremiumSheet.addOptionCard(
                body.context, body,
                PremiumSheet.OptionItem("Fullscreen Landscape", "Rotate to landscape & play edge-to-edge", "⛶")
            ) {
                dlg.dismiss()
                enterFullscreenLandscape()
            }
            PremiumSheet.addOptionCard(
                body.context, body,
                PremiumSheet.OptionItem("Aspect Ratio: Fit / Zoom / Fill", "Cycle video sizing to match your screen", "📐")
            ) {
                dlg.dismiss()
                cycleAspectRatio()
            }
            PremiumSheet.addOptionCard(
                body.context, body,
                PremiumSheet.OptionItem("Rotate Video 90°", "Spin the playback view by a quarter turn", "🔄")
            ) {
                dlg.dismiss()
                rotateVideoQuarter()
            }
            PremiumSheet.addOptionCard(
                body.context, body,
                PremiumSheet.OptionItem("Trim Video", "Cut & export a clean clip locally", "✂️")
            ) {
                dlg.dismiss()
                VideoTrimmerActivity.open(this, f.absolutePath, f.name, 0L)
            }
            PremiumSheet.addOptionCard(
                body.context, body,
                PremiumSheet.OptionItem("Visual Search Current Frame", "Search this video frame on Yandex, Bing, Google & TinEye", "🔍")
            ) {
                dlg.dismiss()
                val posUs = ((exoPlayer?.currentPosition ?: 0L).coerceAtLeast(0L)) * 1000L
                Thread {
                    try {
                        val mmr = android.media.MediaMetadataRetriever()
                        mmr.setDataSource(f.absolutePath)
                        val bmp = mmr.getFrameAtTime(posUs, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                            ?: mmr.getFrameAtTime(0L)
                        mmr.release()
                        if (bmp != null) {
                            val dir = File(cacheDir, "visual_search").apply { mkdirs() }
                            val frameFile = File(dir, "video_frame.jpg")
                            java.io.FileOutputStream(frameFile).use { fos ->
                                bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, fos)
                            }
                            bmp.recycle()
                            runOnUiThread {
                                if (!isFinishing && !isDestroyed) {
                                    VisualSearchWebActivity.open(this, frameFile.absolutePath, "yandex", "${f.nameWithoutExtension}_frame.jpg")
                                }
                            }
                        } else {
                            runOnUiThread { PremiumToast.make(this, "Could not capture video frame", Toast.LENGTH_SHORT).show() }
                        }
                    } catch (e: Exception) {
                        runOnUiThread { PremiumToast.make(this, "Frame capture failed: ${e.message}", Toast.LENGTH_SHORT).show() }
                    }
                }.start()
            }
        }
        dlg.show()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    inner class MediaPagerAdapter : RecyclerView.Adapter<MediaPagerAdapter.PageVH>() {
        inner class PageVH(v: View) : RecyclerView.ViewHolder(v) {
            val zoomImage: ZoomImageView = v.findViewById(R.id.lmvZoomImage)
            val videoContainer: View = v.findViewById(R.id.lmvVideoContainer)
            val playerView: PlayerView = v.findViewById(R.id.lmvPlayerView)
            val touchLayer: View = v.findViewById(R.id.lmvTouchLayer)
            val doubleTapLeft: View = v.findViewById(R.id.lmvDoubleTapLeft)
            val doubleTapLeftText: TextView = v.findViewById(R.id.lmvDoubleTapLeftText)
            val doubleTapRight: View = v.findViewById(R.id.lmvDoubleTapRight)
            val doubleTapRightText: TextView = v.findViewById(R.id.lmvDoubleTapRightText)
            val brightnessBox: View = v.findViewById(R.id.lmvBrightnessBox)
            val brightnessBar: ProgressBar = v.findViewById(R.id.lmvBrightnessBar)
            val volumeBox: View = v.findViewById(R.id.lmvVolumeBox)
            val volumeBar: ProgressBar = v.findViewById(R.id.lmvVolumeBar)
            val centerControls: View = v.findViewById(R.id.lmvCenterControls)
            val btnRewind: ImageButton = v.findViewById(R.id.lmvBtnRewind)
            val btnPlayPause: ImageButton = v.findViewById(R.id.lmvBtnPlayPause)
            val btnForward: ImageButton = v.findViewById(R.id.lmvBtnForward)
            val audioCard: View = v.findViewById(R.id.lmvAudioCard)
            val audioTitle: TextView = v.findViewById(R.id.lmvAudioTitle)
            val audioMeta: TextView = v.findViewById(R.id.lmvAudioMeta)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PageVH =
            PageVH(LayoutInflater.from(parent.context).inflate(R.layout.item_local_viewer_page, parent, false))

        override fun getItemCount() = files.size

        override fun onViewRecycled(holder: PageVH) {
            super.onViewRecycled(holder)
            holder.zoomImage.resetZoom()
            holder.touchLayer.setOnTouchListener(null)
        }

        override fun onBindViewHolder(h: PageVH, position: Int) {
            val f = files[position]
            val cat = LocalFileScanner.classifyExt(f.extension.lowercase(Locale.US))

            h.zoomImage.resetZoom()
            h.zoomImage.visibility = View.GONE
            h.videoContainer.visibility = View.GONE
            h.audioCard.visibility = View.GONE
            h.playerView.player = null

            when (cat) {
                "image" -> {
                    h.zoomImage.visibility = View.VISIBLE
                    h.zoomImage.onSingleTap = { toggleChrome() }
                    h.zoomImage.onSwipeDownDismiss = { finish() }
                    h.zoomImage.onSwipeUpInfo = { showFileInfoSheet() }
                    Glide.with(this@LocalMediaViewerActivity)
                        .load(f)
                        .diskCacheStrategy(DiskCacheStrategy.NONE)
                        .into(h.zoomImage)
                }
                "video" -> {
                    h.videoContainer.visibility = View.VISIBLE
                }
                "audio" -> {
                    h.videoContainer.visibility = View.VISIBLE
                    h.audioCard.visibility = View.VISIBLE
                    h.audioTitle.text = f.name
                    h.audioMeta.text = "${f.extension.uppercase(Locale.US)} • ${Media.formatBytes(f.length())}"
                }
                else -> {
                    h.audioCard.visibility = View.VISIBLE
                    h.audioTitle.text = f.name
                    h.audioMeta.text = Media.formatBytes(f.length())
                }
            }
        }
    }
}
