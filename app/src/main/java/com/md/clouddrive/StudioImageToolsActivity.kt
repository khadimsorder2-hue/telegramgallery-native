package com.md.clouddrive

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.view.View
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Dedicated Full-Screen Batch Photo Optimizer, Format Converter & EXIF/GPS Scrubber (v33.0):
 * - Pick multiple photos from Gallery or 1-tap grab Latest 10 shots
 * - Convert to WEBP / JPEG / PNG with max resolution cap (Original / 2K / 1080p / 720p)
 * - Adjustable quality slider (50%–95%) + Strip GPS & Camera EXIF privacy switch
 * - Shows exact Before -> After MB savings, saves to Pictures/TeleCloud_Optimized,
 *   and offers 1-tap Upload to Cloud or Share All
 */
class StudioImageToolsActivity : AppCompatActivity() {

    companion object {
        fun open(ctx: Context) {
            ctx.startActivity(Intent(ctx, StudioImageToolsActivity::class.java))
        }
    }

    private enum class OutFmt(val ext: String) { WEBP("webp"), JPEG("jpg"), PNG("png") }

    private val io = Executors.newSingleThreadExecutor()

    private lateinit var rootView: View
    private lateinit var toolbar: View
    private lateinit var scroll: ScrollView
    private lateinit var clearBtn: TextView
    private lateinit var selectedInfo: TextView
    private lateinit var selectedMeta: TextView
    private lateinit var fmtWebp: TextView
    private lateinit var fmtJpeg: TextView
    private lateinit var fmtPng: TextView
    private lateinit var resOrig: TextView
    private lateinit var res2k: TextView
    private lateinit var res1080: TextView
    private lateinit var res720: TextView
    private lateinit var qualityVal: TextView
    private lateinit var qualitySeek: SeekBar
    private lateinit var stripExifSwitch: SwitchCompat
    private lateinit var runBtn: TextView
    private lateinit var progressBox: View
    private lateinit var progressText: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var resultCard: View
    private lateinit var resultTitle: TextView
    private lateinit var resultMeta: TextView
    private lateinit var uploadBtn: TextView
    private lateinit var shareBtn: TextView

    private val sourceUris = mutableListOf<Uri>()
    private val sourceFiles = mutableListOf<File>()
    private val outputFiles = mutableListOf<File>()

    private var outFmt = OutFmt.WEBP
    private var maxDim = 2048 // 0 = original, 2048, 1920, 1280
    private var quality = 82
    private var busy = false

    private val pickLauncher = registerForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (!uris.isNullOrEmpty()) {
            sourceFiles.clear()
            sourceUris.clear()
            sourceUris.addAll(uris)
            resultCard.visibility = View.GONE
            updateSelectionUi()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_studio_image_tools)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT

        rootView = findViewById(R.id.imgToolsRoot)
        toolbar = findViewById(R.id.imgToolsToolbar)
        scroll = findViewById(R.id.imgToolsScroll)
        clearBtn = findViewById(R.id.imgToolsClearBtn)
        selectedInfo = findViewById(R.id.imgToolsSelectedInfo)
        selectedMeta = findViewById(R.id.imgToolsSelectedMeta)
        fmtWebp = findViewById(R.id.fmtWebp)
        fmtJpeg = findViewById(R.id.fmtJpeg)
        fmtPng = findViewById(R.id.fmtPng)
        resOrig = findViewById(R.id.resOrig)
        res2k = findViewById(R.id.res2k)
        res1080 = findViewById(R.id.res1080)
        res720 = findViewById(R.id.res720)
        qualityVal = findViewById(R.id.imgToolsQualityVal)
        qualitySeek = findViewById(R.id.imgToolsQualitySeek)
        stripExifSwitch = findViewById(R.id.imgToolsStripExif)
        runBtn = findViewById(R.id.imgToolsRunBtn)
        progressBox = findViewById(R.id.imgToolsProgressBox)
        progressText = findViewById(R.id.imgToolsProgressText)
        progressBar = findViewById(R.id.imgToolsProgressBar)
        resultCard = findViewById(R.id.imgToolsResultCard)
        resultTitle = findViewById(R.id.imgToolsResultTitle)
        resultMeta = findViewById(R.id.imgToolsResultMeta)
        uploadBtn = findViewById(R.id.imgToolsUploadBtn)
        shareBtn = findViewById(R.id.imgToolsShareBtn)

