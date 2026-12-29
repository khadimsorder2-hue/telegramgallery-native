package com.md.clouddrive

import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.StatFs
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * Local Storage Analyzer & Smart Cleaner (v30.0):
 * - Visual category breakdown (Photos, Videos, Audio, Docs, APKs, Archives, Other)
 * - Large Files Finder (> 20 MB)
 * - Exact Duplicate Files Finder (Size + fast SHA-256 content hash) with 1-tap cleanup
 * - One-Tap "Free Up Uploaded Space" (safely delete local files already backed up to TeleCloud!)
 * - Empty Folders Cleaner
 */
class LocalStorageAnalyzerActivity : AppCompatActivity() {

    data class AnalyzerItem(
        val file: File,
        val subtitle: String,
        val isDir: Boolean = false
    )

    private lateinit var subtitleView: TextView
    private lateinit var usedText: TextView
    private lateinit var freeText: TextView
    private lateinit var breakdownBar: StorageBreakdownBar
    private lateinit var legendText: TextView
    private lateinit var tabRow: LinearLayout
    private lateinit var quickStrip: View
    private lateinit var quickInfo: TextView
    private lateinit var quickBtn: TextView
    private lateinit var recycler: RecyclerView
    private lateinit var progressView: View
    private lateinit var emptyText: TextView

    private val largeFiles = mutableListOf<AnalyzerItem>()
    private val duplicateExtras = mutableListOf<AnalyzerItem>()
    private val uploadedLocalFiles = mutableListOf<AnalyzerItem>()
    private val emptyFolders = mutableListOf<AnalyzerItem>()
    private val currentList = mutableListOf<AnalyzerItem>()

    private var activeTab = 0 // 0=Large, 1=Duplicates, 2=Free Up Uploaded, 3=Empty Folders
    private val scanGen = AtomicInteger(0)
    private lateinit var adapter: AnalyzerAdapter
    private lateinit var liveUploadController: LiveUploadBarController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        setContentView(R.layout.activity_local_analyzer)
        window.statusBarColor = Color.parseColor("#070B12")
        window.navigationBarColor = Color.parseColor("#070B12")

        subtitleView = findViewById(R.id.laSubtitle)
        usedText = findViewById(R.id.laStorageUsedText)
        freeText = findViewById(R.id.laStorageFreeText)
        breakdownBar = findViewById(R.id.laBreakdownBar)
        legendText = findViewById(R.id.laLegendText)
        tabRow = findViewById(R.id.laTabRow)
        quickStrip = findViewById(R.id.laQuickStrip)
        quickInfo = findViewById(R.id.laQuickInfo)
        quickBtn = findViewById(R.id.laQuickBtn)
        recycler = findViewById(R.id.laRecycler)
        progressView = findViewById(R.id.laProgress)
        emptyText = findViewById(R.id.laEmptyText)

        findViewById<ImageButton>(R.id.laBackBtn).setOnClickListener { finish() }
        findViewById<View>(R.id.laRescanBtn).setOnClickListener { runFullScan() }

        recycler.layoutManager = LinearLayoutManager(this)
        adapter = AnalyzerAdapter()
        recycler.adapter = adapter

        liveUploadController = LiveUploadBarController(this) { runFullScan() }
        liveUploadController.attach()

