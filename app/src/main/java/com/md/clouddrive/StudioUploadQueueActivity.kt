package com.md.clouddrive

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.Locale

/**
 * Dedicated Full-Screen Upload Queue & Live Transfer Manager (v32.1):
 * - Real-time UploadQueue.TransferStats telemetry (speed, ETA, overall progress, current file)
 * - Filter tabs: All / Active / Failed / Done with live counts
 * - Per-file progress bar, destination folder, error reason, Retry & Remove buttons
 * - Bottom dock: Pause / Resume, Retry All Failed, Clear Done, + Add Files
 */
class StudioUploadQueueActivity : AppCompatActivity() {

    companion object {
        fun open(ctx: Context) {
            ctx.startActivity(Intent(ctx, StudioUploadQueueActivity::class.java))
        }
    }

    private enum class Filter { ALL, ACTIVE, FAILED, DONE }

    private lateinit var titleTv: TextView
    private lateinit var subtitleTv: TextView
    private lateinit var actionPrimary: TextView
    private lateinit var headerSlot: LinearLayout
    private lateinit var recycler: RecyclerView
    private lateinit var emptyView: View
    private lateinit var emptyTitle: TextView
    private lateinit var emptySub: TextView
    private lateinit var bottomDock: LinearLayout

    private var liveBannerTitle: TextView? = null
    private var liveBannerMeta: TextView? = null
    private var liveBannerBar: ProgressBar? = null
    private var liveBannerCard: View? = null

    private var currentFilter = Filter.ALL
    private var allEntries: List<UploadQueue.Entry> = emptyList()
    private val visibleEntries = mutableListOf<UploadQueue.Entry>()
    private lateinit var adapter: QueueAdapter

