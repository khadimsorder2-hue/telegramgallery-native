package com.md.clouddrive

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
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
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/**
 * Dedicated Full-Screen OCR Text-in-Photos Studio (v32.0):
 * - On-device ML Kit TextRecognition with persistent local cache (instant repeat search)
 * - Live search bar + smart filter chips (All, Numbers/IDs, Links, Prices/Receipts)
 * - Photo thumbnail + extracted text preview + 1-tap Copy + Full Text Inspector Sheet
 */
class StudioOcrActivity : AppCompatActivity() {

    companion object {
        private const val CACHE_FILE = "studio_ocr_cache_v32.json"

        fun open(ctx: Context) {
            ctx.startActivity(Intent(ctx, StudioOcrActivity::class.java))
        }
    }

    data class OcrEntry(val path: String, val text: String)

    private val io = Executors.newSingleThreadExecutor()

    private lateinit var rootView: View
    private lateinit var toolbar: View
    private lateinit var titleTv: TextView
    private lateinit var subTv: TextView
    private lateinit var actionPrimary: TextView
    private lateinit var headerSlot: LinearLayout
    private lateinit var recycler: RecyclerView
    private lateinit var emptyView: View
    private lateinit var emptyTitle: TextView
    private lateinit var emptySub: TextView
    private lateinit var busyView: View
    private lateinit var busyText: TextView
    private lateinit var busyBar: ProgressBar

