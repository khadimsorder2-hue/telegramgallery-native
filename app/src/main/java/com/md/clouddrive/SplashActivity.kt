package com.md.clouddrive

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Intent
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Shader
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/**
 * Cinematic 5-second Obsidian-Aurora Splash Screen (v25.0):
 * - Animated aurora glow orbs & drifting stardust backdrop
 * - Sleek icon with breathing scale encircled by dual-layer counter-rotating ring loader
 * - Gradient brand title, live 5-second progress bar & rotating status text
 * - Completely borderless developer credit footer
 */
class SplashActivity : AppCompatActivity() {

    private val splashDurationMs = 5000L
    private val uiHandler = Handler(Looper.getMainLooper())
    private var ambient: SplashAmbientView? = null
    private var ring: PremiumLoadingView? = null
    private var breathAnim: ObjectAnimator? = null
    private var breathAnimY: ObjectAnimator? = null
    private var progressAnim: ObjectAnimator? = null
    private var launched = false

    private val statusSteps = listOf(
        0L to "Initializing cloud engine…",
        1300L to "Syncing folders & media index…",
        2600L to "Preparing live stream pipeline…",
        3900L to "Ready to launch TeleCloud"
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.parseColor("#050B14")
        window.navigationBarColor = Color.parseColor("#050B14")
        setContentView(R.layout.activity_splash)

        val amb = findViewById<SplashAmbientView>(R.id.splashAmbient)
        val rView = findViewById<PremiumLoadingView>(R.id.splashRingLoader)
        val logoCard = findViewById<View>(R.id.splashLogoCard)
        val title = findViewById<TextView>(R.id.splashTitle)
        val tagline = findViewById<View>(R.id.splashTagline)
        val progressBar = findViewById<ProgressBar>(R.id.splashProgressBar)
        val statusText = findViewById<TextView>(R.id.splashStatusText)
        val versionPill = findViewById<TextView>(R.id.splashVersionPill)
        val devCard = findViewById<View>(R.id.devCard)
        val devPhoto = findViewById<ImageView>(R.id.devPhoto)

        ambient = amb
        ring = rView
        amb.start()
        rView.setRingOnlyMode(true)
        rView.startSpin()

        // Apply sleek sky-blue -> mint gradient shader to title text
        title.post {
            val w = title.paint.measureText(title.text.toString()).coerceAtLeast(1f)
            title.paint.shader = LinearGradient(
                0f, 0f, w, 0f,
                intArrayOf(Color.WHITE, Color.parseColor("#38BDF8"), Color.parseColor("#00D4A8")),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
            title.invalidate()
        }

        // Dynamic version pill from BuildConfig
        versionPill.text = "v${try { packageManager.getPackageInfo(packageName, 0).versionName } catch (_: Exception) { "25.0" }}"

        val d = resources.displayMetrics.density
        logoCard.alpha = 0f
        logoCard.scaleX = 0.55f
        logoCard.scaleY = 0.55f
        title.alpha = 0f
        title.translationY = 24f * d
        tagline.alpha = 0f
        tagline.translationY = 20f * d
        progressBar.alpha = 0f
        statusText.alpha = 0f
        versionPill.alpha = 0f
        devCard.alpha = 0f
        devCard.translationY = 24f * d

        // Choreographed entrance animations
        logoCard.animate().alpha(1f).scaleX(1f).scaleY(1f)
            .setDuration(680L).setInterpolator(OvershootInterpolator(1.3f))
            .withEndAction {
                if (isFinishing || isDestroyed) return@withEndAction
                breathAnim = ObjectAnimator.ofFloat(logoCard, View.SCALE_X, 1f, 1.055f, 1f).apply {
                    duration = 2200L
                    repeatCount = ValueAnimator.INFINITE
                    start()
                }
                breathAnimY = ObjectAnimator.ofFloat(logoCard, View.SCALE_Y, 1f, 1.055f, 1f).apply {
                    duration = 2200L
                    repeatCount = ValueAnimator.INFINITE
                    start()
                }
            }.start()

        title.animate().alpha(1f).translationY(0f)
            .setDuration(560L).setStartDelay(220L).setInterpolator(DecelerateInterpolator()).start()
        tagline.animate().alpha(1f).translationY(0f)
            .setDuration(540L).setStartDelay(340L).setInterpolator(DecelerateInterpolator()).start()
        progressBar.animate().alpha(1f)
            .setDuration(420L).setStartDelay(460L).start()
        statusText.animate().alpha(1f)
            .setDuration(420L).setStartDelay(520L).start()
        versionPill.animate().alpha(1f)
            .setDuration(420L).setStartDelay(620L).start()
        devCard.animate().alpha(1f).translationY(0f)
            .setDuration(600L).setStartDelay(560L).setInterpolator(DecelerateInterpolator()).start()

        // Smooth 5-second progress bar
        progressAnim = ObjectAnimator.ofInt(progressBar, "progress", 0, 1000).apply {
            duration = splashDurationMs - 200L
            interpolator = LinearInterpolator()
            start()
        }

        // Cross-fading status text over 5 seconds
        for ((delay, label) in statusSteps) {
            uiHandler.postDelayed({
                if (isFinishing || isDestroyed) return@postDelayed
                if (delay == 0L) {
                    statusText.text = label
                } else {
                    statusText.animate().alpha(0f).setDuration(140L).withEndAction {
                        if (isFinishing || isDestroyed) return@withEndAction
                        statusText.text = label
                        statusText.animate().alpha(1f).setDuration(220L).start()
                    }.start()
                }
            }, delay)
        }

        // Borderless developer avatar
        try {
            val bmp = DevBadge.rounded((96 * d).toInt())
            if (bmp != null) devPhoto.setImageBitmap(bmp) else devPhoto.visibility = View.GONE
        } catch (_: Exception) {
            devPhoto.visibility = View.GONE
        }

        // Hold splash screen for exactly 5 seconds
        uiHandler.postDelayed({
            if (launched || isFinishing || isDestroyed) return@postDelayed
            launched = true
            cleanupAnims()
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
            @Suppress("DEPRECATION")
            overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
        }, splashDurationMs)
    }

    private fun cleanupAnims() {
        uiHandler.removeCallbacksAndMessages(null)
        ambient?.stop()
        ring?.stopSpin()
        breathAnim?.cancel()
        breathAnimY?.cancel()
        progressAnim?.cancel()
    }

    override fun onDestroy() {
        cleanupAnims()
        super.onDestroy()
    }
}
