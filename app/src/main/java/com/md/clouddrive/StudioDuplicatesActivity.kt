package com.md.clouddrive

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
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
import java.io.File
import java.util.concurrent.Executors

/**
 * Dedicated Full-Screen Duplicate & Similar Photo Manager (v32.0):
 * - Two modes: Exact Matches (SHA-256) & Similar Shots (64-bit perceptual dHash)
 * - Displays grouped real thumbnails side-by-side with file sizes & selection checkboxes
 * - 1-Tap "Auto-Select Copies (Keep 1 Best)", Tap thumbnail to open full viewer,
 *   and full bottom controls: Move to Local Trash, Delete Permanently, Upload to Cloud.
 */
class StudioDuplicatesActivity : AppCompatActivity() {

    companion object {
        fun open(ctx: Context) {
            ctx.startActivity(Intent(ctx, StudioDuplicatesActivity::class.java))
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

    private var modeSimilar = false
    private val groups = mutableListOf<OnDeviceMediaTools.DupGroup>()
    private val selectedFiles = LinkedHashSet<String>()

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
        titleTv.text = "Duplicate Finder"
        subTv.text = "Exact SHA-256 & Similar dHash scan"

        actionPrimary.visibility = View.VISIBLE
        actionPrimary.text = "Auto-Select"
        actionPrimary.setOnClickListener { autoSelectCopies() }

        actionSecondary.visibility = View.VISIBLE
        actionSecondary.text = "Rescan"
        actionSecondary.setOnClickListener { runScan() }

        buildModeTabs()
        runScan()
    }

    private fun buildModeTabs() {
        headerSlot.removeAllViews()
        headerSlot.visibility = View.VISIBLE
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        fun pill(label: String, active: Boolean, onClick: () -> Unit) = TextView(this).apply {
            text = label
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(if (active) Color.WHITE else Color.parseColor("#94A3B8"))
            setBackgroundResource(if (active) R.drawable.bg_pill_button_primary else R.drawable.bg_chip)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(8)
            }
            setOnClickListener { onClick() }
        }
        row.addView(pill("Exact Matches", !modeSimilar) {
            if (modeSimilar) { modeSimilar = false; buildModeTabs(); runScan() }
        })
        row.addView(pill("Similar Shots", modeSimilar) {
            if (!modeSimilar) { modeSimilar = true; buildModeTabs(); runScan() }
        })
        headerSlot.addView(row)
    }

    private fun runScan() {
        selectedFiles.clear()
        renderDock()
        busyView.visibility = View.VISIBLE
        busyBar.progress = 0
        busyText.text = if (modeSimilar) "Computing visual fingerprints…" else "Scanning exact duplicates…"

        io.execute {
            val all = OnDeviceMediaTools.listGalleryImages(this, 1800)
            val found = if (modeSimilar) {
                OnDeviceMediaTools.findSimilarPhotos(all, maxHamming = 6) { d, t ->
                    if (d % 10 == 0 || d == t) {
                        runOnUiThread {
                            busyBar.progress = (d * 100) / t.coerceAtLeast(1)
                            busyText.text = "Fingerprinting $d / $t"
                        }
                    }
                }
            } else {
                OnDeviceMediaTools.findExactDuplicates(all) { d, t ->
                    if (d % 5 == 0 || d == t) {
                        runOnUiThread {
                            busyBar.progress = (d * 100) / t.coerceAtLeast(1)
                            busyText.text = "Hashing $d / $t"
                        }
                    }
                }
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                busyView.visibility = View.GONE
                groups.clear()
                groups.addAll(found)
                renderGroups()
            }
        }
    }

    private fun renderGroups() {
        val wasted = groups.sumOf { it.wastedBytes }
        subTv.text = if (groups.isEmpty()) {
            "No duplicates found"
        } else {
            "${groups.size} groups · ${Media.formatBytes(wasted)} reclaimable"
        }
        if (groups.isEmpty()) {
            recycler.visibility = View.GONE
            emptyView.visibility = View.VISIBLE
            emptyTitle.text = "Gallery is clean!"
            emptySub.text = if (modeSimilar) "No visually similar burst shots found." else "No exact duplicate photos found on device."
        } else {
            emptyView.visibility = View.GONE
            recycler.visibility = View.VISIBLE
            recycler.layoutManager = LinearLayoutManager(this)
            recycler.adapter = DupGroupAdapter()
        }
        renderDock()
    }

    private fun autoSelectCopies() {
        selectedFiles.clear()
        for (g in groups) {
            // Keep first (oldest for exact, largest for similar); select all extra copies
            g.files.drop(1).forEach { if (it.exists()) selectedFiles.add(it.absolutePath) }
        }
        recycler.adapter?.notifyDataSetChanged()
        renderDock()
        if (selectedFiles.isNotEmpty()) {
            val bytes = selectedFiles.sumOf { File(it).length() }
            PremiumToast.make(this, "Selected ${selectedFiles.size} copies (${Media.formatBytes(bytes)})", Toast.LENGTH_SHORT).show()
        }
    }