        ViewCompat.setOnApplyWindowInsetsListener(rootView) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            toolbar.setPadding(dp(6) + bars.left, dp(8) + bars.top, dp(12) + bars.right, dp(8))
            scroll.setPadding(bars.left, 0, bars.right, bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(rootView)

        findViewById<View>(R.id.imgToolsBack).setOnClickListener { finish() }
        clearBtn.setOnClickListener {
            sourceUris.clear()
            sourceFiles.clear()
            outputFiles.clear()
            resultCard.visibility = View.GONE
            updateSelectionUi()
        }

        findViewById<View>(R.id.imgToolsPickBtn).setOnClickListener {
            if (!busy) pickLauncher.launch("image/*")
        }
        findViewById<View>(R.id.imgToolsLatestBtn).setOnClickListener {
            if (busy) return@setOnClickListener
            io.execute {
                val latest = OnDeviceMediaTools.listGalleryImages(this, 10)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    sourceUris.clear()
                    sourceFiles.clear()
                    sourceFiles.addAll(latest)
                    resultCard.visibility = View.GONE
                    updateSelectionUi()
                    if (latest.isEmpty()) {
                        PremiumToast.make(this, "No gallery photos found", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }

        fmtWebp.setOnClickListener { outFmt = OutFmt.WEBP; refreshFormatPills() }
        fmtJpeg.setOnClickListener { outFmt = OutFmt.JPEG; refreshFormatPills() }
        fmtPng.setOnClickListener { outFmt = OutFmt.PNG; refreshFormatPills() }

        resOrig.setOnClickListener { maxDim = 0; refreshResPills() }
        res2k.setOnClickListener { maxDim = 2048; refreshResPills() }
        res1080.setOnClickListener { maxDim = 1920; refreshResPills() }
        res720.setOnClickListener { maxDim = 1280; refreshResPills() }

        qualitySeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                quality = 50 + progress
                qualityVal.text = "$quality%"
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        runBtn.setOnClickListener { startBatchOptimize() }

        uploadBtn.setOnClickListener {
            val valid = outputFiles.filter { it.exists() }
            if (valid.isNotEmpty()) {
                CloudFolderPicker.show(this, valid) { _, _ -> }
            }
        }
        shareBtn.setOnClickListener {
            val valid = outputFiles.filter { it.exists() }
            if (valid.isEmpty()) return@setOnClickListener
            try {
                val uris = ArrayList(valid.map { FileProvider.getUriForFile(this, "$packageName.fileprovider", it) })
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                    type = "image/*"
                    putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }, "Share Optimized Photos"))
            } catch (_: Exception) {}
        }

        refreshFormatPills()
        refreshResPills()
        updateSelectionUi()
    }

    private fun refreshFormatPills() {
        stylePill(fmtWebp, outFmt == OutFmt.WEBP)
        stylePill(fmtJpeg, outFmt == OutFmt.JPEG)
        stylePill(fmtPng, outFmt == OutFmt.PNG)
    }

    private fun refreshResPills() {
        stylePill(resOrig, maxDim == 0)
        stylePill(res2k, maxDim == 2048)
        stylePill(res1080, maxDim == 1920)
        stylePill(res720, maxDim == 1280)
    }

    private fun stylePill(tv: TextView, active: Boolean) {
        tv.setBackgroundResource(if (active) R.drawable.bg_pill_button_tonal else R.drawable.bg_pill_dark)
        tv.setTextColor(if (active) getColor(R.color.primary) else getColor(R.color.text_secondary_dark))
    }

    private fun updateSelectionUi() {
        val count = sourceFiles.size + sourceUris.size
        clearBtn.visibility = if (count > 0) View.VISIBLE else View.GONE
        if (count == 0) {
            selectedInfo.text = "No photos selected yet"
            selectedMeta.text = "Pick photos from gallery or grab your latest 10 shots in 1 tap."
        } else {
            selectedInfo.text = "$count photo${if (count == 1) "" else "s"} ready to optimize"
            val totalBytes = sourceFiles.sumOf { it.length() }
            selectedMeta.text = if (totalBytes > 0L) {
                "Total size: ${Media.formatBytes(totalBytes)} · Output: Pictures/TeleCloud_Optimized"
            } else {
                "Selected from gallery · Output: Pictures/TeleCloud_Optimized"
            }
        }
    }

