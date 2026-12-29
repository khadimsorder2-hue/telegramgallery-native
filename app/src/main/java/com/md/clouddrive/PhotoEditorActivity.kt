package com.md.clouddrive

import android.content.Context
import android.content.Intent
import android.graphics.*
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.view.MotionEvent
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs

/**
 * Quick Photo Editor (v11.0):
 * - Interactive 4-corner crop box with rule-of-thirds grid & aspect ratio presets (Free, 1:1, 4:3, 16:9)
 * - Rotate 90° L/R & Flip Horizontal
 * - JPEG Quality / Compression slider (40%–100%)
 * - Save to Downloads/TeleCloud OR Save & Upload directly to a TeleCloud folder
 */
class PhotoEditorActivity : AppCompatActivity() {

    companion object {
        private const val X_PATH = "path"
        private const val X_NAME = "name"
        private const val X_CHAT_ID = "chatId"

        fun open(ctx: Context, filePath: String, fileName: String, chatId: Long = 0L) {
            ctx.startActivity(Intent(ctx, PhotoEditorActivity::class.java).apply {
                putExtra(X_PATH, filePath)
                putExtra(X_NAME, fileName)
                putExtra(X_CHAT_ID, chatId)
            })
        }
    }

    private lateinit var cropView: CropImageView
    private lateinit var qualityLabel: TextView
    private lateinit var qualitySeek: SeekBar

    private var sourceBitmap: Bitmap? = null
    private var baseBitmap: Bitmap? = null
    private var filterMode = 0 // 0 none, 1 mono, 2 sepia, 3 warm, 4 cool, 5 vivid
    private var fileName = "edited.jpg"
    private var chatId = 0L
    private var quality = 85

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        setContentView(R.layout.activity_photo_editor)
        window.decorView.post { UiPolish.polishTree(window.decorView) }
        window.statusBarColor = Color.parseColor("#0E1723")
        window.navigationBarColor = Color.parseColor("#080E16")

        val path = intent.getStringExtra(X_PATH) ?: ""
        fileName = intent.getStringExtra(X_NAME) ?: "photo.jpg"
        chatId = intent.getLongExtra(X_CHAT_ID, 0L)

        qualityLabel = findViewById(R.id.peQualityLabel)
        qualitySeek = findViewById(R.id.peQualitySeek)

