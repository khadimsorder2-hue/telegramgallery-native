package com.md.clouddrive

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import java.io.File
import java.util.concurrent.Executors

/**
 * Dedicated Full-Screen QR & Barcode Gallery Scanner (v32.0):
 * - Scans local gallery photos on-device via Google ML Kit BarcodeScanning
 * - Displays photo thumbnail + decoded content + type badge (URL / Wi-Fi / Email / Text)
 * - 1-tap Open Link, Copy, Share, and View Photo in LocalMediaViewerActivity
 */
class StudioQrScannerActivity : AppCompatActivity() {

    companion object {
        fun open(ctx: Context) {
            ctx.startActivity(Intent(ctx, StudioQrScannerActivity::class.java))
        }
    }

    data class QrHit(val file: File, val value: String, val typeLabel: String, val isUrl: Boolean)

    private val io = Executors.newSingleThreadExecutor()

    private lateinit var rootView: View
    private lateinit var toolbar: View
    private lateinit var titleTv: TextView
    private lateinit var subTv: TextView
    private lateinit var actionPrimary: TextView
    private lateinit var recycler: RecyclerView
    private lateinit var emptyView: View
    private lateinit var emptyTitle: TextView
    private lateinit var emptySub: TextView
    private lateinit var busyView: View
    private lateinit var busyText: TextView
    private lateinit var busyBar: ProgressBar

