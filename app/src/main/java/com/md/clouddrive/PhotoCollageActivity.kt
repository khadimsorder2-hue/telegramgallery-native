package com.md.clouddrive

import android.content.Context
import android.content.Intent
import android.graphics.*
import android.os.Bundle
import android.os.Environment
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.AppCompatButton
import org.drinkless.tdlib.TdApi
import java.io.File
import java.io.FileOutputStream

/**
 * Instant HD Photo Collage Studio (v28.0):
 * Combines 2–4 selected cloud photos into a crisp 1600×1600 rounded collage
 * with switchable layouts, frame themes, shuffle order, Save to Device, and 1-tap Upload to Cloud.
 */
class PhotoCollageActivity : AppCompatActivity() {

    private lateinit var previewImg: ImageView
    private lateinit var loadingPill: TextView
    private lateinit var subTv: TextView
    private lateinit var layoutChips: LinearLayout
    private lateinit var themeChips: LinearLayout

    private var chatId: Long = 0L
    private var msgIds: LongArray = longArrayOf()
    private val bitmaps = mutableListOf<Bitmap>()
    private var renderedCollage: Bitmap? = null

    private var layoutStyle = 0 // 0=Grid, 1=Horizontal/Stack, 2=Hero+Strip
    private var frameTheme = 0  // 0=Obsidian, 1=Pure White, 2=Aurora Gradient, 3=Zero Gap

    private val layoutNames = listOf("Grid", "Split", "Hero Focus")
    private val themeNames = listOf("Obsidian", "Clean White", "Aurora", "Borderless")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        setContentView(R.layout.activity_photo_collage)
        window.statusBarColor = Color.parseColor("#070B12")
        window.navigationBarColor = Color.parseColor("#070B12")

        chatId = intent.getLongExtra("chatId", 0L)
        msgIds = intent.getLongArrayExtra("msgIds") ?: longArrayOf()

        previewImg = findViewById(R.id.colPreviewImg)
        loadingPill = findViewById(R.id.colLoadingPill)
        subTv = findViewById(R.id.colSubTv)
        layoutChips = findViewById(R.id.colLayoutChips)
        themeChips = findViewById(R.id.colThemeChips)

        subTv.text = "${msgIds.size} photos • 1600×1600 HD"
        findViewById<ImageButton>(R.id.colBackBtn).setOnClickListener { finish() }
        findViewById<View>(R.id.colSwapBtn).setOnClickListener {
            if (bitmaps.size >= 2) {
                val first = bitmaps.removeAt(0)
                bitmaps.add(first)
                renderCollageAsync()
            }
        }
        findViewById<AppCompatButton>(R.id.colSaveBtn).setOnClickListener { saveCollage(uploadToCloud = false) }
        findViewById<AppCompatButton>(R.id.colUploadBtn).setOnClickListener { saveCollage(uploadToCloud = true) }

