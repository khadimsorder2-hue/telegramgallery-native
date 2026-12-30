package com.md.clouddrive

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.AudioManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.Settings
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.ScaleGestureDetector
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewConfiguration
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs

/**
 * Shared Pro Video Utilities (v32.0):
 * 1. VideoPlaybackStore: LRU per-video resume position persistence (SharedPreferences, max 160 items)
 * 2. VideoFrameCapturer: 1-tap PixelCopy hardware frame snapshot saved to Pictures/TeleCloud/
 * 3. VideoGestureTouchHelper: Full YouTube + MX Player Pro gesture controller:
 *    - Left vertical swipe: Brightness (reads actual system brightness baseline, vertical bar callback)
 *    - Right vertical swipe: Media Volume (smooth fine-grained drag, vertical bar callback)
 *    - Horizontal swipe (center area): MX Player Pro smooth scrub/seek with live time + delta preview
 *    - Edge horizontal swipe (<24dp from screen edges): passes through to ViewPager2 for next/prev video
 *    - Consecutive double-tap Left / Right: YouTube-style cumulative -10s/-20s/-30s & +10s/+20s/+30s with ripple
 *    - Double-tap Center: Play / Pause toggle
 *    - Long-press hold: YouTube 2.0× Speed boost while held, restores exact speed on release
 *    - Pinch-to-Zoom (2 fingers): Zoom-to-Fill vs Fit aspect ratio toggle
 *    - Single-tap: Cleanly toggles player chrome (or shows Unlock button when locked)
 */
object VideoPlaybackStore {
    private const val PREFS = "telecloud_video_positions"
    private const val KEY = "positions_json"
    private const val MAX_ITEMS = 160

    fun save(ctx: Context, key: String, posMs: Long, durationMs: Long) {
        if (durationMs == C.TIME_UNSET || durationMs < 15_000L) return
        val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val obj = try { JSONObject(sp.getString(KEY, "{}") ?: "{}") } catch (_: Exception) { JSONObject() }
        if (posMs < 5_000L || posMs > (durationMs * 0.95).toLong()) {
            obj.remove(key)
        } else {
            obj.put(key, posMs)
            if (obj.length() > MAX_ITEMS) {
                val first = obj.keys().next()
                obj.remove(first)
            }
        }
        sp.edit().putString(KEY, obj.toString()).apply()
    }

    fun get(ctx: Context, key: String): Long {
        val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val obj = try { JSONObject(sp.getString(KEY, "{}") ?: "{}") } catch (_: Exception) { return 0L }
        return obj.optLong(key, 0L)
    }

    fun formatMs(ms: Long): String {
        val sec = (ms / 1000L).coerceAtLeast(0L)
        val h = sec / 3600L
        val m = (sec % 3600L) / 60L
        val s = sec % 60L
        return if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%02d:%02d", m, s)
    }
}

object VideoFrameCapturer {
    fun capture(activity: Activity, playerView: PlayerView, baseName: String) {
        val surface = playerView.videoSurfaceView
        if (surface is SurfaceView && surface.width > 0 && surface.height > 0) {
            val bmp = Bitmap.createBitmap(surface.width, surface.height, Bitmap.Config.ARGB_8888)
            try {
                PixelCopy.request(surface, bmp, { result ->
                    if (result == PixelCopy.SUCCESS) {
                        saveBitmapToGallery(activity, bmp, baseName)
                    } else {
                        bmp.recycle()
                        activity.runOnUiThread {
                            PremiumToast.make(activity, "Snapshot unavailable on this codec", Toast.LENGTH_SHORT).show()
                        }
                    }
                }, Handler(Looper.getMainLooper()))
            } catch (_: Exception) {
                bmp.recycle()
            }
        } else if (surface is TextureView) {
            val bmp = surface.bitmap
            if (bmp != null) saveBitmapToGallery(activity, bmp, baseName)
        } else {
            PremiumToast.make(activity, "Video surface not ready", Toast.LENGTH_SHORT).show()
        }
    }

