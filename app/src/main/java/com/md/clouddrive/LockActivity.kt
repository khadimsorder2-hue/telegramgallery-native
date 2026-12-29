package com.md.clouddrive

import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors

/**
 * Premium full-screen unlock gate: glass card, app mark, fingerprint ring,
 * biometric prompt with device-credential fallback.
 */
class LockActivity : AppCompatActivity() {

    private val executor = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_lock)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.TRANSPARENT

        val btn = findViewById<Button>(R.id.lockUnlockBtn)
        val hint = findViewById<TextView>(R.id.lockHint)

        // already unlocked? just leave
        if (AppLock.unlocked) { finish(); return }

        btn.setOnClickListener { showPrompt(hint) }
        // fire the prompt right away — premium, zero-friction
        findViewById<View>(R.id.lockRing).post { showPrompt(hint) }
    }

    private fun showPrompt(hint: TextView) {
        if (AppLock.unlocked) { finish(); return }
        if (!AppLock.hardwareAvailable(this)) {
            hint.setText(R.string.lock_no_biometric)
            // nothing to authenticate with — let the user in after tap
            findViewById<Button>(R.id.lockUnlockBtn).setOnClickListener {
                AppLock.markUnlocked(); finish()
            }
            return
        }
        val prompt = BiometricPrompt(this, executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    runOnUiThread {
                        AppLock.markUnlocked()
                        finish()
                        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
                    }
                }

                override fun onAuthenticationError(code: Int, msg: CharSequence) {
                    runOnUiThread {
                        if (code == BiometricPrompt.ERROR_NEGATIVE_BUTTON ||
                            code == BiometricPrompt.ERROR_USER_CANCELED
                        ) {
                            moveTaskToBack(true)
                        } else {
                            hint.text = msg.toString()
                        }
                    }
                }
            })

        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(getString(R.string.lock_title))
            .setSubtitle(getString(R.string.lock_subtitle))
            .setConfirmationRequired(false)
            .apply {
                if (Build.VERSION.SDK_INT >= 30) {
                    setAllowedAuthenticators(
                        BiometricManager.Authenticators.BIOMETRIC_WEAK
                                or BiometricManager.Authenticators.DEVICE_CREDENTIAL
                    )
                } else {
                    setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK)
                    @Suppress("DEPRECATION")
                    setDeviceCredentialAllowed(true)
                }
            }
            .build()
        prompt.authenticate(info)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // stay locked: send the task to background instead of exposing content
        moveTaskToBack(true)
    }

    override fun onDestroy() {
        super.onDestroy()
        executor.shutdown()
    }
}
