package com.md.clouddrive

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Environment
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import java.io.File
import java.util.Locale

/**
 * Dedicated Full-Screen Smart Storage Cleaner (v32.1):
 * - Scans 4 cleanable buckets: App/URL Staging Cache, Local Recycle Bin, Large Files (>50 MB), Temp/APK Files
 * - Filter tabs + direct jumps to Duplicate Finder & Blurry Cleaner
 * - Per-item checkboxes, Tap media to preview in LocalMediaViewerActivity
 * - Bottom dock: Clean Selected (clears cache / moves large & temp files safely to Local Trash or purges)
 */
class StudioSmartCleanerActivity : AppCompatActivity() {

    companion object {
        private const val LARGE_THRESHOLD = 50L * 1024L * 1024L
        fun open(ctx: Context) {
            ctx.startActivity(Intent(ctx, StudioSmartCleanerActivity::class.java))
        }
    }

    enum class Cat(val label: String) {
        ALL("All"),
        CACHE("App Cache"),
        LARGE("Large >50MB"),
        TEMP("Temp & APKs"),
        TRASH("Local Trash")
    }

    data class CleanEntry(
        val id: String,
        val cat: Cat,
        val title: String,
        val subtitle: String,
        val sizeBytes: Long,
        val file: File?,          // single file (for LARGE / TEMP / TRASH)
        val dirToClear: File?,    // directory (for CACHE bucket)
        val trashItem: LocalTrashManager.TrashItem? = null
    )

    private lateinit var titleTv: TextView
    private lateinit var subtitleTv: TextView
    private lateinit var actionPrimary: TextView
    private lateinit var headerSlot: LinearLayout
    private lateinit var recycler: RecyclerView
    private lateinit var emptyView: View
    private lateinit var emptyTitle: TextView
    private lateinit var emptySub: TextView
    private lateinit var busyView: View
    private lateinit var busyText: TextView
    private lateinit var busyBar: ProgressBar
    private lateinit var bottomDock: LinearLayout

