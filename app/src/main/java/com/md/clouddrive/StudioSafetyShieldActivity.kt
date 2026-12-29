package com.md.clouddrive

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat

/**
 * Dedicated Full-Screen Telegram Anti-Ban & Rate-Limit Shield (v32.1):
 * - Live status from TelegramSafetyGuard (Active / FLOOD_WAIT countdown / Emergency Stop)
 * - Master Anti-Ban Guard switch + Max Speed Boost vs Human Pacing switch
 * - Daily Auto-Sync upload cap presets (250 / 500 / 1000 / 2500 / Unlimited)
 * - 1-tap Reset Cooldown / Clear Emergency Stop
 */
class StudioSafetyShieldActivity : AppCompatActivity() {

    companion object {
        fun open(ctx: Context) {
            ctx.startActivity(Intent(ctx, StudioSafetyShieldActivity::class.java))
        }
    }

    private lateinit var statusEmoji: TextView
    private lateinit var statusTitle: TextView
    private lateinit var statusSub: TextView
    private lateinit var btnReset: TextView
    private lateinit var switchGuard: SwitchCompat
    private lateinit var switchTurbo: SwitchCompat
    private lateinit var capGroup: LinearLayout

    private val caps = listOf("250" to 250, "500" to 500, "1K" to 1000, "2.5K" to 2500, "∞" to 0)
    private val ticker = Handler(Looper.getMainLooper())
    private val tickRunnable = object : Runnable {
        override fun run() {
            refreshStatus()
            if (TelegramSafetyGuard.cooldownRemainingSec(this@StudioSafetyShieldActivity) > 0L) {
                ticker.postDelayed(this, 1000L)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_studio_safety_shield)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT

        val root = findViewById<View>(R.id.shieldRoot)
        val toolbar = findViewById<View>(R.id.shieldToolbar)
        val scroll = findViewById<View>(R.id.shieldScroll)

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            toolbar.setPadding(dp(6) + bars.left, dp(8) + bars.top, dp(14) + bars.right, dp(8))
            scroll.setPadding(bars.left, 0, bars.right, bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(root)

        findViewById<View>(R.id.shieldBack).setOnClickListener { finish() }

        statusEmoji = findViewById(R.id.shieldStatusEmoji)
        statusTitle = findViewById(R.id.shieldStatusTitle)
        statusSub = findViewById(R.id.shieldStatusSub)
        btnReset = findViewById(R.id.btnResetCooldown)
        switchGuard = findViewById(R.id.switchGuardEnabled)
        switchTurbo = findViewById(R.id.switchTurboSpeed)
        capGroup = findViewById(R.id.shieldCapGroup)

        switchGuard.isChecked = TelegramSafetyGuard.isEnabled(this)
        switchTurbo.isChecked = TelegramSafetyGuard.isTurboSpeed(this)

        switchGuard.setOnCheckedChangeListener { _, isChecked ->
            TelegramSafetyGuard.setEnabled(this, isChecked)
            refreshStatus()
        }

        switchTurbo.setOnCheckedChangeListener { _, isChecked ->
            TelegramSafetyGuard.setTurboSpeed(this, isChecked)
            refreshStatus()
            PremiumToast.make(
                this,
                if (isChecked) "Max Speed Boost ON (FLOOD_WAIT guard still active)"
                else "Human-paced upload spacing enabled (1.5–3.2s)",
                Toast.LENGTH_SHORT
            ).show()
        }

        btnReset.setOnClickListener {
            TelegramSafetyGuard.clearHardStop(this)
            refreshStatus()
            PremiumToast.make(this, "Cooldown & emergency stop cleared", Toast.LENGTH_SHORT).show()
        }

        renderCapPills()
        refreshStatus()
    }

    override fun onResume() {
        super.onResume()
        ticker.removeCallbacks(tickRunnable)
        ticker.post(tickRunnable)
    }

    override fun onPause() {
        ticker.removeCallbacks(tickRunnable)
        super.onPause()
    }

    private fun renderCapPills() {
        capGroup.removeAllViews()
        val cur = TelegramSafetyGuard.dailyCap(this)
        for ((idx, pair) in caps.withIndex()) {
            val (label, cap) = pair
            val active = cur == cap
            val tv = TextView(this).apply {
                text = label
                gravity = Gravity.CENTER
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setPadding(dp(6), dp(10), dp(6), dp(10))
                setBackgroundResource(if (active) R.drawable.bg_btn_accent else R.drawable.bg_pill_chip)
                setTextColor(if (active) Color.parseColor("#0B111A") else Color.parseColor("#CBD5E1"))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) marginStart = dp(6)
                }
                setOnClickListener {
                    TelegramSafetyGuard.setDailyCap(this@StudioSafetyShieldActivity, cap)
                    renderCapPills()
                    refreshStatus()
                }
            }
            capGroup.addView(tv)
        }
    }

    private fun refreshStatus() {
        val hardStop = TelegramSafetyGuard.hardStopMessage(this)
        val coolSec = TelegramSafetyGuard.cooldownRemainingSec(this)
        val enabled = TelegramSafetyGuard.isEnabled(this)

        when {
            hardStop.isNotBlank() -> {
                statusEmoji.text = "⛔"
                statusEmoji.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#7F1D1D"))
                statusTitle.text = "Emergency Safety Stop"
                statusSub.text = hardStop
                btnReset.visibility = View.VISIBLE
            }
            coolSec > 0L -> {
                statusEmoji.text = "⏳"
                statusEmoji.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#78350F"))
                statusTitle.text = "FLOOD_WAIT Cooldown · ${coolSec}s"
                statusSub.text = TelegramSafetyGuard.statusSummary(this)
                btnReset.visibility = View.VISIBLE
            }
            !enabled -> {
                statusEmoji.text = "⚠️"
                statusEmoji.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#475569"))
                statusTitle.text = "Safety Guard Paused"
                statusSub.text = "Turn ON to protect against Telegram flood limits"
                btnReset.visibility = View.GONE
            }
            else -> {
                statusEmoji.text = "🛡️"
                statusEmoji.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#14532D"))
                statusTitle.text = "Shield Active · Healthy"
                statusSub.text = TelegramSafetyGuard.statusSummary(this)
                btnReset.visibility = View.GONE
            }
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
