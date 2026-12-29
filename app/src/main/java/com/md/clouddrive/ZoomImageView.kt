package com.md.clouddrive

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Matrix
import android.graphics.PointF
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import androidx.appcompat.widget.AppCompatImageView
import kotlin.math.abs

/**
 * Google-Photos-grade pinch-to-zoom, double-tap zoom, smooth pan, 90° rotation.
 * Cooperates cleanly with ViewPager2:
 * - At 1x: horizontal swipe pages ViewPager2; vertical downward drag dismisses; upward flick opens info.
 * - When zoomed: pans smoothly; releases ViewPager2 intercept at left/right edges so user can still swipe pages.
 * - Multi-touch safe: tracks active pointer across ACTION_POINTER_DOWN/UP so lifting a finger never jumps.
 */
class ZoomImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : AppCompatImageView(context, attrs, defStyleAttr) {

    var onSingleTap: (() -> Unit)? = null
    var onSwipeDownDismiss: (() -> Unit)? = null
    var onSwipeUpInfo: (() -> Unit)? = null
    /** Invoked with 0f..1f drag progress while swiping down to dismiss. */
    var onSwipeDragProgress: ((progress: Float) -> Unit)? = null
    /** Invoked with relative zoom (1.0 = fit) during pinch / double-tap. */
    var onZoomChanged: ((scale: Float) -> Unit)? = null

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()

    private var downRawX = 0f
    private var downRawY = 0f
    private var dismissTriggered = false
    private var isSwipeDragging = false
    private var activePointerId = MotionEvent.INVALID_POINTER_ID

    private val drawMatrix = Matrix()
    private val matrixValues = FloatArray(9)
    private var baseScale = 1f
    private var currentScale = 1f
    private var rotationDeg = 0f
    private val minZoom = 1f
    private val maxZoom = 6f

