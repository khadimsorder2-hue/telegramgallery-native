package com.md.clouddrive

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import java.io.File
import java.util.concurrent.Executors

/**
 * Dedicated Full-Screen Blurry Shot Cleaner (v32.0):
 * - Laplacian sharpness scan with Strict (<35) / Balanced (<55) / Sensitive (<85) thresholds
 * - 3-column Glide thumbnail grid showing sharpness score + file size
 * - Tap to inspect in LocalMediaViewerActivity, Select All, Trash, Delete, Share, Upload to Cloud
 */
class StudioBlurryActivity : AppCompatActivity() {

    companion object {
        fun open(ctx: Context) {
            ctx.startActivity(Intent(ctx, StudioBlurryActivity::class.java))
        }
    }

    private val io = Executors.newSingleThreadExecutor()

    private lateinit var rootView: View
    private lateinit var toolbar: View
    private lateinit var titleTv: TextView
    private lateinit var subTv: TextView
    private lateinit var actionPrimary: TextView
    private lateinit var actionSecondary: TextView
    private lateinit var headerSlot: LinearLayout
    private lateinit var recycler: RecyclerView
    private lateinit var emptyView: View
    private lateinit var emptyTitle: TextView
    private lateinit var emptySub: TextView
    private lateinit var busyView: View
    private lateinit var busyText: TextView
    private lateinit var busyBar: ProgressBar
    private lateinit var bottomDock: LinearLayout

    private var threshold = 55.0
    private val hits = mutableListOf<OnDeviceMediaTools.BlurHit>()
    private val selected = LinkedHashSet<String>()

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
        actionSecondary = findViewById(R.id.studioActionSecondary)
        headerSlot = findViewById(R.id.studioHeaderSlot)
        recycler = findViewById(R.id.studioRecycler)
        emptyView = findViewById(R.id.studioEmpty)
        emptyTitle = findViewById(R.id.studioEmptyTitle)
        emptySub = findViewById(R.id.studioEmptySub)
        busyView = findViewById(R.id.studioBusy)
        busyText = findViewById(R.id.studioBusyText)
        busyBar = findViewById(R.id.studioBusyBar)
        bottomDock = findViewById(R.id.studioBottomDock)

        ViewCompat.setOnApplyWindowInsetsListener(rootView) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            toolbar.setPadding(dp(6) + bars.left, dp(8) + bars.top, dp(12) + bars.right, dp(8))
            bottomDock.setPadding(dp(12) + bars.left, dp(10), dp(12) + bars.right, dp(12) + bars.bottom)
            recycler.setPadding(dp(8) + bars.left, dp(6), dp(8) + bars.right, dp(24) + bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(rootView)

        findViewById<View>(R.id.studioBack).setOnClickListener { finish() }
        titleTv.text = "Blurry Photo Cleaner"
        subTv.text = "Laplacian sharpness analysis"

        actionPrimary.visibility = View.VISIBLE
        actionPrimary.text = "Select All"
        actionPrimary.setOnClickListener {
            if (selected.size == hits.size) selected.clear()
            else {
                selected.clear()
                hits.forEach { selected.add(it.file.absolutePath) }
            }
            recycler.adapter?.notifyDataSetChanged()
            renderDock()
        }

        actionSecondary.visibility = View.VISIBLE
        actionSecondary.text = "Rescan"
        actionSecondary.setOnClickListener { runScan() }

        buildThresholdChips()
        runScan()
    }

