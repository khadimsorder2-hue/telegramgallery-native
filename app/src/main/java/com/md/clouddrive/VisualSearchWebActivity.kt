package com.md.clouddrive

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.exifinterface.media.ExifInterface
import com.bumptech.glide.Glide
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream

/**
 * Dedicated Full-Screen Visual Search WebView (v32.2):
 * - Works seamlessly for BOTH Local/Offline media AND Online/Cloud media (auto-downloads via TDLib if not yet cached)
 * - Stages an EXIF-corrected, ≤1440px JPEG inside cacheDir/visual_search/query.jpg so FileProvider & uploads never fail
 * - 4-Engine switcher bar: Yandex (default), Bing Visual Search, Google Images/Lens, TinEye
 * - Automatic JS File/DataTransfer injection on page load + manual ⚡ Attach button + armed onShowFileChooser
 * - Full bottom browser bar: Back, Forward, Reload, Desktop/Mobile UA toggle, Native Google Lens, External Browser
 */
class VisualSearchWebActivity : AppCompatActivity() {

    companion object {
        private const val X_PATH = "path"
        private const val X_ENGINE = "engine"
        private const val X_CLOUD_CHAT = "cloud_chat_id"
        private const val X_CLOUD_MSG = "cloud_msg_id"
        private const val X_CLOUD_FILE = "cloud_file_id"
        private const val X_NAME = "file_name"

        private const val UA_DESKTOP =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:126.0) Gecko/20100101 Firefox/126.0"
        private const val UA_MOBILE =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

        fun open(ctx: Context, path: String, engine: String = "yandex", fileName: String = "photo.jpg") {
            ctx.startActivity(Intent(ctx, VisualSearchWebActivity::class.java).apply {
                putExtra(X_PATH, path)
                putExtra(X_ENGINE, engine)
                putExtra(X_NAME, fileName)
            })
        }