    private fun renderDock() {
        if (selectedFiles.isEmpty()) {
            bottomDock.visibility = View.GONE
            return
        }
        bottomDock.visibility = View.VISIBLE
        bottomDock.removeAllViews()
        val chosen = selectedFiles.map { File(it) }.filter { it.exists() }
        val totalBytes = chosen.sumOf { it.length() }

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
        dockBtn("🗑️ Delete (${Media.formatBytes(totalBytes)})", "#EF4444") { removeSelected(trash = false) }
        dockBtn("☁️ Cloud", "#2AABEE") {
            CloudFolderPicker.show(this, chosen) { _, _ -> }
        }
    }

    private fun removeSelected(trash: Boolean) {
        val chosen = selectedFiles.map { File(it) }.filter { it.exists() }
        if (chosen.isEmpty()) return
        var okCount = 0
        var freed = 0L
        for (f in chosen) {
            val sz = f.length()
            val ok = if (trash) LocalTrashManager.moveToTrash(this, f) else try { f.delete() } catch (_: Exception) { false }
            if (ok) {
                okCount++
                freed += sz
            }
        }
        selectedFiles.clear()
        UiPolish.hapticConfirm(window.decorView)
        PremiumToast.make(
            this,
            "${if (trash) "Trashed" else "Deleted"} $okCount file(s) · freed ${Media.formatBytes(freed)}",
            Toast.LENGTH_SHORT
        ).show()
        runScan()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        io.shutdownNow()
        super.onDestroy()
    }

    inner class DupGroupAdapter : RecyclerView.Adapter<DupGroupAdapter.VH>() {
        inner class VH(val root: LinearLayout) : RecyclerView.ViewHolder(root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val card = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_surface_card)
                setPadding(dp(12), dp(12), dp(12), dp(12))
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(dp(4), dp(4), dp(4), dp(6)) }
            }
            return VH(card)
        }

        override fun getItemCount() = groups.size

        override fun onBindViewHolder(h: VH, pos: Int) {
            val g = groups[pos]
            h.root.removeAllViews()

            val header = TextView(this@StudioDuplicatesActivity).apply {
                text = "${g.files.size} ${if (g.isExact) "exact copies" else "similar shots"}  •  Save ${Media.formatBytes(g.wastedBytes)}"
                setTextColor(Color.WHITE)
                textSize = 13.5f
                setTypeface(null, Typeface.BOLD)
                setPadding(0, 0, 0, dp(8))
            }
            h.root.addView(header)

            val hScroll = HorizontalScrollView(this@StudioDuplicatesActivity).apply {
                isHorizontalScrollBarEnabled = false
            }
            val row = LinearLayout(this@StudioDuplicatesActivity).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            val allPaths = g.files.map { it.absolutePath }
            g.files.forEachIndexed { idx, file ->
                val itemBox = LinearLayout(this@StudioDuplicatesActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(dp(106), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                        marginEnd = dp(8)
                    }
                }
                val thumbFrame = FrameLayout(this@StudioDuplicatesActivity).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(106), dp(106))
                }
                val iv = ImageView(this@StudioDuplicatesActivity).apply {
                    layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    background = null
                    clipToOutline = true
                }
                Glide.with(this@StudioDuplicatesActivity).load(file).centerCrop().into(iv)
                thumbFrame.addView(iv)

                val isSel = selectedFiles.contains(file.absolutePath)
                val check = TextView(this@StudioDuplicatesActivity).apply {
                    text = if (isSel) "✓" else if (idx == 0) "Keep" else ""
                    textSize = 10.5f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(Color.WHITE)
                    gravity = Gravity.CENTER
                    setBackgroundResource(if (isSel) R.drawable.bg_pill_button_primary else R.drawable.bg_pill_dark)
                    setPadding(dp(7), dp(3), dp(7), dp(3))
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        Gravity.TOP or Gravity.END
                    ).apply { setMargins(dp(5), dp(5), dp(5), dp(5)) }
                    setOnClickListener {
                        if (isSel) selectedFiles.remove(file.absolutePath)
                        else selectedFiles.add(file.absolutePath)
                        notifyItemChanged(pos)
                        renderDock()
                    }
                }
                thumbFrame.addView(check)

                iv.setOnClickListener {
                    LocalMediaViewerActivity.open(this@StudioDuplicatesActivity, allPaths, idx)
                }
                iv.setOnLongClickListener {
                    if (isSel) selectedFiles.remove(file.absolutePath)
                    else selectedFiles.add(file.absolutePath)
                    notifyItemChanged(pos)
                    renderDock()
                    true
                }

                itemBox.addView(thumbFrame)
                itemBox.addView(TextView(this@StudioDuplicatesActivity).apply {
                    text = "${Media.formatBytes(file.length())} · ${file.parentFile?.name ?: ""}"
                    setTextColor(Color.parseColor("#94A3B8"))
                    textSize = 10.5f
                    maxLines = 1
                    setPadding(0, dp(4), 0, 0)
                })
                row.addView(itemBox)
            }
            hScroll.addView(row)
            h.root.addView(hScroll)
        }
    }
}