    private fun saveBitmapToGallery(activity: Activity, bmp: Bitmap, baseName: String) {
        Thread {
            try {
                val safe = baseName.substringBeforeLast('.').replace(Regex("[^A-Za-z0-9_-]"), "_").take(40)
                val fileName = "Snap_${safe}_${System.currentTimeMillis()}.jpg"
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val cv = ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                        put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/TeleCloud")
                    }
                    val uri = activity.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv)
                    if (uri != null) {
                        activity.contentResolver.openOutputStream(uri)?.use { out ->
                            bmp.compress(Bitmap.CompressFormat.JPEG, 95, out)
                        }
                    }
                } else {
                    @Suppress("DEPRECATION")
                    val dir = File(
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                        "TeleCloud"
                    ).apply { mkdirs() }
                    FileOutputStream(File(dir, fileName)).use { out ->
                        bmp.compress(Bitmap.CompressFormat.JPEG, 95, out)
                    }
                }
                bmp.recycle()
                activity.runOnUiThread {
                    UiPolish.hapticConfirm(activity.window.decorView)
                    PremiumToast.make(activity, "Frame saved to Pictures/TeleCloud", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                bmp.recycle()
                activity.runOnUiThread {
                    PremiumToast.make(activity, "Snapshot failed: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }
}

/**
 * YouTube + MX Player Pro style touch gesture handler for Media3 ExoPlayer.
 */
@OptIn(UnstableApi::class)
class VideoGestureTouchHelper(
    private val activity: Activity,
    private val targetView: View,
    private val playerProvider: () -> ExoPlayer?,
    private val playerViewProvider: () -> PlayerView? = { null },
    private val isLockedProvider: () -> Boolean,
    private val onSingleTap: () -> Unit,
    private val onShowHud: (String) -> Unit,
    private val onHideHudDelayed: (Long) -> Unit,
    private val onBrightnessVisual: ((percent: Int, visible: Boolean) -> Unit)? = null,
    private val onVolumeVisual: ((percent: Int, visible: Boolean) -> Unit)? = null,
    private val onDoubleTapRipple: ((isRight: Boolean, totalSec: Int) -> Unit)? = null,
    private val onAspectZoomChanged: ((zoomed: Boolean) -> Unit)? = null,
    private val onSeekPreview: ((posMs: Long, durMs: Long) -> Unit)? = null
) : View.OnTouchListener {

    private val audioManager = activity.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val touchSlop = ViewConfiguration.get(activity).scaledTouchSlop.toFloat()
    private val density = activity.resources.displayMetrics.density
    private val edgeMarginPx = 24f * density
    private val handler = Handler(Looper.getMainLooper())

    private enum class DragMode { NONE, BRIGHTNESS, VOLUME, SEEK, DISMISS }
    private var dragMode = DragMode.NONE
    private var downX = 0f
    private var downY = 0f
    private var startBrightness = 0.5f
    private var startVolume = 0
    private var maxVolume = 15
    private var seekStartPos = 0L
    private var pendingSeekPos = -1L

    private var inSpeedBoost = false
    private var previousSpeed = 1f
    private var isPinching = false
    private var pinchAccum = 1f

    // YouTube-style consecutive multi-tap seek accumulator
    private var tapSeekDir = 0 // -1 left, +1 right
    private var tapSeekTotalSec = 0
    private var lastDoubleTapMs = 0L
    private val resetTapSeekRunnable = Runnable {
        tapSeekDir = 0
        tapSeekTotalSec = 0
    }

    private val scaleDetector = ScaleGestureDetector(activity, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
            if (isLockedProvider()) return false
            isPinching = true
            pinchAccum = 1f
            dragMode = DragMode.NONE
            targetView.parent?.requestDisallowInterceptTouchEvent(true)
            return true
        }

        override fun onScale(detector: ScaleGestureDetector): Boolean {
            if (isLockedProvider()) return false
            pinchAccum *= detector.scaleFactor
            return true
        }

        override fun onScaleEnd(detector: ScaleGestureDetector) {
            isPinching = false
            if (isLockedProvider()) return
            val pv = playerViewProvider()
            if (pinchAccum > 1.12f) {
                pv?.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                onAspectZoomChanged?.invoke(true)
                UiPolish.hapticTick(targetView)
                onShowHud("Zoomed to Fill")
                onHideHudDelayed(900L)
            } else if (pinchAccum < 0.88f) {
                pv?.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                onAspectZoomChanged?.invoke(false)
                UiPolish.hapticTick(targetView)
                onShowHud("Original Fit")
                onHideHudDelayed(900L)
            }
        }
    })

    private val gestureDetector = GestureDetector(activity, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            // If user is in the middle of rapid YouTube consecutive taps, treat as another +10s/-10s
            val now = System.currentTimeMillis()
            if (!isLockedProvider() && tapSeekDir != 0 && (now - lastDoubleTapMs) < 620L) {
                val w = targetView.width.coerceAtLeast(1)
                val side = if (e.x < w * 0.40f) -1 else if (e.x > w * 0.60f) 1 else 0
                if (side == tapSeekDir) {
                    performSeekStep(side)
                    return true
                }
            }
            onSingleTap()
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (isLockedProvider()) return true
            val p = playerProvider() ?: return true
            val w = targetView.width.coerceAtLeast(1)
            when {
                e.x < w * 0.38f -> performSeekStep(-1)
                e.x > w * 0.62f -> performSeekStep(1)
                else -> {
                    if (p.isPlaying) {
                        p.pause()
                        onShowHud("⏸ Paused")
                    } else {
                        p.play()
                        onShowHud("▶ Playing")
                    }
                    UiPolish.hapticTick(targetView)
                    onHideHudDelayed(750L)
                }
            }
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            if (isLockedProvider() || dragMode != DragMode.NONE || isPinching) return
            val p = playerProvider() ?: return
            if (p.isPlaying) {
                previousSpeed = p.playbackParameters.speed
                p.playbackParameters = PlaybackParameters(2.0f)
                inSpeedBoost = true
                targetView.parent?.requestDisallowInterceptTouchEvent(true)
                UiPolish.hapticLongPress(targetView)
                onShowHud("2.0× Speed ⏩")
            }
        }
    })