    private val allEntries = mutableListOf<OcrEntry>()
    private val filtered = mutableListOf<OcrEntry>()
    private var activeFilter = 0 // 0=All, 1=Numbers/IDs, 2=Links, 3=Receipts
    private var query = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_studio_ocr)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT

        rootView = findViewById(R.id.studioRoot)
        toolbar = findViewById(R.id.studioToolbar)
        titleTv = findViewById(R.id.studioTitle)
        subTv = findViewById(R.id.studioSubtitle)
        actionPrimary = findViewById(R.id.studioActionPrimary)
        headerSlot = findViewById(R.id.studioHeaderSlot)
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
        titleTv.text = "OCR Photo Search"
        subTv.text = "Extract & search text inside local photos"

        actionPrimary.visibility = View.VISIBLE
        actionPrimary.text = "Scan"
        actionPrimary.setOnClickListener { runOcrScan(forceFresh = true) }

        buildSearchHeader()
        recycler.layoutManager = LinearLayoutManager(this)
        recycler.adapter = OcrAdapter()

        loadCache()
        applyFilter()
        if (allEntries.isEmpty()) {
            runOcrScan(forceFresh = false)
        }
    }

    private fun buildSearchHeader() {
        headerSlot.removeAllViews()
        headerSlot.visibility = View.VISIBLE

        val searchBox = EditText(this).apply {
            hint = "Search text, invoice, NID, phone, link…"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#64748B"))
            setBackgroundResource(R.drawable.bg_search_pill)
            setPadding(dp(14), dp(11), dp(14), dp(11))
            textSize = 14f
            isSingleLine = true
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    query = s?.toString()?.trim().orEmpty()
                    applyFilter()
                }
                override fun afterTextChanged(s: Editable?) {}
            })
        }
        headerSlot.addView(searchBox)

        val scroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(0, dp(8), 0, dp(2))
        }
        val chipRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val labels = listOf("All Text", "Numbers / IDs", "Links / URLs", "Receipts / Prices")
        fun renderChips() {
            chipRow.removeAllViews()
            labels.forEachIndexed { i, lbl ->
                val active = i == activeFilter
                chipRow.addView(TextView(this).apply {
                    text = lbl
                    textSize = 12f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(if (active) Color.WHITE else Color.parseColor("#94A3B8"))
                    setBackgroundResource(if (active) R.drawable.bg_pill_button_primary else R.drawable.bg_chip)
                    setPadding(dp(12), dp(6), dp(12), dp(6))
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                        marginEnd = dp(8)
                    }
                    setOnClickListener {
                        activeFilter = i
                        renderChips()
                        applyFilter()
                    }
                })
            }
        }
        renderChips()
        scroll.addView(chipRow)
        headerSlot.addView(scroll)
    }

    private fun applyFilter() {
        val q = query.lowercase()
        filtered.clear()
        for (e in allEntries) {
            if (!File(e.path).exists()) continue
            val t = e.text
            val matchChip = when (activeFilter) {
                1 -> Regex("\\d{5,}").containsMatchIn(t)
                2 -> t.contains("http", true) || t.contains("www.", true) || t.contains(".com", true)
                3 -> t.contains("total", true) || t.contains("tk", true) || t.contains("bdt", true) ||
                    t.contains("$") || t.contains("৳") || t.contains("invoice", true) || t.contains("receipt", true)
                else -> true
            }
            val matchQ = q.isEmpty() || t.lowercase().contains(q) || File(e.path).name.lowercase().contains(q)
            if (matchChip && matchQ) filtered.add(e)
        }
        subTv.text = "${filtered.size} photo${if (filtered.size == 1) "" else "s"} with text (${allEntries.size} indexed)"
        recycler.adapter?.notifyDataSetChanged()
        if (filtered.isEmpty()) {
            recycler.visibility = View.GONE
            emptyView.visibility = View.VISIBLE
            emptyTitle.text = if (allEntries.isEmpty()) "No text photos scanned yet" else "No matching text found"
            emptySub.text = if (allEntries.isEmpty()) "Tap Scan to index readable text from your local gallery."
            else "Try a different keyword or filter."
        } else {
            emptyView.visibility = View.GONE
            recycler.visibility = View.VISIBLE
        }
    }

    private fun runOcrScan(forceFresh: Boolean) {
        busyView.visibility = View.VISIBLE
        busyBar.progress = 0
        busyText.text = "Scanning photos for text…"

        io.execute {
            val files = OnDeviceMediaTools.listGalleryImages(this, 300)
            if (forceFresh) allEntries.clear()
            val indexedPaths = allEntries.map { it.path }.toHashSet()
            val toScan = files.filter { !indexedPaths.contains(it.absolutePath) }
            val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            val total = toScan.size.coerceAtLeast(1)

            toScan.forEachIndexed { idx, file ->
                if (idx % 3 == 0 || idx == toScan.lastIndex) {
                    val pct = ((idx + 1) * 100) / total
                    runOnUiThread {
                        busyBar.progress = pct
                        busyText.text = "OCR ${idx + 1} / ${toScan.size}"
                    }
                }
                val bmp = OnDeviceMediaTools.decodeScaled(file.absolutePath, 1024) ?: return@forEachIndexed
                try {
                    val txt = Tasks.await(recognizer.process(InputImage.fromBitmap(bmp, 0))).text.trim()
                    if (txt.length >= 6) {
                        allEntries.add(OcrEntry(file.absolutePath, txt.take(2000)))
                    }
                } catch (_: Exception) {
                } finally {
                    bmp.recycle()
                }
            }
            try { recognizer.close() } catch (_: Exception) {}
            saveCache()

            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                busyView.visibility = View.GONE
                applyFilter()
            }
        }
    }

    private fun showFullTextSheet(entry: OcrEntry) {
        val f = File(entry.path)
        val (dlg, body, root) = PremiumSheet.create(this, f.name, "${entry.text.length} characters extracted", "📝")
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(240))
        }
        val tv = TextView(this).apply {
            text = entry.text
            setTextColor(Color.WHITE)
            textSize = 13.5f
            setTextIsSelectable(true)
            setPadding(dp(4), dp(4), dp(4), dp(8))
        }
        scroll.addView(tv)
        body.addView(scroll)

        root.addView(PremiumSheet.primaryButton(this, "Copy Full Text") {
            copyText(entry.text)
            dlg.dismiss()
        })
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        fun smallBtn(lbl: String, onClick: () -> Unit) = TextView(this).apply {
            text = lbl
            setTextColor(Color.WHITE)
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.bg_pill_dark)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(4)
                marginEnd = dp(4)
            }
            setOnClickListener { dlg.dismiss(); onClick() }
        }
        row.addView(smallBtn("🖼️ View Photo") {
            LocalMediaViewerActivity.open(this, listOf(entry.path), 0)
        })
        row.addView(smallBtn("📤 Share Text") {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, entry.text)
            }, "Share extracted text"))
        })
        row.addView(smallBtn("☁️ Upload") {
            CloudFolderPicker.show(this, listOf(f)) { _, _ -> }
        })
        root.addView(row)
        dlg.show()
    }

    private fun copyText(txt: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("OCR Text", txt))
        UiPolish.hapticConfirm(window.decorView)
        PremiumToast.make(this, "Copied text to clipboard", Toast.LENGTH_SHORT).show()
    }

    private fun loadCache() {
        val f = File(filesDir, CACHE_FILE)
        if (!f.exists()) return
        try {
            val arr = JSONArray(f.readText())
            allEntries.clear()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val p = o.optString("p", "")
                val t = o.optString("t", "")
                if (p.isNotEmpty() && t.isNotEmpty() && File(p).exists()) {
                    allEntries.add(OcrEntry(p, t))
                }
            }
        } catch (_: Exception) {}
    }

    private fun saveCache() {
        try {
            val arr = JSONArray()
            for (e in allEntries) {
                arr.put(JSONObject().apply {
                    put("p", e.path)
                    put("t", e.text)
                })
            }
            File(filesDir, CACHE_FILE).writeText(arr.toString())
        } catch (_: Exception) {}
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        io.shutdownNow()
        super.onDestroy()
    }

    inner class OcrAdapter : RecyclerView.Adapter<OcrAdapter.VH>() {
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

        override fun getItemCount() = filtered.size

        override fun onBindViewHolder(h: VH, pos: Int) {
            val item = filtered[pos]
            h.root.removeAllViews()

            val thumb = ImageView(this@StudioOcrActivity).apply {
                layoutParams = LinearLayout.LayoutParams(dp(64), dp(64))
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = null
                clipToOutline = true
                setOnClickListener {
                    LocalMediaViewerActivity.open(this@StudioOcrActivity, filtered.map { it.path }, pos)
                }
            }
            Glide.with(this@StudioOcrActivity).load(File(item.path)).centerCrop().into(thumb)
            h.root.addView(thumb)

            val col = LinearLayout(this@StudioOcrActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(12)
                    marginEnd = dp(8)
                }
            }
            col.addView(TextView(this@StudioOcrActivity).apply {
                text = File(item.path).name
                setTextColor(Color.WHITE)
                textSize = 13.5f
                setTypeface(null, Typeface.BOLD)
                maxLines = 1
            })
            val snippet = if (query.isNotEmpty()) {
                item.text.lines().firstOrNull { it.contains(query, true) } ?: item.text.replace('\n', ' ')
            } else {
                item.text.replace('\n', ' ')
            }
            col.addView(TextView(this@StudioOcrActivity).apply {
                text = snippet.take(120)
                setTextColor(Color.parseColor("#94A3B8"))
                textSize = 12f
                maxLines = 2
                setPadding(0, dp(3), 0, 0)
            })
            h.root.addView(col)

            val copyBtn = TextView(this@StudioOcrActivity).apply {
                text = "Copy"
                setTextColor(Color.parseColor("#2AABEE"))
                textSize = 11.5f
                setTypeface(null, Typeface.BOLD)
                setBackgroundResource(R.drawable.bg_pill_button_tonal)
                setPadding(dp(10), dp(6), dp(10), dp(6))
                setOnClickListener { copyText(item.text) }
            }
            h.root.addView(copyBtn)

            h.root.setOnClickListener { showFullTextSheet(item) }
        }
    }
}
