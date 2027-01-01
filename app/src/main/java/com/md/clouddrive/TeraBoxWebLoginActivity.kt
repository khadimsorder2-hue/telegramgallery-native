package com.md.clouddrive

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.util.concurrent.Executors

/**
 * In-App Persistent-Cookie WebView Login for TeraBox (v36.3).
 *
 * - Sets a Real Android Chrome User-Agent (without `; wv)`) so "Sign in with Google"
 *   works natively and stays logged in across sessions via Android's CookieManager.
 * - Automatically detects `ndus` cookie + `jsToken` right after login and closes cleanly.
 */
class TeraBoxWebLoginActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var progressBar: ProgressBar
    private lateinit var statusTv: TextView
    private val io = Executors.newSingleThreadExecutor()
    private var captured = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeHelper.applyActivitySkin(this)
        super.onCreate(savedInstanceState)

        val dp = resources.displayMetrics.density
        val dark = !ThemeHelper.isLight(this)
        val bg = if (ThemeHelper.isAmoled(this)) Color.BLACK else if (dark) Color.parseColor("#0B111C") else Color.parseColor("#F4F7FB")
        val txtPrimary = if (dark) Color.WHITE else Color.parseColor("#0F172A")
        val txtSec = if (dark) Color.parseColor("#94A3B8") else Color.parseColor("#475569")

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((10 * dp).toInt(), (12 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt())
        }
        val backTv = TextView(this).apply {
            text = "←"
            textSize = 22f
            setTextColor(txtPrimary)
            setPadding((10 * dp).toInt(), (4 * dp).toInt(), (12 * dp).toInt(), (4 * dp).toInt())
            setOnClickListener { finish() }
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val titleTv = TextView(this).apply {
            text = "Connect TeraBox"
            textSize = 16.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(txtPrimary)
        }
        statusTv = TextView(this).apply {
            text = "Sign in with Google — session stays saved in app"
            textSize = 11.5f
            setTextColor(txtSec)
        }
        titleCol.addView(titleTv)
        titleCol.addView(statusTv)

        val manualBtn = TextView(this).apply {
            text = "Paste ndus"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#38BDF8"))
            setPadding((10 * dp).toInt(), (6 * dp).toInt(), (10 * dp).toInt(), (6 * dp).toInt())
            setBackgroundResource(R.drawable.bg_subfolder_card)
            setOnClickListener { promptManualNdus() }
        }

        topBar.addView(backTv)
        topBar.addView(titleCol)
        topBar.addView(manualBtn)
        root.addView(topBar)

        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (3 * dp).toInt())
        }
        root.addView(progressBar)

        webView = WebView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        root.addView(webView)
        setContentView(root)

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(webView, true)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(false)
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            // Real Android Chrome UA (zero `; wv)` so Sign in with Google works seamlessly!)
            userAgentString = TeraBoxClient.REAL_ANDROID_UA
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progressBar.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
                progressBar.progress = newProgress
            }
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                return false
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                if (!url.isNullOrBlank()) checkAndCaptureCookies(url)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (!url.isNullOrBlank()) checkAndCaptureCookies(url)
            }
        }

        webView.loadUrl("https://www.1024terabox.com/wap/home")
    }

    private fun checkAndCaptureCookies(url: String) {
        if (captured) return
        val lower = url.lowercase()
        val isTbHost = lower.contains("terabox.com") || lower.contains("1024terabox.com") || lower.contains("teraboxapp.com")
        if (!isTbHost) return

        val cm = CookieManager.getInstance()
        cm.flush()
        val cookieStr = listOf(url, "https://www.1024terabox.com", "https://www.terabox.com")
            .mapNotNull { cm.getCookie(it) }
            .firstOrNull { it.contains("ndus=") } ?: return

        val ndus = Regex("(?:^|;\\s*)ndus=([^;]+)").find(cookieStr)?.groupValues?.get(1)?.trim().orEmpty()
        if (ndus.length < 10) return

        captured = true
        val host = Regex("^(https?://[^/]+)").find(url)?.groupValues?.get(1) ?: "https://www.1024terabox.com"
        statusTv.text = "✅ Session detected! Syncing account…"

        webView.evaluateJavascript(
            "(function(){try{return window.jsToken || (document.body.innerHTML.match(/fn%28%22([A-F0-9]+)%22%29/i)||[])[1] || '';}catch(e){return '';}})()"
        ) { rawTok ->
            val tok = rawTok?.trim()?.trim('"')?.takeIf { it != "null" && it.length >= 16 }.orEmpty()
            TeraBoxClient.saveSession(this, host, ndus, cookieStr, tok)
            io.execute {
                TeraBoxClient.fetchQuotaAndUser(this)
                runOnUiThread {
                    PremiumToast.make(this, "TeraBox connected (Ad-Free)!", Toast.LENGTH_LONG).show()
                    setResult(RESULT_OK, Intent())
                    finish()
                }
            }
        }
    }

    private fun promptManualNdus() {
        PremiumSheet.showInput(
            this,
            "Paste TeraBox ndus Cookie",
            "Optional fallback: paste your ndus cookie value",
            "ndus value",
            TeraBoxClient.savedNdus(this),
            "Connect"
        ) { raw ->
            if (raw.trim().length >= 10) {
                TeraBoxClient.saveSession(this, "https://www.1024terabox.com", raw.trim())
                io.execute {
                    TeraBoxClient.fetchQuotaAndUser(this)
                    runOnUiThread {
                        PremiumToast.make(this, "TeraBox connected!", Toast.LENGTH_SHORT).show()
                        setResult(RESULT_OK, Intent())
                        finish()
                    }
                }
            } else {
                PremiumToast.make(this, "Invalid ndus cookie", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onBackPressed() {
        if (::webView.isInitialized && webView.canGoBack()) {
            webView.goBack()
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }
}
