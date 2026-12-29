package com.md.clouddrive

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.provider.Settings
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
 * Dedicated Full-Screen App Lock & Privacy Shield (v32.1):
 * - Biometric / Device PIN App Lock toggle (verifies KeyguardManager security)
 * - Auto-Lock Timeout selector (Immediate / 1m / 5m / 15m)
 * - Block Screenshots & Recents Preview (FLAG_SECURE) toggle
 * - Live Test Lock Now + quick jump to Private Vault
 */
class StudioAppLockActivity : AppCompatActivity() {

    companion object {
        fun open(ctx: Context) {
            ctx.startActivity(Intent(ctx, StudioAppLockActivity::class.java))
        }
    }

    private lateinit var statusEmoji: TextView
    private lateinit var statusTitle: TextView
    private lateinit var statusSub: TextView
    private lateinit var switchAppLock: SwitchCompat
    private lateinit var switchIncognito: SwitchCompat
    private lateinit var timeoutGroup: LinearLayout

    private val timeouts = listOf("Now" to 0, "1 min" to 60, "5 min" to 300, "15 min" to 900)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_studio_app_lock)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT

        val root = findViewById<View>(R.id.lockRoot)
        val toolbar = findViewById<View>(R.id.lockToolbar)
        val scroll = findViewById<View>(R.id.lockScroll)

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            toolbar.setPadding(dp(6) + bars.left, dp(8) + bars.top, dp(14) + bars.right, dp(8))
            scroll.setPadding(bars.left, 0, bars.right, bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(root)

        findViewById<View>(R.id.lockBack).setOnClickListener { finish() }

        statusEmoji = findViewById(R.id.lockStatusEmoji)
        statusTitle = findViewById(R.id.lockStatusTitle)
        statusSub = findViewById(R.id.lockStatusSub)
        switchAppLock = findViewById(R.id.switchAppLock)
        switchIncognito = findViewById(R.id.switchIncognito)
        timeoutGroup = findViewById(R.id.lockTimeoutGroup)

        val sp = getSharedPreferences("telecloud_prefs", MODE_PRIVATE)
        switchAppLock.isChecked = Prefs.appLock(this)
        switchIncognito.isChecked = Prefs.incognito(this)

        switchAppLock.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked) {
                val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
                if (km == null || !km.isKeyguardSecure) {
                    switchAppLock.isChecked = false
                    PremiumToast.make(this, "Set a phone PIN/Fingerprint in Android Security Settings first", Toast.LENGTH_LONG).show()
                    try { startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS)) } catch (_: Exception) {}
                    return@setOnCheckedChangeListener
                }
            }
            sp.edit().putBoolean(Prefs.K_FINGERPRINT, isChecked).apply()
            refreshStatus()
        }

        switchIncognito.setOnCheckedChangeListener { _, isChecked ->
            sp.edit().putBoolean(Prefs.K_INCOGNITO, isChecked).apply()
            SecurityHelper.applyScreenSecurity(this)
            refreshStatus()
            PremiumToast.make(
                this,
                if (isChecked) "Screenshots & Recents preview blocked" else "Screenshot protection disabled",
                Toast.LENGTH_SHORT
            ).show()
        }

        findViewById<View>(R.id.btnTestLock).setOnClickListener {
            @Suppress("DEPRECATION")
            val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            if (km == null || !km.isKeyguardSecure) {
                PremiumToast.make(this, "No device screen lock configured", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            @Suppress("DEPRECATION")
            val intent = km.createConfirmDeviceCredentialIntent(
                "TeleCloud Lock Check",
                "Verify your device PIN, Pattern, or Biometrics"
            )
            if (intent != null) {
                startActivityForResult(intent, SecurityHelper.REQ_APP_LOCK)
            }
        }

        findViewById<View>(R.id.btnOpenVault).setOnClickListener {
            StudioVaultActivity.open(this)
        }

        renderTimeoutPills()
        refreshStatus()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == SecurityHelper.REQ_APP_LOCK) {
            if (resultCode == RESULT_OK) {
                SecurityHelper.markUnlocked()
                PremiumToast.make(this, "Device lock verified", Toast.LENGTH_SHORT).show()
            } else {
                PremiumToast.make(this, "Verification cancelled", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun renderTimeoutPills() {
        timeoutGroup.removeAllViews()
        val cur = Prefs.lockTimeoutSec(this)
        for ((idx, pair) in timeouts.withIndex()) {
            val (label, sec) = pair
            val active = cur == sec
            val tv = TextView(this).apply {
                text = label
                gravity = Gravity.CENTER
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setPadding(dp(8), dp(10), dp(8), dp(10))
                setBackgroundResource(if (active) R.drawable.bg_btn_accent else R.drawable.bg_pill_chip)
                setTextColor(if (active) Color.parseColor("#0B111A") else Color.parseColor("#CBD5E1"))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) marginStart = dp(8)
                }
                setOnClickListener {
                    Prefs.setLockTimeoutSec(this@StudioAppLockActivity, sec)
                    renderTimeoutPills()
                    refreshStatus()
                }
            }
            timeoutGroup.addView(tv)
        }
    }

    private fun refreshStatus() {
        val locked = Prefs.appLock(this)
        val incognito = Prefs.incognito(this)
        val curSec = Prefs.lockTimeoutSec(this)
        val toLabel = timeouts.firstOrNull { it.second == curSec }?.first ?: "${curSec}s"

        if (locked) {
            statusEmoji.text = "🔒"
            statusEmoji.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#14532D"))
            statusTitle.text = "App Lock is Protected"
            statusSub.text = "Timeout: $toLabel · Screenshots: ${if (incognito) "Blocked" else "Allowed"}"
        } else {
            statusEmoji.text = "🛡️"
            statusEmoji.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#1E3A5F"))
            statusTitle.text = "App Lock is OFF"
            statusSub.text = if (incognito) "Screenshot blocking is ON · Biometric lock is OFF"
            else "Enable Biometric / Device PIN lock below"
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
