package com.md.clouddrive

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator

/**
 * Lightweight, zero-bloat native shimmer skeleton view for premium loading states.
 */
class ShimmerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shaderMatrix = Matrix()
    private val rect = RectF()
    private var gradient: LinearGradient? = null
    private var translateX = 0f
    private var animator: ValueAnimator? = null
    private val cornerRadius = 14f * resources.displayMetrics.density

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rect.set(0f, 0f, w.toFloat(), h.toFloat())
        if (w > 0) {
            gradient = LinearGradient(
                -w.toFloat(), 0f, 0f, h * 0.35f,
                intArrayOf(0xFF16212C.toInt(), 0xFF233446.toInt(), 0xFF16212C.toInt()),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
            paint.shader = gradient
            startAnim()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (width > 0) startAnim()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        animator?.cancel()
        animator = null
    }

    private fun startAnim() {
        if (animator != null || width <= 0) return
        val w = width.toFloat()
        animator = ValueAnimator.ofFloat(0f, w * 2f).apply {
            duration = 1250L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                translateX = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val g = gradient ?: return
        shaderMatrix.setTranslate(translateX, 0f)
        g.setLocalMatrix(shaderMatrix)
        canvas.drawRoundRect(rect, cornerRadius, cornerRadius, paint)
    }
}