    private fun buildThresholdChips() {
        headerSlot.removeAllViews()
        headerSlot.visibility = View.VISIBLE
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val presets = listOf("Strict (<35)" to 35.0, "Balanced (<55)" to 55.0, "Sensitive (<85)" to 85.0)
        for ((label, value) in presets) {
            val active = threshold == value
            row.addView(TextView(this).apply {
                text = label
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setTextColor(if (active) Color.WHITE else Color.parseColor("#94A3B8"))
                setBackgroundResource(if (active) R.drawable.bg_pill_button_primary else R.drawable.bg_chip)
                setPadding(dp(12), dp(7), dp(12), dp(7))
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(8)
                }
                setOnClickListener {
                    if (threshold != value) {
                        threshold = value
                        buildThresholdChips()
                        runScan()
                    }
                }
            })
        }
        headerSlot.addView(row)
    }

    private fun runScan() {
        selected.clear()
        renderDock()
        busyView.visibility = View.VISIBLE
        busyBar.progress = 0
        busyText.text = "Measuring photo sharpness…"

        io.execute {
            val files = OnDeviceMediaTools.listGalleryImages(this, 450)
            val found = OnDeviceMediaTools.findBlurry(files, threshold = threshold) { d, t ->
                if (d % 8 == 0 || d == t) {
                    runOnUiThread {
                        busyBar.progress = (d * 100) / t.coerceAtLeast(1)
                        busyText.text = "Checking $d / $t"
                    }
                }
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                busyView.visibility = View.GONE
                hits.clear()
                hits.addAll(found)
                val totalSize = hits.sumOf { it.file.length() }
                subTv.text = if (hits.isEmpty()) "All photos look sharp"
                else "${hits.size} blurry candidates · ${Media.formatBytes(totalSize)}"
                if (hits.isEmpty()) {
                    recycler.visibility = View.GONE
                    emptyView.visibility = View.VISIBLE
                    emptyTitle.text = "No blurry photos found"
                    emptySub.text = "Try Sensitive (<85) to include slightly soft shots."
                } else {
                    emptyView.visibility = View.GONE
                    recycler.visibility = View.VISIBLE
                    recycler.layoutManager = GridLayoutManager(this, 3)
                    recycler.adapter = BlurGridAdapter()
                }
            }
        }
    }

    private fun renderDock() {
        if (selected.isEmpty()) {
            bottomDock.visibility = View.GONE
            return
        }
        bottomDock.visibility = View.VISIBLE
        bottomDock.removeAllViews()
        val chosen = selected.map { File(it) }.filter { it.exists() }

        fun dockBtn(label: String, colorHex: String, onClick: () -> Unit) {
            bottomDock.addView(TextView(this).apply {
                text = label
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor(colorHex))
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.bg_pill_dark)
                setPadding(dp(10), dp(10), dp(10), dp(10))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(4)
                    marginEnd = dp(4)
                }
                setOnClickListener { onClick() }
            })
        }

        dockBtn("♻️ Trash (${chosen.size})", "#F59E0B") { removeSelected(trash = true) }
        dockBtn("🗑️ Delete", "#EF4444") { removeSelected(trash = false) }
        dockBtn("📤 Share", "#FFFFFF") {
            try {
                val uris = ArrayList(chosen.map { FileProvider.getUriForFile(this, "$packageName.fileprovider", it) })
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                    type = "image/*"
                    putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }, "Share"))
            } catch (_: Exception) {}
        }
        dockBtn("☁️ Cloud", "#2AABEE") { CloudFolderPicker.show(this, chosen) { _, _ -> } }
    }

    private fun removeSelected(trash: Boolean) {
        val chosen = selected.map { File(it) }.filter { it.exists() }
        var okCount = 0
        for (f in chosen) {
            val ok = if (trash) LocalTrashManager.moveToTrash(this, f) else try { f.delete() } catch (_: Exception) { false }
            if (ok) {
                okCount++
                hits.removeAll { it.file.absolutePath == f.absolutePath }
            }
        }
        selected.clear()
        UiPolish.hapticConfirm(window.decorView)
        PremiumToast.make(this, "${if (trash) "Moved to Trash" else "Deleted"}: $okCount photo(s)", Toast.LENGTH_SHORT).show()
        recycler.adapter?.notifyDataSetChanged()
        renderDock()
        if (hits.isEmpty()) {
            recycler.visibility = View.GONE
            emptyView.visibility = View.VISIBLE
            emptyTitle.text = "All cleaned up!"
            emptySub.text = "No remaining blurry photos."
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        io.shutdownNow()
        super.onDestroy()
    }

    inner class BlurGridAdapter : RecyclerView.Adapter<BlurGridAdapter.VH>() {
        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val thumb: ImageView = v.findViewById(R.id.studioThumb)
            val badgeLeft: TextView = v.findViewById(R.id.studioBadgeLeft)
            val badgeRight: TextView = v.findViewById(R.id.studioBadgeRight)
            val check: ImageView = v.findViewById(R.id.studioCheck)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_studio_photo, parent, false))

        override fun getItemCount() = hits.size

        override fun onBindViewHolder(h: VH, pos: Int) {
            val item = hits[pos]
            Glide.with(this@StudioBlurryActivity).load(item.file).centerCrop().into(h.thumb)
            h.badgeLeft.visibility = View.VISIBLE
            h.badgeLeft.text = "Blur ${"%.0f".format(item.score)}"
            h.badgeRight.visibility = View.VISIBLE
            h.badgeRight.text = Media.formatBytes(item.file.length())

            val isSel = selected.contains(item.file.absolutePath)
            h.check.visibility = View.VISIBLE
            h.check.alpha = if (isSel) 1f else 0.35f
            h.thumb.alpha = if (isSel) 0.72f else 1f

            h.check.setOnClickListener {
                if (isSel) selected.remove(item.file.absolutePath) else selected.add(item.file.absolutePath)
                notifyItemChanged(pos)
                renderDock()
            }
            h.itemView.setOnClickListener {
                if (selected.isNotEmpty()) {
                    if (isSel) selected.remove(item.file.absolutePath) else selected.add(item.file.absolutePath)
                    notifyItemChanged(pos)
                    renderDock()
                } else {
                    LocalMediaViewerActivity.open(this@StudioBlurryActivity, hits.map { it.file.absolutePath }, pos)
                }
            }
            h.itemView.setOnLongClickListener {
                if (isSel) selected.remove(item.file.absolutePath) else selected.add(item.file.absolutePath)
                notifyItemChanged(pos)
                renderDock()
                true
            }
        }
    }
}