        buildChips()
        loadSelectedPhotos()
        window.decorView.post { UiPolish.polishTree(window.decorView) }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::previewImg.isInitialized) previewImg.setImageDrawable(null)
        renderedCollage?.recycle()
        renderedCollage = null
        bitmaps.forEach { try { it.recycle() } catch (_: Exception) {} }
        bitmaps.clear()
    }

    private fun buildChips() {
        val dp = resources.displayMetrics.density
        layoutChips.removeAllViews()
        for ((idx, label) in layoutNames.withIndex()) {
            val active = idx == layoutStyle
            val chip = TextView(this).apply {
                text = label
                textSize = 12f
                setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(if (active) Color.WHITE else Color.parseColor("#B3FFFFFF"))
                setBackgroundResource(if (active) R.drawable.bg_chip_active else R.drawable.bg_chip)
                setPadding((14 * dp).toInt(), (7 * dp).toInt(), (14 * dp).toInt(), (7 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = (8 * dp).toInt() }
                setOnClickListener {
                    layoutStyle = idx
                    buildChips()
                    renderCollageAsync()
                }
            }
            UiPolish.attachSpringPress(chip, 0.95f)
            layoutChips.addView(chip)
        }

        themeChips.removeAllViews()
        for ((idx, label) in themeNames.withIndex()) {
            val active = idx == frameTheme
            val chip = TextView(this).apply {
                text = label
                textSize = 12f
                setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(if (active) Color.WHITE else Color.parseColor("#B3FFFFFF"))
                setBackgroundResource(if (active) R.drawable.bg_chip_active else R.drawable.bg_chip)
                setPadding((14 * dp).toInt(), (7 * dp).toInt(), (14 * dp).toInt(), (7 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = (8 * dp).toInt() }
                setOnClickListener {
                    frameTheme = idx
                    buildChips()
                    renderCollageAsync()
                }
            }
            UiPolish.attachSpringPress(chip, 0.95f)
            themeChips.addView(chip)
        }
    }

    private fun loadSelectedPhotos() {
        loadingPill.visibility = View.VISIBLE
        Thread {
            val loaded = mutableListOf<Bitmap>()
            for (mid in msgIds.take(4)) {
                try {
                    val msg = Td.cast<TdApi.Message>(Td.sendSync(TdApi.GetMessage(chatId, mid), 15))
                    val item = msg?.let { Media.Item.fromMessage(it) } ?: continue
                    val latch = java.util.concurrent.CountDownLatch(1)
                    var path: String? = null
                    FileResolver.download(this, chatId, item) { p ->
                        path = p
                        latch.countDown()
                    }
                    latch.await(25, java.util.concurrent.TimeUnit.SECONDS)
                    val p = path ?: continue
                    val bmp = decodeSampled(p, 1080)
                    if (bmp != null) loaded.add(bmp)
                } catch (_: Exception) {}
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                bitmaps.clear()
                bitmaps.addAll(loaded)
                if (bitmaps.size < 2) {
                    loadingPill.visibility = View.GONE
                    PremiumToast.make(this, "Need at least 2 loaded photos for collage", Toast.LENGTH_SHORT).show()
                    finish()
                    return@runOnUiThread
                }
                renderCollageAsync()
            }
        }.start()
    }

    private fun decodeSampled(path: String, reqSize: Int): Bitmap? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, opts)
        var inSample = 1
        while (opts.outWidth / inSample > reqSize * 2 || opts.outHeight / inSample > reqSize * 2) {
            inSample *= 2
        }
        return BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = inSample })
    }

    private fun renderCollageAsync() {
        if (bitmaps.size < 2) return
        loadingPill.visibility = View.VISIBLE
        val snaps = ArrayList(bitmaps)
        val style = layoutStyle
        val theme = frameTheme
        Thread {
            val out = composeCollage(snaps, style, theme)
            runOnUiThread {
                if (isFinishing || isDestroyed) {
                    out.recycle()
                    return@runOnUiThread
                }
                val prev = renderedCollage
                renderedCollage = out
                previewImg.setImageBitmap(out)
                loadingPill.visibility = View.GONE
                if (prev != null && prev != out) try { prev.recycle() } catch (_: Exception) {}
            }
        }.start()
    }

    private fun composeCollage(pics: List<Bitmap>, style: Int, theme: Int): Bitmap {
        val size = 1600
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        val gap = if (theme == 3) 0f else 22f
        val radius = if (theme == 3) 0f else 28f

        when (theme) {
            0 -> canvas.drawColor(Color.parseColor("#0B111C"))
            1 -> canvas.drawColor(Color.WHITE)
            2 -> {
                val bgPaint = Paint().apply {
                    shader = LinearGradient(
                        0f, 0f, size.toFloat(), size.toFloat(),
                        intArrayOf(Color.parseColor("#0C1628"), Color.parseColor("#1E1B4B"), Color.parseColor("#064E3B")),
                        null, Shader.TileMode.CLAMP
                    )
                }
                canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), bgPaint)
            }
            else -> canvas.drawColor(Color.BLACK)
        }

        val rects = computeRects(pics.size, style, size.toFloat(), gap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        for (i in rects.indices) {
            val src = pics[i % pics.size]
            val dst = rects[i]
            drawCenterCropRounded(canvas, src, dst, radius, paint)
        }
        return bmp
    }

    private fun computeRects(count: Int, style: Int, s: Float, g: Float): List<RectF> {
        val inner = s - g * 2f
        return when (count) {
            2 -> when (style) {
                1 -> { // Top / Bottom split
                    val h = (inner - g) / 2f
                    listOf(RectF(g, g, s - g, g + h), RectF(g, g + h + g, s - g, s - g))
                }
                2 -> { // 65/35 Hero Focus
                    val w1 = (inner - g) * 0.62f
                    listOf(RectF(g, g, g + w1, s - g), RectF(g + w1 + g, g, s - g, s - g))
                }
                else -> { // 50/50 Side-by-side
                    val w = (inner - g) / 2f
                    listOf(RectF(g, g, g + w, s - g), RectF(g + w + g, g, s - g, s - g))
                }
            }
            3 -> when (style) {
                1 -> { // 3 horizontal rows
                    val h = (inner - g * 2f) / 3f
                    listOf(
                        RectF(g, g, s - g, g + h),
                        RectF(g, g + h + g, s - g, g + h * 2f + g),
                        RectF(g, g + (h + g) * 2f, s - g, s - g)
                    )
                }
                2 -> { // Top hero + 2 bottom
                    val h1 = (inner - g) * 0.58f
                    val w2 = (inner - g) / 2f
                    listOf(
                        RectF(g, g, s - g, g + h1),
                        RectF(g, g + h1 + g, g + w2, s - g),
                        RectF(g + w2 + g, g + h1 + g, s - g, s - g)
                    )
                }
                else -> { // Left hero + 2 right stacked
                    val w1 = (inner - g) * 0.55f
                    val h2 = (inner - g) / 2f
                    listOf(
                        RectF(g, g, g + w1, s - g),
                        RectF(g + w1 + g, g, s - g, g + h2),
                        RectF(g + w1 + g, g + h2 + g, s - g, s - g)
                    )
                }
            }
            else -> when (style) {
                1 -> { // 4 vertical strips
                    val w = (inner - g * 3f) / 4f
                    (0..3).map { i -> RectF(g + i * (w + g), g, g + i * (w + g) + w, s - g) }
                }
                2 -> { // Big top + 3 bottom
                    val h1 = (inner - g) * 0.60f
                    val w3 = (inner - g * 2f) / 3f
                    listOf(
                        RectF(g, g, s - g, g + h1),
                        RectF(g, g + h1 + g, g + w3, s - g),
                        RectF(g + w3 + g, g + h1 + g, g + w3 * 2f + g, s - g),
                        RectF(g + (w3 + g) * 2f, g + h1 + g, s - g, s - g)
                    )
                }
                else -> { // Classic 2x2 grid
                    val half = (inner - g) / 2f
                    listOf(
                        RectF(g, g, g + half, g + half),
                        RectF(g + half + g, g, s - g, g + half),
                        RectF(g, g + half + g, g + half, s - g),
                        RectF(g + half + g, g + half + g, s - g, s - g)
                    )
                }
            }
        }
    }

    private fun drawCenterCropRounded(canvas: Canvas, src: Bitmap, dst: RectF, radius: Float, paint: Paint) {
        val save = canvas.save()
        if (radius > 0f) {
            val path = Path().apply { addRoundRect(dst, radius, radius, Path.Direction.CW) }
            canvas.clipPath(path)
        } else {
            canvas.clipRect(dst)
        }
        val scale = maxOf(dst.width() / src.width.toFloat(), dst.height() / src.height.toFloat())
        val scaledW = src.width * scale
        val scaledH = src.height * scale
        val left = dst.left + (dst.width() - scaledW) / 2f
        val top = dst.top + (dst.height() - scaledH) / 2f
        canvas.drawBitmap(src, null, RectF(left, top, left + scaledW, top + scaledH), paint)
        canvas.restoreToCount(save)
    }

    private fun saveCollage(uploadToCloud: Boolean) {
        val bmp = renderedCollage ?: return
        loadingPill.text = if (uploadToCloud) "Uploading Collage…" else "Saving HD Collage…"
        loadingPill.visibility = View.VISIBLE
        Thread {
            try {
                val dlDir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    "TeleCloud"
                ).apply { mkdirs() }
                val outFile = File(dlDir, "TeleCloud_Collage_${System.currentTimeMillis()}.jpg")
                FileOutputStream(outFile).use { fos ->
                    bmp.compress(Bitmap.CompressFormat.JPEG, 94, fos)
                }
                if (uploadToCloud && chatId != 0L) {
                    val photo = TdApi.InputMessagePhoto().apply {
                        this.photo = TdApi.InputPhoto().apply {
                            this.photo = TdApi.InputFileLocal(outFile.absolutePath)
                            this.width = bmp.width
                            this.height = bmp.height
                        }
                        this.caption = TdApi.FormattedText("#Collage", emptyArray())
                    }
                    Td.sendSync(TdApi.SendMessage().apply {
                        this.chatId = this@PhotoCollageActivity.chatId
                        this.inputMessageContent = photo
                    }, 30)
                }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    loadingPill.visibility = View.GONE
                    val msg = if (uploadToCloud) "Collage saved & uploaded to Cloud ✨" else "Saved to Downloads/TeleCloud ✨"
                    PremiumToast.make(this, msg, Toast.LENGTH_LONG).show()
                    if (uploadToCloud) {
                        setResult(RESULT_OK)
                        finish()
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    loadingPill.visibility = View.GONE
                    PremiumToast.make(this, "Collage save failed: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    companion object {
        fun open(ctx: Context, chatId: Long, msgIds: LongArray) {
            ctx.startActivity(Intent(ctx, PhotoCollageActivity::class.java).apply {
                putExtra("chatId", chatId)
                putExtra("msgIds", msgIds)
            })
        }
    }
}
