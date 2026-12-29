package com.md.clouddrive

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.MimeTypeMap
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * Dedicated Offline & Download Manager Hub (v23.0):
 * - 3-column Material 3 media/file grid with Glide thumbnails & spring press feel
 * - Inline search bar + Sort sheet (Newest / Largest / Name A-Z)
 * - Multi-select batch share & batch delete dock
 * - Floating Scroll-to-Top pill + rich empty state with 1-tap Reset Filter
 */
class OfflineHubActivity : AppCompatActivity() {

    data class OfflineFile(
        val file: File,
        val source: String,
        val cat: String
    )

    private lateinit var subtitle: TextView
    private lateinit var activeCard: View
    private lateinit var activeTitle: TextView
    private lateinit var activeBar: ProgressBar
    private lateinit var activeMeta: TextView
    private lateinit var chipRow: LinearLayout
    private lateinit var gridView: RecyclerView
    private lateinit var emptyText: TextView
    private lateinit var emptyContainer: View
    private lateinit var emptyResetBtn: View
    private lateinit var searchInput: EditText
    private lateinit var searchClear: View
    private lateinit var scrollTopPill: View
    private lateinit var selectionDock: View
    private lateinit var selectCount: TextView

    private val allFiles = mutableListOf<OfflineFile>()
    private val displayed = mutableListOf<OfflineFile>()
    private val selectedPaths = LinkedHashSet<String>()
    private var activeFilter = "all"
    private var searchQuery = ""
    private var sortMode = 0 // 0=Newest, 1=Largest, 2=Name A-Z
    private val scanGen = AtomicInteger(0)
    private lateinit var gridAdapter: OfflineGridAdapter
    private lateinit var gridLm: GridLayoutManager

