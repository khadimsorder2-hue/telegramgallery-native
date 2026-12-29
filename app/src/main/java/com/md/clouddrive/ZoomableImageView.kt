package com.md.clouddrive

import android.content.Context
import android.graphics.Matrix
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import androidx.appcompat.widget.AppCompatImageView
import kotlin.math.max
import kotlin.math.min

/**
 * Premium pinch-zoom photo view: two-finger zoom (1x–4x),
 * pan with edge clamping, double-tap to toggle zoom.
 * Cooperates with ViewPager2 horizontal swipes: taps pass through
 * while at 1x; zoomed state consumes touches and pans.
 */
class ZoomableImageView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : AppCompatImageView(context, attrs) {

    private val matrixValues = FloatArray(9)
    private var minScale = 1f
    private var maxScale = 4f

    private var scaleDetector = ScaleGestureDetector(context, object :
        ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(det: ScaleGestureDetector): Boolean {
            postScale(det.scaleFactor, det.focusX, det.focusY)
            return true
        }
    })

    private var gestureDetector = GestureDetector(context, object :
        GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true

        override fun onDoubleTap(e: MotionEvent): Boolean {
            val cur = currentScale()
            if (cur > minScale + 0.05f) {
                animateTo(minScale, width / 2f, height / 2f)
            } else {
                animateTo(2.5f, e.x, e.y)
            }
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (currentScale() > minScale + 0.01f) {
                parent?.requestDisallowInterceptTouchEvent(true)
                postTranslate(-dx, -dy)
                clamp()
                return true
            }
            return false
        }
    })

    private fun currentScale(): Float {
        imageMatrix.getValues(matrixValues)
        return matrixValues[Matrix.MSCALE_X]
    }

    private fun postScale(factor: Float, fx: Float, fy: Float) {
        val m = imageMatrix
        m.postScale(factor, factor, fx, fy)
        val s = currentScale()
        if (s != minScale) {
            val clamped = s.coerceIn(minScale, maxScale)
            if (clamped != s) {
                val fix = clamped / s
                m.postScale(fix, fix, fx, fy)
            }
        }
        imageMatrix = m
        clamp()
    }

    private fun postTranslate(dx: Float, dy: Float) {
        val m = imageMatrix
        m.postTranslate(dx, dy)
        imageMatrix = m
    }

    private fun animateTo(target: Float, fx: Float, fy: Float) {
        val start = currentScale()
        val anim = android.animation.ValueAnimator.ofFloat(start, target)
        anim.duration = 180
        anim.addUpdateListener { a ->
            val s = a.animatedValue as Float
            val cur = currentScale()
            if (cur > 0f) {
                val factor = s / cur
                val m = imageMatrix
                m.postScale(factor, factor, fx, fy)
                imageMatrix = m
                clamp()
            }
        }
        anim.start()
    }

    /** Keep the image on screen while zoomed/panned. */
    private fun clamp() {
        val m = imageMatrix
        m.getValues(matrixValues)
        val scale = matrixValues[Matrix.MSCALE_X]
        val dw = drawable?.intrinsicWidth ?: return
        val dh = drawable?.intrinsicHeight ?: return
        if (dw <= 0 || dh <= 0) return
        val vw = width.toFloat()
        val vh = height.toFloat()
        val w = dw * scale
        val h = dh * scale
        var tx = matrixValues[Matrix.MTRANS_X]
        var ty = matrixValues[Matrix.MTRANS_Y]
        tx = if (w <= vw) (vw - w) / 2f else min(0f, max(vw - w, tx))
        ty = if (h <= vh) (vh - h) / 2f else min(0f, max(vh - h, ty))
        m.postTranslate(tx - matrixValues[Matrix.MTRANS_X], ty - matrixValues[Matrix.MTRANS_Y])
        imageMatrix = m
    }

    /** Reset to fit when the page is rebound to a new photo. */
    fun resetZoom() {
        scaleType = ScaleType.FIT_CENTER
        imageMatrix = Matrix()
    }

    val isZoomed: Boolean get() = currentScale() > minScale + 0.02f

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (drawable == null) return super.onTouchEvent(event)
        val zoomed = currentScale() > minScale + 0.02f
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE ->
                if (zoomed) parent?.requestDisallowInterceptTouchEvent(true)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                parent?.requestDisallowInterceptTouchEvent(false)
        }
        // while zoomed, consume so the pager does not steal the pan;
        // at 1x pass through so taps toggle the chrome and pager swipes work
        return if (zoomed) true else super.onTouchEvent(event)
    }
}