    private fun performSeekStep(dir: Int) {
        val p = playerProvider() ?: return
        val now = System.currentTimeMillis()
        if (dir == tapSeekDir && (now - lastDoubleTapMs) < 750L) {
            tapSeekTotalSec += 10
        } else {
            tapSeekDir = dir
            tapSeekTotalSec = 10
        }
        lastDoubleTapMs = now
        handler.removeCallbacks(resetTapSeekRunnable)
        handler.postDelayed(resetTapSeekRunnable, 750L)

        val deltaMs = dir * 10_000L
        val dur = if (p.duration > 0L) p.duration else Long.MAX_VALUE
        val next = (p.currentPosition + deltaMs).coerceIn(0L, dur)
        p.seekTo(next)
        UiPolish.hapticTick(targetView)
        onDoubleTapRipple?.invoke(dir > 0, tapSeekTotalSec)
        val prefix = if (dir < 0) "⏪ -${tapSeekTotalSec}s" else "⏩ +${tapSeekTotalSec}s"
        onShowHud("$prefix  •  ${VideoPlaybackStore.formatMs(next)}")
        onHideHudDelayed(850L)
    }

    private fun readCurrentBrightness(): Float {
        val lpVal = activity.window.attributes.screenBrightness
        if (lpVal in 0.01f..1.0f) return lpVal
        return try {
            val sys = Settings.System.getInt(activity.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128)
            (sys / 255f).coerceIn(0.05f, 1.0f)
        } catch (_: Exception) {
            0.5f
        }
    }

    override fun onTouch(v: View, event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)

        if (isLockedProvider()) return true

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                dragMode = DragMode.NONE
                pendingSeekPos = -1L
                val w = v.width.coerceAtLeast(1)
                val nearEdge = downX < edgeMarginPx || downX > w - edgeMarginPx
                // Claim touches in center area so MX-style horizontal seek works cleanly inside ViewPager2;
                // leave outer 24dp edges free so user can swipe next/prev video in ViewPager2.
                v.parent?.requestDisallowInterceptTouchEvent(!nearEdge)

