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
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * Dedicated Full-Screen Memories Studio (v33.0):
 * - Automatically builds "On This Day / This Week" flashbacks from previous years
 * - Also curates Monthly Flashbacks across the user's device gallery
 * - Full 3-column gallery view with instant viewer launch, multi-select Cloud Upload, Share, and Trash
 */
class StudioMemoriesActivity : AppCompatActivity() {

    companion object {
        fun open(ctx: Context) {
            ctx.startActivity(Intent(ctx, StudioMemoriesActivity::class.java))
        }
    }

    data class MemoryGroup(
        val title: String,
        val subtitle: String,
        val badge: String,
        val files: List<File>
    )

    private val io = Executors.newSingleThreadExecutor()

    private lateinit var rootView: View
    private lateinit var toolbar: View
    private lateinit var titleTv: TextView
    private lateinit var subTv: TextView
    private lateinit var actionPrimary: TextView
    private lateinit var actionSecondary: TextView
    private lateinit var recycler: RecyclerView
    private lateinit var emptyView: View
    private lateinit var busyView: View
    private lateinit var bottomDock: LinearLayout

    private val memories = mutableListOf<MemoryGroup>()
    private var activeMemory: MemoryGroup? = null
    private val selected = LinkedHashSet<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_studio_memories)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT

        rootView = findViewById(R.id.memRoot)
        toolbar = findViewById(R.id.memToolbar)
        titleTv = findViewById(R.id.memTitle)
        subTv = findViewById(R.id.memSubtitle)
        actionPrimary = findViewById(R.id.memActionPrimary)
        actionSecondary = findViewById(R.id.memActionSecondary)
        recycler = findViewById(R.id.memRecycler)
        emptyView = findViewById(R.id.memEmpty)
        busyView = findViewById(R.id.memBusy)
        bottomDock = findViewById(R.id.memBottomDock)

        ViewCompat.setOnApplyWindowInsetsListener(rootView) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            toolbar.setPadding(dp(6) + bars.left, dp(8) + bars.top, dp(12) + bars.right, dp(8))
            bottomDock.setPadding(dp(12) + bars.left, dp(10), dp(12) + bars.right, dp(12) + bars.bottom)
            recycler.setPadding(dp(8) + bars.left, dp(6), dp(8) + bars.right, dp(24) + bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(rootView)

        findViewById<View>(R.id.memBack).setOnClickListener { handleBack() }
        buildMemories()
    }

    private fun handleBack() {
        when {
            selected.isNotEmpty() -> {
                selected.clear()
                activeMemory?.let { showMemoryDetail(it) }
            }
            activeMemory != null -> {
                activeMemory = null
                showMemoriesGrid()
            }
            else -> finish()
        }
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() = handleBack()

    private fun buildMemories() {
        busyView.visibility = View.VISIBLE
        io.execute {
            val allPhotos = OnDeviceMediaTools.listGalleryImages(this, 2500)
            val now = Calendar.getInstance()
            val curYear = now.get(Calendar.YEAR)
            val curDayOfYear = now.get(Calendar.DAY_OF_YEAR)
            val cal = Calendar.getInstance()
            val monthFmt = SimpleDateFormat("MMMM yyyy", Locale.getDefault())
            val shortFmt = SimpleDateFormat("MMM d, yyyy", Locale.getDefault())

            val onThisDayByYear = LinkedHashMap<Int, MutableList<File>>()
            val byMonth = LinkedHashMap<String, MutableList<File>>()

            for (f in allPhotos) {
                val ts = f.lastModified()
                if (ts <= 0L) continue
                cal.timeInMillis = ts
                val y = cal.get(Calendar.YEAR)
                val doy = cal.get(Calendar.DAY_OF_YEAR)

                // Match "On This Day / Week" across previous years (±4 days)
                if (y < curYear) {
                    val diff = abs(doy - curDayOfYear)
                    if (diff <= 4 || diff >= 361) {
                        onThisDayByYear.getOrPut(y) { mutableListOf() }.add(f)
                    }
                }

                val monthKey = monthFmt.format(Date(ts))
                byMonth.getOrPut(monthKey) { mutableListOf() }.add(f)
            }

            val result = mutableListOf<MemoryGroup>()

            // 1. Prior-year "On This Day" memories first
            onThisDayByYear.entries.sortedByDescending { it.key }.forEach { (year, list) ->
                val ago = curYear - year
                val label = if (ago == 1) "1 Year Ago" else "$ago Years Ago"
                val firstDate = shortFmt.format(Date(list.first().lastModified()))
                result.add(
                    MemoryGroup(
                        title = label,
                        subtitle = "$firstDate · ${Media.formatBytes(list.sumOf { it.length() })}",
                        badge = "✨ ${list.size}",
                        files = list
                    )
                )
            }

            // 2. Monthly Flashbacks (up to 18 richest recent months)
            byMonth.entries.take(18).forEach { (monthName, list) ->
                if (list.size >= 2) {
                    result.add(
                        MemoryGroup(
                            title = monthName,
                            subtitle = "${list.size} photos · ${Media.formatBytes(list.sumOf { it.length() })}",
                            badge = "🕰️ ${list.size}",
                            files = list
                        )
                    )
                }
            }

            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                busyView.visibility = View.GONE
                memories.clear()
                memories.addAll(result)
                showMemoriesGrid()
            }
        }
    }

    private fun showMemoriesGrid() {
        activeMemory = null
        selected.clear()
        bottomDock.visibility = View.GONE

        titleTv.text = "Memories"
        subTv.text = if (memories.isEmpty()) "No memories yet" else "${memories.size} curated flashbacks · 100% private"

        actionPrimary.visibility = View.VISIBLE
        actionPrimary.text = "Refresh"
        actionPrimary.setOnClickListener { buildMemories() }
        actionSecondary.visibility = View.GONE

        if (memories.isEmpty()) {
            recycler.visibility = View.GONE
            emptyView.visibility = View.VISIBLE
        } else {
            emptyView.visibility = View.GONE
            recycler.visibility = View.VISIBLE
            recycler.layoutManager = GridLayoutManager(this, 2)
            recycler.adapter = MemoriesAdapter()
        }
    }

    private fun showMemoryDetail(memory: MemoryGroup) {
        activeMemory = memory
        val existing = memory.files.filter { it.exists() }
        titleTv.text = memory.title
        subTv.text = if (selected.isNotEmpty()) "${selected.size} selected"
        else "${existing.size} photos · ${Media.formatBytes(existing.sumOf { it.length() })}"

        actionPrimary.visibility = View.VISIBLE
        actionPrimary.text = "▶ View"
        actionPrimary.setOnClickListener {
            if (existing.isNotEmpty()) {
                LocalMediaViewerActivity.open(this, existing.map { it.absolutePath }, 0)
            }
        }

        actionSecondary.visibility = View.VISIBLE
        actionSecondary.text = if (selected.size == existing.size && existing.isNotEmpty()) "Clear" else "Select All"
        actionSecondary.setOnClickListener {
            if (selected.size == existing.size) selected.clear()
            else {
                selected.clear()
                existing.forEach { selected.add(it.absolutePath) }
            }
            showMemoryDetail(memory)
        }

        recycler.layoutManager = GridLayoutManager(this, 3)
        recycler.adapter = MemoryPhotosAdapter(existing)
        renderDock()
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

        dockBtn("☁️ Cloud (${chosen.size})", "#2AABEE") { CloudFolderPicker.show(this, chosen) { _, _ -> } }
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
        dockBtn("♻️ Trash", "#EF4444") {
            var count = 0
            for (f in chosen) {
                if (LocalTrashManager.moveToTrash(this, f)) count++
            }
            selected.clear()
            PremiumToast.make(this, "Moved $count photo(s) to Local Trash", Toast.LENGTH_SHORT).show()
            activeMemory?.let { showMemoryDetail(it) }
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        io.shutdownNow()
        super.onDestroy()
    }

    inner class MemoriesAdapter : RecyclerView.Adapter<MemoriesAdapter.VH>() {
        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val cover: ImageView = v.findViewById(R.id.albumCover)
            val count: TextView = v.findViewById(R.id.albumCountBadge)
            val name: TextView = v.findViewById(R.id.albumName)
            val meta: TextView = v.findViewById(R.id.albumMeta)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_smart_album, parent, false))

        override fun getItemCount() = memories.size

        override fun onBindViewHolder(h: VH, pos: Int) {
            val m = memories[pos]
            val coverFile = m.files.firstOrNull { it.exists() }
            if (coverFile != null) {
                Glide.with(this@StudioMemoriesActivity).load(coverFile).centerCrop().into(h.cover)
            }
            h.count.text = m.badge
            h.name.text = m.title
            h.meta.text = m.subtitle
            UiPolish.attachSpringPress(h.itemView, 0.96f)
            h.itemView.setOnClickListener { showMemoryDetail(m) }
        }
    }

    inner class MemoryPhotosAdapter(private val files: List<File>) : RecyclerView.Adapter<MemoryPhotosAdapter.VH>() {
        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val thumb: ImageView = v.findViewById(R.id.studioThumb)
            val check: ImageView = v.findViewById(R.id.studioCheck)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_studio_photo, parent, false))

        override fun getItemCount() = files.size

        override fun onBindViewHolder(h: VH, pos: Int) {
            val f = files[pos]
            Glide.with(this@StudioMemoriesActivity).load(f).centerCrop().into(h.thumb)
            val isSel = selected.contains(f.absolutePath)
            h.check.visibility = if (selected.isNotEmpty()) View.VISIBLE else View.GONE
            h.check.alpha = if (isSel) 1f else 0.35f
            h.thumb.alpha = if (isSel) 0.72f else 1f

            h.itemView.setOnClickListener {
                if (selected.isNotEmpty()) {
                    if (isSel) selected.remove(f.absolutePath) else selected.add(f.absolutePath)
                    notifyItemChanged(pos)
                    subTv.text = "${selected.size} selected"
                    renderDock()
                } else {
                    LocalMediaViewerActivity.open(this@StudioMemoriesActivity, files.map { it.absolutePath }, pos)
                }
            }
            h.itemView.setOnLongClickListener {
                if (isSel) selected.remove(f.absolutePath) else selected.add(f.absolutePath)
                notifyDataSetChanged()
                subTv.text = "${selected.size} selected"
                renderDock()
                true
            }
        }
    }
}
