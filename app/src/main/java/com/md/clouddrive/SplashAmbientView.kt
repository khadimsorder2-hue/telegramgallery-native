package com.md.clouddrive

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.cos
import kotlin.math.sin

/**
 * Lightweight 60fps Obsidian-Aurora animated backdrop for the Splash screen (v25.0).
 * Draws slowly drifting radial glow orbs and subtle rising stardust particles.
 */
class SplashAmbientView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private data class Particle(
        val xFrac: Float,
        val yOffset: Float,
        val speed: Float,
        val radiusDp: Float,
        val alpha: Int
    )

    private val orbPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val particlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        style = Paint.Style.FILL
    }
    private val particles = listOf(
        Particle(0.12f, 0.15f, 0.045f, 1.8f, 95),
        Particle(0.24f, 0.62f, 0.032f, 1.3f, 65),
        Particle(0.36f, 0.35f, 0.052f, 2.0f, 80),
        Particle(0.49f, 0.80f, 0.038f, 1.4f, 70),
        Particle(0.61f, 0.22f, 0.042f, 1.7f, 90),
        Particle(0.73f, 0.58f, 0.035f, 1.2f, 60),
        Particle(0.84f, 0.28f, 0.048f, 2.1f, 85),
        Particle(0.91f, 0.72f, 0.030f, 1.5f, 75),
        Particle(0.18f, 0.90f, 0.040f, 1.6f, 65),
        Particle(0.66f, 0.92f, 0.055f, 1.4f, 80),
        Particle(0.42f, 0.10f, 0.033f, 1.5f, 60),
        Particle(0.79f, 0.08f, 0.044f, 1.8f, 70)
    )

    private var startTime = SystemClock.uptimeMillis()
    private var running = false

    fun start() {
        if (running) return
        running = true
        startTime = SystemClock.uptimeMillis()
        postInvalidateOnAnimation()
    }

    fun stop() {
        running = false
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val elapsed = (SystemClock.uptimeMillis() - startTime) / 1000f
        val d = resources.displayMetrics.density

        // Deep obsidian base fill
        canvas.drawColor(0xFF050B14.toInt())

        // Top-left drifting sky-blue aurora orb
        val x1 = w * (0.24f + 0.10f * sin(elapsed * 0.55f))
        val y1 = h * (0.24f + 0.07f * cos(elapsed * 0.42f))
        val r1 = w * 0.78f
        orbPaint.shader = RadialGradient(
            x1, y1, r1,
            intArrayOf(0x402AABEE, 0x182AABEE, 0x00000000),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(x1, y1, r1, orbPaint)

        // Bottom-right drifting violet/mint aurora orb
        val x2 = w * (0.78f + 0.10f * cos(elapsed * 0.48f))
        val y2 = h * (0.76f + 0.06f * sin(elapsed * 0.38f))
        val r2 = w * 0.74f
        orbPaint.shader = RadialGradient(
            x2, y2, r2,
            intArrayOf(0x386C5CE7, 0x1800D4A8, 0x00000000),
            floatArrayOf(0f, 0.48f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(x2, y2, r2, orbPaint)

        // Subtle pulsing center aura behind brand icon
        val pulse = 1f + 0.12f * sin(elapsed * 2.1f)
        val rc = (135f * d) * pulse
        orbPaint.shader = RadialGradient(
            w / 2f, h * 0.45f, rc,
            intArrayOf(0x3300D4A8, 0x1A2AABEE, 0x00000000),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(w / 2f, h * 0.45f, rc, orbPaint)

        // Floating stardust particles
        orbPaint.shader = null
        for (p in particles) {
            val yFrac = (p.yOffset - elapsed * p.speed) % 1f
            val wrappedY = if (yFrac < 0f) yFrac + 1f else yFrac
            val px = w * p.xFrac + sin(elapsed * 1.1f + p.yOffset * 12f) * (6f * d)
            val py = h * wrappedY
            val twinkle = 0.55f + 0.45f * sin(elapsed * 2.6f + p.xFrac * 18f)
            particlePaint.alpha = (p.alpha * twinkle).toInt().coerceIn(0, 255)
            canvas.drawCircle(px, py, p.radiusDp * d, particlePaint)
        }

        if (running) postInvalidateOnAnimation()
    }
}