    private val hits = mutableListOf<QrHit>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_studio_screen)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT

        rootView = findViewById(R.id.studioRoot)
        toolbar = findViewById(R.id.studioToolbar)
        titleTv = findViewById(R.id.studioTitle)
        subTv = findViewById(R.id.studioSubtitle)
        actionPrimary = findViewById(R.id.studioActionPrimary)
        recycler = findViewById(R.id.studioRecycler)
        emptyView = findViewById(R.id.studioEmpty)
        emptyTitle = findViewById(R.id.studioEmptyTitle)
        emptySub = findViewById(R.id.studioEmptySub)
        busyView = findViewById(R.id.studioBusy)
        busyText = findViewById(R.id.studioBusyText)
        busyBar = findViewById(R.id.studioBusyBar)

        ViewCompat.setOnApplyWindowInsetsListener(rootView) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            toolbar.setPadding(dp(6) + bars.left, dp(8) + bars.top, dp(12) + bars.right, dp(8))
            recycler.setPadding(dp(8) + bars.left, dp(6), dp(8) + bars.right, dp(24) + bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(rootView)

        findViewById<View>(R.id.studioBack).setOnClickListener { finish() }
        titleTv.text = "QR & Barcode Finder"
        subTv.text = "Decode QR codes & barcodes from gallery photos"

        actionPrimary.visibility = View.VISIBLE
        actionPrimary.text = "Rescan"
        actionPrimary.setOnClickListener { runScan() }

        recycler.layoutManager = LinearLayoutManager(this)
        recycler.adapter = QrAdapter()
        runScan()
    }

    private fun runScan() {
        busyView.visibility = View.VISIBLE
        busyBar.progress = 0
        busyText.text = "Scanning gallery for QR & barcodes…"

        io.execute {
            val files = OnDeviceMediaTools.listGalleryImages(this, 320)
            val scanner = BarcodeScanning.getClient()
            val found = mutableListOf<QrHit>()
            val total = files.size.coerceAtLeast(1)

            files.forEachIndexed { idx, file ->
                if (idx % 5 == 0 || idx == files.lastIndex) {
                    val pct = ((idx + 1) * 100) / total
                    runOnUiThread {
                        busyBar.progress = pct
                        busyText.text = "Scanning ${idx + 1} / ${files.size}"
                    }
                }
                val bmp = OnDeviceMediaTools.decodeScaled(file.absolutePath, 1024) ?: return@forEachIndexed
                try {
                    val codes = Tasks.await(scanner.process(InputImage.fromBitmap(bmp, 0)))
                    for (b in codes) {
                        val raw = b.rawValue?.trim().orEmpty()
                        if (raw.isEmpty()) continue
                        val (label, isUrl) = when (b.valueType) {
                            Barcode.TYPE_URL -> "URL" to true
                            Barcode.TYPE_WIFI -> "Wi-Fi" to false
                            Barcode.TYPE_EMAIL -> "Email" to false
                            Barcode.TYPE_PHONE -> "Phone" to false
                            Barcode.TYPE_CONTACT_INFO -> "Contact" to false
                            else -> (if (raw.startsWith("http://") || raw.startsWith("https://")) "URL" to true else "Code" to false)
                        }
                        found.add(QrHit(file, raw, label, isUrl))
                    }
                } catch (_: Exception) {
                } finally {
                    bmp.recycle()
                }
            }
            try { scanner.close() } catch (_: Exception) {}

            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                busyView.visibility = View.GONE
                hits.clear()
                hits.addAll(found)
                subTv.text = "${hits.size} code${if (hits.size == 1) "" else "s"} decoded on-device"
                if (hits.isEmpty()) {
                    recycler.visibility = View.GONE
                    emptyView.visibility = View.VISIBLE
                    emptyTitle.text = "No QR or barcodes found"
                    emptySub.text = "Screenshots or photos containing QR codes will appear here."
                } else {
                    emptyView.visibility = View.GONE
                    recycler.visibility = View.VISIBLE
                    recycler.adapter?.notifyDataSetChanged()
                }
            }
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        io.shutdownNow()
        super.onDestroy()
    }

    inner class QrAdapter : RecyclerView.Adapter<QrAdapter.VH>() {
        inner class VH(val root: LinearLayout) : RecyclerView.ViewHolder(root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val card = LinearLayout(parent.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_surface_card)
                setPadding(dp(10), dp(10), dp(10), dp(10))
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(dp(4), dp(4), dp(4), dp(6)) }
            }
            return VH(card)
        }

        override fun getItemCount() = hits.size

        override fun onBindViewHolder(h: VH, pos: Int) {
            val item = hits[pos]
            h.root.removeAllViews()

            val thumb = ImageView(this@StudioQrScannerActivity).apply {
                layoutParams = LinearLayout.LayoutParams(dp(64), dp(64))
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = null
                clipToOutline = true
                setOnClickListener {
                    LocalMediaViewerActivity.open(this@StudioQrScannerActivity, listOf(item.file.absolutePath), 0)
                }
            }
            Glide.with(this@StudioQrScannerActivity).load(item.file).centerCrop().into(thumb)
            h.root.addView(thumb)

            val col = LinearLayout(this@StudioQrScannerActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(12)
                    marginEnd = dp(8)
                }
            }
            col.addView(TextView(this@StudioQrScannerActivity).apply {
                text = "${item.typeLabel}  •  ${item.file.name}"
                setTextColor(Color.parseColor("#2AABEE"))
                textSize = 11.5f
                setTypeface(null, Typeface.BOLD)
                maxLines = 1
            })
            col.addView(TextView(this@StudioQrScannerActivity).apply {
                text = item.value
                setTextColor(Color.WHITE)
                textSize = 13f
                maxLines = 3
                setPadding(0, dp(3), 0, 0)
            })
            h.root.addView(col)

            val actBtn = TextView(this@StudioQrScannerActivity).apply {
                text = if (item.isUrl) "Open" else "Copy"
                setTextColor(Color.WHITE)
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setBackgroundResource(R.drawable.bg_pill_button_primary)
                setPadding(dp(11), dp(7), dp(11), dp(7))
                setOnClickListener {
                    if (item.isUrl) {
                        try {
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(item.value)))
                        } catch (_: Exception) {
                            PremiumToast.make(this@StudioQrScannerActivity, "Cannot open URL", Toast.LENGTH_SHORT).show()
                        }
                    } else {
                        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("QR Code", item.value))
                        PremiumToast.make(this@StudioQrScannerActivity, "Copied decoded value", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            h.root.addView(actBtn)

            h.root.setOnClickListener {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("QR Code", item.value))
                PremiumToast.make(this@StudioQrScannerActivity, "Copied: ${item.value.take(40)}", Toast.LENGTH_SHORT).show()
            }
        }
    }
}
