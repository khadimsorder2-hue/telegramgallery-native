package com.md.clouddrive

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Environment
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.webkit.MimeTypeMap
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.content.FileProvider
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.FileHeader
import java.io.File

/**
 * Native in-app ZIP Archive Viewer & Extractor powered by zip4j:
 * - Folder-tree navigation with breadcrumb path & Up button
 * - Live search across archive contents
 * - Automatic password prompt for encrypted (AES / ZipCrypto) ZIPs
 * - In-app Text/Code preview & Image preview without leaving TeleCloud
 * - Single-file open/extract & Extract All to Downloads/TeleCloud/<name>/
 */
class ZipViewerActivity : AppCompatActivity() {

    companion object {
        fun open(context: Context, localPath: String, displayName: String) {
            val i = Intent(context, ZipViewerActivity::class.java).apply {
                putExtra("path", localPath)
                putExtra("name", displayName)
            }
            context.startActivity(i)
        }
    }

    data class ZipNode(
        val name: String,
        val fullPath: String,
        val isDir: Boolean,
        val size: Long,
        val compressedSize: Long,
        val childCount: Int,
        val header: FileHeader?
    )

    private var zipPath = ""
    private lateinit var liveUploadController: LiveUploadBarController
    private lateinit var zipUploadBtn: ImageButton
    private var zipDisplayName = ""
    private var zipPassword: String? = null
    private var allHeaders: List<FileHeader> = emptyList()
    private var currentDir = ""
    private var searchQuery = ""
    private val shownNodes = mutableListOf<ZipNode>()

    private lateinit var titleTv: TextView
    private lateinit var summaryTv: TextView
    private lateinit var pathTv: TextView
    private lateinit var upBtn: ImageButton
    private lateinit var emptyTv: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var recycler: RecyclerView
    private lateinit var adapter: ZipAdapter

    override fun onDestroy() {
        super.onDestroy()
        if (::liveUploadController.isInitialized) liveUploadController.detach()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            val c = WindowInsetsControllerCompat(window, window.decorView)
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            c.hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_zip_viewer)
        val contentRoot = findViewById<android.view.View>(android.R.id.content)
        ViewCompat.setOnApplyWindowInsetsListener(contentRoot) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(contentRoot)
        window.decorView.post { UiPolish.polishTree(window.decorView) }
        window.statusBarColor = Color.parseColor("#080E16")
        window.navigationBarColor = Color.parseColor("#080E16")