    private val allEntries = mutableListOf<CleanEntry>()
    private val visibleEntries = mutableListOf<CleanEntry>()
    private val selectedIds = LinkedHashSet<String>()
    private var currentCat = Cat.ALL
    private lateinit var adapter: CleanerAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_studio_cleaner)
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
        busyView = findViewById(R.id.studioBusy)
        busyText = findViewById(R.id.studioBusyText)
        busyBar = findViewById(R.id.studioBusyBar)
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
        titleTv.text = "Smart Cleaner"
        subtitleTv.text = "Scan cache, large files, temp APKs & trash"

        actionPrimary.visibility = View.VISIBLE
        actionPrimary.text = "Rescan"
        actionPrimary.setOnClickListener { runScan() }

        headerSlot.visibility = View.VISIBLE
        adapter = CleanerAdapter()
        recycler.layoutManager = LinearLayoutManager(this)
        recycler.adapter = adapter

        buildHeaderChips()
        runScan()
    }

    private fun buildHeaderChips() {
        headerSlot.removeAllViews()
        val hsv = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

        for (cat in Cat.values()) {
            val active = cat == currentCat
            val chip = TextView(this).apply {
                text = cat.label
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setPadding(dp(12), dp(7), dp(12), dp(7))
                setBackgroundResource(if (active) R.drawable.bg_btn_accent else R.drawable.bg_pill_chip)
                setTextColor(if (active) Color.parseColor("#0B111A") else if (ThemeHelper.isLight(this@StudioSmartCleanerActivity)) ThemeHelper.TEXT_SECONDARY_LIGHT else Color.parseColor("#CBD5E1"))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(8)
                }
                setOnClickListener {
                    currentCat = cat
                    buildHeaderChips()
                    applyFilter()
                }
            }
            row.addView(chip)
        }

        // Quick shortcuts to Duplicates & Blurry Cleaner
        fun addShortcut(label: String, onClick: () -> Unit) {
            val btn = TextView(this).apply {
                text = label
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setPadding(dp(12), dp(7), dp(12), dp(7))
                setBackgroundResource(R.drawable.bg_pill_dark)
                setTextColor(Color.parseColor("#38BDF8"))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(8)
                }
                setOnClickListener { onClick() }
            }
            row.addView(btn)
        }
        addShortcut("🧬 Duplicates →") { StudioDuplicatesActivity.open(this) }
        addShortcut("💧 Blurry →") { StudioBlurryActivity.open(this) }

        hsv.addView(row)
        headerSlot.addView(hsv)
    }

    private fun runScan() {
        busyView.visibility = View.VISIBLE
        busyBar.isIndeterminate = true
        busyText.text = "Scanning storage & cache…"
        emptyView.visibility = View.GONE

        Thread {
            val found = mutableListOf<CleanEntry>()

            // 1. App Cache & URL Staging Cache
            val urlStage = File(cacheDir, "url_staging")
            val stageSize = dirSize(urlStage)
            if (stageSize > 0L) {
                found.add(CleanEntry("cache_url", Cat.CACHE, "Remote URL Staging Cache", "Temporary downloaded files", stageSize, null, urlStage))
            }
            val glideCache = File(cacheDir, "image_manager_disk_cache")
            val glideSize = dirSize(glideCache)
            if (glideSize > 0L) {
                found.add(CleanEntry("cache_glide", Cat.CACHE, "Thumbnail & Image Cache", "Safe to clear (rebuilds automatically)", glideSize, null, glideCache))
            }
            val otherCacheSize = (dirSize(cacheDir) - stageSize - glideSize).coerceAtLeast(0L)
            if (otherCacheSize > 64 * 1024L) {
                found.add(CleanEntry("cache_app", Cat.CACHE, "App Temporary Cache", "Preview & transient buffers", otherCacheSize, null, cacheDir))
            }

            // 2. Local Trash Items
            val trashed = LocalTrashManager.listItems(this)
            for (t in trashed) {
                found.add(
                    CleanEntry(
                        id = "trash_${t.id}",
                        cat = Cat.TRASH,
                        title = t.displayName,
                        subtitle = "In Local Trash · ${t.daysRemaining()}d left",
                        sizeBytes = t.sizeBytes,
                        file = File(t.trashPath),
                        dirToClear = null,
                        trashItem = t
                    )
                )
            }

            // 3. Large Files (>50 MB) & Temp/APK files across primary storage
            val extRoot = Environment.getExternalStorageDirectory()
            val scanRoots = listOf(
                File(extRoot, "Download"),
                File(extRoot, "Downloads"),
                File(extRoot, "Movies"),
                File(extRoot, "DCIM"),
                File(extRoot, "Documents"),
                File(extRoot, "Telegram")
            ).filter { it.exists() && it.isDirectory }.distinctBy { it.canonicalPath }

            val largeList = mutableListOf<File>()
            val tempList = mutableListOf<File>()
            for (r in scanRoots) {
                walkSafe(r, 0, largeList, tempList)
            }
            largeList.sortByDescending { it.length() }
            for (f in largeList.take(80)) {
                found.add(
                    CleanEntry(
                        id = "large_${f.absolutePath}",
                        cat = Cat.LARGE,
                        title = f.name,
                        subtitle = f.parentFile?.name ?: "Storage",
                        sizeBytes = f.length(),
                        file = f,
                        dirToClear = null
                    )
                )
            }
            tempList.sortByDescending { it.length() }
            for (f in tempList.take(80)) {
                found.add(
                    CleanEntry(
                        id = "temp_${f.absolutePath}",
                        cat = Cat.TEMP,
                        title = f.name,
                        subtitle = "${f.extension.uppercase(Locale.US)} · ${f.parentFile?.name ?: "Downloads"}",
                        sizeBytes = f.length(),
                        file = f,
                        dirToClear = null
                    )
                )
            }

            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                busyView.visibility = View.GONE
                allEntries.clear()
                allEntries.addAll(found)
                selectedIds.clear()
                // Pre-select safe App Cache items automatically
                for (e in allEntries) {
                    if (e.cat == Cat.CACHE) selectedIds.add(e.id)
                }
                val totalSz = allEntries.sumOf { it.sizeBytes }
                subtitleTv.text = "${allEntries.size} items · ${formatBytes(totalSz)} found"
                applyFilter()
            }
        }.start()
    }

    private fun walkSafe(dir: File, depth: Int, largeOut: MutableList<File>, tempOut: MutableList<File>) {
        if (depth > 5 || largeOut.size + tempOut.size > 300) return
        val kids = dir.listFiles() ?: return
        for (f in kids) {
            if (f.name.startsWith(".")) continue
            if (f.isDirectory) {
                walkSafe(f, depth + 1, largeOut, tempOut)
            } else if (f.isFile) {
                val ext = f.extension.lowercase(Locale.US)
                val len = f.length()
                if (ext in setOf("tmp", "temp", "bak", "log", "apk")) {
                    if (len > 0L) tempOut.add(f)
                } else if (len >= LARGE_THRESHOLD) {
                    largeOut.add(f)
                }
            }
        }
    }

    private fun applyFilter() {
        visibleEntries.clear()
        for (e in allEntries) {
            if (currentCat == Cat.ALL || e.cat == currentCat) visibleEntries.add(e)
        }
        adapter.notifyDataSetChanged()
        if (visibleEntries.isEmpty()) {
            emptyView.visibility = View.VISIBLE
            emptyTitle.text = "Storage looks clean!"
            emptySub.text = "Nothing to clean in ${currentCat.label}."
        } else {
            emptyView.visibility = View.GONE
        }
        updateBottomDock()
    }

    private fun updateBottomDock() {
        val sel = allEntries.filter { it.id in selectedIds }
        if (sel.isEmpty()) {
            bottomDock.visibility = View.GONE
            return
        }
        val bytes = sel.sumOf { it.sizeBytes }
        bottomDock.visibility = View.VISIBLE
        bottomDock.removeAllViews()

        val btnSelectAll = TextView(this).apply {
            text = if (visibleEntries.all { it.id in selectedIds }) "Clear Sel" else "Select All"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#CBD5E1"))
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setBackgroundResource(R.drawable.bg_pill_chip)
            setOnClickListener {
                val allSel = visibleEntries.all { it.id in selectedIds }
                if (allSel) visibleEntries.forEach { selectedIds.remove(it.id) }
                else visibleEntries.forEach { selectedIds.add(it.id) }
                adapter.notifyDataSetChanged()
                updateBottomDock()
            }
        }

        val btnClean = TextView(this).apply {
            text = "🧹 Clean ${sel.size} (${formatBytes(bytes)})"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#0B111A"))
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(10), dp(14), dp(10))
            setBackgroundResource(R.drawable.bg_btn_accent)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(10)
            }
            setOnClickListener { confirmAndClean(sel, bytes) }
        }

        bottomDock.addView(btnSelectAll)
        bottomDock.addView(btnClean)
    }

    private fun confirmAndClean(sel: List<CleanEntry>, bytes: Long) {
        AlertDialog.Builder(this)
            .setTitle("Clean ${sel.size} item(s)?")
            .setMessage("This will free up to ${formatBytes(bytes)}. Cache & trash items are purged permanently; large/temp files are moved safely to Local Trash.")
            .setPositiveButton("Clean Now") { _, _ ->
                busyView.visibility = View.VISIBLE
                busyText.text = "Cleaning…"
                Thread {
                    var freed = 0L
                    var cleaned = 0
                    for (e in sel) {
                        val ok = when (e.cat) {
                            Cat.CACHE -> {
                                val d = e.dirToClear
                                if (d != null && d.exists()) {
                                    clearDirContents(d)
                                    true
                                } else false
                            }
                            Cat.TRASH -> {
                                e.trashItem?.let { LocalTrashManager.deletePermanently(this, it) } ?: false
                            }
                            Cat.LARGE, Cat.TEMP -> {
                                val f = e.file
                                if (f != null && f.exists()) {
                                    LocalTrashManager.moveToTrash(this, f) || f.delete()
                                } else false
                            }
                            Cat.ALL -> false
                        }
                        if (ok) {
                            freed += e.sizeBytes
                            cleaned++
                        }
                    }
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        PremiumToast.make(this, "Cleaned $cleaned item(s) · Freed ${formatBytes(freed)}", Toast.LENGTH_LONG).show()
                        runScan()
                    }
                }.start()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun clearDirContents(dir: File) {
        val kids = dir.listFiles() ?: return
        for (k in kids) {
            try {
                if (k.isDirectory) k.deleteRecursively() else k.delete()
            } catch (_: Exception) {}
        }
    }

    private fun dirSize(dir: File?): Long {
        if (dir == null || !dir.exists()) return 0L
        if (dir.isFile) return dir.length()
        var sum = 0L
        dir.listFiles()?.forEach { sum += if (it.isDirectory) dirSize(it) else it.length() }
        return sum
    }

    private fun formatBytes(b: Long): String = when {
        b >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f GB", b / (1024.0 * 1024.0 * 1024.0))
        b >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", b / (1024.0 * 1024.0))
        b >= 1024L -> String.format(Locale.US, "%.1f KB", b / 1024.0)
        else -> "$b B"
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    inner class CleanerAdapter : RecyclerView.Adapter<CleanerAdapter.VH>() {
        inner class VH(val card: LinearLayout, val cb: CheckBox, val thumb: ImageView, val title: TextView, val sub: TextView, val size: TextView) : RecyclerView.ViewHolder(card)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val card = LinearLayout(parent.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                setBackgroundResource(R.drawable.bg_surface_card)
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(8)
                }
            }
            val cb = CheckBox(parent.context)
            val thumb = ImageView(parent.context).apply {
                layoutParams = LinearLayout.LayoutParams(dp(42), dp(42)).apply { marginEnd = dp(10) }
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundResource(R.drawable.bg_pill_chip)
            }
            val col = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val title = TextView(parent.context).apply {
                setTextColor(Color.parseColor("#F8FAFC"))
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                maxLines = 1
            }
            val sub = TextView(parent.context).apply {
                setTextColor(Color.parseColor("#8FA0B8"))
                textSize = 11.5f
                maxLines = 1
            }
            col.addView(title)
            col.addView(sub)

            val size = TextView(parent.context).apply {
                setTextColor(Color.parseColor("#38BDF8"))
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setPadding(dp(8), 0, 0, 0)
            }

            card.addView(cb)
            card.addView(thumb)
            card.addView(col)
            card.addView(size)
            return VH(card, cb, thumb, title, sub, size)
        }

        override fun getItemCount() = visibleEntries.size

        override fun onBindViewHolder(h: VH, pos: Int) {
            val e = visibleEntries[pos]
            h.title.text = e.title
            h.sub.text = e.subtitle
            h.size.text = formatBytes(e.sizeBytes)

            val f = e.file
            if (f != null && f.exists() && f.extension.lowercase(Locale.US) in setOf("jpg", "jpeg", "png", "webp", "mp4", "mkv", "mov")) {
                h.thumb.visibility = View.VISIBLE
                Glide.with(h.thumb).load(f).centerCrop().into(h.thumb)
            } else {
                h.thumb.visibility = View.GONE
            }

            h.cb.setOnCheckedChangeListener(null)
            h.cb.isChecked = e.id in selectedIds
            h.cb.setOnCheckedChangeListener { _, checked ->
                if (checked) selectedIds.add(e.id) else selectedIds.remove(e.id)
                updateBottomDock()
            }

            h.card.setOnClickListener {
                if (f != null && f.exists() && f.extension.lowercase(Locale.US) in setOf("jpg", "jpeg", "png", "webp", "mp4", "mkv", "mov")) {
                    LocalMediaViewerActivity.open(this@StudioSmartCleanerActivity, listOf(f.absolutePath), 0)
                } else if (e.cat == Cat.TRASH) {
                    StudioLocalTrashActivity.open(this@StudioSmartCleanerActivity)
                } else {
                    h.cb.toggle()
                }
            }
        }
    }
}
