package com.md.clouddrive

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.pdf.PdfRenderer
import android.widget.Toast
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.util.LruCache
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.io.File
import java.util.concurrent.Executors

/**
 * Zero-bloat native in-app PDF Viewer (v31.0) backed by Android's built-in PdfRenderer.
 * - Background page rendering with bounded LRU cache (low-RAM safe)
 * - Hardware-accelerated Reading Mode: Normal -> Dark Invert (Night) -> Warm Sepia (ReadEra-inspired)
 * - Live page indicator (tappable) + Jump-to-Page dialog + Upload to Cloud + Share
 */
class PdfViewerActivity : AppCompatActivity() {

    companion object {
        private const val PREF_PDF_MODE = "pdf_reading_mode" // 0 = Day, 1 = Night Invert, 2 = Warm Sepia

        fun open(context: Context, localPath: String, displayName: String) {
            val i = Intent(context, PdfViewerActivity::class.java).apply {
                putExtra("path", localPath)
                putExtra("name", displayName)
            }
            context.startActivity(i)
        }
    }

    private var pdfPath = ""
    private var pdfName = ""
    private var pfd: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null
    private val renderLock = Any()
    private val executor = Executors.newSingleThreadExecutor()
    private val pageCache = object : LruCache<Int, Bitmap>(6) {
        override fun entryRemoved(evicted: Boolean, key: Int, oldValue: Bitmap?, newValue: Bitmap?) {}
    }

    private lateinit var pageCounter: TextView
    private lateinit var modeBtn: TextView
    private lateinit var recycler: RecyclerView
    private lateinit var lm: LinearLayoutManager
    private lateinit var adapter: PageAdapter
    private lateinit var liveUploadController: LiveUploadBarController
    private lateinit var pdfUploadBtn: ImageButton
    private var pageCount = 0
    private var readingMode = 0

    private val invertFilter = ColorMatrixColorFilter(
        ColorMatrix(
            floatArrayOf(
                -1f, 0f, 0f, 0f, 245f,
                0f, -1f, 0f, 0f, 245f,
                0f, 0f, -1f, 0f, 245f,
                0f, 0f, 0f, 1f, 0f
            )
        )
    )