    private val addFilesPicker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (!uris.isNullOrEmpty()) {
            UploadActivity.start(this, ArrayList(uris), 0L)
        }
    }

    private val statsListener: (UploadQueue.TransferStats) -> Unit = { stats ->
        if (!isFinishing && !isDestroyed) {
            updateLiveBanner(stats)
            reloadEntries()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_studio_upload_queue)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT

        val root = findViewById<View>(R.id.studioRoot)
        val toolbar = findViewById<View>(R.id.studioToolbar)
        titleTv = findViewById(R.id.studioTitle)
        subtitleTv = findViewById(R.id.studioSubtitle)
        actionPrimary = findViewById(R.id.studioActionPrimary)
        headerSlot = findViewById(R.id.studioHeaderSlot)
        recycler = findViewById(R.id.studioRecycler)
        emptyView = findViewById(R.id.studioEmpty)
        emptyTitle = findViewById(R.id.studioEmptyTitle)
        emptySub = findViewById(R.id.studioEmptySub)
        bottomDock = findViewById(R.id.studioBottomDock)

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            toolbar.setPadding(dp(6) + bars.left, dp(8) + bars.top, dp(12) + bars.right, dp(8))
            bottomDock.setPadding(dp(12) + bars.left, dp(10), dp(12) + bars.right, dp(12) + bars.bottom)
            recycler.setPadding(dp(12) + bars.left, dp(6), dp(12) + bars.right, dp(24) + bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(root)

        findViewById<View>(R.id.studioBack).setOnClickListener { finish() }
        titleTv.text = "Upload Queue"
        subtitleTv.text = "Live transfers, retries & upload history"

        actionPrimary.visibility = View.VISIBLE
        actionPrimary.text = "+ Upload"
        actionPrimary.setOnClickListener { addFilesPicker.launch(arrayOf("*/*")) }

        headerSlot.visibility = View.VISIBLE
        adapter = QueueAdapter()
        recycler.layoutManager = LinearLayoutManager(this)
        recycler.adapter = adapter

        buildHeader()
        reloadEntries()
        updateBottomDock(UploadQueue.currentStats)
    }

    override fun onStart() {
        super.onStart()
        UploadQueue.addListener(statsListener)
    }

    override fun onStop() {
        UploadQueue.removeListener(statsListener)
        super.onStop()
    }

    private fun buildHeader() {
        headerSlot.removeAllViews()

        // Live Transfer Banner Card
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setBackgroundResource(R.drawable.bg_surface_card)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10)
            }
            visibility = View.GONE
        }
        val tTv = TextView(this).apply {
            setTextColor(Color.parseColor("#F8FAFC"))
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            maxLines = 1
        }
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(6)).apply {
                topMargin = dp(8)
                bottomMargin = dp(6)
            }
        }
        val mTv = TextView(this).apply {
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 12f
        }
        card.addView(tTv)
        card.addView(bar)
        card.addView(mTv)
        liveBannerCard = card
        liveBannerTitle = tTv
        liveBannerBar = bar
        liveBannerMeta = mTv
        headerSlot.addView(card)

        // Filter Chips
        val hsv = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val activeCount = allEntries.count { it.state == UploadQueue.STATE_PENDING || it.state == UploadQueue.STATE_UPLOADING }
        val failedCount = allEntries.count { it.state == UploadQueue.STATE_FAILED }
        val doneCount = allEntries.count { it.state == UploadQueue.STATE_DONE }

        val tabs = listOf(
            Filter.ALL to "All (${allEntries.size})",
            Filter.ACTIVE to "Active ($activeCount)",
            Filter.FAILED to "Failed ($failedCount)",
            Filter.DONE to "Done ($doneCount)"
        )
        for ((f, lbl) in tabs) {
            val active = f == currentFilter
            val tv = TextView(this).apply {
                text = lbl
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setPadding(dp(12), dp(7), dp(12), dp(7))
                setBackgroundResource(if (active) R.drawable.bg_btn_accent else R.drawable.bg_pill_chip)
                setTextColor(if (active) Color.parseColor("#0B111A") else Color.parseColor("#CBD5E1"))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(8)
                }
                setOnClickListener {
                    currentFilter = f
                    buildHeader()
                    applyFilter()
                    updateLiveBanner(UploadQueue.currentStats)
                }
            }
            row.addView(tv)
        }
        hsv.addView(row)
        headerSlot.addView(hsv)
    }

    private fun updateLiveBanner(stats: UploadQueue.TransferStats) {
        val card = liveBannerCard ?: return
        if (!stats.isRunning && !stats.isPaused) {
            card.visibility = View.GONE
        } else {
            card.visibility = View.VISIBLE
            val stateLbl = if (stats.isPaused) "Paused" else "Uploading"
            liveBannerTitle?.text = "$stateLbl · ${stats.currentFileName.ifBlank { "Preparing..." }}"
            liveBannerBar?.progress = stats.overallPercent
            val spd = if (stats.speedBytesPerSec > 0) "${formatBytes(stats.speedBytesPerSec.toLong())}/s" else "—"
            val eta = if (stats.etaSeconds > 0) " · ETA ${stats.etaSeconds}s" else ""
            liveBannerMeta?.text = "${stats.overallPercent}% · ${stats.completedFiles}/${stats.totalFiles} files · $spd$eta"
        }
        updateBottomDock(stats)
    }

    private fun reloadEntries() {
        allEntries = UploadQueue.all(this)
        val activeCount = allEntries.count { it.state == UploadQueue.STATE_PENDING || it.state == UploadQueue.STATE_UPLOADING }
        val failedCount = allEntries.count { it.state == UploadQueue.STATE_FAILED }
        subtitleTv.text = "${allEntries.size} total · $activeCount active · $failedCount failed"
        applyFilter()
    }

    private fun applyFilter() {
        visibleEntries.clear()
        for (e in allEntries) {
            val match = when (currentFilter) {
                Filter.ALL -> true
                Filter.ACTIVE -> e.state == UploadQueue.STATE_PENDING || e.state == UploadQueue.STATE_UPLOADING
                Filter.FAILED -> e.state == UploadQueue.STATE_FAILED
                Filter.DONE -> e.state == UploadQueue.STATE_DONE
            }
            if (match) visibleEntries.add(e)
        }
        adapter.notifyDataSetChanged()
        if (visibleEntries.isEmpty()) {
            emptyView.visibility = View.VISIBLE
            emptyTitle.text = "Queue is empty"
            emptySub.text = "Tap + Upload above to send files to Telegram Cloud."
        } else {
            emptyView.visibility = View.GONE
        }
    }

    private fun updateBottomDock(stats: UploadQueue.TransferStats) {
        bottomDock.visibility = View.VISIBLE
        bottomDock.removeAllViews()

        fun addBtn(label: String, accent: Boolean = false, onClick: () -> Unit) {
            val b = TextView(this).apply {
                text = label
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(dp(10), dp(10), dp(10), dp(10))
                setBackgroundResource(if (accent) R.drawable.bg_btn_accent else R.drawable.bg_pill_chip)
                setTextColor(if (accent) Color.parseColor("#0B111A") else Color.parseColor("#E2E8F0"))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(6)
                }
                setOnClickListener { onClick() }
            }
            bottomDock.addView(b)
        }

        if (stats.isRunning && !stats.isPaused) {
            addBtn("⏸ Pause", accent = true) {
                UploadQueue.pause()
                PremiumToast.make(this, "Upload queue paused", Toast.LENGTH_SHORT).show()
            }
        } else if (stats.isPaused || allEntries.any { it.state == UploadQueue.STATE_PENDING }) {
            addBtn("▶ Resume", accent = true) {
                UploadQueue.resume(this)
                PremiumToast.make(this, "Resuming uploads…", Toast.LENGTH_SHORT).show()
            }
        }

        if (allEntries.any { it.state == UploadQueue.STATE_FAILED }) {
            addBtn("↻ Retry Failed") {
                UploadQueue.retryFailed(this)
                reloadEntries()
                PremiumToast.make(this, "Retrying failed uploads…", Toast.LENGTH_SHORT).show()
            }
        }

        if (allEntries.any { it.state == UploadQueue.STATE_DONE }) {
            addBtn("Clear Done") {
                UploadQueue.clearDone(this)
                buildHeader()
                reloadEntries()
                PremiumToast.make(this, "Cleared completed transfers", Toast.LENGTH_SHORT).show()
            }
        }

        if (bottomDock.childCount == 0) {
            addBtn("+ Add Files to Upload", accent = true) {
                addFilesPicker.launch(arrayOf("*/*"))
            }
        }
    }

    private fun formatBytes(b: Long): String = when {
        b >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f GB", b / (1024.0 * 1024.0 * 1024.0))
        b >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", b / (1024.0 * 1024.0))
        b >= 1024L -> String.format(Locale.US, "%.1f KB", b / 1024.0)
        else -> "$b B"
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    inner class QueueAdapter : RecyclerView.Adapter<QueueAdapter.VH>() {
        inner class VH(
            val card: LinearLayout,
            val title: TextView,
            val badge: TextView,
            val meta: TextView,
            val bar: ProgressBar,
            val btnRetry: TextView,
            val btnRemove: TextView
        ) : RecyclerView.ViewHolder(card)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val card = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
                setBackgroundResource(R.drawable.bg_surface_card)
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(8)
                }
            }
            val top = LinearLayout(parent.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val title = TextView(parent.context).apply {
                setTextColor(Color.parseColor("#F8FAFC"))
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                maxLines = 1
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val badge = TextView(parent.context).apply {
                textSize = 11f
                setTypeface(null, Typeface.BOLD)
                setPadding(dp(8), dp(3), dp(8), dp(3))
                setBackgroundResource(R.drawable.bg_pill_chip)
            }
            top.addView(title)
            top.addView(badge)

            val meta = TextView(parent.context).apply {
                setTextColor(Color.parseColor("#8FA0B8"))
                textSize = 12f
                setPadding(0, dp(4), 0, dp(6))
            }
            val bar = ProgressBar(parent.context, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(5)).apply {
                    bottomMargin = dp(8)
                }
            }
            val actions = LinearLayout(parent.context).apply { orientation = LinearLayout.HORIZONTAL }
            val btnRetry = TextView(parent.context).apply {
                text = "↻ Retry"
                setTextColor(Color.parseColor("#38BDF8"))
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setPadding(dp(10), dp(6), dp(10), dp(6))
                setBackgroundResource(R.drawable.bg_pill_chip)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(8)
                }
            }
            val btnRemove = TextView(parent.context).apply {
                text = "Remove"
                setTextColor(Color.parseColor("#FCA5A5"))
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setPadding(dp(10), dp(6), dp(10), dp(6))
                setBackgroundResource(R.drawable.bg_pill_chip)
            }
            actions.addView(btnRetry)
            actions.addView(btnRemove)

            card.addView(top)
            card.addView(meta)
            card.addView(bar)
            card.addView(actions)
            return VH(card, title, badge, meta, bar, btnRetry, btnRemove)
        }

        override fun getItemCount() = visibleEntries.size

        override fun onBindViewHolder(h: VH, pos: Int) {
            val e = visibleEntries[pos]
            h.title.text = e.name
            val dest = e.destFolderName.ifBlank { "Saved Messages" }
            val sz = if (e.size > 0) formatBytes(e.size) else ""
            val errSuffix = if (e.error.isNotBlank()) " · ${e.error}" else ""
            h.meta.text = "$sz → $dest$errSuffix"

            when (e.state) {
                UploadQueue.STATE_UPLOADING -> {
                    h.badge.text = "Uploading ${e.progress}%"
                    h.badge.setTextColor(Color.parseColor("#38BDF8"))
                    h.bar.visibility = View.VISIBLE
                    h.bar.progress = e.progress
                    h.btnRetry.visibility = View.GONE
                }
                UploadQueue.STATE_PENDING -> {
                    h.badge.text = "Queued"
                    h.badge.setTextColor(Color.parseColor("#FBBF24"))
                    h.bar.visibility = View.GONE
                    h.btnRetry.visibility = View.GONE
                }
                UploadQueue.STATE_DONE -> {
                    h.badge.text = "Uploaded"
                    h.badge.setTextColor(Color.parseColor("#34D399"))
                    h.bar.visibility = View.GONE
                    h.btnRetry.visibility = View.GONE
                }
                else -> {
                    h.badge.text = "Failed"
                    h.badge.setTextColor(Color.parseColor("#FCA5A5"))
                    h.bar.visibility = View.GONE
                    h.btnRetry.visibility = View.VISIBLE
                }
            }

            h.btnRetry.setOnClickListener {
                UploadQueue.retryEntry(this@StudioUploadQueueActivity, e.uri, e.chatId)
                reloadEntries()
            }
            h.btnRemove.setOnClickListener {
                UploadQueue.removeEntry(this@StudioUploadQueueActivity, e.uri, e.chatId)
                buildHeader()
                reloadEntries()
            }
        }
    }
}