                startBrightness = readCurrentBrightness()
                maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                startVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                seekStartPos = playerProvider()?.currentPosition ?: 0L
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                dragMode = DragMode.NONE
                v.parent?.requestDisallowInterceptTouchEvent(true)
            }

            MotionEvent.ACTION_MOVE -> {
                if (inSpeedBoost || isPinching || event.pointerCount > 1) return true
                val dx = event.x - downX
                val dy = downY - event.y // positive = swipe up
                val w = v.width.coerceAtLeast(1)
                val nearEdge = downX < edgeMarginPx || downX > w - edgeMarginPx
                if (nearEdge) return true

                if (dragMode == DragMode.NONE) {
                    if (abs(dy) > touchSlop * 1.3f && abs(dy) > abs(dx) * 1.3f) {
                        // Center zone swipe-down dismisses the player; left/right zones keep brightness/volume
                        dragMode = if (dy < 0f && downX in (w * 0.36f)..(w * 0.64f)) {
                            DragMode.DISMISS
                        } else if (downX < w * 0.5f) {
                            DragMode.BRIGHTNESS
                        } else {
                            DragMode.VOLUME
                        }
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                    } else if (abs(dx) > touchSlop * 1.5f && abs(dx) > abs(dy) * 1.3f) {
                        val dur = playerProvider()?.duration ?: 0L
                        if (dur > 0L) {
                            dragMode = DragMode.SEEK
                            v.parent?.requestDisallowInterceptTouchEvent(true)
                        }
                    }
                }

                when (dragMode) {
                    DragMode.BRIGHTNESS -> {
                        val h = (v.height * 0.62f).coerceAtLeast(1f)
                        val nextB = (startBrightness + (dy / h)).coerceIn(0.02f, 1.0f)
                        val lp = activity.window.attributes
                        lp.screenBrightness = nextB
                        activity.window.attributes = lp
                        val pct = (nextB * 100f).toInt().coerceIn(1, 100)
                        onBrightnessVisual?.invoke(pct, true)
                        onShowHud("☀ Brightness $pct%")
                    }
                    DragMode.VOLUME -> {
                        val h = (v.height * 0.62f).coerceAtLeast(1f)
                        val deltaRatio = dy / h
                        val nextV = (startVolume + (deltaRatio * maxVolume)).toInt().coerceIn(0, maxVolume)
                        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, nextV, 0)
                        val pct = ((nextV * 100) / maxVolume).coerceIn(0, 100)
                        onVolumeVisual?.invoke(pct, true)
                        val icon = if (nextV == 0) "🔇" else "🔊"
                        onShowHud("$icon Volume $pct%")
                    }
                    DragMode.SEEK -> {
                        val p = playerProvider()
                        val dur = p?.duration ?: 0L
                        if (p != null && dur > 0L) {
                            val spanMs = minOf(dur, 120_000L).coerceAtLeast(15_000L)
                            val deltaMs = ((dx / w.toFloat()) * spanMs).toLong()
                            pendingSeekPos = (seekStartPos + deltaMs).coerceIn(0L, dur)
                            val sign = if (deltaMs >= 0L) "+" else "-"
                            val deltaSec = abs(deltaMs) / 1000L
                            onSeekPreview?.invoke(pendingSeekPos, dur)
                            onShowHud("${VideoPlaybackStore.formatMs(pendingSeekPos)}  ($sign${deltaSec}s)")
                        }
                    }
                    DragMode.DISMISS -> {
                        val pullDown = (-dy).coerceAtLeast(0f)
                        val threshold = 110f * density
                        val progress = (pullDown / (threshold * 1.6f)).coerceIn(0f, 1f)
                        playerViewProvider()?.translationY = pullDown * 0.55f
                        playerViewProvider()?.alpha = (1f - progress * 0.45f).coerceIn(0.45f, 1f)
                        if (pullDown >= threshold) {
                            onShowHud("↓ Release to close")
                        }
                    }
                    DragMode.NONE -> Unit
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragMode == DragMode.DISMISS) {
                    val pullDown = (event.y - downY).coerceAtLeast(0f)
                    val pv = playerViewProvider()
                    if (event.actionMasked == MotionEvent.ACTION_UP && pullDown >= 110f * density) {
                        activity.finish()
                    } else {
                        pv?.animate()?.translationY(0f)?.alpha(1f)?.setDuration(160L)?.start()
                        onHideHudDelayed(150L)
                    }
                }
                if (inSpeedBoost) {
                    inSpeedBoost = false
                    playerProvider()?.playbackParameters = PlaybackParameters(previousSpeed)
                    onHideHudDelayed(250L)
                }
                if (dragMode == DragMode.SEEK && pendingSeekPos >= 0L) {
                    playerProvider()?.seekTo(pendingSeekPos)
                    onHideHudDelayed(500L)
                }
                if (dragMode == DragMode.BRIGHTNESS) {
                    onBrightnessVisual?.invoke(0, false)
                    onHideHudDelayed(600L)
                }
                if (dragMode == DragMode.VOLUME) {
                    onVolumeVisual?.invoke(0, false)
                    onHideHudDelayed(600L)
                }
                dragMode = DragMode.NONE
                pendingSeekPos = -1L
                v.parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return true
    }
}
