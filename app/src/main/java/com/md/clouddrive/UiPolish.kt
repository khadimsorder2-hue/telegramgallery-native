package com.md.clouddrive

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator

/**
 * Premium tactile micro-interactions & Haptic Feedback Hierarchy (v31.0).
 * - Soft scale + overshoot press; safe tag key; never blocks clicks.
 * - API 26–34 safe HapticFeedbackConstants (respects system haptic settings).
 */
object UiPolish {

    private val SPRING_TAG = Any()

    fun hapticTick(view: View?) {
        if (view == null) return
        val code = if (Build.VERSION.SDK_INT >= 34) {
            HapticFeedbackConstants.SEGMENT_TICK
        } else {
            HapticFeedbackConstants.CLOCK_TICK
        }
        view.performHapticFeedback(code)
    }

    fun hapticConfirm(view: View?) {
        if (view == null) return
        val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.CONFIRM
        } else {
            HapticFeedbackConstants.VIRTUAL_KEY
        }
        view.performHapticFeedback(code)
    }

    fun hapticReject(view: View?) {
        if (view == null) return
        val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.REJECT
        } else {
            HapticFeedbackConstants.LONG_PRESS
        }
        view.performHapticFeedback(code)
    }

    fun hapticLongPress(view: View?) {
        view?.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }

    @SuppressLint("ClickableViewAccessibility")
    fun attachSpringPress(view: View, downScale: Float = 0.97f) {
        if (view.getTag(SPRING_TAG.hashCode()) == true) return
        view.setTag(SPRING_TAG.hashCode(), true)
        view.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate().cancel()
                    v.animate()
                        .scaleX(downScale)
                        .scaleY(downScale)
                        .alpha(0.92f)
                        .setDuration(90L)
                        .setInterpolator(DecelerateInterpolator(1.4f))
                        .start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().cancel()
                    v.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .alpha(1f)
                        .setDuration(200L)
                        .setInterpolator(OvershootInterpolator(1.35f))
                        .start()
                }
            }
            false // never consume — clicks/long-clicks still fire
        }
    }

    fun polishTree(root: View?) {
        if (root == null) return
        val clickable = root.isClickable || root is android.widget.Button ||
            root is android.widget.ImageButton ||
            root is com.google.android.material.floatingactionbutton.FloatingActionButton
        if (clickable && root.getTag(SPRING_TAG.hashCode()) != true) {
            attachSpringPress(root, if (root is android.widget.ImageButton) 0.92f else 0.97f)
        }
        if (root is android.view.ViewGroup) {
            for (i in 0 until root.childCount) {
                polishTree(root.getChildAt(i))
            }
        }
    }
}

/**
 * Multi-color segmented rounded bar for Storage & Live Summary.
 */
class StorageBreakdownBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    data class Segment(val weight: Float, val color: Int)

    private var segments: List<Segment> = emptyList()
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x18FFFFFF
        style = Paint.Style.FILL
    }
    private val segPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val rect = RectF()

    fun setSegments(items: List<Segment>) {
        segments = items.filter { it.weight > 0f }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val r = h / 2f
        trackPaint.color = if (ThemeHelper.isLight(context)) 0x1A0F172A else 0x18FFFFFF
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, r, r, trackPaint)

        val total = segments.sumOf { it.weight.toDouble() }.toFloat()
        if (total <= 0f) return

        val gap = 3f * resources.displayMetrics.density
        val usableW = (w - gap * (segments.size - 1).coerceAtLeast(0)).coerceAtLeast(0f)
        var x = 0f
        for ((idx, seg) in segments.withIndex()) {
            val rawW = (seg.weight / total) * usableW
            val segW = if (idx == segments.lastIndex) (w - x).coerceAtLeast(0f) else rawW.coerceAtLeast(h * 0.45f)
            if (segW > 0.5f) {
                segPaint.color = seg.color
                rect.set(x, 0f, (x + segW).coerceAtMost(w), h)
                canvas.drawRoundRect(rect, r, r, segPaint)
                x += segW + gap
            }
        }
    }
}