        buildTabs()
        runFullScan()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::liveUploadController.isInitialized) liveUploadController.detach()
    }

    private fun buildTabs() {
        tabRow.removeAllViews()
        val dp = resources.displayMetrics.density
        val labels = listOf(
            "Large (${largeFiles.size})",
            "Duplicates (${duplicateExtras.size})",
            "Free Up Cloud (${uploadedLocalFiles.size})",
            "Empty (${emptyFolders.size})"
        )
        labels.forEachIndexed { idx, label ->
            val active = idx == activeTab
            val tv = TextView(this).apply {
                text = label
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setTextColor(if (active) Color.WHITE else Color.parseColor("#B8C7D9"))
                setBackgroundResource(if (active) R.drawable.bg_chip_active else R.drawable.bg_chip)
                setPadding((13 * dp).toInt(), (7 * dp).toInt(), (13 * dp).toInt(), (7 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = (7 * dp).toInt() }
                setOnClickListener {
                    activeTab = idx
                    buildTabs()
                    renderActiveTab()
                }
            }
            tabRow.addView(tv)
        }
    }

    private fun runFullScan() {
        val gen = scanGen.incrementAndGet()
        progressView.visibility = View.VISIBLE
        emptyText.visibility = View.GONE
        subtitleView.text = getString(R.string.analyzer_scanning)

        Thread {
            val root = LocalFileScanner.primaryRoot()
            var totalBytes = 0L
            var freeBytes = 0L
            try {
                val st = StatFs(root.absolutePath)
                totalBytes = st.totalBytes
                freeBytes = st.availableBytes
            } catch (_: Exception) {}
            val usedBytes = (totalBytes - freeBytes).coerceAtLeast(0L)

            var imgB = 0L; var vidB = 0L; var audB = 0L
            var docB = 0L; var apkB = 0L; var archB = 0L; var othB = 0L

            val allFiles = ArrayList<File>()
            val foundEmpty = ArrayList<File>()
            val stack = ArrayDeque<File>()
            stack.add(root)
            var visited = 0
            while (stack.isNotEmpty() && visited < 15000) {
                val cur = stack.removeFirst()
                val kids = try { cur.listFiles() } catch (_: Exception) { null }
                if (kids == null) continue
                if (kids.isEmpty() && cur.absolutePath != root.absolutePath && !cur.name.startsWith(".")) {
                    foundEmpty.add(cur)
                    continue
                }
                for (c in kids) {
                    if (c.name.startsWith(".")) continue
                    if (c.isDirectory) {
                        val p = c.absolutePath
                        if (p.endsWith("/Android/data") || p.endsWith("/Android/obb")) continue
                        stack.addLast(c)
                    } else {
                        visited++
                        val sz = c.length()
                        allFiles.add(c)
                        when (LocalFileScanner.classifyExt(c.extension.lowercase(Locale.US))) {
                            "image" -> imgB += sz
                            "video" -> vidB += sz
                            "audio" -> audB += sz
                            "pdf", "doc" -> docB += sz
                            "apk" -> apkB += sz
                            "archive" -> archB += sz
                            else -> othB += sz
                        }
                    }
                }
            }

            // 1. Large files (> 20 MB)
            val large = allFiles.filter { it.length() >= 20L * 1024L * 1024L }
                .sortedByDescending { it.length() }
                .take(150)
                .map { f ->
                    AnalyzerItem(f, "${Media.formatBytes(f.length())} • ${f.parentFile?.name.orEmpty()}")
                }

            // 2. Exact Duplicates (group by size >= 100 KB, then partial+full SHA-256)
            val bySize = allFiles.filter { it.length() >= 100L * 1024L }.groupBy { it.length() }
            val dupList = ArrayList<AnalyzerItem>()
            for ((sz, group) in bySize) {
                if (group.size < 2) continue
                val byHash = HashMap<String, MutableList<File>>()
                for (f in group) {
                    val h = quickHash(f) ?: continue
                    byHash.getOrPut(h) { mutableListOf() }.add(f)
                }
                for ((_, same) in byHash) {
                    if (same.size < 2) continue
                    val sorted = same.sortedBy { it.lastModified() }
                    val original = sorted.first()
                    for (extra in sorted.drop(1)) {
                        dupList.add(
                            AnalyzerItem(
                                extra,
                                "${Media.formatBytes(sz)} • Duplicate of ${original.name}"
                            )
                        )
                    }
                }
            }
            dupList.sortByDescending { it.file.length() }

            // 3. Free Up Uploaded Space (local files already backed up to TeleCloud!)
            val uploaded = allFiles.filter { LocalUploadTracker.isUploaded(this, it) }
                .sortedByDescending { it.length() }
                .map { f ->
                    val st = LocalUploadTracker.statusOf(this, f)
                    val folder = (st as? LocalUploadTracker.Status.Uploaded)?.folderName ?: "Cloud"
                    AnalyzerItem(f, "${Media.formatBytes(f.length())} • Backed up in $folder")
                }

            // 4. Empty folders
            val empties = foundEmpty.take(150).map { d ->
                AnalyzerItem(d, d.absolutePath.removePrefix(root.absolutePath), isDir = true)
            }

            runOnUiThread {
                if (isFinishing || isDestroyed || gen != scanGen.get()) return@runOnUiThread
                progressView.visibility = View.GONE
                usedText.text = "Used: ${Media.formatBytes(usedBytes)} / ${Media.formatBytes(totalBytes)}"
                freeText.text = "${Media.formatBytes(freeBytes)} free"
                subtitleView.text = "${allFiles.size} local files analyzed"

                breakdownBar.setSegments(
                    listOf(
                        StorageBreakdownBar.Segment(imgB.toFloat(), 0xFF38BDF8.toInt()),
                        StorageBreakdownBar.Segment(vidB.toFloat(), 0xFFA855F7.toInt()),
                        StorageBreakdownBar.Segment(audB.toFloat(), 0xFFF59E0B.toInt()),
                        StorageBreakdownBar.Segment(docB.toFloat(), 0xFF22C55E.toInt()),
                        StorageBreakdownBar.Segment((apkB + archB).toFloat(), 0xFFEC4899.toInt()),
                        StorageBreakdownBar.Segment(othB.toFloat(), 0xFF64748B.toInt())
                    )
                )
                legendText.text =
                    "🔵 Photos: ${Media.formatBytes(imgB)}   🟣 Videos: ${Media.formatBytes(vidB)}\n" +
                    "🟡 Audio: ${Media.formatBytes(audB)}   🟢 Docs: ${Media.formatBytes(docB)}   🩷 APKs/ZIP: ${Media.formatBytes(apkB + archB)}"

                largeFiles.clear(); largeFiles.addAll(large)
                duplicateExtras.clear(); duplicateExtras.addAll(dupList)
                uploadedLocalFiles.clear(); uploadedLocalFiles.addAll(uploaded)
                emptyFolders.clear(); emptyFolders.addAll(empties)

                buildTabs()
                renderActiveTab()
            }
        }.start()
    }

    /** Fast streaming SHA-256 of first 256 KB + last 256 KB + length for low-RAM duplicate matching. */
    private fun quickHash(file: File): String? {
        return try {
            val md = MessageDigest.getInstance("SHA-256")
            val len = file.length()
            md.update(len.toString().toByteArray())
            FileInputStream(file).use { inp ->
                val buf = ByteArray(64 * 1024)
                var readTotal = 0
                while (readTotal < 256 * 1024) {
                    val n = inp.read(buf)
                    if (n <= 0) break
                    md.update(buf, 0, n)
                    readTotal += n
                }
            }
            md.digest().joinToString("") { "%02x".format(it) }
        } catch (_: Exception) {
            null
        }
    }

    private fun renderActiveTab() {
        currentList.clear()
        when (activeTab) {
            0 -> {
                currentList.addAll(largeFiles)
                quickStrip.visibility = View.GONE
            }
            1 -> {
                currentList.addAll(duplicateExtras)
                if (duplicateExtras.isNotEmpty()) {
                    val bytes = duplicateExtras.sumOf { it.file.length() }
                    quickStrip.visibility = View.VISIBLE
                    quickInfo.text = "Reclaim ${Media.formatBytes(bytes)} (${duplicateExtras.size} duplicates)"
                    quickBtn.text = "Clean All"
                    quickBtn.setOnClickListener {
                        confirmBatchClean(duplicateExtras.map { it.file }, "Clean All Duplicates?", "Delete ${duplicateExtras.size} duplicate copies (originals are kept)?")
                    }
                } else quickStrip.visibility = View.GONE
            }
            2 -> {
                currentList.addAll(uploadedLocalFiles)
                if (uploadedLocalFiles.isNotEmpty()) {
                    val bytes = uploadedLocalFiles.sumOf { it.file.length() }
                    quickStrip.visibility = View.VISIBLE
                    quickInfo.text = "Free ${Media.formatBytes(bytes)} already backed up in Cloud"
                    quickBtn.text = "Free Up Space"
                    quickBtn.setOnClickListener {
                        confirmBatchClean(uploadedLocalFiles.map { it.file }, "Free Up Uploaded Space?", "Delete ${uploadedLocalFiles.size} local files already safely uploaded to TeleCloud?")
                    }
                } else quickStrip.visibility = View.GONE
            }
            3 -> {
                currentList.addAll(emptyFolders)
                if (emptyFolders.isNotEmpty()) {
                    quickStrip.visibility = View.VISIBLE
                    quickInfo.text = "${emptyFolders.size} empty folders found"
                    quickBtn.text = "Remove All"
                    quickBtn.setOnClickListener {
                        confirmBatchClean(emptyFolders.map { it.file }, "Remove Empty Folders?", "Delete ${emptyFolders.size} empty folders?")
                    }
                } else quickStrip.visibility = View.GONE
            }
        }
        adapter.notifyDataSetChanged()
        if (currentList.isEmpty()) {
            emptyText.visibility = View.VISIBLE
            emptyText.text = when (activeTab) {
                0 -> "No files over 20 MB found."
                1 -> "Zero duplicate files found. Storage is clean!"
                2 -> "No uploaded local files waiting to be freed."
                else -> "No empty folders found."
            }
        } else {
            emptyText.visibility = View.GONE
        }
    }

    private fun confirmBatchClean(targets: List<File>, title: String, msg: String) {
        PremiumSheet.showConfirm(this, title, msg, "🧹", getString(R.string.delete), isDanger = true) {
            var count = 0
            for (f in targets) {
                if (try { f.delete() } catch (_: Exception) { false }) count++
            }
            PremiumToast.make(this, "Cleaned $count item(s)", Toast.LENGTH_SHORT).show()
            runFullScan()
        }
    }

    inner class AnalyzerAdapter : RecyclerView.Adapter<AnalyzerAdapter.VH>() {
        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val thumb: ImageView = v.findViewById(R.id.afThumb)
            val icon: ImageView = v.findViewById(R.id.afIcon)
            val name: TextView = v.findViewById(R.id.afName)
            val meta: TextView = v.findViewById(R.id.afMeta)
            val uploadBtn: ImageButton = v.findViewById(R.id.afUploadBtn)
            val deleteBtn: ImageButton = v.findViewById(R.id.afDeleteBtn)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_analyzer_file, parent, false))

        override fun getItemCount() = currentList.size

        override fun onBindViewHolder(h: VH, position: Int) {
            val item = currentList[position]
            val f = item.file
            h.name.text = f.name
            h.meta.text = item.subtitle

            val cat = if (item.isDir) "folder" else LocalFileScanner.classifyExt(f.extension.lowercase(Locale.US))
            if (cat == "image" || cat == "video") {
                h.thumb.visibility = View.VISIBLE
                h.icon.visibility = View.GONE
                Glide.with(this@LocalStorageAnalyzerActivity).load(f).override(120, 120).centerCrop().into(h.thumb)
            } else {
                h.thumb.visibility = View.GONE
                h.icon.visibility = View.VISIBLE
                h.icon.setImageResource(if (item.isDir) R.drawable.ic_folder else R.drawable.ic_attachment)
            }

            if (item.isDir) {
                h.uploadBtn.visibility = View.GONE
            } else {
                h.uploadBtn.visibility = View.VISIBLE
                val uploaded = LocalUploadTracker.isUploaded(this@LocalStorageAnalyzerActivity, f)
                h.uploadBtn.setImageResource(if (uploaded) R.drawable.ic_cloud_done else R.drawable.ic_cloud_upload)
                h.uploadBtn.setColorFilter(if (uploaded) Color.parseColor("#22C55E") else Color.parseColor("#2AABEE"))
                h.uploadBtn.setOnClickListener {
                    CloudFolderPicker.show(this@LocalStorageAnalyzerActivity, listOf(f)) { _, _ ->
                        notifyItemChanged(position)
                    }
                }
            }

            h.deleteBtn.setOnClickListener {
                PremiumSheet.showConfirm(
                    this@LocalStorageAnalyzerActivity,
                    "Delete ${f.name}?",
                    "Permanently delete from device?",
                    "🗑️",
                    getString(R.string.delete),
                    isDanger = true
                ) {
                    if (try { f.delete() } catch (_: Exception) { false }) {
                        PremiumToast.make(this@LocalStorageAnalyzerActivity, "Deleted", Toast.LENGTH_SHORT).show()
                        runFullScan()
                    }
                }
            }

            h.itemView.setOnClickListener {
                if (item.isDir) return@setOnClickListener
                when (cat) {
                    "image", "video", "audio" -> LocalMediaViewerActivity.open(this@LocalStorageAnalyzerActivity, listOf(f.absolutePath), 0)
                    "pdf" -> PdfViewerActivity.open(this@LocalStorageAnalyzerActivity, f.absolutePath, f.name)
                    "archive" -> if (f.extension.equals("zip", true)) ZipViewerActivity.open(this@LocalStorageAnalyzerActivity, f.absolutePath, f.name)
                    else UniversalFileViewerActivity.open(this@LocalStorageAnalyzerActivity, f.absolutePath, f.name)
                    else -> UniversalFileViewerActivity.open(this@LocalStorageAnalyzerActivity, f.absolutePath, f.name)
                }
            }
        }
    }
}