    private var isDragging = false
    private val lastTouch = PointF()
    private var zoomAnimator: ValueAnimator? = null
    private var isScaling = false

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
            isScaling = true
            cancelSwipeDismissIfActive()
            parent?.requestDisallowInterceptTouchEvent(true)
            return true
        }

        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val target = (currentScale * detector.scaleFactor).coerceIn(minZoom * 0.90f, maxZoom * 1.08f)
            val delta = target / currentScale
            currentScale = target
            drawMatrix.postScale(delta, delta, detector.focusX, detector.focusY)
            fixTranslation()
            imageMatrix = drawMatrix
            onZoomChanged?.invoke(currentScale.coerceIn(minZoom, maxZoom))
            return true
        }

        override fun onScaleEnd(detector: ScaleGestureDetector) {
            isScaling = false
            when {
                currentScale < minZoom -> animateZoomTo(minZoom, detector.focusX, detector.focusY, bounce = true)
                currentScale > maxZoom -> animateZoomTo(maxZoom, detector.focusX, detector.focusY, bounce = true)
                else -> onZoomChanged?.invoke(currentScale)
            }
        }
    })

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            onSingleTap?.invoke()
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            val target = if (currentScale > 1.35f) 1f else 2.75f
            animateZoomTo(target, e.x, e.y, bounce = false)
            return true
        }
    })

    init {
        scaleType = ScaleType.MATRIX
    }

    override fun setImageDrawable(drawable: Drawable?) {
        super.setImageDrawable(drawable)
        rotationDeg = 0f
        post { fitToScreen() }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        fitToScreen()
    }

    fun resetZoom() {
        rotationDeg = 0f
        translationY = 0f
        scaleX = 1f
        scaleY = 1f
        alpha = 1f
        fitToScreen()
        onZoomChanged?.invoke(1f)
    }

    fun currentZoom(): Float = currentScale

    /** Rotate photo 90° clockwise and refit cleanly to the viewport. */
    fun rotate90() {
        rotationDeg = (rotationDeg + 90f) % 360f
        fitToScreen()
        onZoomChanged?.invoke(1f)
    }

    private fun effectiveDrawableSize(): Pair<Float, Float> {
        val d = drawable ?: return 0f to 0f
        val dw = d.intrinsicWidth.toFloat()
        val dh = d.intrinsicHeight.toFloat()
        return if (rotationDeg == 90f || rotationDeg == 270f) dh to dw else dw to dh
    }

    private fun fitToScreen() {
        val d = drawable ?: return
        val vw = width.toFloat()
        val vh = height.toFloat()
        val dw = d.intrinsicWidth.toFloat()
        val dh = d.intrinsicHeight.toFloat()
        if (vw <= 0f || vh <= 0f || dw <= 0f || dh <= 0f) return

        val (effW, effH) = effectiveDrawableSize()
        val scale = minOf(vw / effW, vh / effH)
        baseScale = scale
        currentScale = 1f

        drawMatrix.reset()
        drawMatrix.postTranslate(-dw / 2f, -dh / 2f)
        if (rotationDeg != 0f) drawMatrix.postRotate(rotationDeg)
        drawMatrix.postScale(scale, scale)
        drawMatrix.postTranslate(vw / 2f, vh / 2f)
        imageMatrix = drawMatrix
    }

    private fun animateZoomTo(targetScale: Float, focusX: Float, focusY: Float, bounce: Boolean = false) {
        zoomAnimator?.cancel()
        val startScale = currentScale
        zoomAnimator = ValueAnimator.ofFloat(startScale, targetScale).apply {
            duration = if (bounce) 260L else 220L
            interpolator = if (bounce) OvershootInterpolator(1.12f) else DecelerateInterpolator()
            addUpdateListener { anim ->
                val next = anim.animatedValue as Float
                val factor = if (currentScale == 0f) 1f else next / currentScale
                currentScale = next
                drawMatrix.postScale(factor, factor, focusX, focusY)
                fixTranslation()
                imageMatrix = drawMatrix
                onZoomChanged?.invoke(currentScale.coerceIn(minZoom, maxZoom))
            }
            start()
        }
    }

    private fun cancelSwipeDismissIfActive() {
        if (isSwipeDragging) {
            isSwipeDragging = false
            animate().translationY(0f).scaleX(1f).scaleY(1f).setDuration(140L).start()
            onSwipeDragProgress?.invoke(0f)
        }
    }

    private fun fixTranslation() {
        val d = drawable ?: return
        val vw = width.toFloat()
        val vh = height.toFloat()
        drawMatrix.getValues(matrixValues)
        val pts = floatArrayOf(0f, 0f, d.intrinsicWidth.toFloat(), d.intrinsicHeight.toFloat())
        drawMatrix.mapPoints(pts)
        val left = minOf(pts[0], pts[2])
        val right = maxOf(pts[0], pts[2])
        val top = minOf(pts[1], pts[3])
        val bottom = maxOf(pts[1], pts[3])
        var dx = 0f
        var dy = 0f
        val contentWidth = right - left
        val contentHeight = bottom - top
        if (contentWidth <= vw) {
            dx = vw / 2f - (left + right) / 2f
        } else {
            if (left > 0) dx = -left
            if (right < vw) dx = vw - right
        }
        if (contentHeight <= vh) {
            dy = vh / 2f - (top + bottom) / 2f
        } else {
            if (top > 0) dy = -top
            if (bottom < vh) dy = vh - bottom
        }
        if (dx != 0f || dy != 0f) {
            drawMatrix.postTranslate(dx, dy)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activePointerId = event.getPointerId(0)
                downRawX = event.rawX
                downRawY = event.rawY
                dismissTriggered = false
                isSwipeDragging = false
                lastTouch.set(event.x, event.y)
                isDragging = currentScale > 1.05f
                parent?.requestDisallowInterceptTouchEvent(currentScale > 1.05f)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                // Multi-touch started (pinch): immediately cancel swipe-down & prevent ViewPager2 hijack
                cancelSwipeDismissIfActive()
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                if (isScaling || event.pointerCount > 1) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
                val idx = event.findPointerIndex(activePointerId).takeIf { it >= 0 } ?: 0
                val curX = event.getX(idx)
                val curY = event.getY(idx)
                if (currentScale > 1.05f) {
                    val dx = curX - lastTouch.x
                    val dy = curY - lastTouch.y
                    // Allow ViewPager2 to take over when user drags horizontally past the image edge
                    val hittingEdge = abs(dx) > abs(dy) * 1.4f && (
                        (dx > 0 && !canScrollHorizontallyCompat(-1)) ||
                        (dx < 0 && !canScrollHorizontallyCompat(1))
                    )
                    if (hittingEdge) {
                        parent?.requestDisallowInterceptTouchEvent(false)
                    } else {
                        drawMatrix.postTranslate(dx, dy)
                        fixTranslation()
                        imageMatrix = drawMatrix
                        parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    lastTouch.set(curX, curY)
                } else if (!dismissTriggered) {
                    val dy = event.rawY - downRawY
                    val dx = abs(event.rawX - downRawX)
                    if (!isSwipeDragging && dy > touchSlop * 1.6f && dy > dx * 1.8f) {
                        isSwipeDragging = true
                        parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    if (isSwipeDragging) {
                        val clampedDy = dy.coerceAtLeast(0f)
                        val progress = (clampedDy / 420f).coerceIn(0f, 1f)
                        translationY = clampedDy
                        val sc = 1f - (progress * 0.24f)
                        scaleX = sc
                        scaleY = sc
                        onSwipeDragProgress?.invoke(progress)
                    } else {
                        parent?.requestDisallowInterceptTouchEvent(false)
                    }
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                // Seamlessly hand off tracking to remaining pointer so panning never jumps
                val pointerIndex = event.actionIndex
                val pointerId = event.getPointerId(pointerIndex)
                if (pointerId == activePointerId) {
                    val newIndex = if (pointerIndex == 0) 1 else 0
                    if (newIndex < event.pointerCount) {
                        activePointerId = event.getPointerId(newIndex)
                        lastTouch.set(event.getX(newIndex), event.getY(newIndex))
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val upDy = event.rawY - downRawY
                val upDx = abs(event.rawX - downRawX)
                if (event.actionMasked == MotionEvent.ACTION_UP &&
                    !isSwipeDragging && !isScaling && currentScale <= 1.05f &&
                    upDy < -140f && abs(upDy) > upDx * 1.6f
                ) {
                    onSwipeUpInfo?.invoke()
                }
                isDragging = false
                activePointerId = MotionEvent.INVALID_POINTER_ID
                if (isSwipeDragging) {
                    isSwipeDragging = false
                    if (translationY > 170f && !dismissTriggered) {
                        dismissTriggered = true
                        animate().translationY(height.toFloat() * 0.6f).alpha(0f).scaleX(0.68f).scaleY(0.68f)
                            .setDuration(150L)
                            .withEndAction { onSwipeDownDismiss?.invoke() }
                            .start()
                    } else {
                        animate().translationY(0f).scaleX(1f).scaleY(1f).setDuration(180L)
                            .setInterpolator(DecelerateInterpolator()).start()
                        onSwipeDragProgress?.invoke(0f)
                    }
                }
                parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return true
    }

    /** ViewPager2 cooperation: allow horizontal swipe when not zoomed or at edge. */
    fun canScrollHorizontallyCompat(direction: Int): Boolean {
        if (currentScale <= 1.05f) return false
        val d = drawable ?: return false
        val pts = floatArrayOf(0f, 0f, d.intrinsicWidth.toFloat(), d.intrinsicHeight.toFloat())
        drawMatrix.mapPoints(pts)
        val left = minOf(pts[0], pts[2])
        val right = maxOf(pts[0], pts[2])
        return if (direction < 0) left < -2f else right > width + 2f
    }
}
