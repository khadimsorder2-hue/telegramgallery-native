package com.md.clouddrive

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

/**
 * In-App Bangla Google Drive Setup Wizard (v35.6):
 * - 1-tap clickable Google Cloud Console deep-links
 * - Clear Bangla step-by-step guide
 * - Built-in OAuth 2.0 PKCE loopback sign-in (no external server!)
 */
class GoogleDriveSetupActivity : AppCompatActivity() {

    companion object {
        fun open(ctx: Context) {
            ctx.startActivity(Intent(ctx, GoogleDriveSetupActivity::class.java))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        setContentView(R.layout.activity_gdrive_setup)
        ThemeHelper.applyActivitySkin(this)

        findViewById<ImageButton>(R.id.backBtn).setOnClickListener { finish() }

        val openDriveBtn = findViewById<TextView>(R.id.openDriveBtn)
        if (GoogleDriveClient.isConnected(this)) {
            openDriveBtn.visibility = View.VISIBLE
            openDriveBtn.setOnClickListener {
                GoogleDriveActivity.open(this)
                finish()
            }
        }

        val clientIdInput = findViewById<EditText>(R.id.clientIdInput)
        val clientSecretInput = findViewById<EditText>(R.id.clientSecretInput)
        val statusText = findViewById<TextView>(R.id.statusText)
        val connectBtn = findViewById<Button>(R.id.connectBtn)

        clientIdInput.setText(GoogleDriveClient.savedClientId(this))
        clientSecretInput.setText(GoogleDriveClient.savedClientSecret(this))

        fun openUrl(url: String) {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            } catch (_: Exception) {
                PremiumToast.make(this, "ব্রাউজার ওপেন করা যায়নি", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<Button>(R.id.step1Btn).setOnClickListener { openUrl(GoogleDriveClient.CONSOLE_CREATE_PROJECT) }
        findViewById<Button>(R.id.step2Btn).setOnClickListener { openUrl(GoogleDriveClient.CONSOLE_ENABLE_DRIVE_API) }
        findViewById<Button>(R.id.step3Btn).setOnClickListener { openUrl(GoogleDriveClient.CONSOLE_AUTH_OVERVIEW) }
        findViewById<Button>(R.id.step3bBtn).setOnClickListener { openUrl(GoogleDriveClient.CONSOLE_AUTH_AUDIENCE) }
        findViewById<Button>(R.id.step4Btn).setOnClickListener { openUrl(GoogleDriveClient.CONSOLE_CREATE_CLIENT) }

        connectBtn.setOnClickListener {
            val cid = clientIdInput.text.toString().trim()
            val csec = clientSecretInput.text.toString().trim()
            if (cid.isEmpty()) {
                PremiumToast.make(this, "আগে Client ID পেস্ট করুন", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            connectBtn.isEnabled = false
            statusText.visibility = View.VISIBLE
            statusText.text = "⏳ লোকাল অথেনটিকেশন চালু হচ্ছে…"

            GoogleDriveClient.startLoopbackAuth(
                this,
                cid,
                csec,
                onStatus = { msg ->
                    if (!isFinishing && !isDestroyed) {
                        statusText.visibility = View.VISIBLE
                        statusText.text = "⏳ $msg"
                    }
                },
                onResult = { success, msg ->
                    if (isFinishing || isDestroyed) return@startLoopbackAuth
                    connectBtn.isEnabled = true
                    statusText.visibility = View.VISIBLE
                    statusText.text = msg
                    PremiumToast.make(this, msg, Toast.LENGTH_LONG).show()
                    if (success) {
                        GoogleDriveActivity.open(this)
                        finish()
                    }
                }
            )
        }
    }

    override fun onDestroy() {
        GoogleDriveClient.cancelPendingAuth()
        super.onDestroy()
    }
}
