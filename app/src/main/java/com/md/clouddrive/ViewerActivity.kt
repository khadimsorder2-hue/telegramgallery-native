package com.md.clouddrive

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.*
import android.widget.*
import androidx.annotation.OptIn
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.bumptech.glide.Glide
import org.drinkless.tdlib.TdApi
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * Full-screen native viewer & Media3 ExoPlayer (v4.5):
 * - Photos: ZoomImageView free pinch zoom (1x-6x), double-tap zoom, smooth pan, 90° rotate, ★ favorite, bottom filmstrip scrubber
 * - Videos: Jetpack Media3 ExoPlayer + Telegram-native progressive streaming (TdLibDataSource)
 *   with -10s/+10s, double-tap seek, playback speed (0.5x-2x), brightness/volume swipe gestures,
 *   aspect ratio toggle, mute, screen lock, orientation rotate, and 1-tap download
 * - Audio: ExoPlayer-powered player with speed & seek
 * - Docs: Open With, Download, Share, File Details
 */
@OptIn(UnstableApi::class)
class ViewerActivity : AppCompatActivity() {

    companion object {
        fun openLocal(ctx: Context, paths: ArrayList<String>, startIndex: Int = 0) {
            ctx.startActivity(Intent(ctx, ViewerActivity::class.java).apply {
                putStringArrayListExtra("localPaths", paths)
                putExtra("localStartIndex", startIndex)
            })
        }
    }

    private var chatId = 0L
    private var startId = 0L
    private var ids: LongArray = longArrayOf()
    private var chatIds: LongArray = longArrayOf()
    private var slideshowRunning = false
    private var slideshowIntervalMs = 4000L
    private val slideshowRunnable = object : Runnable {
        override fun run() {
            if (!slideshowRunning || isFinishing || isDestroyed || items.size <= 1) return
            val nextIdx = pager.currentItem + 1
            if (albumScoped && nextIdx >= items.size) {
                slideshowRunning = false
                exitAlbumBoundary()
                return
            }
            val next = nextIdx % items.size
            pager.setCurrentItem(next, true)
            uiHandler.postDelayed(this, slideshowIntervalMs)
        }
    }
    private var localPaths: ArrayList<String>? = null
    private var localStartIndex = 0
    private var albumScoped = false
    private var boundaryExitTriggered = false

    private lateinit var pager: ViewPager2
    private lateinit var adapter: ViewerAdapter
    private lateinit var filmstripRecycler: RecyclerView
    private lateinit var filmstripAdapter: FilmstripAdapter
    private lateinit var topBar: View
    private lateinit var btnFav: ImageButton
    private lateinit var btnRotatePhoto: ImageButton
    private lateinit var loadingOverlay: View
    private lateinit var loadingPct: TextView
    private lateinit var loadingSub: TextView
    private lateinit var premiumLoading: PremiumLoadingView
    private lateinit var gestureHud: TextView

    private val items = mutableListOf<Media.Item>()
    private val localFileById = ConcurrentHashMap<Int, String>()
    private val uiHandler = Handler(Looper.getMainLooper())
    private var pageCbRegistered = false
    @Volatile private var savingFileId = 0
    private var activeDownload: java.util.concurrent.atomic.AtomicBoolean? = null
    private var pendingOpenItem: Media.Item? = null