    private val sepiaFilter = ColorMatrixColorFilter(
        ColorMatrix(
            floatArrayOf(
                0.96f, 0f, 0f, 0f, 8f,
                0f, 0.91f, 0f, 0f, 4f,
                0f, 0f, 0.78f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f
            )
        )
    )

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            val c = WindowInsetsControllerCompat(window, window.decorView)
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            c.hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_pdf_viewer)
        val contentRoot = findViewById<android.view.View>(android.R.id.content)
        ViewCompat.setOnApplyWindowInsetsListener(contentRoot) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(contentRoot)
        window.decorView.post { UiPolish.polishTree(window.decorView) }
        window.statusBarColor = Color.parseColor("#080E16")
        window.navigationBarColor = Color.parseColor("#080E16")

        pdfPath = intent.getStringExtra("path") ?: ""
        pdfName = intent.getStringExtra("name") ?: File(pdfPath).name
        val file = File(pdfPath)
        if (!file.exists()) {
            PremiumToast.make(this, R.string.err_td, Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        readingMode = getSharedPreferences("telecloud_ui", Context.MODE_PRIVATE).getInt(PREF_PDF_MODE, 0)

        findViewById<TextView>(R.id.pdfTitle).text = pdfName
        pageCounter = findViewById(R.id.pdfPageCounter)
        modeBtn = findViewById(R.id.pdfModeBtn)
        recycler = findViewById(R.id.pdfRecycler)
        findViewById<ImageButton>(R.id.pdfBackBtn).setOnClickListener { finish() }
        findViewById<ImageButton>(R.id.pdfShareBtn).setOnClickListener { sharePdf(file) }
        pdfUploadBtn = findViewById(R.id.pdfUploadBtn)
        val refreshUploadIcon = {
            val uploaded = LocalUploadTracker.isUploaded(this, file)
            pdfUploadBtn.setImageResource(if (uploaded) R.drawable.ic_cloud_done else R.drawable.ic_cloud_upload)
            pdfUploadBtn.setColorFilter(if (uploaded) Color.parseColor("#22C55E") else Color.parseColor("#2AABEE"))
        }
        refreshUploadIcon()
        pdfUploadBtn.setOnClickListener {
            CloudFolderPicker.show(this, listOf(file)) { _, _ -> refreshUploadIcon() }
        }
        liveUploadController = LiveUploadBarController(this) { refreshUploadIcon() }
        liveUploadController.attach()

        findViewById<TextView>(R.id.pdfJumpBtn).setOnClickListener { promptJumpToPage() }
        pageCounter.setOnClickListener { promptJumpToPage() }
        modeBtn.setOnClickListener {
            readingMode = (readingMode + 1) % 3
            getSharedPreferences("telecloud_ui", Context.MODE_PRIVATE).edit()
                .putInt(PREF_PDF_MODE, readingMode).apply()
            UiPolish.hapticTick(modeBtn)
            applyReadingMode()
        }

        try {
            pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            renderer = PdfRenderer(pfd!!)
            pageCount = renderer!!.pageCount
        } catch (ex: Exception) {
            PremiumToast.make(this, "Cannot open PDF: ${ex.message}", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        lm = LinearLayoutManager(this)
        adapter = PageAdapter()
        recycler.layoutManager = lm
        recycler.adapter = adapter
        recycler.setHasFixedSize(false)
        applyReadingMode()
        updatePageCounter(0)

        recycler.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                val first = lm.findFirstVisibleItemPosition().coerceAtLeast(0)
                updatePageCounter(first)
            }
        })
    }

    private fun applyReadingMode() {
        when (readingMode) {
            1 -> {
                modeBtn.text = "🌙 Night"
                recycler.setBackgroundColor(Color.parseColor("#0B0F14"))
            }
            2 -> {
                modeBtn.text = "📜 Sepia"
                recycler.setBackgroundColor(Color.parseColor("#231E18"))
            }
            else -> {
                modeBtn.text = "☀️ Day"
                recycler.setBackgroundColor(Color.TRANSPARENT)
            }
        }
        if (::adapter.isInitialized) adapter.notifyDataSetChanged()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::liveUploadController.isInitialized) liveUploadController.detach()
        executor.shutdownNow()
        synchronized(renderLock) {
            try { renderer?.close() } catch (_: Exception) {}
            try { pfd?.close() } catch (_: Exception) {}
            renderer = null
            pfd = null
        }
        pageCache.evictAll()
    }

    private fun updatePageCounter(index: Int) {
        pageCounter.text = "Page ${(index + 1).coerceAtMost(pageCount.coerceAtLeast(1))} / $pageCount"
    }

    private fun promptJumpToPage() {
        if (pageCount <= 1) return
        PremiumSheet.showInput(
            this,
            getString(R.string.pdf_go_page),
            "Jump to any page (1 – $pageCount)",
            "1..$pageCount",
            "",
            "Go"
        ) { raw ->
            val target = raw.toIntOrNull()
            if (target != null && target in 1..pageCount) {
                lm.scrollToPositionWithOffset(target - 1, 0)
                updatePageCounter(target - 1)
            }
        }
    }

    private fun sharePdf(file: File) {
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "application/pdf"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, pdfName))
        } catch (_: Exception) {
            PremiumToast.make(this, R.string.no_app_open, Toast.LENGTH_SHORT).show()
        }
    }

    inner class PageAdapter : RecyclerView.Adapter<PageAdapter.PVH>() {
        inner class PVH(val iv: ImageView) : RecyclerView.ViewHolder(iv)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PVH {
            val dp = resources.displayMetrics.density
            val iv = ImageView(this@PdfViewerActivity).apply {
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_CENTER
                setBackgroundColor(Color.WHITE)
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (10 * dp).toInt() }
            }
            return PVH(iv)
        }

        override fun getItemCount() = pageCount

        override fun onBindViewHolder(holder: PVH, position: Int) {
            holder.iv.tag = position
            holder.iv.setOnClickListener { openZoomedPage(position) }
            holder.iv.colorFilter = when (readingMode) {
                1 -> invertFilter
                2 -> sepiaFilter
                else -> null
            }
            holder.iv.setBackgroundColor(if (readingMode == 1) Color.parseColor("#11161D") else Color.WHITE)

            val cached = pageCache.get(position)
            if (cached != null && !cached.isRecycled) {
                holder.iv.setImageBitmap(cached)
                return
            }
            holder.iv.setImageDrawable(null)
            holder.iv.minimumHeight = (resources.displayMetrics.widthPixels * 1.35f).toInt()

            executor.execute {
                val bmp = renderPage(position)
                if (bmp != null) {
                    pageCache.put(position, bmp)
                    runOnUiThread {
                        if (holder.iv.tag == position && !isFinishing) {
                            holder.iv.setImageBitmap(bmp)
                        }
                    }
                }
            }
        }

        /** Full-screen, sharper copy of one page with pinch and double-tap zoom. */
        private fun openZoomedPage(index: Int) {
            executor.execute {
                val bmp = renderZoomPage(index)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (bmp == null) {
                        Toast.makeText(this@PdfViewerActivity, "Could not zoom this page", Toast.LENGTH_SHORT).show()
                        return@runOnUiThread
                    }
                    val view = com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView(this@PdfViewerActivity)
                    view.setImage(com.davemorrissey.labs.subscaleview.ImageSource.cachedBitmap(bmp))
                    view.maxScale = 4f
                    val dialog = android.app.Dialog(this@PdfViewerActivity, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
                    dialog.setContentView(view)
                    dialog.setOnDismissListener { view.recycle() }
                    dialog.show()
                }
            }
        }

        private fun renderZoomPage(index: Int): Bitmap? = synchronized(renderLock) {
            val r = renderer ?: return null
            if (index !in 0 until r.pageCount) return null
            try {
                r.openPage(index).use { page ->
                    val target = resources.displayMetrics.widthPixels * 2.5f
                    // Keep the longest side within 4096 px so phones can draw it.
                    val scale = minOf(target / page.width, 4096f / maxOf(page.width, page.height))
                    val bmp = Bitmap.createBitmap(
                        (page.width * scale).toInt().coerceAtLeast(1),
                        (page.height * scale).toInt().coerceAtLeast(1),
                        Bitmap.Config.ARGB_8888
                    )
                    bmp.eraseColor(Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bmp
                }
            } catch (_: Exception) {
                null
            } catch (_: OutOfMemoryError) {
                null
            }
        }

        private fun renderPage(index: Int): Bitmap? = synchronized(renderLock) {
            val r = renderer ?: return null
            if (index !in 0 until r.pageCount) return null
            try {
                r.openPage(index).use { page ->
                    val screenW = resources.displayMetrics.widthPixels.coerceAtMost(1440)
                    val scale = screenW.toFloat() / page.width.coerceAtLeast(1)
                    val h = (page.height * scale).toInt().coerceAtLeast(1)
                    val bmp = Bitmap.createBitmap(screenW, h, Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bmp
                }
            } catch (_: Exception) {
                null
            }
        }
    }
}
