package com.md.clouddrive

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.Gravity
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.util.concurrent.Executors

/**
 * Premium Multi-Mirror Persistent-Cookie WebView Login for TeraBox (v36.9).
 *
 * Fixes login URL accessibility across regions/ISPs:
 * - Starts on the real mobile web login URL (`https://www.terabox.com/wap/outlogin`)
 *   instead of the auth-only `/wap/home` path.
 * - Includes 5 official mirror chips with automatic failover on DNS/timeout/HTTP errors.
 * - Supports Google OAuth popup windows (`window.open`) inside the same WebView.
 * - Strips `; wv)` dynamically from UA and pre-seeds `PANWEB=1` cookie.
 */
class TeraBoxWebLoginActivity : AppCompatActivity() {

    private data class Mirror(val label: String, val baseHost: String, val loginUrl: String)

    private val mirrors = listOf(
        Mirror("terabox.com", "https://www.terabox.com", "https://www.terabox.com/wap/outlogin"),
        Mirror("1024terabox", "https://www.1024terabox.com", "https://www.1024terabox.com/wap/outlogin"),
        Mirror("terabox.app", "https://www.terabox.app", "https://www.terabox.app/"),
        Mirror("1024tera", "https://www.1024tera.com", "https://www.1024tera.com/"),
        Mirror("teraboxlink", "https://www.teraboxlink.com", "https://www.teraboxlink.com/")
    )

    private lateinit var webView: WebView
    private lateinit var progressBar: ProgressBar
    private lateinit var statusTv: TextView
    private lateinit var errorBanner: LinearLayout
    private lateinit var errorTitleTv: TextView
    private lateinit var errorSubTv: TextView
    private val mirrorChips = ArrayList<TextView>()

    private val io = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var captured = false
    private var activeMirrorIdx = 0
    private var autoFailoverCount = 0
    private var pageLoadedOk = false