        zipPath = intent.getStringExtra("path") ?: ""
        zipDisplayName = intent.getStringExtra("name") ?: File(zipPath).name
        if (zipPath.isBlank() || !File(zipPath).exists()) {
            PremiumToast.make(this, R.string.err_td, Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        titleTv = findViewById(R.id.zipTitle)
        summaryTv = findViewById(R.id.zipSummary)
        pathTv = findViewById(R.id.zipPathText)
        upBtn = findViewById(R.id.zipUpBtn)
        emptyTv = findViewById(R.id.zipEmptyText)
        progressBar = findViewById(R.id.zipProgressBar)
        recycler = findViewById(R.id.zipRecycler)

        titleTv.text = zipDisplayName
        findViewById<ImageButton>(R.id.zipBackBtn).setOnClickListener {
            if (currentDir.isNotEmpty() && searchQuery.isEmpty()) navigateUp() else finish()
        }
        upBtn.setOnClickListener { navigateUp() }
        findViewById<View>(R.id.zipExtractAllBtn).setOnClickListener { extractAll() }
        zipUploadBtn = findViewById(R.id.zipUploadBtn)
        val zipF = File(zipPath)
        val refreshUploadIcon = {
            val uploaded = zipF.exists() && LocalUploadTracker.isUploaded(this, zipF)
            zipUploadBtn.setImageResource(if (uploaded) R.drawable.ic_cloud_done else R.drawable.ic_cloud_upload)
            zipUploadBtn.setColorFilter(if (uploaded) Color.parseColor("#22C55E") else Color.parseColor("#2AABEE"))
        }
        refreshUploadIcon()
        zipUploadBtn.setOnClickListener {
            if (zipF.exists()) {
                CloudFolderPicker.show(this, listOf(zipF)) { _, _ -> refreshUploadIcon() }
            }
        }
        liveUploadController = LiveUploadBarController(this) { refreshUploadIcon() }
        liveUploadController.attach()

        val searchInput = findViewById<EditText>(R.id.zipSearchInput)
        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                searchQuery = s?.toString()?.trim().orEmpty()
                rebuildListing()
            }
        })

        adapter = ZipAdapter()
        recycler.layoutManager = LinearLayoutManager(this)
        recycler.adapter = adapter

        loadArchive()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (currentDir.isNotEmpty() && searchQuery.isEmpty()) {
            navigateUp()
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    private fun navigateUp() {
        val trimmed = currentDir.trimEnd('/')
        val idx = trimmed.lastIndexOf('/')
        currentDir = if (idx >= 0) trimmed.substring(0, idx + 1) else ""
        rebuildListing()
    }

    private fun loadArchive() {
        progressBar.visibility = View.VISIBLE
        progressBar.isIndeterminate = true
        Thread {
            try {
                val zf = ZipFile(zipPath)
                val headers = zf.fileHeaders ?: emptyList()
                val totalFiles = headers.count { !it.isDirectory }
                val totalUncompressed = headers.sumOf { it.uncompressedSize.coerceAtLeast(0L) }
                val encrypted = try { zf.isEncrypted } catch (_: Exception) { false }

                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    progressBar.visibility = View.GONE
                    allHeaders = headers
                    val lockTag = if (encrypted) "  •  🔒 Protected" else ""
                    summaryTv.text = "$totalFiles files  •  ${Media.formatBytes(totalUncompressed)}$lockTag"
                    rebuildListing()
                }
            } catch (ex: Exception) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    progressBar.visibility = View.GONE
                    emptyTv.visibility = View.VISIBLE
                    emptyTv.text = "Cannot read ZIP archive: ${ex.message}"
                }
            }
        }.start()
    }

    private fun rebuildListing() {
        shownNodes.clear()
        if (searchQuery.isNotEmpty()) {
            val q = searchQuery.lowercase()
            pathTv.text = "Search: \"$searchQuery\""
            upBtn.visibility = View.GONE
            for (h in allHeaders) {
                if (h.isDirectory) continue
                val clean = h.fileName.replace('\\', '/')
                if (clean.lowercase().contains(q)) {
                    shownNodes.add(
                        ZipNode(
                            name = clean.substringAfterLast('/'),
                            fullPath = clean,
                            isDir = false,
                            size = h.uncompressedSize,
                            compressedSize = h.compressedSize,
                            childCount = 0,
                            header = h
                        )
                    )
                }
            }
        } else {
            pathTv.text = if (currentDir.isEmpty()) "/" else "/${currentDir.trimEnd('/')}"
            upBtn.visibility = if (currentDir.isEmpty()) View.GONE else View.VISIBLE

            val dirs = LinkedHashMap<String, Int>()
            val files = mutableListOf<ZipNode>()
            for (h in allHeaders) {
                val clean = h.fileName.replace('\\', '/').trimStart('/')
                if (!clean.startsWith(currentDir)) continue
                val rest = clean.removePrefix(currentDir)
                if (rest.isEmpty()) continue
                val slashIdx = rest.indexOf('/')
                if (slashIdx >= 0) {
                    val dirName = rest.substring(0, slashIdx)
                    dirs[dirName] = (dirs[dirName] ?: 0) + (if (h.isDirectory) 0 else 1)
                } else if (!h.isDirectory) {
                    files.add(
                        ZipNode(
                            name = rest,
                            fullPath = clean,
                            isDir = false,
                            size = h.uncompressedSize,
                            compressedSize = h.compressedSize,
                            childCount = 0,
                            header = h
                        )
                    )
                }
            }

            dirs.entries.sortedBy { it.key.lowercase() }.forEach { (name, cnt) ->
                shownNodes.add(ZipNode(name, "$currentDir$name/", true, 0L, 0L, cnt, null))
            }
            files.sortBy { it.name.lowercase() }
            shownNodes.addAll(files)
        }

        emptyTv.visibility = if (shownNodes.isEmpty()) View.VISIBLE else View.GONE
        if (shownNodes.isEmpty()) emptyTv.text = getString(R.string.empty_search)
        adapter.notifyDataSetChanged()
    }

    private fun ensurePasswordIfNeeded(onReady: (String?) -> Unit) {
        val zf = ZipFile(zipPath)
        val encrypted = try { zf.isEncrypted } catch (_: Exception) { false }
        if (!encrypted || !zipPassword.isNullOrEmpty()) {
            onReady(zipPassword)
            return
        }
        PremiumSheet.showInput(
            this,
            getString(R.string.zip_password_title),
            "Enter archive PIN / password to unlock",
            getString(R.string.zip_password_hint),
            "",
            getString(R.string.ok)
        ) { pw ->
            zipPassword = pw
            onReady(zipPassword)
        }
    }

    private fun openEntry(node: ZipNode) {
        val header = node.header ?: return
        ensurePasswordIfNeeded { pwd ->
            progressBar.visibility = View.VISIBLE
            progressBar.isIndeterminate = true
            Thread {
                try {
                    val zf = ZipFile(zipPath)
                    if (!pwd.isNullOrEmpty()) zf.setPassword(pwd.toCharArray())
                    val outDir = File(cacheDir, "zip_preview").apply { mkdirs() }
                    val safeName = node.name.replace(Regex("[^a-zA-Z0-9._\\- ]"), "_")
                    zf.extractFile(header, outDir.absolutePath, safeName)
                    val extracted = File(outDir, safeName)

                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        progressBar.visibility = View.GONE
                        val ext = node.name.substringAfterLast('.', "").lowercase()
                        when {
                            ext in setOf("txt", "md", "json", "xml", "kt", "java", "py", "js", "ts", "html", "css", "csv", "log", "yml", "yaml", "ini", "gradle", "sh") && extracted.length() <= 512_000L -> {
                                showTextPreview(node.name, extracted)
                            }
                            ext in setOf("jpg", "jpeg", "png", "webp", "bmp") -> {
                                showImagePreview(node.name, extracted)
                            }
                            else -> openWithSystem(node.name, extracted)
                        }
                    }
                } catch (ex: Exception) {
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        progressBar.visibility = View.GONE
                        zipPassword = null
                        PremiumToast.make(this, "Failed to open: ${ex.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }.start()
        }
    }

    private fun showTextPreview(name: String, file: File) {
        val text = try { file.readText(Charsets.UTF_8) } catch (_: Exception) { "" }
        val scroll = ScrollView(this)
        val tv = TextView(this).apply {
            this.text = text
            typeface = Typeface.MONOSPACE
            textSize = 12f
            setTextColor(Color.WHITE)
            setPadding(32, 24, 32, 24)
            setTextIsSelectable(true)
        }
        scroll.addView(tv)
        val (dlg, body, root) = PremiumSheet.create(this, name, "Extracted text preview", "📄")
        body.addView(scroll)
        root.addView(PremiumSheet.primaryButton(this, getString(R.string.copy_caption)) {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText(name, text))
            PremiumToast.make(this, R.string.copied, Toast.LENGTH_SHORT).show()
            dlg.dismiss()
        })
        dlg.show()
    }

    private fun showImagePreview(name: String, file: File) {
        val bmp = BitmapFactory.decodeFile(file.absolutePath)
        if (bmp == null) {
            openWithSystem(name, file)
            return
        }
        val iv = ImageView(this).apply {
            setImageBitmap(bmp)
            adjustViewBounds = true
            setPadding(16, 16, 16, 16)
        }
        val (dlg, body, root) = PremiumSheet.create(this, name, "Image preview", "🖼️")
        body.addView(iv)
        root.addView(PremiumSheet.primaryButton(this, getString(R.string.open_file)) {
            dlg.dismiss()
            openWithSystem(name, file)
        })
        dlg.show()
    }

    private fun openWithSystem(name: String, file: File) {
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val ext = name.substringAfterLast('.', "").lowercase()
            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, name))
        } catch (_: Exception) {
            PremiumToast.make(this, R.string.no_app_open, Toast.LENGTH_SHORT).show()
        }
    }

    private fun extractAll() {
        ensurePasswordIfNeeded { pwd ->
            progressBar.visibility = View.VISIBLE
            progressBar.isIndeterminate = false
            progressBar.progress = 0
            Thread {
                try {
                    val baseName = zipDisplayName.substringBeforeLast('.').replace(Regex("[^a-zA-Z0-9._\\- ]"), "_")
                    @Suppress("DEPRECATION")
                    val dlDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                    var destDir = File(File(dlDir, "TeleCloud"), baseName)
                    var copy = 2
                    while (destDir.exists()) destDir = File(File(dlDir, "TeleCloud"), "$baseName ($copy)").also { copy++ }
                    destDir.mkdirs()
                    val folderName = destDir.name

                    val zf = ZipFile(zipPath)
                    if (!pwd.isNullOrEmpty()) zf.setPassword(pwd.toCharArray())
                    val filesOnly = allHeaders.filter { !it.isDirectory }
                    val total = filesOnly.size.coerceAtLeast(1)
                    filesOnly.forEachIndexed { idx, h ->
                        zf.extractFile(h, destDir.absolutePath)
                        val pct = (((idx + 1) * 100) / total).coerceIn(0, 100)
                        runOnUiThread { progressBar.progress = pct }
                    }
                    TransferNotificationHelper.showDownloadDone(
                        this, "Extracted to Downloads/TeleCloud/$folderName", filesOnly.size
                    )
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        progressBar.visibility = View.GONE
                        PremiumToast.make(this, getString(R.string.zip_extracted_to, "Downloads/TeleCloud/$folderName"), Toast.LENGTH_LONG).show()
                    }
                } catch (ex: Exception) {
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        progressBar.visibility = View.GONE
                        zipPassword = null
                        PremiumToast.make(this, "Extract failed: ${ex.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }.start()
        }
    }

    inner class ZipAdapter : RecyclerView.Adapter<ZipAdapter.ZVH>() {
        inner class ZVH(v: View) : RecyclerView.ViewHolder(v) {
            val icon: ImageView = v.findViewById(R.id.zipEntryIcon)
            val name: TextView = v.findViewById(R.id.zipEntryName)
            val meta: TextView = v.findViewById(R.id.zipEntryMeta)
            val chevron: ImageView = v.findViewById(R.id.zipEntryChevron)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ZVH =
            ZVH(layoutInflater.inflate(R.layout.item_zip_entry, parent, false))

        override fun getItemCount() = shownNodes.size

        override fun onBindViewHolder(holder: ZVH, position: Int) {
            val node = shownNodes[position]
            holder.name.text = node.name
            if (node.isDir) {
                holder.icon.setImageResource(R.drawable.ic_folder)
                holder.icon.backgroundTintList = ColorStateList.valueOf(0xFFF59E0B.toInt())
                holder.meta.text = "${node.childCount} files"
                holder.chevron.visibility = View.VISIBLE
                holder.itemView.setOnClickListener {
                    currentDir = node.fullPath
                    rebuildListing()
                }
            } else {
                val ext = node.name.substringAfterLast('.', "").lowercase()
                val (res, color) = when (ext) {
                    "jpg", "jpeg", "png", "webp", "gif" -> R.drawable.ic_photo to 0xFF2AABEE.toInt()
                    "mp4", "mkv", "mov", "webm" -> R.drawable.ic_video to 0xFF8B5CF6.toInt()
                    "mp3", "m4a", "wav", "ogg", "flac" -> R.drawable.ic_audio to 0xFF00D4A8.toInt()
                    "zip", "rar", "7z" -> R.drawable.ic_zip to 0xFFF59E0B.toInt()
                    else -> R.drawable.ic_attachment to 0xFF64748B.toInt()
                }
                holder.icon.setImageResource(res)
                holder.icon.backgroundTintList = ColorStateList.valueOf(color)
                val pathHint = if (searchQuery.isNotEmpty()) "  •  ${node.fullPath}" else ""
                holder.meta.text = "${Media.formatBytes(node.size)}$pathHint"
                holder.chevron.visibility = View.GONE
                holder.itemView.setOnClickListener { openEntry(node) }
            }
        }
    }
}