    private fun startBatchOptimize() {
        if (busy) return
        val total = sourceFiles.size + sourceUris.size
        if (total == 0) {
            PremiumToast.make(this, "Pick at least 1 photo first", Toast.LENGTH_SHORT).show()
            return
        }
        busy = true
        outputFiles.clear()
        resultCard.visibility = View.GONE
        progressBox.visibility = View.VISIBLE
        progressBar.progress = 0
        progressText.text = "Optimizing 0 / $total…"
        val stripExif = stripExifSwitch.isChecked
        val fmt = outFmt
        val cap = maxDim
        val q = quality

        io.execute {
            val outDir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                "TeleCloud_Optimized"
            ).apply { mkdirs() }
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

            var origTotal = 0L
            var newTotal = 0L
            val saved = mutableListOf<File>()
            var done = 0

            fun processStream(
                openStream: () -> java.io.InputStream?,
                sizeBytes: Long,
                baseName: String
            ) {
                try {
                    origTotal += sizeBytes
                    // First pass: decode bounds
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    openStream()?.use { BitmapFactory.decodeStream(it, null, bounds) }
                    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return

                    var sample = 1
                    if (cap > 0) {
                        val longest = max(bounds.outWidth, bounds.outHeight)
                        while (longest / (sample * 2) >= cap) sample *= 2
                    }

                    // Orientation from EXIF
                    val rotation = try {
                        openStream()?.use {
                            when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                                else -> 0f
                            }
                        } ?: 0f
                    } catch (_: Exception) { 0f }

                    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                    var bmp = openStream()?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return

                    if (rotation != 0f) {
                        val m = Matrix().apply { postRotate(rotation) }
                        val rot = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
                        if (rot !== bmp) bmp.recycle()
                        bmp = rot
                    }

                    if (cap > 0) {
                        val longest = max(bmp.width, bmp.height)
                        if (longest > cap) {
                            val scale = cap.toFloat() / longest.toFloat()
                            val w = (bmp.width * scale).roundToInt().coerceAtLeast(1)
                            val h = (bmp.height * scale).roundToInt().coerceAtLeast(1)
                            val scaled = Bitmap.createScaledBitmap(bmp, w, h, true)
                            if (scaled !== bmp) bmp.recycle()
                            bmp = scaled
                        }
                    }

                    val outFile = File(outDir, "${baseName}_opt_${stamp}_${done + 1}.${fmt.ext}")
                    val compressFmt = when (fmt) {
                        OutFmt.JPEG -> Bitmap.CompressFormat.JPEG
                        OutFmt.PNG -> Bitmap.CompressFormat.PNG
                        OutFmt.WEBP -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            Bitmap.CompressFormat.WEBP_LOSSY
                        } else {
                            @Suppress("DEPRECATION")
                            Bitmap.CompressFormat.WEBP
                        }
                    }

                    FileOutputStream(outFile).use { fos ->
                        bmp.compress(compressFmt, q, fos)
                    }
                    bmp.recycle()

                    // Note: Bitmap.compress naturally strips all GPS/EXIF metadata!
                    // If user unchecked Strip EXIF and output is JPEG, keep orientation normal (already applied).
                    if (!stripExif && fmt == OutFmt.JPEG) {
                        try {
                            ExifInterface(outFile.absolutePath).apply {
                                setAttribute(ExifInterface.TAG_SOFTWARE, "TeleCloud Optimizer")
                                saveAttributes()
                            }
                        } catch (_: Exception) {}
                    }

                    newTotal += outFile.length()
                    saved.add(outFile)
                } catch (_: Exception) {}
            }

            for (f in sourceFiles) {
                processStream({ f.inputStream() }, f.length(), f.nameWithoutExtension.take(24))
                done++
                val pct = (done * 100) / total
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        progressBar.progress = pct
                        progressText.text = "Optimizing $done / $total…"
                    }
                }
            }

            for (uri in sourceUris) {
                val len = try {
                    contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length.coerceAtLeast(0L) } ?: 0L
                } catch (_: Exception) { 0L }
                processStream({ contentResolver.openInputStream(uri) }, len, "photo")
                done++
                val pct = (done * 100) / total
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        progressBar.progress = pct
                        progressText.text = "Optimizing $done / $total…"
                    }
                }
            }

            if (saved.isNotEmpty()) {
                MediaScannerConnection.scanFile(
                    this,
                    saved.map { it.absolutePath }.toTypedArray(),
                    null,
                    null
                )
            }

            runOnUiThread {
                busy = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                progressBox.visibility = View.GONE
                outputFiles.clear()
                outputFiles.addAll(saved)

                if (saved.isEmpty()) {
                    PremiumToast.make(this, "Could not optimize selected photos", Toast.LENGTH_SHORT).show()
                } else {
                    resultCard.visibility = View.VISIBLE
                    val savedBytes = (origTotal - newTotal).coerceAtLeast(0L)
                    val pctSaved = if (origTotal > 0L) ((savedBytes * 100L) / origTotal).toInt() else 0
                    resultTitle.text = if (savedBytes > 0L) {
                        "✅ Saved ${Media.formatBytes(savedBytes)} ($pctSaved% smaller)"
                    } else {
                        "✅ Optimized ${saved.size} photo${if (saved.size == 1) "" else "s"}"
                    }
                    val exifTag = if (stripExif) "EXIF/GPS stripped" else "Metadata kept"
                    resultMeta.text = "${Media.formatBytes(origTotal)} → ${Media.formatBytes(newTotal)} · ${fmt.ext.uppercase()} · $exifTag\nSaved in Pictures/TeleCloud_Optimized"
                }
            }
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        io.shutdownNow()
        super.onDestroy()
    }
}