    private val timeoutRunnable = Runnable {
        if (!captured && !pageLoadedOk && !isFinishing && !isDestroyed) {
            handleMirrorFailure("Connection timed out on ${mirrors[activeMirrorIdx].label}")
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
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

        // Premium Top Bar
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((8 * dp).toInt(), (12 * dp).toInt(), (12 * dp).toInt(), (8 * dp).toInt())
        }
        val backTv = TextView(this).apply {
            text = "←"
            textSize = 22f
            setTextColor(txtPrimary)
            setPadding((10 * dp).toInt(), (4 * dp).toInt(), (10 * dp).toInt(), (4 * dp).toInt())
            setOnClickListener { finish() }
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val titleTv = TextView(this).apply {
            text = "Connect TeraBox"
            textSize = 17f
            setTypeface(null, Typeface.BOLD)
            setTextColor(txtPrimary)
        }
        statusTv = TextView(this).apply {
            text = "● Connecting to terabox.com…"
            textSize = 11.5f
            setTextColor(Color.parseColor("#38BDF8"))
            maxLines = 1
        }
        titleCol.addView(titleTv)
        titleCol.addView(statusTv)

        val browserBtn = TextView(this).apply {
            text = "↗ Chrome"
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(txtPrimary)
            setPadding((10 * dp).toInt(), (6 * dp).toInt(), (10 * dp).toInt(), (6 * dp).toInt())
            setBackgroundResource(R.drawable.bg_tb_pill_idle)
            setOnClickListener {
                val u = mirrors[activeMirrorIdx].loginUrl
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)))
                } catch (_: Exception) {
                    PremiumToast.make(this@TeraBoxWebLoginActivity, "No browser found", Toast.LENGTH_SHORT).show()
                }
            }
        }
        val manualBtn = TextView(this).apply {
            text = "ndus"
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding((12 * dp).toInt(), (6 * dp).toInt(), (12 * dp).toInt(), (6 * dp).toInt())
            setBackgroundResource(R.drawable.bg_tb_pill_active)
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.marginStart = (6 * dp).toInt()
            layoutParams = lp
            setOnClickListener { promptManualNdus() }
        }

        topBar.addView(backTv)
        topBar.addView(titleCol)
        topBar.addView(browserBtn)
        topBar.addView(manualBtn)
        root.addView(topBar)

        // Mirror Switcher Chip Row
        val chipScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setPadding((12 * dp).toInt(), (2 * dp).toInt(), (12 * dp).toInt(), (8 * dp).toInt())
        }
        val chipRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        mirrors.forEachIndexed { idx, m ->
            val chip = TextView(this).apply {
                text = m.label
                textSize = 11.5f
                setTypeface(null, Typeface.BOLD)
                setPadding((12 * dp).toInt(), (6 * dp).toInt(), (12 * dp).toInt(), (6 * dp).toInt())
                val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                lp.marginEnd = (6 * dp).toInt()
                layoutParams = lp
                setOnClickListener {
                    autoFailoverCount = 0
                    loadMirror(idx)
                }
            }
            mirrorChips.add(chip)
            chipRow.addView(chip)
        }
        chipScroll.addView(chipRow)
        root.addView(chipScroll)

        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (3 * dp).toInt())
        }
        root.addView(progressBar)

        // Inline Friendly Error / Failover Banner (replaces blank WebView error pages)
        errorBanner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setBackgroundResource(R.drawable.bg_tb_hero_card)
            setPadding((16 * dp).toInt(), (14 * dp).toInt(), (16 * dp).toInt(), (14 * dp).toInt())
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.setMargins((12 * dp).toInt(), (8 * dp).toInt(), (12 * dp).toInt(), (8 * dp).toInt())
            layoutParams = lp
        }
        errorTitleTv = TextView(this).apply {
            text = "Mirror unreachable"
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(txtPrimary)
        }
        errorSubTv = TextView(this).apply {
            text = "Try switching mirror, opening in Chrome, or pasting ndus cookie."
            textSize = 12f
            setTextColor(txtSec)
            setPadding(0, (3 * dp).toInt(), 0, (10 * dp).toInt())
        }
        val errBtns = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val retryBtn = TextView(this).apply {
            text = "↻ Retry"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(txtPrimary)
            setBackgroundResource(R.drawable.bg_tb_pill_idle)
            setPadding((12 * dp).toInt(), (7 * dp).toInt(), (12 * dp).toInt(), (7 * dp).toInt())
            setOnClickListener { loadMirror(activeMirrorIdx) }
        }
        val nextBtn = TextView(this).apply {
            text = "Next Mirror →"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            setBackgroundResource(R.drawable.bg_tb_pill_active)
            setPadding((14 * dp).toInt(), (7 * dp).toInt(), (14 * dp).toInt(), (7 * dp).toInt())
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.marginStart = (8 * dp).toInt()
            layoutParams = lp
            setOnClickListener {
                autoFailoverCount = 0
                loadMirror((activeMirrorIdx + 1) % mirrors.size)
            }
        }
        val pasteErrBtn = TextView(this).apply {
            text = "Paste ndus"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#38BDF8"))
            setBackgroundResource(R.drawable.bg_tb_pill_idle)
            setPadding((12 * dp).toInt(), (7 * dp).toInt(), (12 * dp).toInt(), (7 * dp).toInt())
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.marginStart = (8 * dp).toInt()
            layoutParams = lp
            setOnClickListener { promptManualNdus() }
        }
        errBtns.addView(retryBtn)
        errBtns.addView(nextBtn)
        errBtns.addView(pasteErrBtn)
        errorBanner.addView(errorTitleTv)
        errorBanner.addView(errorSubTv)
        errorBanner.addView(errBtns)
        root.addView(errorBanner)

        webView = WebView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        root.addView(webView)
        setContentView(root)
        ThemeHelper.applyActivitySkin(this)

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(webView, true)

        val cleanUa = try {
            val sysUa = webView.settings.userAgentString.orEmpty()
            sysUa.replace("; wv)", ")").replace(Regex("Version/\\d+\\.\\d+\\s*"), "")
                .takeIf { it.contains("Chrome/") && !it.contains("; wv") }
                ?: TeraBoxClient.REAL_ANDROID_UA
        } catch (_: Exception) {
            TeraBoxClient.REAL_ANDROID_UA
        }

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(true)
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            cacheMode = WebSettings.LOAD_DEFAULT
            userAgentString = cleanUa
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progressBar.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
                progressBar.progress = newProgress
            }

            // Capture Google OAuth / `window.open` popups into the same WebView
            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                val temp = WebView(this@TeraBoxWebLoginActivity)
                temp.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(v: WebView?, request: WebResourceRequest?): Boolean {
                        val target = request?.url?.toString()
                        if (!target.isNullOrBlank()) {
                            webView.loadUrl(target)
                        }
                        temp.destroy()
                        return true
                    }
                }
                transport.webView = temp
                resultMsg.sendToTarget()
                return true
            }
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val u = request?.url ?: return false
                val scheme = u.scheme?.lowercase().orEmpty()
                if (scheme != "http" && scheme != "https") {
                    // Block `dubox://` / `terabox://` app-install hijack links!
                    return true
                }
                return false
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                if (!url.isNullOrBlank()) checkAndCaptureCookies(url)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                mainHandler.removeCallbacks(timeoutRunnable)
                if (!url.isNullOrBlank() && !url.startsWith("data:") && !url.startsWith("about:")) {
                    pageLoadedOk = true
                    errorBanner.visibility = View.GONE
                    statusTv.text = "● Ready · Sign in with Google on ${mirrors[activeMirrorIdx].label}"
                    statusTv.setTextColor(Color.parseColor("#22C55E"))
                    checkAndCaptureCookies(url)
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (request?.isForMainFrame == true) {
                    val desc = error?.description?.toString() ?: "Network error"
                    handleMirrorFailure("${mirrors[activeMirrorIdx].label}: $desc")
                }
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: WebResourceResponse?
            ) {
                if (request?.isForMainFrame == true) {
                    val code = errorResponse?.statusCode ?: 0
                    if (code == 403 || code == 404 || code >= 500) {
                        handleMirrorFailure("${mirrors[activeMirrorIdx].label} returned HTTP $code")
                    }
                }
            }
        }

        // Start with the saved/active mirror if valid, otherwise `terabox.com/wap/outlogin`
        val savedHost = TeraBoxClient.activeHost(this)
        val initialIdx = mirrors.indexOfFirst { savedHost.contains(it.label) }.takeIf { it >= 0 } ?: 0
        loadMirror(initialIdx)
    }

    private fun renderMirrorChips() {
        val dark = !ThemeHelper.isLight(this)
        val idleText = if (dark) Color.parseColor("#CBD5E1") else Color.parseColor("#334155")
        mirrorChips.forEachIndexed { idx, chip ->
            if (idx == activeMirrorIdx) {
                chip.setBackgroundResource(R.drawable.bg_tb_pill_active)
                chip.setTextColor(Color.WHITE)
            } else {
                chip.setBackgroundResource(R.drawable.bg_tb_pill_idle)
                chip.setTextColor(idleText)
            }
        }
    }

    private fun loadMirror(idx: Int) {
        activeMirrorIdx = idx.coerceIn(0, mirrors.lastIndex)
        pageLoadedOk = false
        renderMirrorChips()
        val m = mirrors[activeMirrorIdx]
        errorBanner.visibility = View.GONE
        statusTv.text = "● Connecting to ${m.label}…"
        statusTv.setTextColor(Color.parseColor("#38BDF8"))
        try {
            val cm = CookieManager.getInstance()
            cm.setCookie(m.baseHost, "PANWEB=1; path=/")
            cm.flush()
        } catch (_: Exception) {}
        mainHandler.removeCallbacks(timeoutRunnable)
        mainHandler.postDelayed(timeoutRunnable, 14_000L)
        webView.stopLoading()
        webView.loadUrl(m.loginUrl)
    }

    private fun handleMirrorFailure(reason: String) {
        if (captured || isFinishing || isDestroyed) return
        mainHandler.removeCallbacks(timeoutRunnable)
        if (autoFailoverCount < mirrors.size - 1) {
            autoFailoverCount++
            val nextIdx = (activeMirrorIdx + 1) % mirrors.size
            statusTv.text = "↻ Switching mirror → ${mirrors[nextIdx].label}…"
            statusTv.setTextColor(Color.parseColor("#F59E0B"))
            mainHandler.postDelayed({
                if (!captured && !isFinishing && !isDestroyed) loadMirror(nextIdx)
            }, 900L)
        } else {
            errorTitleTv.text = "Could not reach TeraBox mirrors"
            errorSubTv.text = "$reason. Try Chrome, a VPN, or tap Paste ndus."
            errorBanner.visibility = View.VISIBLE
            statusTv.text = "● Offline / ISP blocked"
            statusTv.setTextColor(Color.parseColor("#EF4444"))
        }
    }

    private fun checkAndCaptureCookies(url: String) {
        if (captured) return
        val lower = url.lowercase()
        val isTbHost = TeraBoxClient.SUPPORTED_SHARE_HOSTS.any { lower.contains(it) }
        if (!isTbHost) return

        val cm = CookieManager.getInstance()
        cm.flush()
        val candidates = ArrayList<String>()
        candidates.add(url)
        mirrors.forEach { candidates.add(it.baseHost) }
        val cookieStr = candidates.mapNotNull { cm.getCookie(it) }.firstOrNull { it.contains("ndus=") } ?: return

        val ndus = Regex("(?:^|;\\s*)ndus=([^;]+)").find(cookieStr)?.groupValues?.get(1)?.trim().orEmpty()
        if (ndus.length < 10) return

        captured = true
        mainHandler.removeCallbacks(timeoutRunnable)
        val host = Regex("^(https?://[^/]+)").find(url)?.groupValues?.get(1) ?: mirrors[activeMirrorIdx].baseHost
        statusTv.text = "✅ Session captured! Syncing account…"
        statusTv.setTextColor(Color.parseColor("#22C55E"))

        webView.evaluateJavascript(
            "(function(){try{var html=document.body?document.body.innerHTML:'';var j=window.jsToken||(html.match(/fn%28%22([A-F0-9]{20,})%22%29/i)||[])[1]||'';var b=window.bdstoken||(html.match(/\"bdstoken\"\\s*:\\s*\"([^\"]{8,})\"/)||[])[1]||'';return j+'|||'+b;}catch(e){return '|||';}})()"
        ) { rawTok ->
            val clean = rawTok?.trim()?.trim('"').orEmpty()
            val parts = clean.split("|||")
            val tok = parts.getOrNull(0)?.takeIf { it != "null" && it.length >= 16 }.orEmpty()
            val bds = parts.getOrNull(1)?.takeIf { it != "null" && it.length >= 8 }.orEmpty()
            TeraBoxClient.saveSession(this, host, ndus, cookieStr, tok, bds)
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
            "Works even if your ISP blocks the in-app login page",
            "ndus cookie value",
            TeraBoxClient.savedNdus(this),
            "Connect"
        ) { raw ->
            if (raw.trim().length >= 10) {
                val host = mirrors[activeMirrorIdx].baseHost
                TeraBoxClient.saveSession(this, host, raw.trim())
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

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
