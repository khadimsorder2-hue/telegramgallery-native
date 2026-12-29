package com.md.clouddrive

import android.content.Intent
import android.graphics.*
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.FileProvider
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Multi-Page Camera-to-PDF Document Scanner (v15.0):
 * - Snap multiple pages with Camera OR pick images from Gallery
 * - Optional "Magic B&W High-Contrast" document scan filter
 * - Native Android PdfDocument multi-page A4 export -> Save to Downloads OR Save & Upload to TeleCloud
 */
class DocScannerActivity : AppCompatActivity() {

    private lateinit var pdfNameInput: EditText
    private lateinit var magicSwitch: SwitchCompat
    private lateinit var pagesGrid: RecyclerView
    private lateinit var emptyText: TextView

    private val pageFiles = mutableListOf<File>()
    private var pendingCameraFile: File? = null
    private lateinit var adapter: PageAdapter

    private val cameraLauncher = registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val f = pendingCameraFile
        pendingCameraFile = null
        if (ok && f != null && f.exists() && f.length() > 0) {
            pageFiles.add(f)
            refreshPages()
        }
    }

    private val galleryLauncher = registerForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isNullOrEmpty()) return@registerForActivityResult
        Thread {
            val dir = File(cacheDir, "tc_scan_pages").apply { mkdirs() }
            for ((i, u) in uris.withIndex()) {
                try {
                    val out = File(dir, "scan_${System.currentTimeMillis()}_$i.jpg")
                    contentResolver.openInputStream(u)?.use { inp ->
                        FileOutputStream(out).use { fos -> inp.copyTo(fos) }
                    }
                    if (out.exists() && out.length() > 0) pageFiles.add(out)
                } catch (_: Exception) {}
            }
            runOnUiThread { refreshPages() }
        }.start()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        setContentView(R.layout.activity_doc_scanner)
        window.decorView.post { UiPolish.polishTree(window.decorView) }
        window.statusBarColor = Color.parseColor("#0E1723")
        window.navigationBarColor = Color.parseColor("#080E16")

        pdfNameInput = findViewById(R.id.dsPdfName)
        magicSwitch = findViewById(R.id.dsMagicSwitch)
        pagesGrid = findViewById(R.id.dsPagesGrid)
        emptyText = findViewById(R.id.dsEmptyText)

        pdfNameInput.setText("Scan_" + SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date()))

        findViewById<ImageButton>(R.id.dsBack).setOnClickListener { finish() }
        findViewById<Button>(R.id.dsCameraBtn).setOnClickListener { launchCameraPage() }
        findViewById<Button>(R.id.dsGalleryBtn).setOnClickListener { galleryLauncher.launch("image/*") }
        findViewById<Button>(R.id.dsExportBtn).setOnClickListener { promptExportPdf() }

        adapter = PageAdapter()
        pagesGrid.layoutManager = GridLayoutManager(this, 2)
        pagesGrid.adapter = adapter
        refreshPages()
    }

    private fun launchCameraPage() {
        try {
            val dir = File(cacheDir, "tc_scan_pages").apply { mkdirs() }
            val f = File(dir, "cam_${System.currentTimeMillis()}.jpg")
            pendingCameraFile = f
            val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", f)
            cameraLauncher.launch(uri)
        } catch (e: Exception) {
            PremiumToast.make(this, "Camera unavailable: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun refreshPages() {
        emptyText.visibility = if (pageFiles.isEmpty()) View.VISIBLE else View.GONE
        adapter.notifyDataSetChanged()
    }

    private fun promptExportPdf() {
        if (pageFiles.isEmpty()) {
            PremiumToast.make(this, "Add at least 1 page first", Toast.LENGTH_SHORT).show()
            return
        }
        val opts = arrayOf(
            getString(R.string.photo_save_downloads),
            getString(R.string.photo_save_upload)
        )
        PremiumSheet.showOptions(
            this,
            getString(R.string.export_pdf),
            "${pageFiles.size} scanned page(s) ready",
            "📄",
            listOf(
                PremiumSheet.OptionItem(opts[0], "Save PDF to Downloads/TeleCloud", "💾"),
                PremiumSheet.OptionItem(opts[1], "Save locally & upload to Telegram", "☁️")
            )
        ) { which -> buildAndSavePdf(uploadAfter = which == 1) }
    }

    private fun buildAndSavePdf(uploadAfter: Boolean) {
        val rawName = pdfNameInput.text.toString().trim()
            .ifBlank { "Scan_${System.currentTimeMillis()}" }
            .replace(Regex("[^a-zA-Z0-9._\\- ]"), "_")
        val fileName = if (rawName.lowercase(Locale.US).endsWith(".pdf")) rawName else "$rawName.pdf"
        val useMagic = magicSwitch.isChecked

        PremiumToast.make(this, "Building ${pageFiles.size}-page PDF…", Toast.LENGTH_SHORT).show()
        Thread {
            val pdf = PdfDocument()
            try {
                // Standard A4 @ 150 DPI = 1240 x 1754 px (sharp & compact!)
                val pageW = 1240
                val pageH = 1754
                val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                if (useMagic) {
                    val cm = ColorMatrix()
                    cm.setSaturation(0f)
                    val contrast = 1.65f
                    val offset = -85f
                    val boost = ColorMatrix(floatArrayOf(
                        contrast, 0f, 0f, 0f, offset,
                        0f, contrast, 0f, 0f, offset,
                        0f, 0f, contrast, 0f, offset,
                        0f, 0f, 0f, 1f, 0f
                    ))
                    cm.postConcat(boost)
                    paint.colorFilter = ColorMatrixColorFilter(cm)
                }

                for ((idx, f) in pageFiles.withIndex()) {
                    val bmp = decodeScaled(f.absolutePath, 1600) ?: continue
                    val info = PdfDocument.PageInfo.Builder(pageW, pageH, idx + 1).create()
                    val page = pdf.startPage(info)
                    page.canvas.drawColor(Color.WHITE)
                    val scale = minOf((pageW - 40f) / bmp.width, (pageH - 40f) / bmp.height)
                    val dw = bmp.width * scale
                    val dh = bmp.height * scale
                    val left = (pageW - dw) / 2f
                    val top = (pageH - dh) / 2f
                    page.canvas.drawBitmap(bmp, null, RectF(left, top, left + dw, top + dh), paint)
                    pdf.finishPage(page)
                    bmp.recycle()
                }

                val outDir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    "TeleCloud"
                ).apply { mkdirs() }
                val outFile = File(outDir, fileName)
                FileOutputStream(outFile).use { pdf.writeTo(it) }

                if (uploadAfter) {
                    val destId = Td.ensureSavedMessagesChat()
                    UploadQueue.enqueue(
                        this, Uri.fromFile(outFile), destId,
                        fromSync = false, asDocument = true, caption = "#ScannedPDF"
                    )
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        PremiumToast.make(this, "PDF saved & queued for upload (${Media.formatBytes(outFile.length())})", Toast.LENGTH_LONG).show()
                        UploadActivity.openMonitor(this)
                        finish()
                    }
                } else {
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        PremiumToast.make(this, "Saved to Downloads/TeleCloud/$fileName (${Media.formatBytes(outFile.length())})", Toast.LENGTH_LONG).show()
                        PdfViewerActivity.open(this, outFile.absolutePath, outFile.name)
                        finish()
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    PremiumToast.make(this, "PDF export failed: ${e.message}", Toast.LENGTH_LONG).show()
                }
            } finally {
                try { pdf.close() } catch (_: Exception) {}
            }
        }.start()
    }

    private fun decodeScaled(path: String, maxDim: Int): Bitmap? = try {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, o)
        var s = 1
        while (o.outWidth / s > maxDim || o.outHeight / s > maxDim) s *= 2
        BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = s })
    } catch (_: Exception) { null }

    inner class PageAdapter : RecyclerView.Adapter<PageAdapter.VH>() {
        inner class VH(val root: FrameLayout, val iv: ImageView, val badge: TextView) : RecyclerView.ViewHolder(root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val d = resources.displayMetrics.density
            val box = FrameLayout(this@DocScannerActivity).apply {
                val w = (resources.displayMetrics.widthPixels - (32 * d).toInt()) / 2
                layoutParams = ViewGroup.MarginLayoutParams(w, (w * 1.32f).toInt()).apply {
                    setMargins((5 * d).toInt(), (5 * d).toInt(), (5 * d).toInt(), (5 * d).toInt())
                }
                setBackgroundResource(R.drawable.bg_surface_card)
            }
            val iv = ImageView(this@DocScannerActivity).apply {
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
                )
                scaleType = ImageView.ScaleType.CENTER_CROP
            }
            val badge = TextView(this@DocScannerActivity).apply {
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM or Gravity.START
                ).apply { setMargins((8 * d).toInt(), 0, 0, (8 * d).toInt()) }
                setBackgroundResource(R.drawable.bg_pill_dark)
                setPadding((8 * d).toInt(), (3 * d).toInt(), (8 * d).toInt(), (3 * d).toInt())
                textSize = 11f
                setTextColor(Color.WHITE)
            }
            box.addView(iv)
            box.addView(badge)
            return VH(box, iv, badge)
        }

        override fun getItemCount() = pageFiles.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val f = pageFiles[position]
            holder.badge.text = "Page ${position + 1}"
            Glide.with(this@DocScannerActivity).load(f).centerCrop().into(holder.iv)
            holder.root.setOnClickListener {
                PremiumSheet.showOptions(
                    this@DocScannerActivity,
                    "Page ${position + 1}",
                    "Reorder or remove scanned page",
                    "📄",
                    listOf(
                        PremiumSheet.OptionItem("Move Left", "Shift page earlier", "⬅️"),
                        PremiumSheet.OptionItem("Move Right", "Shift page later", "➡️"),
                        PremiumSheet.OptionItem("Remove Page", "Delete this page from PDF", "🗑️", isDanger = true)
                    )
                ) { which ->
                    when (which) {
                        0 -> if (position > 0) {
                            val tmp = pageFiles.removeAt(position)
                            pageFiles.add(position - 1, tmp)
                            refreshPages()
                        }
                        1 -> if (position < pageFiles.lastIndex) {
                            val tmp = pageFiles.removeAt(position)
                            pageFiles.add(position + 1, tmp)
                            refreshPages()
                        }
                        2 -> {
                            pageFiles.removeAt(position)
                            refreshPages()
                        }
                    }
                }
            }
        }
    }
}
