package com.md.clouddrive

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SweepGradient
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.min

/**
 * Flagship Dual-Layer Circular Loader (v22.0):
 * - Outer ring: Sky-Blue -> Violet gradient sweeping clockwise
 * - Inner ring: Emerald Mint counter-rotating arc
 * - Supports determinate percentage mode (for file downloads) and ring-only mode (for Splash icon halo)
 */
class PremiumLoadingView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    private val density = resources.displayMetrics.density
    private var percent = 0
    private var indeterminate = true
    private var ringOnlyMode = false

    private val outerStroke = 3.6f * density
    private val innerStroke = 2.6f * density

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = outerStroke
        strokeCap = Paint.Cap.ROUND
        color = 0x1EFFFFFF
    }
    private val outerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = outerStroke
        strokeCap = Paint.Cap.ROUND
    }
    private val innerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = innerStroke
        strokeCap = Paint.Cap.ROUND
        color = 0xFF00D4A8.toInt()
    }
    private val innerTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = innerStroke
        strokeCap = Paint.Cap.ROUND
        color = 0x1600D4A8
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        isFakeBoldText = true
        textAlign = Paint.Align.CENTER
    }

    private val outerRect = RectF()
    private val innerRect = RectF()
    private var outerAngle = 0f
    private var innerAngle = 0f

    private val animator = ValueAnimator.ofFloat(0f, 360f).apply {
        duration = 1200L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            val v = it.animatedValue as Float
            outerAngle = v
            innerAngle = -v * 1.35f
            invalidate()
        }
    }

    fun setRingOnlyMode(enabled: Boolean) {
        ringOnlyMode = enabled
        indeterminate = true
        invalidate()
    }

    fun setPercent(p: Int) {
        percent = p.coerceIn(0, 100)
        indeterminate = false
        invalidate()
    }

    fun resetIndeterminate() {
        indeterminate = true
        invalidate()
    }

    fun startSpin() {
        if (!animator.isRunning) animator.start()
    }

    fun stopSpin() {
        animator.cancel()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val cx = w / 2f
        val cy = h / 2f
        outerPaint.shader = SweepGradient(
            cx, cy,
            intArrayOf(0xFF2AABEE.toInt(), 0xFF7C4DFF.toInt(), 0xFF00D4A8.toInt(), 0xFF2AABEE.toInt()),
            null
        )
        textPaint.textSize = min(w, h) * 0.25f
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val maxR = (min(width, height) - outerStroke) / 2f - 2f * density
        val innerGap = if (ringOnlyMode) 7.5f * density else 6.5f * density
        val innerR = (maxR - innerGap).coerceAtLeast(4f * density)

        outerRect.set(cx - maxR, cy - maxR, cx + maxR, cy + maxR)
        innerRect.set(cx - innerR, cy - innerR, cx + innerR, cy + innerR)

        // Subtle dual circular tracks
        canvas.drawArc(outerRect, 0f, 360f, false, trackPaint)
        canvas.drawArc(innerRect, 0f, 360f, false, innerTrackPaint)

        if (indeterminate || ringOnlyMode) {
            // Outer clockwise arc
            canvas.save()
            canvas.rotate(outerAngle, cx, cy)
            canvas.drawArc(outerRect, 0f, 135f, false, outerPaint)
            canvas.restore()

            // Inner counter-clockwise arc
            canvas.save()
            canvas.rotate(innerAngle, cx, cy)
            canvas.drawArc(innerRect, 40f, 110f, false, innerPaint)
            canvas.restore()
        } else {
            // Determinate outer progress + spinning inner accent
            canvas.drawArc(outerRect, -90f, 360f * percent / 100f, false, outerPaint)
            canvas.save()
            canvas.rotate(innerAngle, cx, cy)
            canvas.drawArc(innerRect, 0f, 95f, false, innerPaint)
            canvas.restore()

            val y = cy - (textPaint.ascent() + textPaint.descent()) / 2f
            canvas.drawText("$percent%", cx, y, textPaint)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (visibility == VISIBLE) startSpin()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        stopSpin()
    }
}