        val container = findViewById<FrameLayout>(R.id.peCanvasContainer)
        cropView = CropImageView(this)
        container.addView(cropView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))

        findViewById<ImageButton>(R.id.peBack).setOnClickListener { finish() }

        // Load bitmap safely (downscale if > 2048px to protect low-RAM devices)
        val bmp = decodeSampled(path, 2048)
        if (bmp == null) {
            PremiumToast.make(this, "Could not load photo", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        sourceBitmap = bmp
        cropView.setBitmap(bmp)

        baseBitmap = bmp.copy(bmp.config ?: Bitmap.Config.ARGB_8888, true)

        val brightSeek = findViewById<SeekBar>(R.id.peBrightSeek)
        val contrastSeek = findViewById<SeekBar>(R.id.peContrastSeek)
        val satSeek = findViewById<SeekBar>(R.id.peSatSeek)
        val adjListener = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) applyLooks()
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) { applyLooks() }
        }
        brightSeek.setOnSeekBarChangeListener(adjListener)
        contrastSeek.setOnSeekBarChangeListener(adjListener)
        satSeek.setOnSeekBarChangeListener(adjListener)

        fun selectFilter(mode: Int, active: View) {
            filterMode = mode
            listOf(R.id.peFilterNone, R.id.peFilterMono, R.id.peFilterSepia, R.id.peFilterWarm, R.id.peFilterCool, R.id.peFilterVivid).forEach { id ->
                findViewById<View>(id).setBackgroundResource(R.drawable.bg_chip)
            }
            active.setBackgroundResource(R.drawable.bg_pill_button_primary)
            applyLooks()
        }
        findViewById<View>(R.id.peFilterNone).setOnClickListener { selectFilter(0, it) }
        findViewById<View>(R.id.peFilterMono).setOnClickListener { selectFilter(1, it) }
        findViewById<View>(R.id.peFilterSepia).setOnClickListener { selectFilter(2, it) }
        findViewById<View>(R.id.peFilterWarm).setOnClickListener { selectFilter(3, it) }
        findViewById<View>(R.id.peFilterCool).setOnClickListener { selectFilter(4, it) }
        findViewById<View>(R.id.peFilterVivid).setOnClickListener { selectFilter(5, it) }


        findViewById<Button>(R.id.peRotateLeft).setOnClickListener { transformBitmap(-90f, false) }
        findViewById<Button>(R.id.peRotateRight).setOnClickListener { transformBitmap(90f, false) }
        findViewById<Button>(R.id.peFlipH).setOnClickListener { transformBitmap(0f, true) }

        findViewById<Button>(R.id.peAspectFree).setOnClickListener { cropView.setAspectRatio(0f) }
        findViewById<Button>(R.id.peAspect11).setOnClickListener { cropView.setAspectRatio(1f) }
        findViewById<Button>(R.id.peAspect43).setOnClickListener { cropView.setAspectRatio(4f / 3f) }
        findViewById<Button>(R.id.peAspect169).setOnClickListener { cropView.setAspectRatio(16f / 9f) }

        qualitySeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                quality = 40 + progress
                qualityLabel.text = "Quality: $quality%"
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        findViewById<Button>(R.id.peSaveBtn).setOnClickListener { showSaveOptions() }
    }

    private fun decodeSampled(path: String, maxDim: Int): Bitmap? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, opts)
        var sample = 1
        while (opts.outWidth / sample > maxDim || opts.outHeight / sample > maxDim) sample *= 2
        val load = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeFile(path, load)
    }


    /** Apply brightness / contrast / saturation + selected filter on top of baseBitmap. */
    private fun applyLooks() {
        val base = baseBitmap ?: return
        val b = ((findViewById<SeekBar>(R.id.peBrightSeek).progress) / 100f) // 0..2
        val c = ((findViewById<SeekBar>(R.id.peContrastSeek).progress) / 100f)
        val s = ((findViewById<SeekBar>(R.id.peSatSeek).progress) / 100f)

        val cm = ColorMatrix()
        // Contrast around midpoint
        val translate = (-0.5f * c + 0.5f) * 255f
        cm.postConcat(ColorMatrix(floatArrayOf(
            c, 0f, 0f, 0f, translate,
            0f, c, 0f, 0f, translate,
            0f, 0f, c, 0f, translate,
            0f, 0f, 0f, 1f, 0f
        )))
        // Brightness
        val br = (b - 1f) * 80f
        cm.postConcat(ColorMatrix(floatArrayOf(
            1f, 0f, 0f, 0f, br,
            0f, 1f, 0f, 0f, br,
            0f, 0f, 1f, 0f, br,
            0f, 0f, 0f, 1f, 0f
        )))
        // Saturation
        val sat = ColorMatrix(); sat.setSaturation(s); cm.postConcat(sat)

        when (filterMode) {
            1 -> { val g = ColorMatrix(); g.setSaturation(0f); cm.postConcat(g) }
            2 -> cm.postConcat(ColorMatrix(floatArrayOf(
                0.393f, 0.769f, 0.189f, 0f, 0f,
                0.349f, 0.686f, 0.168f, 0f, 0f,
                0.272f, 0.534f, 0.131f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f
            )))
            3 -> cm.postConcat(ColorMatrix(floatArrayOf(
                1.1f, 0f, 0f, 0f, 15f,
                0f, 1.0f, 0f, 0f, 5f,
                0f, 0f, 0.9f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f
            )))
            4 -> cm.postConcat(ColorMatrix(floatArrayOf(
                0.9f, 0f, 0f, 0f, 0f,
                0f, 1.0f, 0f, 0f, 5f,
                0f, 0f, 1.15f, 0f, 20f,
                0f, 0f, 0f, 1f, 0f
            )))
            5 -> cm.postConcat(ColorMatrix(floatArrayOf(
                1.2f, 0f, 0f, 0f, 0f,
                0f, 1.15f, 0f, 0f, 0f,
                0f, 0f, 1.2f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f
            )))
        }

        val out = Bitmap.createBitmap(base.width, base.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        paint.colorFilter = ColorMatrixColorFilter(cm)
        canvas.drawBitmap(base, 0f, 0f, paint)
        try { if (sourceBitmap != null && sourceBitmap !== base && sourceBitmap !== out) sourceBitmap?.recycle() } catch (_: Exception) {}
        sourceBitmap = out
        cropView.setBitmap(out)
    }

    private fun transformBitmap(rotateDeg: Float, flipH: Boolean) {
        val cur = baseBitmap ?: sourceBitmap ?: return
        val m = Matrix()
        if (rotateDeg != 0f) m.postRotate(rotateDeg)
        if (flipH) m.postScale(-1f, 1f, cur.width / 2f, cur.height / 2f)
        val next = Bitmap.createBitmap(cur, 0, 0, cur.width, cur.height, m, true)
        if (next != cur && cur != sourceBitmap) { /* keep */ }
        try { if (baseBitmap != null && baseBitmap !== next) baseBitmap?.recycle() } catch (_: Exception) {}
        baseBitmap = next
        applyLooks()
    }

    private fun showSaveOptions() {
        val opts = arrayOf(
            getString(R.string.photo_save_downloads),
            getString(R.string.photo_save_upload)
        )
        PremiumSheet.showOptions(
            this,
            getString(R.string.photo_editor_title),
            fileName,
            "🎨",
            listOf(
                PremiumSheet.OptionItem(opts[0], "Save edited JPEG to Downloads/TeleCloud", "💾"),
                PremiumSheet.OptionItem(opts[1], "Save & upload to Telegram", "☁️")
            )
        ) { which ->
                val cropped = cropView.getCroppedBitmap() ?: return@showOptions
                val baseName = fileName.substringBeforeLast('.')
                val outName = "${baseName}_edited_${System.currentTimeMillis() % 10000}.jpg"
                Thread {
                    try {
                        val outDir = File(
                            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                            "TeleCloud"
                        ).apply { mkdirs() }
                        val outFile = File(outDir, outName)
                        FileOutputStream(outFile).use { fos ->
                            cropped.compress(Bitmap.CompressFormat.JPEG, quality, fos)
                        }
                        if (intent.getBooleanExtra("returnResult", false)) {
                            runOnUiThread {
                                if (isFinishing || isDestroyed) return@runOnUiThread
                                setResult(RESULT_OK, Intent().putExtra("editedPath", outFile.absolutePath))
                                PremiumToast.make(this, "Photo updated for upload", Toast.LENGTH_SHORT).show()
                                finish()
                            }
                        } else if (which == 1) {
                            val targetChat = if (chatId != 0L) chatId else Td.ensureSavedMessagesChat()
                            UploadQueue.enqueue(this, Uri.fromFile(outFile), targetChat, fromSync = false)
                            runOnUiThread {
                                if (isFinishing || isDestroyed) return@runOnUiThread
                                PremiumToast.make(this, "Saved & queued for upload (${Media.formatBytes(outFile.length())})", Toast.LENGTH_LONG).show()
                                UploadActivity.openMonitor(this)
                                finish()
                            }
                        } else {
                            runOnUiThread {
                                if (isFinishing || isDestroyed) return@runOnUiThread
                                PremiumToast.make(this, "Saved to Downloads/TeleCloud/$outName (${Media.formatBytes(outFile.length())})", Toast.LENGTH_LONG).show()
                                finish()
                            }
                        }
                    } catch (e: Exception) {
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            PremiumToast.make(this, "Save failed: ${e.message}", Toast.LENGTH_SHORT).show()
                        }
                    }
                }.start()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        try { sourceBitmap?.recycle() } catch (_: Exception) {}
        try { if (baseBitmap !== sourceBitmap) baseBitmap?.recycle() } catch (_: Exception) {}
        sourceBitmap = null
        baseBitmap = null
    }

    /** Lightweight interactive crop canvas with rule-of-thirds overlay & 4-corner handles. */
    class CropImageView(ctx: Context) : View(ctx) {
        private var bmp: Bitmap? = null
        private val imgRect = RectF()
        private val cropRect = RectF()
        private var dragMode = 0 // 1=TL, 2=TR, 3=BL, 4=BR, 5=MOVE
        private var lastX = 0f
        private var lastY = 0f

        private val scrimPaint = Paint().apply { color = 0xAA000000.toInt() }
        private val borderPaint = Paint().apply {
            color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 3f; isAntiAlias = true
        }
        private val gridPaint = Paint().apply {
            color = 0x66FFFFFF; style = Paint.Style.STROKE; strokeWidth = 1.5f
        }
        private val handlePaint = Paint().apply {
            color = 0xFF2AABEE.toInt(); style = Paint.Style.FILL; isAntiAlias = true
        }

        fun setBitmap(b: Bitmap) {
            bmp = b
            requestLayout()
            post { resetRects(); invalidate() }
        }

        fun setAspectRatio(ratio: Float) {
            if (imgRect.isEmpty) return
            if (ratio <= 0f) {
                cropRect.set(imgRect)
            } else {
                val cx = imgRect.centerX()
                val cy = imgRect.centerY()
                var w = imgRect.width() * 0.9f
                var h = w / ratio
                if (h > imgRect.height() * 0.9f) {
                    h = imgRect.height() * 0.9f
                    w = h * ratio
                }
                cropRect.set(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
            }
            invalidate()
        }

        private fun resetRects() {
            val b = bmp ?: return
            if (width <= 0 || height <= 0) return
            val pad = 32f
            val availW = (width - pad * 2).coerceAtLeast(1f)
            val availH = (height - pad * 2).coerceAtLeast(1f)
            val scale = minOf(availW / b.width, availH / b.height)
            val dw = b.width * scale
            val dh = b.height * scale
            val left = (width - dw) / 2f
            val top = (height - dh) / 2f
            imgRect.set(left, top, left + dw, top + dh)
            cropRect.set(imgRect)
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            resetRects()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val b = bmp ?: return
            canvas.drawBitmap(b, null, imgRect, null)
            // Dark scrim outside crop box
            canvas.drawRect(imgRect.left, imgRect.top, imgRect.right, cropRect.top, scrimPaint)
            canvas.drawRect(imgRect.left, cropRect.bottom, imgRect.right, imgRect.bottom, scrimPaint)
            canvas.drawRect(imgRect.left, cropRect.top, cropRect.left, cropRect.bottom, scrimPaint)
            canvas.drawRect(cropRect.right, cropRect.top, imgRect.right, cropRect.bottom, scrimPaint)

            // Rule-of-thirds grid
            val tw = cropRect.width() / 3f
            val th = cropRect.height() / 3f
            canvas.drawLine(cropRect.left + tw, cropRect.top, cropRect.left + tw, cropRect.bottom, gridPaint)
            canvas.drawLine(cropRect.left + 2 * tw, cropRect.top, cropRect.left + 2 * tw, cropRect.bottom, gridPaint)
            canvas.drawLine(cropRect.left, cropRect.top + th, cropRect.right, cropRect.top + th, gridPaint)
            canvas.drawLine(cropRect.left, cropRect.top + 2 * th, cropRect.right, cropRect.top + 2 * th, gridPaint)

            // Border & 4 corner handles
            canvas.drawRect(cropRect, borderPaint)
            val r = 14f
            canvas.drawCircle(cropRect.left, cropRect.top, r, handlePaint)
            canvas.drawCircle(cropRect.right, cropRect.top, r, handlePaint)
            canvas.drawCircle(cropRect.left, cropRect.bottom, r, handlePaint)
            canvas.drawCircle(cropRect.right, cropRect.bottom, r, handlePaint)
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            val touchR = 48f
            val minSz = 80f
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    lastX = e.x; lastY = e.y
                    dragMode = when {
                        abs(e.x - cropRect.left) < touchR && abs(e.y - cropRect.top) < touchR -> 1
                        abs(e.x - cropRect.right) < touchR && abs(e.y - cropRect.top) < touchR -> 2
                        abs(e.x - cropRect.left) < touchR && abs(e.y - cropRect.bottom) < touchR -> 3
                        abs(e.x - cropRect.right) < touchR && abs(e.y - cropRect.bottom) < touchR -> 4
                        cropRect.contains(e.x, e.y) -> 5
                        else -> 0
                    }
                    return dragMode != 0
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.x - lastX
                    val dy = e.y - lastY
                    lastX = e.x; lastY = e.y
                    when (dragMode) {
                        1 -> {
                            cropRect.left = (cropRect.left + dx).coerceIn(imgRect.left, cropRect.right - minSz)
                            cropRect.top = (cropRect.top + dy).coerceIn(imgRect.top, cropRect.bottom - minSz)
                        }
                        2 -> {
                            cropRect.right = (cropRect.right + dx).coerceIn(cropRect.left + minSz, imgRect.right)
                            cropRect.top = (cropRect.top + dy).coerceIn(imgRect.top, cropRect.bottom - minSz)
                        }
                        3 -> {
                            cropRect.left = (cropRect.left + dx).coerceIn(imgRect.left, cropRect.right - minSz)
                            cropRect.bottom = (cropRect.bottom + dy).coerceIn(cropRect.top + minSz, imgRect.bottom)
                        }
                        4 -> {
                            cropRect.right = (cropRect.right + dx).coerceIn(cropRect.left + minSz, imgRect.right)
                            cropRect.bottom = (cropRect.bottom + dy).coerceIn(cropRect.top + minSz, imgRect.bottom)
                        }
                        5 -> {
                            val nx = dx.coerceIn(imgRect.left - cropRect.left, imgRect.right - cropRect.right)
                            val ny = dy.coerceIn(imgRect.top - cropRect.top, imgRect.bottom - cropRect.bottom)
                            cropRect.offset(nx, ny)
                        }
                    }
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> dragMode = 0
            }
            return super.onTouchEvent(e)
        }

        fun getCroppedBitmap(): Bitmap? {
            val b = bmp ?: return null
            if (imgRect.isEmpty) return b
            val sx = b.width / imgRect.width()
            val sy = b.height / imgRect.height()
            val x = ((cropRect.left - imgRect.left) * sx).toInt().coerceIn(0, b.width - 1)
            val y = ((cropRect.top - imgRect.top) * sy).toInt().coerceIn(0, b.height - 1)
            val w = (cropRect.width() * sx).toInt().coerceIn(1, b.width - x)
            val h = (cropRect.height() * sy).toInt().coerceIn(1, b.height - y)
            return Bitmap.createBitmap(b, x, y, w, h)
        }
    }
}