        fun openCloud(
            ctx: Context,
            chatId: Long,
            messageId: Long,
            fileId: Int,
            cachedPath: String?,
            fileName: String = "photo.jpg",
            engine: String = "yandex"
        ) {
            ctx.startActivity(Intent(ctx, VisualSearchWebActivity::class.java).apply {
                putExtra(X_PATH, cachedPath.orEmpty())
                putExtra(X_CLOUD_CHAT, chatId)
                putExtra(X_CLOUD_MSG, messageId)
                putExtra(X_CLOUD_FILE, fileId)
                putExtra(X_NAME, fileName)
                putExtra(X_ENGINE, engine)
            })
        }
    }

    private data class EngineSpec(val id: String, val label: String, val url: String, val domain: String)

    private val engines = listOf(
        EngineSpec("yandex", "🟣 Yandex", "https://yandex.com/images/", "yandex.com"),
        EngineSpec("bing", "🔵 Bing Visual", "https://www.bing.com/visualsearch?FORM=BGIVS1", "bing.com"),
        EngineSpec("google", "🔎 Google", "https://images.google.com/", "images.google.com"),
        EngineSpec("tineye", "🎯 TinEye", "https://tineye.com/", "tineye.com")
    )

    private lateinit var web: WebView
    private lateinit var progress: ProgressBar
    private lateinit var queryThumb: ImageView
    private lateinit var titleTv: TextView
    private lateinit var urlSubTv: TextView
    private lateinit var attachBtn: TextView
    private lateinit var engineGroup: LinearLayout
    private lateinit var statusBanner: View
    private lateinit var statusText: TextView
    private lateinit var loadingOverlay: View
    private lateinit var loadingText: TextView
    private lateinit var loadingSub: TextView
    private lateinit var loadingThumb: ImageView
    private lateinit var navBack: TextView
    private lateinit var navFwd: TextView
    private lateinit var uaToggle: TextView

    private var stagedFile: File? = null
    private var stagedBase64: String? = null
    private var currentEngine = "yandex"
    private var desktopMode = true
    private var autoInjectedForCurrentEngine = false
    private var filePathCallback: ValueCallback<Array<Uri>>? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_visual_search)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT

        val root = findViewById<View>(R.id.vsRoot)
        val toolbar = findViewById<View>(R.id.vsToolbar)
        val bottomBar = findViewById<View>(R.id.vsBottomBar)

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            toolbar.setPadding(dp(6) + bars.left, dp(8) + bars.top, dp(12) + bars.right, dp(8))
            bottomBar.setPadding(dp(10) + bars.left, dp(8), dp(10) + bars.right, dp(10) + bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(root)

        web = findViewById(R.id.vsWeb)
        progress = findViewById(R.id.vsProgress)
        queryThumb = findViewById(R.id.vsQueryThumb)
        titleTv = findViewById(R.id.vsTitle)
        urlSubTv = findViewById(R.id.vsUrlSub)
        attachBtn = findViewById(R.id.vsAttachBtn)
        engineGroup = findViewById(R.id.vsEngineGroup)
        statusBanner = findViewById(R.id.vsStatusBanner)
        statusText = findViewById(R.id.vsStatusText)
        loadingOverlay = findViewById(R.id.vsLoadingOverlay)
        loadingText = findViewById(R.id.vsLoadingText)
        loadingSub = findViewById(R.id.vsLoadingSub)
        loadingThumb = findViewById(R.id.vsLoadingThumb)
        findViewById<View>(R.id.vsLoadingSkip).setOnClickListener { hidePremiumOverlay() }
        navBack = findViewById(R.id.vsNavBack)
        navFwd = findViewById(R.id.vsNavFwd)
        uaToggle = findViewById(R.id.vsUaToggle)

        currentEngine = intent.getStringExtra(X_ENGINE)?.takeIf { id -> engines.any { it.id == id } } ?: "yandex"

        findViewById<ImageButton>(R.id.vsBack).setOnClickListener { finish() }
        findViewById<View>(R.id.vsStatusDismiss).setOnClickListener { statusBanner.visibility = View.GONE }

        attachBtn.setOnClickListener {
            if (stagedBase64 == null) {
                PremiumToast.make(this, "Photo is still preparing…", Toast.LENGTH_SHORT).show()
            } else {
                statusBanner.visibility = View.VISIBLE
                statusText.text = "Attaching photo to page…"
                injectAutoAttach(userTriggered = true)
            }
        }

        navBack.setOnClickListener { if (web.canGoBack()) web.goBack() }
        navFwd.setOnClickListener { if (web.canGoForward()) web.goForward() }
        findViewById<View>(R.id.vsNavReload).setOnClickListener {
            autoInjectedForCurrentEngine = false
            web.reload()
        }

        uaToggle.setOnClickListener {
            desktopMode = !desktopMode
            web.settings.userAgentString = if (desktopMode) UA_DESKTOP else UA_MOBILE
            uaToggle.text = if (desktopMode) "🖥 Desk" else "📱 Mob"
            autoInjectedForCurrentEngine = false
            loadCurrentEngine()
        }

        findViewById<View>(R.id.vsLensBtn).setOnClickListener {
            val f = stagedFile
            if (f != null && f.exists()) {
                VisualSearch.openGoogleLens(this, f)
            } else {
                PremiumToast.make(this, "Photo not ready yet", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<View>(R.id.vsExtBrowserBtn).setOnClickListener {
            val curUrl = web.url ?: engines.first { it.id == currentEngine }.url
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(curUrl)))
            } catch (_: Exception) {
                PremiumToast.make(this, "No external browser found", Toast.LENGTH_SHORT).show()
            }
        }

        configureWebView()
        renderEngineChips()
        preparePhotoAndLaunch()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView() {
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.addJavascriptInterface(object {
            @JavascriptInterface
            fun getPhotoBase64(): String = stagedBase64.orEmpty()
        }, "TeleCloudVS")

        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            loadsImagesAutomatically = true
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            userAgentString = UA_DESKTOP
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            setSupportZoom(true)
            allowFileAccess = true
            allowContentAccess = true
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(false)
            mediaPlaybackRequiresUserGesture = false
        }

        web.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView?,
                callback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                filePathCallback?.onReceiveValue(null)
                filePathCallback = callback
                val f = stagedFile
                if (f != null && f.exists()) {
                    try {
                        val uri = FileProvider.getUriForFile(
                            this@VisualSearchWebActivity,
                            "${packageName}.fileprovider",
                            f
                        )
                        grantUriPermission("com.android.webview", uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        grantUriPermission("com.google.android.webview", uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        callback?.onReceiveValue(arrayOf(uri))
                        filePathCallback = null
                        statusBanner.visibility = View.VISIBLE
                        statusText.text = "Photo attached! Loading visual matches…"
                        showPremiumOverlay("Photo Attached!", "Loading visual matches…")
                        web.postDelayed({ if (!isFinishing && !isDestroyed) hidePremiumOverlay() }, 1800L)
                        return true
                    } catch (_: Exception) {}
                }
                callback?.onReceiveValue(null)
                filePathCallback = null
                return true
            }

            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progress.progress = newProgress
                progress.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
            }
        }

        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val u = request?.url?.toString().orEmpty()
                if (u.startsWith("http://") || u.startsWith("https://")) return false
                return true
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                progress.visibility = View.VISIBLE
                updateUrlSub(url)
                updateNavArrows()
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                progress.visibility = View.GONE
                updateUrlSub(url)
                updateNavArrows()

                // Soften headless/webdriver fingerprint
                view?.evaluateJavascript(
                    "(function(){try{Object.defineProperty(navigator,'webdriver',{get:function(){return undefined;}});}catch(e){}})();",
                    null
                )

                val u = url.orEmpty().lowercase()
                val isSearchLanding = when (currentEngine) {
                    "yandex" -> u.contains("yandex.") && !u.contains("cbir_id=") && !u.contains("rpt=imageview")
                    "bing" -> u.contains("bing.com/visualsearch") && !u.contains("imgurl=") && !u.contains("insightsToken=")
                    "google" -> (u.contains("images.google.") || u.contains("google.com/imghp")) && !u.contains("lens.google.com/search")
                    "tineye" -> u.contains("tineye.com") && !u.contains("/search/")
                    else -> false
                }

                if (isSearchLanding && !autoInjectedForCurrentEngine && stagedBase64 != null) {
                    autoInjectedForCurrentEngine = true
                    showPremiumOverlay("Auto-Attaching Photo…", "Uploading photo automatically to ${engines.first { it.id == currentEngine }.label}")
                    web.postDelayed({
                        if (!isFinishing && !isDestroyed) injectAutoAttach(userTriggered = false)
                    }, 550L)
                    // Failsafe so overlay never stays stuck
                    web.postDelayed({
                        if (!isFinishing && !isDestroyed) hidePremiumOverlay()
                    }, 4200L)
                } else if (!isSearchLanding && u.isNotBlank()) {
                    hidePremiumOverlay()
                    statusText.text = "Showing visual search results · switch engines above anytime"
                }
            }
        }
    }

    private fun preparePhotoAndLaunch() {
        val localPath = intent.getStringExtra(X_PATH).orEmpty()
        val cloudChat = intent.getLongExtra(X_CLOUD_CHAT, 0L)
        val cloudMsg = intent.getLongExtra(X_CLOUD_MSG, 0L)
        val cloudFile = intent.getIntExtra(X_CLOUD_FILE, 0)

        loadingOverlay.visibility = View.VISIBLE
        val hasLocal = localPath.isNotBlank() && File(localPath).exists()
        loadingText.text = if (hasLocal) "Optimizing photo for search…" else "Downloading photo from Telegram Cloud…"
        loadingSub.text = if (hasLocal) "Creating fast high-clarity match image" else "Fetching full photo automatically for WebView search"

        Thread {
            try {
                var sourceFile: File? = if (hasLocal) File(localPath) else null
                if (sourceFile == null && cloudFile != 0) {
                    Td.init(applicationContext)
                    val tdFile = Td.downloadFileBlocking(cloudChat, cloudMsg, cloudFile, timeoutSec = 90)
                    val downloaded = tdFile?.local?.path
                    if (!downloaded.isNullOrBlank() && File(downloaded).exists()) {
                        sourceFile = File(downloaded)
                    }
                }
                if (sourceFile == null || !sourceFile.exists()) {
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        loadingOverlay.visibility = View.GONE
                        PremiumToast.make(this, "Could not load photo for Visual Search", Toast.LENGTH_LONG).show()
                        finish()
                    }
                    return@Thread
                }

                val (outFile, b64) = stageOptimizedJpeg(sourceFile)
                stagedFile = outFile
                stagedBase64 = b64

                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    Glide.with(this).load(outFile).centerCrop().into(queryThumb)
                    Glide.with(this).load(outFile).centerCrop().into(loadingThumb)
                    showPremiumOverlay("Opening ${engines.first { it.id == currentEngine }.label}…", "Auto-attaching your photo for instant visual match")
                    loadCurrentEngine()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    loadingOverlay.visibility = View.GONE
                    PremiumToast.make(this, "Search prep failed: ${e.message}", Toast.LENGTH_LONG).show()
                    finish()
                }
            }
        }.start()
    }

    private fun stageOptimizedJpeg(src: File): Pair<File, String> {
        val dir = File(cacheDir, "visual_search").apply { mkdirs() }
        val outFile = File(dir, "query.jpg")

        // Decode bounds
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(src.absolutePath, opts)
        val maxDim = 1080
        var sample = 1
        while (opts.outWidth / sample > maxDim * 2 || opts.outHeight / sample > maxDim * 2) {
            sample *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        var bmp = BitmapFactory.decodeFile(src.absolutePath, decodeOpts)
            ?: throw IllegalStateException("Unsupported image format")

        // Apply EXIF rotation
        try {
            val exif = ExifInterface(src.absolutePath)
            val ori = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            val deg = when (ori) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
            if (deg != 0f) {
                val m = Matrix().apply { postRotate(deg) }
                val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
                if (rotated !== bmp) bmp.recycle()
                bmp = rotated
            }
        } catch (_: Exception) {}

        // Final scale if still > 1440px
        val longest = maxOf(bmp.width, bmp.height)
        if (longest > maxDim) {
            val scale = maxDim.toFloat() / longest.toFloat()
            val nw = (bmp.width * scale).toInt().coerceAtLeast(1)
            val nh = (bmp.height * scale).toInt().coerceAtLeast(1)
            val scaled = Bitmap.createScaledBitmap(bmp, nw, nh, true)
            if (scaled !== bmp) bmp.recycle()
            bmp = scaled
        }

        val baos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 80, baos)
        bmp.recycle()
        val bytes = baos.toByteArray()

        FileOutputStream(outFile).use { it.write(bytes) }
        val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
        return outFile to b64
    }

    /**
     * Injects the staged JPEG directly into the active engine's <input type="file"> using DataTransfer,
     * clicking the camera/upload trigger first if the file input is lazily mounted.
     */
    private fun injectAutoAttach(userTriggered: Boolean) {
        if (stagedBase64.isNullOrEmpty()) return
        val js = """
            (function() {
              try {
                var b64 = (window.TeleCloudVS && window.TeleCloudVS.getPhotoBase64) ? window.TeleCloudVS.getPhotoBase64() : '';
                if (!b64) return 'no_b64';
                function makeFile() {
                  var bin = atob(b64);
                  var arr = new Uint8Array(bin.length);
                  for (var i = 0; i < bin.length; i++) arr[i] = bin.charCodeAt(i);
                  return new File([arr], 'photo.jpg', { type: 'image/jpeg' });
                }
                function attachToInput(inp) {
                  if (!inp) return false;
                  var dt = new DataTransfer();
                  dt.items.add(makeFile());
                  inp.files = dt.files;
                  inp.dispatchEvent(new Event('input', { bubbles: true }));
                  inp.dispatchEvent(new Event('change', { bubbles: true }));
                  if (inp.form && location.hostname.indexOf('tineye') !== -1) {
                    try { inp.form.submit(); } catch(e){}
                  }
                  return true;
                }
                function findFileInput() {
                  var all = document.querySelectorAll('input[type="file"]');
                  for (var i = 0; i < all.length; i++) {
                    if (!all[i].disabled) return all[i];
                  }
                  return null;
                }
                var inp = findFileInput();
                if (inp && attachToInput(inp)) return 'attached_direct';

                var selectors = [
                  'button[aria-label*="Search by image" i]',
                  'div[aria-label*="Search by image" i]',
                  'button[aria-label*="image" i]',
                  'button[title*="image" i]',
                  '.cbir-button',
                  '[data-bem*="cbir"]',
                  '#sb_sbi',
                  '.sbi_btn',
                  '.nDcEnd',
                  'label[for*="upload" i]',
                  '#upload_button'
                ];
                for (var s = 0; s < selectors.length; s++) {
                  var btn = document.querySelector(selectors[s]);
                  if (btn) { btn.click(); break; }
                }
                var tries = 0;
                var timer = setInterval(function() {
                  tries++;
                  var inp2 = findFileInput();
                  if (inp2 && attachToInput(inp2)) {
                    clearInterval(timer);
                  } else if (tries >= 10) {
                    clearInterval(timer);
                  }
                }, 400);
                return 'triggered_camera';
              } catch (e) {
                return 'err:' + e;
              }
            })();
        """.trimIndent()

        web.evaluateJavascript(js) { res ->
            if (isFinishing || isDestroyed) return@evaluateJavascript
            val cleaned = res?.trim('"').orEmpty()
            when {
                cleaned == "attached_direct" -> {
                    statusBanner.visibility = View.VISIBLE
                    statusText.text = "Photo auto-uploaded! Loading visual matches…"
                }
                cleaned == "triggered_camera" -> {
                    statusBanner.visibility = View.VISIBLE
                    statusText.text = "Auto-attaching photo… or tap camera icon / ⚡ Attach"
                }
                userTriggered -> {
                    statusBanner.visibility = View.VISIBLE
                    statusText.text = "Tap the camera / upload button on the page — photo attaches in 1 tap"
                }
            }
        }
    }

    private fun renderEngineChips() {
        engineGroup.removeAllViews()
        for ((idx, spec) in engines.withIndex()) {
            val active = spec.id == currentEngine
            val tv = TextView(this).apply {
                text = spec.label
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(dp(12), dp(7), dp(12), dp(7))
                setBackgroundResource(if (active) R.drawable.bg_btn_accent else R.drawable.bg_pill_chip)
                setTextColor(if (active) Color.parseColor("#0B111A") else Color.parseColor("#CBD5E1"))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    if (idx > 0) marginStart = dp(8)
                }
                setOnClickListener {
                    if (currentEngine != spec.id) {
                        currentEngine = spec.id
                        renderEngineChips()
                        loadCurrentEngine()
                    }
                }
            }
            engineGroup.addView(tv)
        }
    }

    private fun loadCurrentEngine() {
        val spec = engines.firstOrNull { it.id == currentEngine } ?: engines.first()
        autoInjectedForCurrentEngine = false
        titleTv.text = "Visual Search"
        urlSubTv.text = spec.domain
        statusBanner.visibility = View.VISIBLE
        statusText.text = "Loading ${spec.domain}… photo will auto-attach"
        web.loadUrl(spec.url)
    }

    private fun updateUrlSub(url: String?) {
        val host = try { Uri.parse(url.orEmpty()).host } catch (_: Exception) { null }
        if (!host.isNullOrBlank()) urlSubTv.text = host.removePrefix("www.")
    }

    private fun updateNavArrows() {
        navBack.alpha = if (web.canGoBack()) 1f else 0.35f
        navFwd.alpha = if (web.canGoForward()) 1f else 0.35f
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }


    private fun showPremiumOverlay(title: String, sub: String) {
        loadingText.text = title
        loadingSub.text = sub
        if (loadingOverlay.visibility != View.VISIBLE) {
            loadingOverlay.alpha = 1f
            loadingOverlay.visibility = View.VISIBLE
        }
    }

    private fun hidePremiumOverlay() {
        if (loadingOverlay.visibility != View.VISIBLE) return
        loadingOverlay.animate().alpha(0f).setDuration(260L).withEndAction {
            loadingOverlay.visibility = View.GONE
            loadingOverlay.alpha = 1f
        }.start()
    }

    override fun onDestroy() {
        try {
            web.stopLoading()
            web.removeJavascriptInterface("TeleCloudVS")
            (web.parent as? ViewGroup)?.removeView(web)
            web.destroy()
        } catch (_: Exception) {}
        super.onDestroy()
    }
}