    private val dlListener: (DownloadTracker.DownloadStats) -> Unit = { st ->
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            if (st.isActive) {
                activeCard.visibility = View.VISIBLE
                val countInfo = if (st.totalFiles > 1) " (${st.completedFiles}/${st.totalFiles})" else ""
                activeTitle.text = "Downloading: ${st.fileName}$countInfo"
                activeBar.progress = st.percent
                activeMeta.text = "${Media.formatBytes(st.bytesDone)} / ${Media.formatBytes(st.bytesTotal)}  •  ${Media.formatBytes(st.speedBytesPerSec.toLong())}/s"
            } else {
                activeCard.visibility = View.GONE
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        setContentView(R.layout.activity_offline_hub)
        window.statusBarColor = Color.parseColor("#060B12")
        window.navigationBarColor = Color.parseColor("#060B12")

        subtitle = findViewById(R.id.ohSubtitle)
        activeCard = findViewById(R.id.ohActiveCard)
        activeTitle = findViewById(R.id.ohActiveTitle)
        activeBar = findViewById(R.id.ohActiveBar)
        activeMeta = findViewById(R.id.ohActiveMeta)
        chipRow = findViewById(R.id.ohChipRow)
        gridView = findViewById(R.id.ohGridView)
        emptyText = findViewById(R.id.ohEmptyText)
        emptyContainer = findViewById(R.id.ohEmptyContainer)
        emptyResetBtn = findViewById(R.id.ohEmptyResetBtn)
        searchInput = findViewById(R.id.ohSearchInput)
        searchClear = findViewById(R.id.ohSearchClear)
        scrollTopPill = findViewById(R.id.ohScrollTopPill)
        selectionDock = findViewById(R.id.ohSelectionDock)
        selectCount = findViewById(R.id.ohSelectCount)

        gridLm = GridLayoutManager(this, 3)
        gridView.layoutManager = gridLm
        gridAdapter = OfflineGridAdapter()
        gridView.adapter = gridAdapter

        gridView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                val first = gridLm.findFirstVisibleItemPosition()
                val show = first >= 9 && selectedPaths.isEmpty()
                scrollTopPill.visibility = if (show) View.VISIBLE else View.GONE
            }
        })
        scrollTopPill.apply {
            UiPolish.attachSpringPress(this, 0.94f)
            setOnClickListener { gridView.smoothScrollToPosition(0) }
        }

        findViewById<ImageButton>(R.id.ohBack).setOnClickListener { finish() }
        findViewById<View>(R.id.ohRefreshBtn).setOnClickListener { scanOfflineFiles() }
        findViewById<View>(R.id.ohSortBtn).setOnClickListener { showSortSheet() }

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s?.toString()?.trim().orEmpty()
                searchClear.visibility = if (searchQuery.isNotEmpty()) View.VISIBLE else View.GONE
                renderGrid()
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        searchClear.setOnClickListener { searchInput.setText("") }
        emptyResetBtn.setOnClickListener {
            activeFilter = "all"
            searchInput.setText("")
            buildChips()
            renderGrid()
        }

        findViewById<View>(R.id.ohSelectClose).setOnClickListener { clearSelection() }
        findViewById<View>(R.id.ohBatchShare).setOnClickListener { batchShareSelected() }
        findViewById<View>(R.id.ohBatchDelete).setOnClickListener { batchDeleteSelected() }

        DownloadTracker.addListener(dlListener)
        buildChips()
        scanOfflineFiles()
    }

    override fun onDestroy() {
        super.onDestroy()
        DownloadTracker.removeListener(dlListener)
    }

    private fun showSortSheet() {
        val opts = listOf(
            PremiumSheet.OptionItem("Newest First", if (sortMode == 0) "Active" else "Sort by modified date", "🕒"),
            PremiumSheet.OptionItem("Largest First", if (sortMode == 1) "Active" else "Biggest files first", "📊"),
            PremiumSheet.OptionItem("Name (A–Z)", if (sortMode == 2) "Active" else "Alphabetical order", "🔤")
        )
        PremiumSheet.showOptions(this, "Sort Offline Files", null, "↕️", opts) { which ->
            sortMode = which
            renderGrid()
        }
    }

    private fun clearSelection() {
        selectedPaths.clear()
        updateSelectionUi()
        gridAdapter.notifyDataSetChanged()
    }

    private fun updateSelectionUi() {
        if (selectedPaths.isEmpty()) {
            selectionDock.visibility = View.GONE
        } else {
            selectionDock.visibility = View.VISIBLE
            scrollTopPill.visibility = View.GONE
            selectCount.text = "${selectedPaths.size} selected"
        }
    }

    private fun batchShareSelected() {
        val uris = ArrayList<Uri>()
        for (p in selectedPaths) {
            val f = File(p)
            if (f.exists()) {
                try {
                    uris.add(FileProvider.getUriForFile(this, "${packageName}.fileprovider", f))
                } catch (_: Exception) {}
            }
        }
        if (uris.isEmpty()) return
        try {
            val i = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "*/*"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(i, "Share ${uris.size} file(s)"))
        } catch (e: Exception) {
            PremiumToast.make(this, "Share failed: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun batchDeleteSelected() {
        val count = selectedPaths.size
        if (count == 0) return
        PremiumSheet.showConfirm(
            this,
            "Delete $count Offline File(s)?",
            "Selected files will be removed from device storage.",
            "🗑️",
            "Delete",
            isDanger = true
        ) {
            val targets = selectedPaths.toList()
            selectedPaths.clear()
            updateSelectionUi()
            Thread {
                for (p in targets) {
                    try { File(p).delete() } catch (_: Exception) {}
                }
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        PremiumToast.make(this, "Deleted $count file(s)", Toast.LENGTH_SHORT).show()
                        scanOfflineFiles()
                    }
                }
            }.start()
        }
    }

    private fun buildChips() {
        chipRow.removeAllViews()
        val cats = listOf(
            "all" to "All",
            "video" to "🎬 Videos",
            "photo" to "📷 Photos",
            "audio" to "🎵 Audio",
            "doc" to "📄 Docs & ZIP"
        )
        val d = resources.displayMetrics.density
        for ((key, label) in cats) {
            val active = activeFilter == key
            val count = if (key == "all") allFiles.size else allFiles.count { it.cat == key }
            val tv = TextView(this).apply {
                text = if (allFiles.isNotEmpty()) "$label ($count)" else label
                textSize = 12f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setTextColor(if (active) Color.WHITE else 0xCCFFFFFF.toInt())
                setBackgroundResource(if (active) R.drawable.bg_pill_button_primary else R.drawable.bg_pill_button_tonal)
                setPadding((14 * d).toInt(), (7 * d).toInt(), (14 * d).toInt(), (7 * d).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = (8 * d).toInt() }
                setOnClickListener {
                    activeFilter = key
                    buildChips()
                    renderGrid()
                }
            }
            UiPolish.attachSpringPress(tv, 0.94f)
            chipRow.addView(tv)
        }
    }

    private fun scanOfflineFiles() {
        val gen = scanGen.incrementAndGet()
        subtitle.text = "Scanning offline storage…"
        Thread {
            val found = mutableListOf<OfflineFile>()
            val seen = HashSet<String>()

            fun collect(dir: File?, label: String) {
                if (dir == null || !dir.exists()) return
                dir.walkTopDown().maxDepth(4).forEach { f ->
                    if (f.isFile && f.length() > 1024 && !f.name.startsWith(".") && seen.add(f.absolutePath)) {
                        val ext = f.extension.lowercase(Locale.US)
                        val cat = when (ext) {
                            "mp4", "mkv", "webm", "mov", "avi", "3gp", "ts" -> "video"
                            "jpg", "jpeg", "png", "webp", "gif", "heic", "bmp" -> "photo"
                            "mp3", "m4a", "aac", "ogg", "opus", "flac", "wav" -> "audio"
                            else -> "doc"
                        }
                        found.add(OfflineFile(f, label, cat))
                    }
                }
            }

            val dlDir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "TeleCloud"
            )
            collect(dlDir, "DL")

            val slot = Prefs.activeAccountSlot(this)
            val tdDirName = if (slot == 0) "tdlib" else "tdlib_acc_$slot"
            val tdFiles = File(getDir(tdDirName, MODE_PRIVATE), "files")
            for (sub in listOf("videos", "documents", "music", "photos", "animations")) {
                collect(File(tdFiles, sub), "Cache")
            }

            val totalBytes = found.sumOf { it.file.length() }

            runOnUiThread {
                if (isFinishing || isDestroyed || gen != scanGen.get()) return@runOnUiThread
                allFiles.clear()
                allFiles.addAll(found)
                subtitle.text = getString(R.string.offline_hub_files_count, found.size) +
                    "  •  " + getString(R.string.offline_hub_storage_fmt, Media.formatBytes(totalBytes))
                buildChips()
                renderGrid()
            }
        }.start()
    }

    private fun renderGrid() {
        val q = searchQuery.lowercase(Locale.US)
        val filtered = allFiles.filter {
            (activeFilter == "all" || it.cat == activeFilter) &&
                (q.isEmpty() || it.file.name.lowercase(Locale.US).contains(q))
        }
        val sorted = when (sortMode) {
            1 -> filtered.sortedByDescending { it.file.length() }
            2 -> filtered.sortedBy { it.file.name.lowercase(Locale.US) }
            else -> filtered.sortedByDescending { it.file.lastModified() }
        }
        displayed.clear()
        displayed.addAll(sorted)
        val empty = displayed.isEmpty()
        emptyContainer.visibility = if (empty) View.VISIBLE else View.GONE
        emptyResetBtn.visibility = if (empty && (activeFilter != "all" || q.isNotEmpty())) View.VISIBLE else View.GONE
        emptyText.visibility = View.VISIBLE
        gridView.visibility = if (empty) View.GONE else View.VISIBLE
        gridAdapter.notifyDataSetChanged()
    }

    inner class OfflineGridAdapter : RecyclerView.Adapter<OfflineGridAdapter.VH>() {

        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val thumb: ImageView = v.findViewById(R.id.ogThumb)
            val iconBox: View = v.findViewById(R.id.ogIconBox)
            val iconCircle: View = v.findViewById(R.id.ogIconCircle)
            val icon: ImageView = v.findViewById(R.id.ogIcon)
            val play: View = v.findViewById(R.id.ogPlay)
            val source: TextView = v.findViewById(R.id.ogSource)
            val ext: TextView = v.findViewById(R.id.ogExt)
            val name: TextView = v.findViewById(R.id.ogName)
            val size: TextView = v.findViewById(R.id.ogSize)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_offline_grid, parent, false)
            return VH(v)
        }

        override fun getItemCount(): Int = displayed.size

        override fun onBindViewHolder(h: VH, pos: Int) {
            val item = displayed[pos]
            val f = item.file
            val extStr = f.extension.uppercase(Locale.US).ifBlank { "FILE" }.take(5)
            val isSelected = selectedPaths.contains(f.absolutePath)

            h.source.text = if (isSelected) "✓" else item.source
            h.ext.text = extStr
            h.name.text = f.name
            h.size.text = Media.formatBytes(f.length())
            h.itemView.alpha = if (isSelected) 0.78f else 1.0f
            UiPolish.attachSpringPress(h.itemView, 0.95f)

            if (item.cat == "photo" || item.cat == "video") {
                h.thumb.visibility = View.VISIBLE
                h.iconBox.visibility = View.GONE
                h.play.visibility = if (item.cat == "video") View.VISIBLE else View.GONE
                Glide.with(this@OfflineHubActivity)
                    .load(f)
                    .diskCacheStrategy(DiskCacheStrategy.AUTOMATIC)
                    .placeholder(R.color.thumb_placeholder)
                    .centerCrop()
                    .into(h.thumb)
            } else {
                Glide.with(this@OfflineHubActivity).clear(h.thumb)
                h.thumb.visibility = View.GONE
                h.play.visibility = View.GONE
                h.iconBox.visibility = View.VISIBLE
                val (resId, tintHex, bgHex) = when {
                    item.cat == "audio" -> Triple(R.drawable.ic_audio, 0xFFFFB300.toInt(), 0x26FFB300)
                    extStr in listOf("ZIP", "RAR", "7Z", "TAR", "GZ") -> Triple(R.drawable.ic_zip, 0xFF7C4DFF.toInt(), 0x267C4DFF)
                    extStr == "PDF" -> Triple(R.drawable.ic_attachment, 0xFFEF4444.toInt(), 0x26EF4444)
                    else -> Triple(R.drawable.ic_attachment, 0xFF26A69A.toInt(), 0x2626A69A)
                }
                h.icon.setImageResource(resId)
                h.icon.setColorFilter(tintHex)
                h.iconCircle.background = null
                h.iconCircle.backgroundTintList = null
            }

            h.itemView.setOnClickListener {
                if (selectedPaths.isNotEmpty()) {
                    toggleSelect(f.absolutePath, pos)
                } else {
                    openOfflineItem(item)
                }
            }
            h.itemView.setOnLongClickListener {
                if (selectedPaths.isEmpty()) {
                    showItemActions(item, pos)
                } else {
                    toggleSelect(f.absolutePath, pos)
                }
                true
            }
        }
    }

    private fun toggleSelect(path: String, pos: Int) {
        if (!selectedPaths.remove(path)) selectedPaths.add(path)
        updateSelectionUi()
        gridAdapter.notifyItemChanged(pos)
    }

    private fun showItemActions(item: OfflineFile, pos: Int) {
        val opts = mutableListOf(
            PremiumSheet.OptionItem("Select Multiple", "Batch share or delete files", "☑️"),
            PremiumSheet.OptionItem("Open In-App", "Full-screen built-in viewer", "👁️"),
            PremiumSheet.OptionItem("Open With External App", "Choose another installed app", "↗️"),
            PremiumSheet.OptionItem("Share File", Media.formatBytes(item.file.length()), "📤")
        )
        if (item.cat == "video") opts.add(PremiumSheet.OptionItem("Trim Video", "Lossless fast MP4 cut", "✂️"))
        if (item.cat == "photo") opts.add(PremiumSheet.OptionItem("Edit Photo", "Crop, rotate & compress", "✏️"))
        opts.add(PremiumSheet.OptionItem("Delete Local File", "Remove from device storage", "🗑️", isDanger = true))

        PremiumSheet.showOptions(this, item.file.name, "Offline file actions", "📥", opts) { which ->
            when {
                which == 0 -> toggleSelect(item.file.absolutePath, pos)
                which == 1 -> openOfflineItem(item)
                which == 2 -> openExternal(item.file)
                which == 3 -> shareLocalFile(item.file)
                which == 4 && item.cat == "video" -> VideoTrimmerActivity.open(this, item.file.absolutePath, item.file.name)
                which == 4 && item.cat == "photo" -> PhotoEditorActivity.open(this, item.file.absolutePath, item.file.name)
                else -> {
                    item.file.delete()
                    scanOfflineFiles()
                }
            }
        }
    }

    private fun openOfflineItem(item: OfflineFile) {
        val f = item.file
        val ext = f.extension.lowercase(Locale.US)
        when {
            ext == "zip" -> ZipViewerActivity.open(this, f.absolutePath, f.name)
            ext == "pdf" -> PdfViewerActivity.open(this, f.absolutePath, f.name)
            item.cat == "photo" || item.cat == "video" || item.cat == "audio" -> {
                val mediaItems = displayed.filter { it.cat == "photo" || it.cat == "video" || it.cat == "audio" }
                val paths = ArrayList(mediaItems.map { it.file.absolutePath })
                val idx = mediaItems.indexOfFirst { it.file.absolutePath == f.absolutePath }.coerceAtLeast(0)
                if (paths.isNotEmpty()) {
                    ViewerActivity.openLocal(this, paths, idx)
                }
            }
            else -> UniversalFileViewerActivity.open(this, f.absolutePath, f.name)
        }
    }

    private fun openExternal(f: File) {
        try {
            val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", f)
            val ext = f.extension.lowercase(Locale.US)
            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
            val i = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(i, f.name))
        } catch (e: Exception) {
            PremiumToast.make(this, "Cannot open: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun shareLocalFile(f: File) {
        try {
            val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", f)
            val ext = f.extension.lowercase(Locale.US)
            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
            val i = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(i, f.name))
        } catch (e: Exception) {
            PremiumToast.make(this, "Share failed: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }
}