    private var exoPlayer: ExoPlayer? = null
    private var activeVideoHolder: ViewerAdapter.VH? = null
    private var activeAudioHolder: ViewerAdapter.VH? = null
    private var activePhotoView: ZoomImageView? = null
    private var currentSpeedIdx = 2 // 1.0x
    private val speeds = floatArrayOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f)
    private var showRemainingTime = false
    private var resizeIdx = 0
    private val resizeModes = intArrayOf(
        AspectRatioFrameLayout.RESIZE_MODE_FIT,
        AspectRatioFrameLayout.RESIZE_MODE_FILL,
        AspectRatioFrameLayout.RESIZE_MODE_ZOOM,
        AspectRatioFrameLayout.RESIZE_MODE_FIXED_WIDTH
    )
    private val resizeNames = arrayOf("Fit", "Fill", "Zoom", "16:9 Width")
    private var isMuted = false
    private var isLocked = false
    private var isLoopOne = false
    private var chromeVisible = true
    private var latestInsetBottom = 0
    private var latestInsetLeft = 0
    private var latestInsetRight = 0

    private val hideControlsRunnable = Runnable { setChromeVisible(false) }
    private val hideHudRunnable = Runnable { gestureHud.visibility = View.GONE }

    private val progressTicker = object : Runnable {
        override fun run() {
            val player = exoPlayer
            if (player != null) {
                val dur = player.duration.coerceAtLeast(0L)
                val pos = player.currentPosition.coerceAtLeast(0L)
                val buf = player.bufferedPosition.coerceAtLeast(0L)

                activeVideoHolder?.let { h ->
                    if (dur > 0L) {
                        h.videoSeek.progress = ((pos * 1000L) / dur).toInt().coerceIn(0, 1000)
                        h.videoSeek.secondaryProgress = ((buf * 1000L) / dur).toInt().coerceIn(0, 1000)
                    }
                    h.timeCurrent.text = Media.formatDurationMs(pos)
                    h.timeTotal.text = if (showRemainingTime && dur > 0L) "-${Media.formatDurationMs((dur - pos).coerceAtLeast(0L))}" else Media.formatDurationMs(dur)
                    h.btnPlayPause.setImageResource(if (player.isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
                }

                activeAudioHolder?.let { h ->
                    if (dur > 0L) {
                        h.audioSeek.progress = ((pos * 1000L) / dur).toInt().coerceIn(0, 1000)
                    }
                    h.audioTime.text = "${Media.formatDurationMs(pos)} / ${Media.formatDurationMs(dur)}"
                    h.audioPlayPause.setImageResource(if (player.isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
                }
            }
            uiHandler.postDelayed(this, 350L)
        }
    }

    private val fileListener: (TdApi.File) -> Unit = { f ->
        val loc = f.local
        if (loc != null && loc.isDownloadingCompleted && !loc.path.isNullOrEmpty()) {
            // Only trust the path if it really exists on disk; otherwise fall back
            // to the preserved original (TDLib may report dead temp upload paths).
            val usable = File(loc.path).exists()
            val curItem = currentItem()
            val fallback = if (!usable && curItem != null) Prefs.originalPath(this@ViewerActivity, chatIdFor(curItem), curItem.messageId) else null
            if (usable || !fallback.isNullOrEmpty()) {
                if (usable) localFileById[f.id] = loc.path!!
                uiHandler.post {
                    val cur = currentItem()
                    if (cur != null && cur.mainFile()?.id == f.id) {
                        val resolved = localFileById[f.id] ?: fallback
                        if (resolved != null) localFileById[f.id] = resolved
                        loadingOverlay.visibility = View.GONE
                        if (cur.isPhoto || cur.isDocument) {
                            adapter.notifyItemChanged(pager.currentItem)
                        }
                    }
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        setContentView(R.layout.activity_viewer)
        window.decorView.post { UiPolish.polishTree(window.decorView) }
        if (Prefs.keepScreenOn(this)) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        enableImmersiveFullscreen()

        chatId = intent.getLongExtra("chatId", 0L)
        startId = intent.getLongExtra("startId", 0L)
        ids = intent.getLongArrayExtra("ids") ?: longArrayOf()
        chatIds = intent.getLongArrayExtra("chatIds") ?: longArrayOf()
        localPaths = intent.getStringArrayListExtra("localPaths")
        localStartIndex = intent.getIntExtra("localStartIndex", 0)
        albumScoped = intent.getBooleanExtra("albumScoped", false)

        pager = findViewById(R.id.pager)
        filmstripRecycler = findViewById(R.id.filmstripRecycler)
        topBar = findViewById(R.id.topBar)
        btnFav = findViewById(R.id.viewerFav)
        btnRotatePhoto = findViewById(R.id.viewerRotatePhoto)
        loadingOverlay = findViewById(R.id.viewerLoading)
        loadingPct = findViewById(R.id.loadingPct)
        loadingSub = findViewById(R.id.loadingSub)
        premiumLoading = findViewById(R.id.premiumLoading)
        gestureHud = findViewById(R.id.gestureHud)

        val viewerRoot = findViewById<View>(R.id.viewerRoot)
        val dpVal = { v: Int -> (v * resources.displayMetrics.density).toInt() }
        ViewCompat.setOnApplyWindowInsetsListener(viewerRoot) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            latestInsetBottom = bars.bottom
            latestInsetLeft = bars.left
            latestInsetRight = bars.right
            topBar.setPadding(
                dpVal(6) + bars.left,
                dpVal(12) + bars.top,
                dpVal(6) + bars.right,
                dpVal(20)
            )
            filmstripRecycler.setPadding(
                dpVal(12) + bars.left,
                dpVal(10),
                dpVal(12) + bars.right,
                dpVal(10) + bars.bottom
            )
            activeVideoHolder?.videoControls?.setPadding(
                dpVal(16) + bars.left,
                dpVal(14),
                dpVal(16) + bars.right,
                dpVal(14) + bars.bottom
            )
            insets
        }
        ViewCompat.requestApplyInsets(viewerRoot)

        adapter = ViewerAdapter()
        pager.adapter = adapter
        pager.offscreenPageLimit = 1
        if (albumScoped) {
            attachAlbumBoundaryExit()
        }

        filmstripAdapter = FilmstripAdapter()
        filmstripRecycler.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        filmstripRecycler.adapter = filmstripAdapter

        findViewById<ImageButton>(R.id.viewerBack).setOnClickListener { finish() }
        btnFav.setOnClickListener { toggleFavoriteCurrent() }
        btnRotatePhoto.setOnClickListener {
            activePhotoView?.rotate90()
            showHud(getString(R.string.rotate_photo))
        }
        findViewById<ImageButton>(R.id.viewerDownload).setOnClickListener { downloadCurrent() }
        findViewById<ImageButton>(R.id.viewerShare).setOnClickListener { shareCurrent() }
        findViewById<ImageButton>(R.id.viewerInfo).setOnClickListener { showInfoSheet() }
        findViewById<ImageButton>(R.id.viewerDelete).setOnClickListener { deleteCurrent() }

        Td.init(applicationContext)
        Td.addFileListener(fileListener)

        uiHandler.post(progressTicker)
        Thread { loadItems() }.start()
    }

    private fun persistCurrentPlaybackPos() {
        val p = exoPlayer ?: return
        val cur = currentItem() ?: return
        if (cur.isVideo || cur.isVideoDocument || cur.isAudio) {
            Prefs.savePlaybackPos(this, chatIdFor(cur), cur.messageId, p.currentPosition, p.duration)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) enableImmersiveFullscreen()
    }

    private fun enableImmersiveFullscreen() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val ctrl = WindowInsetsControllerCompat(window, window.decorView)
        ctrl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        ctrl.hide(WindowInsetsCompat.Type.systemBars())
    }

    override fun onPause() {
        super.onPause()
        persistCurrentPlaybackPos()
        val inPip = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode
        val bgOn = Prefs.bgAudioPlay(this)
        if (!inPip && !bgOn) {
            exoPlayer?.pause()
        } else if (bgOn && exoPlayer?.isPlaying == true) {
            TransferNotificationHelper.showBgAudioNotification(this, currentItem()?.fileName() ?: "TeleCloud Media")
        }
    }

    override fun onResume() {
        super.onResume()
        SecurityHelper.applyScreenSecurity(this)
        TransferNotificationHelper.clearBgAudioNotification(this)
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if ((currentItem()?.isVideo == true || currentItem()?.isVideoDocument == true) && exoPlayer?.isPlaying == true) {
            enterPipIfSupported()
        }
    }

    @Suppress("DEPRECATION")
    private fun enterPipIfSupported() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                val vs = exoPlayer?.videoSize
                val ratio = if (vs != null && vs.width > 0 && vs.height > 0) {
                    val r = vs.width.toFloat() / vs.height.toFloat()
                    when {
                        r < 0.42f -> android.util.Rational(42, 100)
                        r > 2.39f -> android.util.Rational(239, 100)
                        else -> android.util.Rational(vs.width, vs.height)
                    }
                } else {
                    android.util.Rational(16, 9)
                }
                val params = android.app.PictureInPictureParams.Builder()
                    .setAspectRatio(ratio)
                    .build()
                enterPictureInPictureMode(params)
            } catch (_: Exception) {}
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (isInPictureInPictureMode) {
            setChromeVisible(false)
        } else {
            setChromeVisible(true)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        stopSlideshow()
        cancelActiveDownload()
        uiHandler.removeCallbacksAndMessages(null)
        Td.removeFileListener(fileListener)
        releasePlayer()
    }

    private var activeStreamFileId: Int = 0
    private var streamRetryMsgId: Long = 0L
    private var activeBoundMsgId: Long = 0L
    private var lastSelectedPos: Int = -1

    private fun releasePlayer() {
        persistCurrentPlaybackPos()
        TransferNotificationHelper.clearBgAudioNotification(this)
        val prevStreamId = activeStreamFileId
        activeStreamFileId = 0
        activeBoundMsgId = 0L
        if (prevStreamId > 0 && !DownloadTracker.isActiveFile(prevStreamId)) {
            Td.send(TdApi.CancelDownloadFile(prevStreamId, false), null)
        }
        activeVideoHolder?.playerView?.player = null
        activeVideoHolder = null
        activeAudioHolder = null
        exoPlayer?.release()
        exoPlayer = null
        premiumLoading.stopSpin()
    }

    private fun applyOrientationResizeMode(pv: PlayerView?, orientation: Int = resources.configuration.orientation) {
        val view = pv ?: return
        if (orientation == Configuration.ORIENTATION_LANDSCAPE) {
            resizeIdx = 2 // Landscape Fill/Zoom mode
            view.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        } else {
            resizeIdx = 0 // Portrait Fit mode
            view.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val cur = currentItem()
        if (cur?.isVideo == true || cur?.isVideoDocument == true) {
            applyOrientationResizeMode(activeVideoHolder?.playerView, newConfig.orientation)
        }
    }

    private fun startActivePageMediaIfNeeded(pos: Int) {
        if (isFinishing || isDestroyed) return
        if (pos != pager.currentItem) return
        val item = items.getOrNull(pos) ?: return
        if (!item.isVideo && !item.isVideoDocument && !item.isAudio) return
        if (exoPlayer != null && activeBoundMsgId == item.messageId) return
        val rv = pager.getChildAt(0) as? RecyclerView ?: return
        val vh = rv.findViewHolderForAdapterPosition(pos) as? ViewerAdapter.VH ?: return
        if (item.isVideo || item.isVideoDocument) {
            startExoPlayerFor(item, vh, null)
            setChromeVisible(true)
        } else if (item.isAudio) {
            startExoPlayerFor(item, null, vh)
        }
    }

    private fun loadItems() {
        val lp = localPaths
        if (!lp.isNullOrEmpty()) {
            val localItems = lp.mapIndexedNotNull { idx, path ->
                val f = File(path)
                if (!f.exists() || !f.isFile) return@mapIndexedNotNull null
                val ext = f.extension.lowercase(java.util.Locale.US)
                val tdFile = TdApi.File().apply {
                    id = -(idx + 1)
                    size = f.length()
                    expectedSize = f.length()
                    local = TdApi.LocalFile().apply {
                        this.path = f.absolutePath
                        canBeDownloaded = false
                        canBeDeleted = false
                        isDownloadingActive = false
                        isDownloadingCompleted = true
                        downloadedPrefixSize = f.length()
                        downloadedSize = f.length()
                    }
                }
                val msgId = -(idx + 1L)
                val dateSec = (f.lastModified() / 1000L).toInt()
                when (ext) {
                    "jpg", "jpeg", "png", "webp", "heic", "bmp" -> Media.Item(
                        messageId = msgId,
                        albumId = 0L,
                        date = dateSec,
                        caption = f.nameWithoutExtension,
                        photo = TdApi.Photo().apply {
                            sizes = arrayOf(TdApi.PhotoSize().apply {
                                type = "x"
                                photo = tdFile
                            })
                        }
                    )
                    "gif" -> Media.Item(
                        messageId = msgId,
                        albumId = 0L,
                        date = dateSec,
                        animation = TdApi.Animation().apply {
                            fileName = f.name
                            mimeType = "image/gif"
                            animation = tdFile
                        }
                    )
                    "mp4", "mkv", "webm", "mov", "avi", "3gp", "ts" -> Media.Item(
                        messageId = msgId,
                        albumId = 0L,
                        date = dateSec,
                        video = TdApi.Video().apply {
                            fileName = f.name
                            mimeType = "video/mp4"
                            video = tdFile
                        }
                    )
                    "mp3", "m4a", "aac", "ogg", "opus", "flac", "wav" -> Media.Item(
                        messageId = msgId,
                        albumId = 0L,
                        date = dateSec,
                        audio = TdApi.Audio().apply {
                            fileName = f.name
                            title = f.nameWithoutExtension
                            mimeType = "audio/*"
                            audio = tdFile
                        }
                    )
                    else -> Media.Item(
                        messageId = msgId,
                        albumId = 0L,
                        date = dateSec,
                        document = TdApi.Document().apply {
                            fileName = f.name
                            mimeType = "*/*"
                            document = tdFile
                        }
                    )
                }
            }
            uiHandler.post {
                if (isFinishing || isDestroyed) return@post
                items.clear()
                items.addAll(localItems)
                adapter.notifyDataSetChanged()
                filmstripAdapter.notifyDataSetChanged()
                val start = localStartIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0))
                pager.setCurrentItem(start, false)
                updateHeader(start)
                registerPageCb()
                prepareItem(items.getOrNull(start))
                lastSelectedPos = start
                prefetchNeighbors(start)
                pager.post { startActivePageMediaIfNeeded(start) }
            }
            return
        }
        if (chatId == 0L) chatId = Td.ensureSavedMessagesChat()

        if (ids.isNotEmpty()) {
            val byKey = HashMap<String, Media.Item>()
            if (chatIds.size == ids.size && chatIds.distinct().size > 1) {
                val grouped = LinkedHashMap<Long, MutableList<Long>>()
                for (i in ids.indices) {
                    val cid = if (chatIds[i] != 0L) chatIds[i] else chatId
                    grouped.getOrPut(cid) { mutableListOf() }.add(ids[i])
                }
                for ((cid, msgList) in grouped) {
                    for (chunk in msgList.chunked(50)) {
                        val req = TdApi.GetMessages().apply {
                            this.chatId = cid
                            this.messageIds = chunk.toLongArray()
                        }
                        val res = Td.cast<TdApi.Messages>(Td.sendSync(req, 20))
                        if (res != null) {
                            for (m in res.messages) {
                                if (m != null) Media.Item.fromMessage(m)?.let { byKey["${it.chatId}_${it.messageId}"] = it }
                            }
                        }
                    }
                }
                val ordered = ids.indices.mapNotNull { i ->
                    val cid = if (chatIds[i] != 0L) chatIds[i] else chatId
                    byKey["${cid}_${ids[i]}"]
                }
                uiHandler.post {
                    if (isFinishing || isDestroyed) return@post
                    items.clear()
                    items.addAll(ordered)
                    adapter.notifyDataSetChanged()
                    filmstripAdapter.notifyDataSetChanged()
                    val start = items.indexOfFirst { it.messageId == startId }.coerceAtLeast(0)
                    pager.setCurrentItem(start, false)
                    updateHeader(start)
                    registerPageCb()
                    prepareItem(items.getOrNull(start))
                    lastSelectedPos = start
                    prefetchNeighbors(start)
                    pager.post { startActivePageMediaIfNeeded(start) }
                }
                return
            }
            val list = mutableListOf<Media.Item>()
            val chunks = ids.toList().chunked(50)
            for (chunk in chunks) {
                val req = TdApi.GetMessages().apply {
                    this.chatId = this@ViewerActivity.chatId
                    this.messageIds = chunk.toLongArray()
                }
                val res = Td.cast<TdApi.Messages>(Td.sendSync(req, 20))
                if (res != null) {
                    for (m in res.messages) {
                        if (m != null) Media.Item.fromMessage(m)?.let { list.add(it) }
                    }
                }
            }
            val byId = list.associateBy { it.messageId }
            val ordered = ids.toList().mapNotNull { byId[it] }
            uiHandler.post {
                if (isFinishing || isDestroyed) return@post
                items.clear()
                items.addAll(ordered)
                adapter.notifyDataSetChanged()
                filmstripAdapter.notifyDataSetChanged()
                val start = items.indexOfFirst { it.messageId == startId }.coerceAtLeast(0)
                pager.setCurrentItem(start, false)
                updateHeader(start)
                registerPageCb()
                prepareItem(items.getOrNull(start))
                lastSelectedPos = start
                prefetchNeighbors(start)
                pager.post { startActivePageMediaIfNeeded(start) }
            }
            return
        }

        if (startId != 0L) {
            val m = Td.cast<TdApi.Message>(Td.sendSync(TdApi.GetMessage(chatId, startId), 20))
            val item = m?.let { Media.Item.fromMessage(it) }
            uiHandler.post {
                if (item == null) { finish(); return@post }
                items.clear()
                items.add(item)
                adapter.notifyDataSetChanged()
                filmstripAdapter.notifyDataSetChanged()
                updateHeader(0)
                lastSelectedPos = 0
                registerPageCb()
                prepareItem(item)
                pager.post { startActivePageMediaIfNeeded(0) }
            }
        }
    }

    private fun exitAlbumBoundary() {
        if (boundaryExitTriggered || isFinishing || isDestroyed) return
        boundaryExitTriggered = true
        PremiumToast.make(this, "No more files in this gallery", Toast.LENGTH_SHORT).show()
        finish()
    }

    private fun attachAlbumBoundaryExit() {
        val rv = pager.getChildAt(0) as? RecyclerView ?: return
        val thresholdPx = 68f * resources.displayMetrics.density
        var downX = 0f
        var downY = 0f
        var downPos = -1
        rv.addOnItemTouchListener(object : RecyclerView.SimpleOnItemTouchListener() {
            override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
                if (!albumScoped || isLocked || items.isEmpty()) return false
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = e.rawX
                        downY = e.rawY
                        downPos = pager.currentItem
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (downPos == pager.currentItem && (activePhotoView?.currentZoom() ?: 1f) <= 1.05f) {
                            val dx = e.rawX - downX
                            val dy = e.rawY - downY
                            val mostlyHorizontal = kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.3f
                            if (mostlyHorizontal) {
                                val atStartGoingPrev = downPos == 0 && dx > thresholdPx
                                val atEndGoingNext = downPos == items.lastIndex && dx < -thresholdPx
                                if (atStartGoingPrev || atEndGoingNext) {
                                    exitAlbumBoundary()
                                }
                            }
                        }
                        downPos = -1
                    }
                }
                return false
            }
        })
    }

    private fun registerPageCb() {
        if (pageCbRegistered) return
        pageCbRegistered = true
        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                val item = items.getOrNull(position)
                if (position == lastSelectedPos && item != null && activeBoundMsgId == item.messageId && exoPlayer != null) {
                    return
                }
                lastSelectedPos = position
                releasePlayer()
                activePhotoView = null
                isLocked = false
                setChromeVisible(true)
                updateHeader(position)
                prepareItem(item)
                prefetchNeighbors(position)
                if (item?.isVideo == true || item?.isVideoDocument == true || item?.isAudio == true) {
                    pager.post { startActivePageMediaIfNeeded(position) }
                } else {
                    adapter.notifyItemChanged(position)
                }
            }
        })
    }

    private fun updateHeader(pos: Int) {
        val it = items.getOrNull(pos)
        findViewById<TextView>(R.id.viewerTitle).text = it?.fileName() ?: ""
        val prefix = if (albumScoped) "Gallery  •  " else ""
        findViewById<TextView>(R.id.viewerCounter).text =
            if (it != null) "${prefix}${pos + 1} / ${items.size}  •  ${Media.formatBytes(it.sizeBytes())}" else ""

        // Context-aware ultra-clean top bar: for videos, hide all extra top buttons (moved into premium ⋮ Options menu)
        val localMode = !localPaths.isNullOrEmpty() || (it?.messageId ?: 0L) < 0L
        val isVid = it?.isVideo == true || it?.isVideoDocument == true
        val showExtraTop = !isVid
        btnFav.visibility = if (showExtraTop && !localMode) View.VISIBLE else View.GONE
        findViewById<View>(R.id.viewerDownload).visibility = if (showExtraTop && !localMode) View.VISIBLE else View.GONE
        findViewById<View>(R.id.viewerInfo).visibility = if (showExtraTop) View.VISIBLE else View.GONE
        findViewById<View>(R.id.viewerShare).visibility = if (showExtraTop) View.VISIBLE else View.GONE
        findViewById<View>(R.id.viewerDelete).visibility = if (showExtraTop) View.VISIBLE else View.GONE
        if (it != null) {
            if (!localMode) {
                val fav = Prefs.isFavorite(this, chatIdFor(it), it.messageId)
                btnFav.setImageResource(if (fav) R.drawable.ic_star else R.drawable.ic_star_outline)
                btnFav.setColorFilter(if (fav) 0xFFFFC107.toInt() else Color.WHITE)
            }
            btnRotatePhoto.visibility = if (it.isPhoto || it.isImageDocument) View.VISIBLE else View.GONE
            if (!isVid) {
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
        }

        // Filmstrip visibility & sync
        val showStrip = chromeVisible && !isLocked && items.size > 1 && (it?.isVideo != true && it?.isVideoDocument != true)
        filmstripRecycler.visibility = if (showStrip) View.VISIBLE else View.GONE
        if (items.size > 1) {
            filmstripAdapter.setSelected(pos)
            filmstripRecycler.smoothScrollToPosition(pos.coerceIn(0, items.size - 1))
        }
    }

    private fun toggleFavoriteCurrent() {
        val item = currentItem() ?: return
        if (isLocalMode()) {
            PremiumToast.make(this, "Favorites are for cloud files", Toast.LENGTH_SHORT).show()
            return
        }
        val added = Prefs.toggleFavorite(this, chatIdFor(item), item.messageId)
        btnFav.setImageResource(if (added) R.drawable.ic_star else R.drawable.ic_star_outline)
        btnFav.setColorFilter(if (added) 0xFFFFC107.toInt() else Color.WHITE)
        showHud(getString(if (added) R.string.added_favorite else R.string.removed_favorite))
    }

    @Volatile private var activeDownloadFileId: Int = 0
    private val prefetchedFileIds = HashSet<Int>()

    /**
     * Smart Lookahead Prefetch Engine (v35.1):
     * - Pre-downloads next 2 & prev 1 cloud photos (priority 18) for 0ms instant swiping.
     * - Pre-warms first 2 MB of next cloud video (priority 12) for instant ExoPlayer startup.
     * - Cancels stale prefetches outside the active neighborhood to keep bandwidth focused.
     */
    private fun prefetchNeighbors(pos: Int) {
        if (isLocalMode() || items.isEmpty()) return
        val keepIds = HashSet<Int>()
        items.getOrNull(pos)?.mainFile()?.id?.let { if (it != 0) keepIds.add(it) }

        val neighborOffsets = intArrayOf(1, 2, -1)
        for (off in neighborOffsets) {
            val nItem = items.getOrNull(pos + off) ?: continue
            val f = nItem.mainFile() ?: continue
            if (f.id == 0) continue
            keepIds.add(f.id)

            val alreadyLocal = localFileById[f.id]?.let { File(it).exists() && File(it).length() > 0L } == true ||
                (f.local?.isDownloadingCompleted == true && !f.local.path.isNullOrEmpty() && File(f.local.path).exists())
            if (alreadyLocal) continue

            if (nItem.isPhoto || nItem.isImageDocument) {
                if (prefetchedFileIds.add(f.id)) {
                    Td.send(TdApi.DownloadFile(f.id, 18, 0, 0, false), null)
                }
            } else if ((nItem.isVideo || nItem.isVideoDocument) && off == 1) {
                if (prefetchedFileIds.add(f.id)) {
                    val warmBytes = minOf(2L * 1024L * 1024L, nItem.sizeBytes().coerceAtLeast(1L))
                    Td.send(TdApi.DownloadFile(f.id, 12, 0, warmBytes, false), null)
                }
            }
        }

        val stale = prefetchedFileIds.filter { it !in keepIds }
        for (oldId in stale) {
            prefetchedFileIds.remove(oldId)
            if (oldId != activeStreamFileId && !DownloadTracker.isActiveFile(oldId)) {
                Td.send(TdApi.CancelDownloadFile(oldId, false), null)
            }
        }
    }

    private fun prepareItem(item: Media.Item?) {
        item ?: return
        val file = item.mainFile() ?: return
        val cid = chatIdFor(item)
        val valid = localFileById[file.id]?.takeIf { File(it).exists() && File(it).length() > 0L }
            ?: FileResolver.validLocalPath(this@ViewerActivity, cid, item)
        if (valid != null) {
            localFileById[file.id] = valid
            loadingOverlay.visibility = View.GONE
            return
        }
        if (item.isVideo || item.isVideoDocument || item.isAudio) {
            // Streams progressively via TdLibDataSource — no full download overlay needed
            cancelActiveDownload()
            loadingOverlay.visibility = View.GONE
            return
        }
        // Avoid cancelling & restarting an already-running download for the exact same file
        if (activeDownload != null && activeDownload?.get() == false && activeDownloadFileId == file.id) {
            return
        }
        beginPremiumDownload(item, file)
    }

    /**
     * Full-quality download with compact dual-ring overlay.
     * Guards against cancelled callbacks so switching pages or duplicate prepareItem calls
     * NEVER trigger a false "Check internet & try again" error.
     */
    private fun beginPremiumDownload(item: Media.Item, file: TdApi.File) {
        cancelActiveDownload()
        loadingOverlay.visibility = View.VISIBLE
        premiumLoading.resetIndeterminate()
        premiumLoading.startSpin()
        loadingPct.text = getString(R.string.loading_file)
        loadingSub.text = Media.formatBytes(item.sizeBytes())
        val flag = java.util.concurrent.atomic.AtomicBoolean(false)
        activeDownload = flag
        activeDownloadFileId = file.id
        val chat = chatIdFor(item)
        FileResolver.download(this@ViewerActivity, chat, item, flag,
            onProgress = { pct, done, total ->
                uiHandler.post {
                    if (isFinishing || isDestroyed || flag.get()) return@post
                    premiumLoading.setPercent(pct)
                    loadingPct.text = getString(R.string.downloading_pct, pct)
                    loadingSub.text = "${Media.formatBytes(done)} / ${Media.formatBytes(total)}"
                }
            },
            onResult = { path ->
                uiHandler.post {
                    if (isFinishing || isDestroyed || flag.get()) return@post
                    if (activeDownload === flag) {
                        activeDownload = null
                        activeDownloadFileId = 0
                    }
                    premiumLoading.stopSpin()
                    loadingOverlay.visibility = View.GONE
                    if (path != null) {
                        localFileById[file.id] = path
                        val pos = items.indexOfFirst { it.messageId == item.messageId }
                        if (pos >= 0) adapter.notifyItemChanged(pos)
                        maybeAutoOpen(item, path)
                    } else {
                        val pos = items.indexOfFirst { it.messageId == item.messageId }
                        if (pos == pager.currentItem) {
                            PremiumToast.make(this@ViewerActivity, R.string.download_failed, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            })
    }

    private fun cancelActiveDownload() {
        activeDownload?.set(true)
        activeDownload = null
        activeDownloadFileId = 0
        if (this::premiumLoading.isInitialized) premiumLoading.stopSpin()
    }

    private fun maybeAutoOpen(item: Media.Item, path: String) {
        val want = pendingOpenItem ?: return
        pendingOpenItem = null
        if (want.messageId != item.messageId) return
        openDocumentInternal(item, path)
    }

    private fun openDocumentInternal(item: Media.Item, path: String) {
        val fName = item.fileName()
        when (fName.substringAfterLast('.', "").lowercase()) {
            "zip" -> ZipViewerActivity.open(this@ViewerActivity, path, fName)
            "pdf" -> PdfViewerActivity.open(this@ViewerActivity, path, fName)
            else -> {
                if (SplitApkInstaller.isInstallableBundle(fName)) {
                    SplitApkInstaller.showInstallSheet(this@ViewerActivity, File(path))
                } else {
                    UniversalFileViewerActivity.open(this@ViewerActivity, path, fName)
                }
            }
        }
    }

    private fun currentItem(): Media.Item? = items.getOrNull(pager.currentItem)

    private fun isLocalMode(): Boolean = !localPaths.isNullOrEmpty() || (currentItem()?.messageId ?: 0L) < 0L

    private fun setChromeVisible(visible: Boolean) {
        chromeVisible = visible
        uiHandler.removeCallbacks(hideControlsRunnable)
        val targetVis = if (visible && !isLocked) View.VISIBLE else View.GONE
        topBar.visibility = targetVis
        val cur = currentItem()
        val showStrip = visible && !isLocked && items.size > 1 && cur?.isVideo != true
        filmstripRecycler.visibility = if (showStrip) View.VISIBLE else View.GONE
        activeVideoHolder?.let { h ->
            h.videoControls.visibility = targetVis
            h.centerControls.visibility = targetVis
            h.btnUnlock.visibility = if (isLocked) View.VISIBLE else View.GONE
        }
        val insetCtrl = WindowInsetsControllerCompat(window, window.decorView)
        if (visible && !isLocked) {
            insetCtrl.show(WindowInsetsCompat.Type.systemBars())
        } else {
            insetCtrl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            insetCtrl.hide(WindowInsetsCompat.Type.systemBars())
        }
        if (visible && !isLocked && (cur?.isVideo == true || cur?.isVideoDocument == true)) {
            uiHandler.postDelayed(hideControlsRunnable, 4000L)
        }
    }

    private fun showHud(text: String) {
        uiHandler.removeCallbacks(hideHudRunnable)
        gestureHud.text = text
        gestureHud.visibility = View.VISIBLE
        uiHandler.postDelayed(hideHudRunnable, 950L)
    }

    // ------------------------------------------------------------------
    // Actions: Download, Share, Info, Delete
    // ------------------------------------------------------------------

    /** Open With ▸ Device Apps: reuse cached local copy, else download, then premium app sheet. */
    private fun openWithCurrent(item: Media.Item) {
        val file = item.mainFile()
        val existing = file?.let { localFileById[it.id]?.takeIf { p -> File(p).exists() } }
            ?: FileResolver.validLocalPath(this@ViewerActivity, chatIdFor(item), item)
        if (!existing.isNullOrEmpty() && File(existing).exists()) {
            OpenWithHelper.show(this, File(existing), item.mimeType(), item.fileName())
            return
        }
        if (file == null) {
            PremiumToast.make(this, "File not available for external apps", Toast.LENGTH_SHORT).show()
            return
        }
        loadingOverlay.visibility = View.VISIBLE
        loadingPct.text = getString(R.string.downloading_to_save)
        Thread {
            val done = Td.downloadFileBlocking(chatIdFor(item), item.messageId, file.id, 300)
            val path = done?.local?.path
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                loadingOverlay.visibility = View.GONE
                if (!path.isNullOrEmpty() && File(path).exists()) {
                    localFileById[file.id] = path
                    OpenWithHelper.show(this@ViewerActivity, File(path), item.mimeType(), item.fileName())
                } else {
                    PremiumToast.make(this, R.string.err_td, Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    private fun downloadCurrent() {
        val item = currentItem() ?: return
        val file = item.mainFile() ?: return
        val existingPath = localFileById[file.id]?.takeIf { File(it).exists() }
            ?: FileResolver.validLocalPath(this@ViewerActivity, chatIdFor(item), item)
        if (!existingPath.isNullOrEmpty() && File(existingPath).exists()) {
            saveFileToGallery(item, File(existingPath))
            return
        }
        savingFileId = file.id
        loadingOverlay.visibility = View.VISIBLE
        loadingPct.text = getString(R.string.downloading_to_save)
        DownloadTracker.begin(this, file.id, item.fileName(), item.sizeBytes(), 0, 1)
        Thread {
            val done = Td.downloadFileBlocking(chatIdFor(item), item.messageId, file.id, 300)
            val path = done?.local?.path
            val ok = !path.isNullOrEmpty() && File(path).exists()
            DownloadTracker.finish(this, file.id, ok, item.fileName(), 1)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                savingFileId = 0
                loadingOverlay.visibility = View.GONE
                if (ok && path != null) {
                    localFileById[file.id] = path
                    saveFileToGallery(item, File(path))
                } else {
                    PremiumToast.make(this, R.string.err_td, Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    private fun saveFileToGallery(item: Media.Item, src: File) {
        try {
            val name = item.fileName()
            val mime = item.mimeType()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val (collection, relPath) = when {
                    item.isPhoto -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI to "${Environment.DIRECTORY_PICTURES}/TeleCloud"
                    item.isVideo -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI to "${Environment.DIRECTORY_MOVIES}/TeleCloud"
                    item.isAudio -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI to "${Environment.DIRECTORY_MUSIC}/TeleCloud"
                    else -> MediaStore.Downloads.EXTERNAL_CONTENT_URI to "${Environment.DIRECTORY_DOWNLOADS}/TeleCloud"
                }
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
                }
                val uri = contentResolver.insert(collection, values) ?: throw IllegalStateException()
                contentResolver.openOutputStream(uri)?.use { out ->
                    src.inputStream().use { it.copyTo(out) }
                }
            } else {
                @Suppress("DEPRECATION")
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "TeleCloud")
                dir.mkdirs()
                val dst = File(dir, name)
                src.inputStream().use { inp -> FileOutputStream(dst).use { out -> inp.copyTo(out) } }
            }
            PremiumToast.make(this, R.string.saved_to_downloads, Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            PremiumToast.make(this, R.string.err_td, Toast.LENGTH_SHORT).show()
        }
    }

    private fun shareCurrent() {
        val item = currentItem() ?: return
        val file = item.mainFile() ?: return
        val path = localFileById[file.id] ?: file.local?.path?.takeIf { file.local.isDownloadingCompleted }
        if (path.isNullOrEmpty() || !File(path).exists()) {
            PremiumToast.make(this, R.string.wait_download, Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", File(path))
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = item.mimeType()
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, item.fileName()))
        } catch (_: Exception) {
            PremiumToast.make(this, R.string.no_app_open, Toast.LENGTH_SHORT).show()
        }
    }

    private fun showInfoSheet() {
        val item = currentItem() ?: return
        val dims = item.dimensions()
        val sb = StringBuilder()
        sb.append("Name: ").append(item.fileName()).append("\n")
        sb.append("Size: ").append(Media.formatBytes(item.sizeBytes())).append("\n")
        sb.append("Type: ").append(item.mimeType()).append("\n")
        if (dims != null && dims.first > 0) {
            sb.append("Resolution: ").append(dims.first).append(" × ").append(dims.second).append("\n")
        }
        if (item.durationSec() > 0) {
            sb.append("Duration: ").append(Media.formatDuration(item.durationSec())).append("\n")
        }
        sb.append("Offline Cache: ").append(if (item.isCachedLocally()) "Available" else "Cloud only").append("\n")
        sb.append("Uploaded: ").append(Media.formatDateTime(item.date))
        // Real EXIF Metadata for cached photos
        if (item.isPhoto) {
            val f = item.mainFile()
            val path = f?.let { localFileById[it.id] ?: it.local?.path?.takeIf { p -> it.local.isDownloadingCompleted && !p.isNullOrEmpty() } }
            if (!path.isNullOrEmpty() && File(path).exists()) {
                try {
                    val exif = ExifInterface(path)
                    val make = exif.getAttribute(ExifInterface.TAG_MAKE)?.trim().orEmpty()
                    val model = exif.getAttribute(ExifInterface.TAG_MODEL)?.trim().orEmpty()
                    val cam = listOf(make, model).filter { it.isNotEmpty() }.joinToString(" ")
                    val fNum = exif.getAttribute(ExifInterface.TAG_F_NUMBER)?.let { "f/$it" }.orEmpty()
                    val iso = exif.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)?.let { "ISO $it" }.orEmpty()
                    val focal = exif.getAttribute(ExifInterface.TAG_FOCAL_LENGTH)?.let { "${it}mm" }.orEmpty()
                    if (cam.isNotEmpty()) sb.append("\nCamera: ").append(cam)
                    val spec = listOf(fNum, iso, focal).filter { it.isNotEmpty() }.joinToString(" • ")
                    if (spec.isNotEmpty()) sb.append("\nEXIF: ").append(spec)
                } catch (_: Exception) {}
            }
        }
        if (item.caption.isNotBlank()) {
            sb.append("\nCaption: ").append(item.caption)
        }
        val (dlg, body, root) = PremiumSheet.create(this, getString(R.string.file_info), item.fileName(), "ℹ️")
        // Premium info cards (row chips) instead of plain text dump
        fun infoRow(label: String, value: String) {
            if (value.isBlank()) return
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply {
                    setColor(0xFF151D2A.toInt())
                    cornerRadius = 14f * resources.displayMetrics.density
                }
                setPadding(
                    PremiumSheet.dp(this@ViewerActivity, 14),
                    PremiumSheet.dp(this@ViewerActivity, 10),
                    PremiumSheet.dp(this@ViewerActivity, 14),
                    PremiumSheet.dp(this@ViewerActivity, 10)
                )
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = PremiumSheet.dp(this@ViewerActivity, 8) }
            }
            row.addView(TextView(this).apply {
                text = label.uppercase()
                textSize = 10.5f
                setTextColor(0xFF64748B.toInt())
                letterSpacing = 0.06f
            })
            row.addView(TextView(this).apply {
                text = value
                textSize = 14f
                setTextColor(0xFFF1F5F9.toInt())
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setPadding(0, PremiumSheet.dp(this@ViewerActivity, 3), 0, 0)
                setTextIsSelectable(true)
            })
            body.addView(row)
        }
        infoRow("Name", item.fileName())
        infoRow("Size", Media.formatBytes(item.sizeBytes()))
        infoRow("Type", item.mimeType())
        if (dims != null && dims.first > 0) infoRow("Resolution", "${dims.first} × ${dims.second}")
        if (item.durationSec() > 0) infoRow("Duration", Media.formatDuration(item.durationSec()))
        infoRow("Cache", if (item.isCachedLocally()) "Available offline" else "Cloud only")
        infoRow("Uploaded", Media.formatDateTime(item.date))
        // parse optional camera lines from sb builder extras already appended
        val full = sb.toString()
        full.lineSequence().forEach { line ->
            when {
                line.startsWith("Camera: ") -> infoRow("Camera", line.removePrefix("Camera: "))
                line.startsWith("EXIF: ") -> infoRow("EXIF", line.removePrefix("EXIF: "))
                line.startsWith("Caption: ") -> infoRow("Caption", line.removePrefix("Caption: "))
            }
        }
        PremiumSheet.addOptionCard(body.context, body, PremiumSheet.OptionItem(getString(R.string.edit_caption), "Update caption on Telegram", "✏️")) {
            dlg.dismiss(); promptEditCaption(item)
        }
        PremiumSheet.addOptionCard(body.context, body, PremiumSheet.OptionItem("Open With ▸ Device Apps", "Download if needed, then pick any compatible device app", "📲")) {
            dlg.dismiss(); openWithCurrent(item)
        }
        if (!isLocalMode()) {
            PremiumSheet.addOptionCard(body.context, body, PremiumSheet.OptionItem("Smart Tags (#Travel, #NID…)", "Organize with searchable color-coded #tags", "🏷️")) {
                dlg.dismiss()
                MediaProActions.showSmartTagSheet(this, chatIdFor(item), item) {
                    updateHeader(pager.currentItem)
                }
            }
        }
        val lpPhoto = localFileById[item.mainFile()?.id ?: 0]?.takeIf { File(it).exists() }
            ?: item.mainFile()?.local?.path?.takeIf { File(it).exists() }
        if (item.isPhoto || item.isImageDocument) {
            PremiumSheet.addOptionCard(body.context, body, PremiumSheet.OptionItem("Full EXIF & GPS Map", "Camera lens, ISO, resolution & GPS location", "📷")) {
                dlg.dismiss()
                PhotoExifSheet.show(this, item, lpPhoto)
            }
            if (!lpPhoto.isNullOrEmpty() && File(lpPhoto).exists()) {
                PremiumSheet.addOptionCard(body.context, body, PremiumSheet.OptionItem("Share without EXIF / GPS", "Strip camera & location metadata before sharing", "🛡️")) {
                    dlg.dismiss()
                    PrivacyShareHelper.shareWithoutExif(this, File(lpPhoto))
                }
                PremiumSheet.addOptionCard(body.context, body, PremiumSheet.OptionItem("Set as Wallpaper", "Apply HD photo to Home or Lock Screen", "🖼️")) {
                    dlg.dismiss()
                    MediaProActions.showWallpaperSheet(this, lpPhoto)
                }
            }
            if (!isLocalMode()) {
                val otherPhoto = items.firstOrNull { it.messageId != item.messageId && (it.isPhoto || it.isImageDocument) }
                if (otherPhoto != null) {
                    PremiumSheet.addOptionCard(body.context, body, PremiumSheet.OptionItem("Compare with Next Photo", "Side-by-side zoom comparison & keep best", "⚖️")) {
                        dlg.dismiss()
                        PhotoCompareActivity.open(this, chatIdFor(item), item.messageId, chatIdFor(otherPhoto), otherPhoto.messageId)
                    }
                }
            }
        }
        if (item.isVideo || item.isVideoDocument) {
            val lpVid = localFileById[item.mainFile()?.id ?: 0]?.takeIf { File(it).exists() }
                ?: item.mainFile()?.local?.path?.takeIf { File(it).exists() }
            if (!lpVid.isNullOrEmpty()) {
                PremiumSheet.addOptionCard(body.context, body, PremiumSheet.OptionItem("Export current frame", "Save still JPEG at this timestamp", "📷")) {
                    dlg.dismiss()
                    MediaProActions.exportVideoFrame(this, lpVid, exoPlayer?.currentPosition ?: 0L)
                }
                PremiumSheet.addOptionCard(body.context, body, PremiumSheet.OptionItem("Export Short Clip (5s / 10s / 15s)", "Cut instant shareable clip from current moment", "🎞️")) {
                    dlg.dismiss()
                    MediaProActions.showShortClipSheet(this, lpVid, exoPlayer?.currentPosition ?: 0L)
                }
            }
        }
        if (item.isPhoto || item.isImageDocument) {
            PremiumSheet.addOptionCard(body.context, body, PremiumSheet.OptionItem("Visual Search (WebView)", "Yandex, Bing, Google & TinEye — works for Cloud & Local", "🔍")) {
                dlg.dismiss()
                val fid = item.mainFile()?.id ?: 0
                if (!lpPhoto.isNullOrEmpty() && File(lpPhoto).exists()) {
                    VisualSearchWebActivity.open(this, lpPhoto, "yandex", item.fileName())
                } else if (fid != 0) {
                    VisualSearchWebActivity.openCloud(this, chatIdFor(item), item.messageId, fid, lpPhoto, item.fileName(), "yandex")
                } else {
                    PremiumToast.make(this, "Photo is not ready for search yet", Toast.LENGTH_SHORT).show()
                }
            }
        }
        if (item.isPhoto && !lpPhoto.isNullOrEmpty() && File(lpPhoto).exists()) {
            PremiumSheet.addOptionCard(body.context, body, PremiumSheet.OptionItem(getString(R.string.photo_ai_tools), "Edit, Live OCR, QR Scan & Forward", "✨")) {
                dlg.dismiss()
                PremiumSheet.showOptions(
                    this,
                    getString(R.string.photo_ai_tools),
                    item.fileName(),
                    "✨",
                    listOf(
                        PremiumSheet.OptionItem(getString(R.string.edit_photo), "Crop, rotate & filters", "🎨"),
                        PremiumSheet.OptionItem("Visual Search", "Google Lens / Yandex / Bing — find similar photos", "🔍"),
                        PremiumSheet.OptionItem("Live Text Scan (OCR)", "Copy text, open links, call numbers & email", "📝"),
                        PremiumSheet.OptionItem(getString(R.string.scan_qr_photo), "Read QR / Barcode", "📷"),
                        PremiumSheet.OptionItem(getString(R.string.forward_to_folder), "Send copy to another Drive folder", "📤")
                    )
                ) { which ->
                    when (which) {
                        0 -> PhotoEditorActivity.open(this, lpPhoto, item.fileName(), chatIdFor(item))
                        1 -> VisualSearch.showSheet(this, lpPhoto, item.fileName())
                        2 -> PhotoExifSheet.showLiveOcrSheet(this, lpPhoto)
                        3 -> runPhotoBarcodeDialog(lpPhoto)
                        4 -> forwardCurrentToFolder(item)
                    }
                }
            }
        } else if (!isLocalMode()) {
            PremiumSheet.addOptionCard(body.context, body, PremiumSheet.OptionItem(getString(R.string.forward_to_folder), "Send copy to another Drive folder", "📤")) {
                dlg.dismiss(); forwardCurrentToFolder(item)
            }
        }
        if (!isLocalMode()) {
            PremiumSheet.addOptionCard(body.context, body, PremiumSheet.OptionItem("Send to Telegram User", "Search by phone number or @username", "✈️")) {
                dlg.dismiss()
                TelegramUserSendHelper.promptAndSend(this, chatIdFor(item), longArrayOf(item.messageId), item.fileName())
            }
            PremiumSheet.addOptionCard(body.context, body, PremiumSheet.OptionItem(getString(R.string.move_to_folder), "Move file & remove from current folder", "📦")) {
                dlg.dismiss(); moveCurrentToFolder(item)
            }
        }
        PremiumSheet.addOptionCard(body.context, body, PremiumSheet.OptionItem("Telegram AI & Smart Tools", "AI Translate, Speech-to-Text, OCR & Auto-Caption", "🤖")) {
            dlg.dismiss()
            val lp = item.mainFile()?.let { mf -> localFileById[mf.id] ?: mf.local?.path?.takeIf { File(it).exists() } }
            TelegramAiTools.showFileAiSheet(this, chatIdFor(item), item, lp, isLocalMode()) { newCap ->
                val idx = items.indexOfFirst { it.messageId == item.messageId }
                if (idx >= 0) items[idx] = items[idx].copy(caption = newCap)
            }
        }
        if (items.size > 1 && (item.isPhoto || item.isImageDocument)) {
            PremiumSheet.addOptionCard(
                body.context,
                body,
                PremiumSheet.OptionItem(
                    if (slideshowRunning) getString(R.string.slideshow_stop) else getString(R.string.slideshow_start),
                    if (slideshowRunning) "Currently playing slideshow" else "Auto-advance photos (3s / 5s / 10s)",
                    if (slideshowRunning) "⏹️" else "🎞️"
                )
            ) {
                dlg.dismiss()
                if (slideshowRunning) stopSlideshow() else promptSlideshow()
            }
        }
        dlg.show()
    }

    private fun chatIdFor(item: Media.Item): Long = if (item.chatId != 0L) item.chatId else chatId

    private fun moveCurrentToFolder(item: Media.Item) {
        val srcChatId = chatIdFor(item)
        val folders = Prefs.folders(this)
        val dests = mutableListOf<Pair<Long, String>>()
        val savedId = Td.savedChatId()
        if (srcChatId != savedId && savedId != 0L) dests.add(Pair(savedId, getString(R.string.saved_messages)))
        for (f in folders) {
            if (f.chatId != srcChatId) dests.add(Pair(f.chatId, f.title))
        }
        if (dests.isEmpty()) {
            PremiumToast.make(this, R.string.no_other_folders, Toast.LENGTH_SHORT).show()
            return
        }
        PremiumSheet.showOptions(
            this,
            getString(R.string.move_to_folder),
            item.fileName(),
            "📦",
            dests.map { PremiumSheet.OptionItem(it.second, "Move here & delete from current folder", "📁") }
        ) { which ->
            val destId = dests[which].first
            val destTitle = dests[which].second
            Thread {
                val fwd = Td.sendSync(TdApi.ForwardMessages().apply {
                    this.chatId = destId
                    this.fromChatId = srcChatId
                    this.messageIds = longArrayOf(item.messageId)
                    this.sendCopy = true
                }, 20)
                if (fwd is TdApi.Error || fwd == null) {
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            PremiumToast.make(this, (fwd as? TdApi.Error)?.message ?: getString(R.string.err_td), Toast.LENGTH_SHORT).show()
                        }
                    }
                    return@Thread
                }
                Td.sendSync(TdApi.DeleteMessages().apply {
                    this.chatId = srcChatId
                    this.messageIds = longArrayOf(item.messageId)
                    this.revoke = true
                }, 15)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    val idx = items.indexOfFirst { it.messageId == item.messageId && chatIdFor(it) == srcChatId }
                    if (idx >= 0) {
                        items.removeAt(idx)
                        adapter.notifyDataSetChanged()
                        filmstripAdapter.notifyDataSetChanged()
                    }
                    PremiumToast.make(this, getString(R.string.moved_done, destTitle), Toast.LENGTH_SHORT).show()
                    if (items.isEmpty()) finish() else updateHeader(pager.currentItem.coerceAtMost(items.size - 1))
                }
            }.start()
        }
    }

    private fun promptSlideshow() {
        val speedsOpt = listOf(
            PremiumSheet.OptionItem("Fast (3 seconds)", "Smooth photo showcase", "⚡"),
            PremiumSheet.OptionItem("Balanced (5 seconds)", "Recommended viewing pace", "🎞️"),
            PremiumSheet.OptionItem("Relaxed (10 seconds)", "Slow ambient slideshow", "🌙")
        )
        PremiumSheet.showOptions(this, getString(R.string.slideshow_start), "Choose photo interval", "🎞️", speedsOpt) { which ->
            slideshowIntervalMs = when (which) {
                0 -> 3000L
                2 -> 10000L
                else -> 5000L
            }
            slideshowRunning = true
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            setChromeVisible(false)
            showHud("▶ Slideshow (${slideshowIntervalMs / 1000}s) • Tap to stop")
            uiHandler.removeCallbacks(slideshowRunnable)
            uiHandler.postDelayed(slideshowRunnable, slideshowIntervalMs)
        }
    }

    private fun stopSlideshow() {
        if (!slideshowRunning) return
        slideshowRunning = false
        uiHandler.removeCallbacks(slideshowRunnable)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        showHud("⏹ Slideshow stopped")
    }

    private fun captureVideoFrame(holder: ViewerAdapter.VH) {
        val sv = holder.playerView.videoSurfaceView
        if (sv == null || sv.width <= 0 || sv.height <= 0) {
            PremiumToast.make(this, R.string.frame_failed, Toast.LENGTH_SHORT).show()
            return
        }
        val bmp = android.graphics.Bitmap.createBitmap(sv.width, sv.height, android.graphics.Bitmap.Config.ARGB_8888)
        fun saveBitmap(b: android.graphics.Bitmap) {
            Thread {
                try {
                    val name = "TeleCloud_Frame_${System.currentTimeMillis()}.png"
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val cv = ContentValues().apply {
                            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                            put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/TeleCloud")
                        }
                        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv)
                            ?: throw IllegalStateException("Insert failed")
                        contentResolver.openOutputStream(uri)?.use { out ->
                            b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
                        }
                    } else {
                        @Suppress("DEPRECATION")
                        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "TeleCloud").apply { mkdirs() }
                        FileOutputStream(File(dir, name)).use { out ->
                            b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
                        }
                    }
                    b.recycle()
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            PremiumToast.make(this, R.string.frame_saved, Toast.LENGTH_SHORT).show()
                        }
                    }
                } catch (_: Exception) {
                    b.recycle()
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            PremiumToast.make(this, R.string.frame_failed, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }.start()
        }
        when {
            sv is android.view.TextureView -> {
                val tb = sv.bitmap
                if (tb != null) {
                    bmp.recycle()
                    saveBitmap(tb)
                } else {
                    bmp.recycle()
                    PremiumToast.make(this, R.string.frame_failed, Toast.LENGTH_SHORT).show()
                }
            }
            sv is android.view.SurfaceView && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O -> {
                try {
                    android.view.PixelCopy.request(sv, bmp, { result ->
                        if (result == android.view.PixelCopy.SUCCESS) {
                            saveBitmap(bmp)
                        } else {
                            bmp.recycle()
                            runOnUiThread {
                                if (!isFinishing && !isDestroyed) PremiumToast.make(this, R.string.frame_failed, Toast.LENGTH_SHORT).show()
                            }
                        }
                    }, uiHandler)
                } catch (_: Exception) {
                    bmp.recycle()
                    PremiumToast.make(this, R.string.frame_failed, Toast.LENGTH_SHORT).show()
                }
            }
            else -> {
                bmp.recycle()
                PremiumToast.make(this, R.string.frame_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun promptEditCaption(item: Media.Item) {
        if (isLocalMode()) {
            PremiumToast.make(this, "Caption editing is for cloud files", Toast.LENGTH_SHORT).show()
            return
        }
        PremiumSheet.showInput(
            this,
            getString(R.string.edit_caption),
            item.fileName(),
            getString(R.string.upload_caption_hint),
            item.caption,
            getString(R.string.save)
        ) { newCap ->
            Thread {
                val req = TdApi.EditMessageCaption().apply {
                    chatId = chatIdFor(item)
                    messageId = item.messageId
                    caption = TdApi.FormattedText(newCap, emptyArray())
                }
                val res = Td.sendSync(req, 15)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (res is TdApi.Error) {
                        PremiumToast.make(this, res.message ?: getString(R.string.err_td), Toast.LENGTH_SHORT).show()
                    } else {
                        val idx = items.indexOfFirst { it.messageId == item.messageId }
                        if (idx >= 0) items[idx] = items[idx].copy(caption = newCap)
                        PremiumToast.make(this, R.string.caption_updated, Toast.LENGTH_SHORT).show()
                    }
                }
            }.start()
        }
    }

    private fun openCurrentInExternalPlayer() {
        val item = currentItem() ?: return
        val file = item.mainFile() ?: return
        val path = localFileById[file.id] ?: file.local?.path?.takeIf { file.local.isDownloadingCompleted }
        if (path.isNullOrEmpty() || !File(path).exists()) {
            PremiumToast.make(this, R.string.external_needs_cache, Toast.LENGTH_LONG).show()
            return
        }
        try {
            exoPlayer?.pause()
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", File(path))
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, item.mimeType().ifBlank { "video/*" })
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, getString(R.string.open_external_player)))
        } catch (_: Exception) {
            PremiumToast.make(this, R.string.no_app_open, Toast.LENGTH_SHORT).show()
        }
    }

    private fun forwardCurrentToFolder(item: Media.Item) {
        val folders = Prefs.folders(this)
        val dests = mutableListOf<Pair<Long, String>>()
        val srcCid = chatIdFor(item)
        val savedId = Td.savedChatId()
        if (srcCid != savedId) dests.add(Pair(savedId, getString(R.string.saved_messages)))
        for (f in folders) {
            if (f.chatId != srcCid) dests.add(Pair(f.chatId, f.title))
        }
        if (dests.isEmpty()) {
            PremiumToast.make(this, R.string.no_other_folders, Toast.LENGTH_SHORT).show()
            return
        }
        PremiumSheet.showOptions(
            this,
            getString(R.string.forward_to_folder),
            item.fileName(),
            "📤",
            dests.map { PremiumSheet.OptionItem(it.second, null, "📁") }
        ) { which ->
            val destId = dests[which].first
            Thread {
                val req = TdApi.ForwardMessages().apply {
                    this.chatId = destId
                    this.fromChatId = chatIdFor(item)
                    this.messageIds = longArrayOf(item.messageId)
                    this.sendCopy = true
                }
                val res = Td.sendSync(req, 20)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (res is TdApi.Error) PremiumToast.make(this, res.message ?: getString(R.string.err_td), Toast.LENGTH_SHORT).show()
                    else PremiumToast.make(this, getString(R.string.forwarded_done, dests[which].second), Toast.LENGTH_SHORT).show()
                }
            }.start()
        }
    }

    private fun deleteCurrent() {
        val item = currentItem() ?: return
        if (isLocalMode()) {
            val path = item.mainFile()?.local?.path
            PremiumSheet.showConfirm(
                this,
                "Delete Local File?",
                "Remove ${item.fileName()} from device storage?",
                "🗑️",
                "Delete",
                isDanger = true
            ) {
                if (!path.isNullOrEmpty()) {
                    try { File(path).delete() } catch (_: Exception) {}
                }
                val idx = pager.currentItem
                if (idx in items.indices) {
                    items.removeAt(idx)
                    adapter.notifyDataSetChanged()
                    filmstripAdapter.notifyDataSetChanged()
                }
                PremiumToast.make(this, "Deleted local file", Toast.LENGTH_SHORT).show()
                if (items.isEmpty()) finish() else updateHeader(pager.currentItem.coerceAtMost(items.size - 1))
            }
            return
        }
        val doDelete = {
            Td.send(TdApi.DeleteMessages().apply {
                chatId = chatIdFor(item)
                messageIds = longArrayOf(item.messageId)
                revoke = true
            }) { obj ->
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (obj is TdApi.Error) {
                        PremiumToast.make(this, R.string.err_td, Toast.LENGTH_SHORT).show()
                    } else {
                        releasePlayer()
                        val pos = items.indexOfFirst { it.messageId == item.messageId }
                        if (pos >= 0) {
                            items.removeAt(pos)
                            ids = ids.filter { it != item.messageId }.toLongArray()
                            adapter.notifyDataSetChanged()
                            filmstripAdapter.notifyDataSetChanged()
                            if (items.isEmpty()) finish()
                            else updateHeader(pager.currentItem.coerceAtMost(items.size - 1))
                        }
                    }
                }
            }
        }
        if (Prefs.confirmDelete(this)) {
            PremiumSheet.showConfirm(
                this,
                getString(R.string.delete),
                getString(R.string.delete_file_q, item.fileName()),
                "🗑️",
                getString(R.string.delete),
                isDanger = true
            ) { doDelete() }
        } else doDelete()
    }

    // ------------------------------------------------------------------
    // ExoPlayer Setup (Local or Telegram Streaming)
    // ------------------------------------------------------------------

    private fun startExoPlayerFor(item: Media.Item, videoHolder: ViewerAdapter.VH?, audioHolder: ViewerAdapter.VH?) {
        releasePlayer()
        val file = item.mainFile() ?: return
        val expectedSize = item.sizeBytes()
        fun isFullyDownloadedFile(p: String?): Boolean {
            if (p.isNullOrEmpty()) return false
            val fObj = File(p)
            if (!fObj.exists() || !fObj.isFile) return false
            if (isLocalMode()) return true
            return file.local?.isDownloadingCompleted == true &&
                (expectedSize <= 0L || fObj.length() >= expectedSize - 1024L)
        }
        val itemChatId = chatIdFor(item)
        val preservedOriginal = Prefs.originalPath(this, itemChatId, item.messageId)?.takeIf {
            val f = File(it); f.exists() && f.isFile && f.length() > 0L
        }
        val localPath = localFileById[file.id]?.takeIf { isFullyDownloadedFile(it) }
            ?: file.local?.path?.takeIf { isFullyDownloadedFile(it) }
            ?: preservedOriginal

        val loadControl = androidx.media3.exoplayer.DefaultLoadControl.Builder()
            .setBufferDurationsMs(12_000, 45_000, 350, 900)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
        val player = ExoPlayer.Builder(this).setLoadControl(loadControl).build()
        exoPlayer = player
        activeBoundMsgId = item.messageId
        activeVideoHolder = videoHolder
        activeAudioHolder = audioHolder

        if (videoHolder != null) {
            // Orientation is dictated by the video's own aspect ratio (locked):
            // portrait stays portrait, wide videos flip to landscape. No free
            // sensor rotation and no manual rotate — see onVideoSizeChanged.
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            videoHolder.playerView.player = player
            applyOrientationResizeMode(videoHolder.playerView)
        }

        if (!localPath.isNullOrEmpty()) {
            activeStreamFileId = 0
            player.setMediaItem(MediaItem.fromUri(Uri.fromFile(File(localPath))))
            videoHolder?.streamModeBadge?.text = "● Offline"
        } else {
            activeStreamFileId = file.id
            loadingOverlay.visibility = View.VISIBLE
            premiumLoading.resetIndeterminate()
            premiumLoading.startSpin()
            loadingPct.text = getString(R.string.streaming_ready)
            loadingSub.text = if (expectedSize > 0L) Media.formatBytes(expectedSize) else ""
            val streamUri = TdLibDataSource.buildUri(file.id, expectedSize, itemChatId, item.messageId)
            val source = ProgressiveMediaSource.Factory(TdLibDataSource.Factory())
                .createMediaSource(MediaItem.fromUri(streamUri))
            player.setMediaSource(source)
            videoHolder?.streamModeBadge?.text = "● Direct Stream"
        }

        player.playbackParameters = PlaybackParameters(speeds[currentSpeedIdx])
        player.volume = if (isMuted) 0f else 1f
        isLoopOne = item.animation != null
        player.repeatMode = if (isLoopOne) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF

        player.addListener(object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    // Lock to the video's own ratio: wide video -> landscape,
                    // tall/square video -> portrait. Fixed orientation, sensor ignored.
                    requestedOrientation = if (videoSize.width > videoSize.height)
                        ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                    else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                    applyOrientationResizeMode(videoHolder?.playerView)
                }
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_BUFFERING) {
                    loadingOverlay.visibility = View.VISIBLE
                    premiumLoading.resetIndeterminate()
                    premiumLoading.startSpin()
                    loadingPct.text = getString(R.string.streaming_ready)
                    loadingSub.text = if (expectedSize > 0L) Media.formatBytes(expectedSize) else ""
                } else {
                    premiumLoading.stopSpin()
                    loadingOverlay.visibility = View.GONE
                    if (state == Player.STATE_READY) {
                        if (streamRetryMsgId == item.messageId) streamRetryMsgId = 0L
                    } else if (state == Player.STATE_ENDED && !isLoopOne && Prefs.autoPlayNext(this@ViewerActivity)) {
                        val next = pager.currentItem + 1
                        if (next < items.size) {
                            pager.setCurrentItem(next, true)
                        } else if (albumScoped) {
                            exitAlbumBoundary()
                        }
                    }
                }
            }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                premiumLoading.stopSpin()
                loadingOverlay.visibility = View.GONE
                val resumeMs = player.currentPosition.coerceAtLeast(0L)
                if (streamRetryMsgId != item.messageId && !isLocalMode() && itemChatId != 0L && item.messageId > 0L) {
                    streamRetryMsgId = item.messageId
                    if (resumeMs > 3_000L) {
                        Prefs.savePlaybackPos(this@ViewerActivity, itemChatId, item.messageId, resumeMs, player.duration)
                    }
                    showHud("Reconnecting stream…")
                    Thread {
                        val freshMsg = Td.cast<TdApi.Message>(Td.sendSync(TdApi.GetMessage(itemChatId, item.messageId), 12))
                        val freshItem = freshMsg?.let { Media.Item.fromMessage(it) } ?: item
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            val pos = items.indexOfFirst { it.messageId == item.messageId }
                            if (pos >= 0) items[pos] = freshItem
                            if (currentItem()?.messageId == item.messageId) {
                                startExoPlayerFor(freshItem, videoHolder, audioHolder)
                            }
                        }
                    }.start()
                } else {
                    PremiumToast.make(this@ViewerActivity, "Stream interrupted. Check connection & try again", Toast.LENGTH_LONG).show()
                }
            }
        })

        // Resume Playback (Continue Watching)
        val savedPos = Prefs.getPlaybackPos(this, itemChatId, item.messageId)
        if (savedPos > 3_000L) {
            player.seekTo(savedPos)
            showHud("Resumed ${Media.formatDurationMs(savedPos)}")
        }
        player.prepare()
        player.playWhenReady = true
    }

    private fun showTrackSelectorDialog() {
        val player = exoPlayer ?: return
        val tracks = player.currentTracks
        val options = mutableListOf<Pair<String, () -> Unit>>()

        // Audio tracks
        for (group in tracks.groups) {
            if (group.type == C.TRACK_TYPE_AUDIO && group.length > 0) {
                for (i in 0 until group.length) {
                    val fmt = group.getTrackFormat(i)
                    val lang = fmt.language?.uppercase() ?: "Audio ${i + 1}"
                    val label = fmt.label?.takeIf { it.isNotBlank() } ?: lang
                    val selectedMark = if (group.isTrackSelected(i)) " ✓" else ""
                    options.add("🔊 Audio: $label$selectedMark" to {
                        val params = player.trackSelectionParameters.buildUpon()
                            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, i))
                            .build()
                        player.trackSelectionParameters = params
                        showHud("Audio: $label")
                    })
                }
            }
        }
        // Subtitle tracks
        var hasSubs = false
        for (group in tracks.groups) {
            if (group.type == C.TRACK_TYPE_TEXT && group.length > 0) {
                hasSubs = true
                for (i in 0 until group.length) {
                    val fmt = group.getTrackFormat(i)
                    val lang = fmt.language?.uppercase() ?: "Sub ${i + 1}"
                    val label = fmt.label?.takeIf { it.isNotBlank() } ?: lang
                    val selectedMark = if (group.isTrackSelected(i)) " ✓" else ""
                    options.add("💬 Subtitle: $label$selectedMark" to {
                        val params = player.trackSelectionParameters.buildUpon()
                            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, i))
                            .build()
                        player.trackSelectionParameters = params
                        showHud("Sub: $label")
                    })
                }
            }
        }
        if (hasSubs) {
            options.add("🚫 Disable Subtitles" to {
                val params = player.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                    .build()
                player.trackSelectionParameters = params
                showHud("Subtitles Off")
            })
        }

        if (options.isEmpty()) {
            PremiumToast.make(this, R.string.no_extra_tracks, Toast.LENGTH_SHORT).show()
            return
        }
        PremiumSheet.showOptions(
            this,
            getString(R.string.tracks_title),
            "Select audio or subtitle stream",
            "🎙️",
            options.map { PremiumSheet.OptionItem(it.first, null, "🎧") }
        ) { which -> options[which].second() }
    }

    // ------------------------------------------------------------------
    // Bottom Filmstrip Thumbnail Scrubber Adapter
    // ------------------------------------------------------------------

    inner class FilmstripAdapter : RecyclerView.Adapter<FilmstripAdapter.FVH>() {
        private var selectedIndex = 0

        fun setSelected(pos: Int) {
            val prev = selectedIndex
            selectedIndex = pos
            if (prev in items.indices) notifyItemChanged(prev)
            if (pos in items.indices) notifyItemChanged(pos)
        }

        inner class FVH(v: View) : RecyclerView.ViewHolder(v) {
            val container: View = v.findViewById(R.id.filmstripContainer)
            val thumb: ImageView = v.findViewById(R.id.filmstripThumb)
            val play: View = v.findViewById(R.id.filmstripPlay)
            val selectedRing: View = v.findViewById(R.id.filmstripSelectedRing)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): FVH =
            FVH(layoutInflater.inflate(R.layout.item_filmstrip, parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(holder: FVH, position: Int) {
            val item = items[position]
            val isCur = position == selectedIndex
            holder.selectedRing.visibility = if (isCur) View.VISIBLE else View.GONE
            holder.container.alpha = if (isCur) 1.0f else 0.55f
            holder.container.scaleX = if (isCur) 1.06f else 1.0f
            holder.container.scaleY = if (isCur) 1.06f else 1.0f
            holder.play.visibility = if (item.isVideo) View.VISIBLE else View.GONE

            val thumbFile = item.thumbFile()
            val localThumb = thumbFile?.local?.path?.takeIf { thumbFile.local.isDownloadingCompleted && !it.isNullOrEmpty() }
            if (!localThumb.isNullOrEmpty()) {
                Glide.with(this@ViewerActivity).load(File(localThumb)).override(120, 120).centerCrop().into(holder.thumb)
            } else {
                val bmp = Td.minithumbnail(item.miniBytes())
                if (bmp != null) holder.thumb.setImageBitmap(bmp)
                else holder.thumb.setImageResource(R.color.thumb_placeholder)
            }

            holder.itemView.setOnClickListener {
                if (position != pager.currentItem) {
                    pager.setCurrentItem(position, true)
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // ViewPager2 Adapter
    // ------------------------------------------------------------------

    inner class ViewerAdapter : RecyclerView.Adapter<ViewerAdapter.VH>() {

        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val image: ZoomImageView = v.findViewById(R.id.fullImage)
            val videoContainer: View = v.findViewById(R.id.videoContainer)
            val playerView: PlayerView = v.findViewById(R.id.playerView)
            val playerTouchLayer: View = v.findViewById(R.id.playerTouchLayer)
            val centerControls: View = v.findViewById(R.id.centerControls)
            val btnRewind: ImageButton = v.findViewById(R.id.btnRewind)
            val btnPlayPause: ImageButton = v.findViewById(R.id.btnPlayPause)
            val btnForward: ImageButton = v.findViewById(R.id.btnForward)
            val btnUnlock: ImageButton = v.findViewById(R.id.btnUnlock)
            val videoControls: View = v.findViewById(R.id.videoControls)
            val videoSeek: SeekBar = v.findViewById(R.id.videoSeek)
            val timeCurrent: TextView = v.findViewById(R.id.timeCurrent)
            val timeTotal: TextView = v.findViewById(R.id.timeTotal)
            val doubleTapLeft: View = v.findViewById(R.id.doubleTapLeft)
            val doubleTapLeftText: TextView = v.findViewById(R.id.doubleTapLeftText)
            val doubleTapRight: View = v.findViewById(R.id.doubleTapRight)
            val doubleTapRightText: TextView = v.findViewById(R.id.doubleTapRightText)
            val streamModeBadge: TextView = v.findViewById(R.id.streamModeBadge)
            val btnPlayerOptions: View = v.findViewById(R.id.btnPlayerOptions)
            val brightnessBarBox: View = v.findViewById(R.id.brightnessBarBox)
            val brightnessProgress: ProgressBar = v.findViewById(R.id.brightnessProgress)
            val volumeBarBox: View = v.findViewById(R.id.volumeBarBox)
            val volumeProgress: ProgressBar = v.findViewById(R.id.volumeProgress)

            val audioCard: View = v.findViewById(R.id.audioCard)
            val audioTitle: TextView = v.findViewById(R.id.audioTitle)
            val audioSub: TextView = v.findViewById(R.id.audioSub)
            val audioSeek: SeekBar = v.findViewById(R.id.audioSeek)
            val audioPlayPause: ImageButton = v.findViewById(R.id.audioPlayPause)
            val audioTime: TextView = v.findViewById(R.id.audioTime)
            val audioSpeedBtn: TextView = v.findViewById(R.id.audioSpeedBtn)

            val docCard: View = v.findViewById(R.id.docCard)
            val docIcon: ImageView = v.findViewById(R.id.docIcon)
            val docTitle: TextView = v.findViewById(R.id.docTitle)
            val docInfo: TextView = v.findViewById(R.id.docInfo)
            val docOpenBtn: Button = v.findViewById(R.id.docOpenBtn)
            val docDownloadBtn: Button = v.findViewById(R.id.docDownloadBtn)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(layoutInflater.inflate(R.layout.item_viewer, parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            val file = item.mainFile()
            val fullPath = file?.let { f ->
                localFileById[f.id]?.takeIf { File(it).exists() }
                    ?: FileResolver.validLocalPath(this@ViewerActivity, chatIdFor(item), item)
            }

            holder.image.visibility = View.GONE
            holder.videoContainer.visibility = View.GONE
            holder.audioCard.visibility = View.GONE
            holder.docCard.visibility = View.GONE

            when {
                (item.isPhoto || item.isImageDocument) -> {
                    holder.image.visibility = View.VISIBLE
                    holder.image.resetZoom()
                    if (position == pager.currentItem) activePhotoView = holder.image
                    holder.image.onSingleTap = {
                if (slideshowRunning) stopSlideshow()
                setChromeVisible(!chromeVisible)
            }
                    holder.image.onSwipeDownDismiss = { finish() }
                    holder.image.onSwipeUpInfo = {
                        val lp = localFileById[item.mainFile()?.id ?: 0] ?: item.mainFile()?.local?.path
                        PhotoExifSheet.show(this@ViewerActivity, item, lp)
                    }
            holder.image.onSwipeDragProgress = { p ->
                val alphaByte = ((1f - p * 0.82f) * 255f).toInt().coerceIn(40, 255)
                window.decorView.setBackgroundColor(Color.argb(alphaByte, 0, 0, 0))
                topBar.alpha = (1f - p * 2.5f).coerceIn(0f, 1f)
            }
                    holder.image.onZoomChanged = { scale ->
                        if (scale > 1.05f) {
                            val label = if (scale >= 9.95f) "10×" else String.format("%.1f×", scale)
                            showHud(label)
                        }
                    }
                    if (!fullPath.isNullOrEmpty() && File(fullPath).exists()) {
                        Glide.with(this@ViewerActivity)
                            .load(File(fullPath))
                            .dontAnimate()
                            .placeholder(holder.image.drawable)
                            .into(holder.image)
                    } else {
                        val tf = item.thumbFile()
                        val thumbPath = tf?.local?.path?.takeIf {
                            tf.local?.isDownloadingCompleted == true && File(it).exists()
                        }
                        if (!thumbPath.isNullOrEmpty()) {
                            Glide.with(this@ViewerActivity).load(File(thumbPath)).into(holder.image)
                        } else {
                            Td.minithumbnail(item.miniBytes())?.let { holder.image.setImageBitmap(it) }
                        }
                        if (position == pager.currentItem) prepareItem(item)
                    }
                }
                (item.isVideo || item.isVideoDocument) -> {
                    holder.videoContainer.visibility = View.VISIBLE
                    wireVideoControls(holder)
                    if (position == pager.currentItem) {
                        if (exoPlayer == null || activeBoundMsgId != item.messageId) {
                            startExoPlayerFor(item, holder, null)
                        } else {
                            activeVideoHolder = holder
                            holder.playerView.player = exoPlayer
                            applyOrientationResizeMode(holder.playerView)
                        }
                        setChromeVisible(true)
                    }
                }
                item.isAudio -> {
                    holder.audioCard.visibility = View.VISIBLE
                    holder.audioTitle.text = item.audio?.title?.takeIf { it.isNotBlank() } ?: item.fileName()
                    holder.audioSub.text = "${Media.formatDuration(item.durationSec())}  •  ${Media.formatBytes(item.sizeBytes())}"
                    wireAudioControls(holder)
                    if (position == pager.currentItem) {
                        startExoPlayerFor(item, null, holder)
                    }
                }
                else -> {
                    holder.docCard.visibility = View.VISIBLE
                    val fName = item.fileName()
                    val ext = fName.substringAfterLast('.', "").lowercase()
                    val isZip = ext == "zip"
                    val isPdf = ext == "pdf"
                    val isText = ext in setOf("txt", "md", "json", "xml", "kt", "java", "py", "js", "ts", "html", "css", "csv", "log", "yml", "yaml", "sh", "gradle")
                    holder.docIcon.setImageResource(if (isZip) R.drawable.ic_zip else R.drawable.ic_attachment)
                    holder.docTitle.text = fName
                    holder.docInfo.text = "${Media.formatBytes(item.sizeBytes())}  •  ${Media.formatDate(item.date)}"
                    val extLower = fName.substringAfterLast('.', "").lowercase()
                    holder.docOpenBtn.text = getString(
                        when {
                            isZip -> R.string.open_zip_in_app
                            isPdf -> R.string.open_pdf_in_app
                            else -> UniversalFileViewerActivity.isSupportedLabel(extLower)
                        }
                    )
                    holder.docDownloadBtn.setOnClickListener { downloadCurrent() }
                    holder.docOpenBtn.setOnClickListener {
                        if (!fullPath.isNullOrEmpty() && File(fullPath).exists()) {
                            openDocumentInternal(item, fullPath)
                        } else {
                            pendingOpenItem = item
                            if (file != null) beginPremiumDownload(item, file)
                            PremiumToast.make(this@ViewerActivity, R.string.downloading, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        }

        private fun wireVideoControls(holder: VH) {
            holder.timeTotal.setOnClickListener { showRemainingTime = !showRemainingTime }
            holder.btnPlayPause.setOnClickListener {
                val p = exoPlayer ?: return@setOnClickListener
                if (p.isPlaying) p.pause() else p.play()
                setChromeVisible(true)
            }
            holder.btnRewind.setOnClickListener {
                val p = exoPlayer ?: return@setOnClickListener
                p.seekTo((p.currentPosition - 10_000L).coerceAtLeast(0L))
                showHud("« 10s")
                setChromeVisible(true)
            }
            holder.btnForward.setOnClickListener {
                val p = exoPlayer ?: return@setOnClickListener
                val max = p.duration.takeIf { it > 0L } ?: Long.MAX_VALUE
                p.seekTo((p.currentPosition + 10_000L).coerceAtMost(max))
                showHud("10s »")
                setChromeVisible(true)
            }
            holder.btnPlayerOptions.setOnClickListener {
                showPlayerOptionsGrid(holder)
            }
            holder.btnUnlock.setOnClickListener {
                isLocked = false
                setChromeVisible(true)
                showHud(getString(R.string.player_unlocked))
            }
            holder.videoSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                private var scrubStartMs = 0L
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        val p = exoPlayer ?: return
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
                    scrubStartMs = exoPlayer?.currentPosition ?: 0L
                    uiHandler.removeCallbacks(hideControlsRunnable)
                }
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    setChromeVisible(true)
                }
            })

            val dpVal = { v: Int -> (v * resources.displayMetrics.density).toInt() }
            holder.videoControls.setPadding(
                dpVal(16) + latestInsetLeft,
                dpVal(14),
                dpVal(16) + latestInsetRight,
                dpVal(14) + latestInsetBottom
            )

            fun triggerRipple(view: View, label: TextView, text: String) {
                label.text = text
                view.animate().cancel()
                view.alpha = 0f
                view.scaleX = 0.84f
                view.scaleY = 0.84f
                view.visibility = View.VISIBLE
                view.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(120L).withEndAction {
                    view.animate().alpha(0f).setStartDelay(240L).setDuration(180L).withEndAction {
                        view.visibility = View.GONE
                    }.start()
                }.start()
            }

            holder.playerTouchLayer.setOnTouchListener(
                VideoGestureTouchHelper(
                    activity = this@ViewerActivity,
                    targetView = holder.playerTouchLayer,
                    playerProvider = { exoPlayer },
                    playerViewProvider = { holder.playerView },
                    isLockedProvider = { isLocked },
                    onSingleTap = {
                        if (isLocked) {
                            holder.btnUnlock.visibility = View.VISIBLE
                        } else {
                            setChromeVisible(!chromeVisible)
                        }
                    },
                    onShowHud = { txt -> showHud(txt) },
                    onHideHudDelayed = { ms ->
                        uiHandler.removeCallbacks(hideHudRunnable)
                        uiHandler.postDelayed(hideHudRunnable, ms)
                    },
                    onBrightnessVisual = { pct, vis ->
                        holder.brightnessBarBox.visibility = if (vis) View.VISIBLE else View.GONE
                        if (vis) holder.brightnessProgress.progress = pct
                    },
                    onVolumeVisual = { pct, vis ->
                        holder.volumeBarBox.visibility = if (vis) View.VISIBLE else View.GONE
                        if (vis) holder.volumeProgress.progress = pct
                    },
                    onDoubleTapRipple = { isRight, totalSec ->
                        if (isRight) {
                            triggerRipple(holder.doubleTapRight, holder.doubleTapRightText, "+${totalSec}s")
                        } else {
                            triggerRipple(holder.doubleTapLeft, holder.doubleTapLeftText, "-${totalSec}s")
                        }
                    },
                    onAspectZoomChanged = { zoomed ->
                        resizeIdx = if (zoomed) 2 else 0
                    },
                    onSeekPreview = { posMs, durMs ->
                        if (durMs > 0L) {
                            holder.videoSeek.progress = ((posMs * 1000L) / durMs).toInt().coerceIn(0, 1000)
                            holder.timeCurrent.text = Media.formatDurationMs(posMs)
                        }
                    }
                )
            )
        }

        private fun wireAudioControls(holder: VH) {
            holder.audioSpeedBtn.text = "${speeds[currentSpeedIdx]}x"
            holder.audioPlayPause.setOnClickListener {
                val p = exoPlayer ?: return@setOnClickListener
                if (p.isPlaying) p.pause() else p.play()
            }
            holder.audioSpeedBtn.setOnClickListener {
                currentSpeedIdx = (currentSpeedIdx + 1) % speeds.size
                val spd = speeds[currentSpeedIdx]
                exoPlayer?.playbackParameters = PlaybackParameters(spd)
                holder.audioSpeedBtn.text = "${spd}x"
            }
            holder.audioSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        val p = exoPlayer ?: return
                        val dur = p.duration
                        if (dur > 0L) p.seekTo((dur * progress) / 1000L)
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }

        private fun showInAppTextReader(name: String, file: File) {
            val content = try {
                if (file.length() > 512_000L) file.readText(Charsets.UTF_8).take(120_000) + "\n\n[Truncated]"
                else file.readText(Charsets.UTF_8)
            } catch (_: Exception) { "" }
            val scroll = ScrollView(this@ViewerActivity)
            val tv = TextView(this@ViewerActivity).apply {
                text = content
                typeface = android.graphics.Typeface.MONOSPACE
                textSize = 12f
                setTextColor(Color.WHITE)
                setPadding(32, 24, 32, 24)
                setTextIsSelectable(true)
            }
            scroll.addView(tv)
            val (dlg, body, root) = PremiumSheet.create(this@ViewerActivity, name, "Text preview", "📄")
            body.addView(scroll)
            root.addView(PremiumSheet.primaryButton(this@ViewerActivity, getString(R.string.copy_caption)) {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText(name, content))
                PremiumToast.make(this@ViewerActivity, R.string.copied, Toast.LENGTH_SHORT).show()
                dlg.dismiss()
            })
            dlg.show()
        }

        private fun openDoc(item: Media.Item, path: String) {
            try {
                val uri = FileProvider.getUriForFile(this@ViewerActivity, "$packageName.fileprovider", File(path))
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, item.mimeType())
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(intent, item.fileName()))
            } catch (_: Exception) {
                PremiumToast.make(this@ViewerActivity, R.string.no_app_open, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun runPhotoOcrDialog(path: String) {
        PremiumToast.make(this, R.string.ocr_scanning, Toast.LENGTH_SHORT).show()
        AiGalleryEngine.extractTextNow(path) { txt ->
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (txt.isBlank()) {
                    PremiumToast.make(this, R.string.ocr_no_text, Toast.LENGTH_SHORT).show()
                } else {
                    PremiumSheet.showConfirm(
                        this,
                        getString(R.string.ocr_extract_text),
                        txt,
                        "📝",
                        getString(R.string.copy_text),
                        isDanger = false
                    ) {
                        val cm = getSystemService(android.content.ClipboardManager::class.java)
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("OCR", txt))
                        PremiumToast.make(this, R.string.copied_clipboard, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun showPlayerOptionsGrid(holder: ViewerAdapter.VH) {
        val d = resources.displayMetrics.density
        val cur = currentItem()
        val modeLabel = holder.streamModeBadge.text?.toString()?.takeIf { it.isNotBlank() } ?: ""
        val subLine = listOfNotNull(
            modeLabel.takeIf { it.isNotEmpty() },
            cur?.let { Media.formatBytes(it.sizeBytes()) }
        ).joinToString("  •  ")

        val (dlg, body, _) = PremiumSheet.create(
            this,
            cur?.fileName() ?: getString(R.string.player_options_title),
            subLine.ifEmpty { null },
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

        val isLooping = exoPlayer?.repeatMode == Player.REPEAT_MODE_ONE
        val autoNext = Prefs.autoPlayNext(this)
        val bgOn = Prefs.bgAudioPlay(this)

        addTile("⚡", "Speed", "${speeds[currentSpeedIdx]}x", currentSpeedIdx != 2) {
            PremiumSheet.showSingleChoice(
                this,
                getString(R.string.playback_speed),
                null,
                speeds.map { "${it}x" },
                currentSpeedIdx
            ) { which ->
                currentSpeedIdx = which
                val spd = speeds[currentSpeedIdx]
                exoPlayer?.playbackParameters = PlaybackParameters(spd)
                showHud("Speed ${spd}x")
            }
        }
        addTile("🎙", "Tracks", "Audio/Sub") {
            showTrackSelectorDialog()
        }
        addTile("🔁", "Loop", if (isLooping) "ON" else "OFF", isLooping) {
            isLoopOne = !isLoopOne
            exoPlayer?.repeatMode = if (isLoopOne) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            showHud(if (isLoopOne) "Loop Single ON" else "Loop OFF")
        }
        addTile("⏭", "Auto-Next", if (autoNext) "ON" else "OFF", autoNext) {
            val nextVal = !Prefs.autoPlayNext(this)
            Prefs.setAutoPlayNext(this, nextVal)
            showHud(if (nextVal) "Auto-Play Next ON" else "Auto-Play Next OFF")
        }
        addTile("🎧", "BG Audio", if (bgOn) "ON" else "OFF", bgOn) {
            val next = !Prefs.bgAudioPlay(this)
            Prefs.setBgAudioPlay(this, next)
            showHud(if (next) "Background Audio ON" else "Background Audio OFF")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            addTile("📺", "PiP", "Float Window") {
                enterPipIfSupported()
            }
        }
        addTile("🔒", "Lock", "Touch Lock") {
            isLocked = true
            setChromeVisible(false)
            showHud(getString(R.string.player_locked))
        }
        addTile("📐", "Resize", resizeNames[resizeIdx]) {
            resizeIdx = (resizeIdx + 1) % resizeModes.size
            holder.playerView.resizeMode = resizeModes[resizeIdx]
            showHud(resizeNames[resizeIdx])
        }
        addTile(if (isMuted) "🔇" else "🔊", "Audio", if (isMuted) "Muted" else "On", isMuted) {
            isMuted = !isMuted
            exoPlayer?.volume = if (isMuted) 0f else 1f
            showHud(if (isMuted) "Muted" else "Unmuted")
        }
        addTile("🎬", "External", "MX / VLC") {
            openCurrentInExternalPlayer()
        }
        addTile("✂️", "Trim", "Lossless Cut") {
            val cur = items.getOrNull(pager.currentItem)
            val lp = cur?.mainFile()?.local?.path
            if (cur != null && !lp.isNullOrEmpty() && File(lp).exists()) {
                VideoTrimmerActivity.open(this, lp, cur.fileName(), chatIdFor(cur))
            } else {
                PremiumToast.make(this, R.string.trim_download_first, Toast.LENGTH_SHORT).show()
            }
        }
        addTile("💾", "Save", "To Device") {
            downloadCurrent()
        }
        addTile("📸", "Snapshot", "Save Frame") {
            captureVideoFrame(holder)
        }
        if (!isLocalMode()) {
            addTile("✈️", "Send User", "By Phone") {
                currentItem()?.let { cur ->
                    TelegramUserSendHelper.promptAndSend(this, chatIdFor(cur), longArrayOf(cur.messageId), cur.fileName())
                }
            }
            addTile("📦", "Move", "Other Folder") {
                currentItem()?.let { moveCurrentToFolder(it) }
            }
        }
        addTile("🤖", "TG AI", "Translate/AI") {
            currentItem()?.let { cur ->
                val lp = cur.mainFile()?.let { mf -> localFileById[mf.id] ?: mf.local?.path?.takeIf { File(it).exists() } }
                TelegramAiTools.showFileAiSheet(this, chatIdFor(cur), cur, lp, isLocalMode()) { newCap ->
                    val idx = items.indexOfFirst { it.messageId == cur.messageId }
                    if (idx >= 0) items[idx] = items[idx].copy(caption = newCap)
                }
            }
        }
        if (!isLocalMode() && cur != null) {
            val cid = chatIdFor(cur)
            val isFav = Prefs.isFavorite(this, cid, cur.messageId)
            addTile(if (isFav) "⭐" else "☆", "Favorite", if (isFav) "Saved" else "Add", isFav) {
                toggleFavoriteCurrent()
            }
            val itemTags = TagManager.tagsFor(this, cid, cur.messageId)
            addTile("🏷️", "Tags", if (itemTags.isEmpty()) "Add Tag" else "${itemTags.size} Active", itemTags.isNotEmpty()) {
                TagManager.showTagSheet(this, cid, cur.messageId, cur.fileName())
            }
        }
        addTile("📤", "Share", "Send File") {
            shareCurrent()
        }
        addTile("ℹ️", "Info", "Details") {
            showInfoSheet()
        }
        addTile("🗑️", "Delete", "Remove") {
            deleteCurrent()
        }

        body.addView(grid)
        dlg.show()
    }

    private fun runPhotoBarcodeDialog(path: String) {
        PremiumToast.make(this, R.string.scan_qr_scanning, Toast.LENGTH_SHORT).show()
        AiGalleryEngine.scanBarcodeNow(path) { codes ->
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (codes.isEmpty()) {
                    PremiumToast.make(this, R.string.scan_qr_none, Toast.LENGTH_SHORT).show()
                } else {
                    val joined = codes.joinToString("\n\n")
                    val first = codes.first()
                    val (dlg, body, root) = PremiumSheet.create(this, getString(R.string.scan_qr_photo), "Detected code", "📷")
                    body.addView(TextView(this).apply {
                        text = joined; textSize = 14f; setTextColor(Color.WHITE); setTextIsSelectable(true)
                        setPadding(0, 0, 0, PremiumSheet.dp(this@ViewerActivity, 12))
                    })
                    if (first.startsWith("http://") || first.startsWith("https://")) {
                        PremiumSheet.addOptionCard(this, body, PremiumSheet.OptionItem("Open Link", first, "🔗")) {
                            dlg.dismiss()
                            try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(first))) } catch (_: Exception) {}
                        }
                    }
                    root.addView(PremiumSheet.primaryButton(this, getString(R.string.copy_text)) {
                        val cm = getSystemService(android.content.ClipboardManager::class.java)
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("QR", joined))
                        PremiumToast.make(this, R.string.copied_clipboard, Toast.LENGTH_SHORT).show()
                        dlg.dismiss()
                    })
                    dlg.show()
                }
            }
        }
    }
}
