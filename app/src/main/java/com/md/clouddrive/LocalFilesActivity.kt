package com.md.clouddrive

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.util.LruCache
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.google.android.material.card.MaterialCardView
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Full-Featured Local Storage File Manager (v29.0):
 * - Grid view (2 / 3 / 4 columns) with thumbnails for Photos/Videos, real APK app icons, and color-coded folder/file icons
 * - Browse full storage hierarchy with interactive breadcrumbs & volume switcher + Smart Category chips
 * - Open & view every file in-app (LocalMediaViewerActivity, PdfViewerActivity, ZipViewerActivity, UniversalFileViewerActivity)
 * - Multi-select mode with batch Upload to Cloud (CloudFolderPicker), Share & Delete
 * - Green Uploaded icon badge (ic_cloud_done) on already-uploaded files + Blue badge while uploading
 * - Persistent bottom live upload progress bar (speed, ETA, %, pause/resume)
 */
class LocalFilesActivity : AppCompatActivity() {

    private lateinit var titleView: TextView
    private lateinit var subtitleView: TextView
    private lateinit var searchInput: EditText
    private lateinit var searchClear: View
    private lateinit var permBanner: View
    private lateinit var chipRow: LinearLayout
    private lateinit var breadcrumbBar: View
    private lateinit var breadcrumbScroll: HorizontalScrollView
    private lateinit var breadcrumbRow: LinearLayout
    private lateinit var upBtn: View
    private lateinit var refreshLayout: SwipeRefreshLayout
    private lateinit var gridView: RecyclerView
    private lateinit var progressView: View
    private lateinit var emptyContainer: View
    private lateinit var emptyText: TextView
    private lateinit var scrollTopPill: View
    private lateinit var selectionDock: View
    private lateinit var selectCount: TextView
    private lateinit var pasteBar: View
    private lateinit var pasteText: TextView

    private val rawEntries = mutableListOf<LocalFileScanner.LocalEntry>()
    private val displayed = mutableListOf<LocalFileScanner.LocalEntry>()
    private val selectedPaths = LinkedHashSet<String>()
    private var selectMode = false

    private var activeRoot: File = LocalFileScanner.primaryRoot()
    private var currentDir: File = activeRoot
    private var activeMode: LocalFileScanner.FilterMode = LocalFileScanner.FilterMode.BROWSE
    private var searchQuery = ""
    private var sortMode = 0 // 0=Newest, 1=Oldest, 2=Largest, 3=Smallest, 4=Name A-Z
    private var gridCols = 2
    private var showHidden = false

    private val scanGen = AtomicInteger(0)
    private val searchRunnable = Runnable { applyFilterAndSort() }
    private val iconExecutor = Executors.newFixedThreadPool(2)
    private val apkIconCache = LruCache<String, Drawable>(48)

    private lateinit var gridLm: GridLayoutManager
    private lateinit var adapter: LocalGridAdapter
    private lateinit var liveUploadController: LiveUploadBarController

    private val legacyPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        updatePermissionBanner()
        
        intent.getStringExtra("startPath")?.let { sp ->
            val f = java.io.File(sp)
            if (f.exists() && f.isDirectory) currentDir = f
        }

        loadEntries()
    }

    private val allFilesSettingsLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        updatePermissionBanner()
        loadEntries()
    }

    private val uploadStatusListener: () -> Unit = {
        runOnUiThread {
            if (!isFinishing && !isDestroyed) {
                if (activeMode == LocalFileScanner.FilterMode.UPLOADED) {
                    loadEntries()
                } else {
                    adapter.notifyDataSetChanged()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        setContentView(R.layout.activity_local_files)
        ThemeHelper.applySystemBars(this)

        titleView = findViewById(R.id.lfTitle)
        subtitleView = findViewById(R.id.lfSubtitle)
        searchInput = findViewById(R.id.lfSearchInput)
        searchClear = findViewById(R.id.lfSearchClear)
        permBanner = findViewById(R.id.lfPermBanner)
        chipRow = findViewById(R.id.lfChipRow)
        breadcrumbBar = findViewById(R.id.lfBreadcrumbBar)
        breadcrumbScroll = findViewById(R.id.lfBreadcrumbScroll)
        breadcrumbRow = findViewById(R.id.lfBreadcrumbRow)
        upBtn = findViewById(R.id.lfUpBtn)
        refreshLayout = findViewById(R.id.lfRefresh)
        gridView = findViewById(R.id.lfGridView)
        progressView = findViewById(R.id.lfProgress)
        emptyContainer = findViewById(R.id.lfEmptyContainer)
        emptyText = findViewById(R.id.lfEmptyText)
        scrollTopPill = findViewById(R.id.lfScrollTopPill)
        selectionDock = findViewById(R.id.lfSelectionDock)
        selectCount = findViewById(R.id.lfSelectCount)
        pasteBar = findViewById(R.id.lfPasteBar)
        pasteText = findViewById(R.id.lfPasteText)

        intent.getStringExtra("startPath")?.let { sp ->
            val f = File(sp)
            if (f.exists() && f.isDirectory) {
                currentDir = f
                if (f.absolutePath != activeRoot.absolutePath && !f.absolutePath.startsWith(activeRoot.absolutePath)) {
                    activeRoot = f
                }
            }
        }
        gridCols = getSharedPreferences("telecloud_local_grid", MODE_PRIVATE).getInt("cols_v2", 3).coerceIn(2, 5)
        gridLm = GridLayoutManager(this, gridCols)
        gridView.layoutManager = gridLm
        gridView.setHasFixedSize(true)
        gridView.setItemViewCacheSize(24)
        gridView.itemAnimator = null
        adapter = LocalGridAdapter()
        gridView.adapter = adapter
        attachPinchZoomGrid()
        attachDragMultiSelect()
        attachFastScroller()

        gridView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                val first = gridLm.findFirstVisibleItemPosition()
                scrollTopPill.visibility = if (first >= 12 && !selectMode) View.VISIBLE else View.GONE
            }
        })
        scrollTopPill.apply {
            UiPolish.attachSpringPress(this, 0.94f)
            setOnClickListener {
                UiPolish.hapticTick(this)
                if (gridLm.findFirstVisibleItemPosition() > 30) {
                    gridView.scrollToPosition(18)
                }
                gridView.smoothScrollToPosition(0)
            }
        }

        refreshLayout.setColorSchemeColors(
            ContextCompat.getColor(this, R.color.primary),
            ContextCompat.getColor(this, R.color.accent)
        )
        refreshLayout.setColorSchemeColors(ThemeHelper.accentColor(this), ContextCompat.getColor(this, R.color.accent))
        refreshLayout.setProgressBackgroundColorSchemeColor(if (ThemeHelper.isLight(this)) ThemeHelper.SURFACE_LIGHT else Color.parseColor("#121C2A"))
        refreshLayout.setOnRefreshListener { loadEntries() }

        findViewById<View>(R.id.lfBackBtn).setOnClickListener { handleBackNavigation() }
        findViewById<View>(R.id.lfColumnsBtn).setOnClickListener { cycleGridColumns() }
        updateGridBtnIcon()
        findViewById<View>(R.id.lfSortBtn).setOnClickListener { showSortSheet() }
        findViewById<View>(R.id.lfSelectBtn).setOnClickListener { toggleSelectMode() }
        findViewById<View>(R.id.lfMoreBtn).setOnClickListener { showMoreSheet() }
        findViewById<View>(R.id.lfPermGrantBtn).setOnClickListener { requestStorageAccess() }
        upBtn.setOnClickListener { navigateUpOneLevel() }

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s?.toString()?.trim().orEmpty()
                searchClear.visibility = if (searchQuery.isNotEmpty()) View.VISIBLE else View.GONE
                searchInput.removeCallbacks(searchRunnable)
                searchInput.postDelayed(searchRunnable, 200)
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        searchClear.setOnClickListener { searchInput.setText("") }

        findViewById<View>(R.id.lfSelectClose).setOnClickListener { exitSelectMode() }
        findViewById<View>(R.id.lfSelectAllBtn).setOnClickListener { toggleSelectAll() }
        findViewById<View>(R.id.lfInvertSelectBtn)?.setOnClickListener { invertSelection() }
        findViewById<View>(R.id.lfBatchUploadBtn).apply {
            UiPolish.attachSpringPress(this, 0.95f)
            setOnClickListener { uploadSelectedFiles() }
        }
        findViewById<View>(R.id.lfBatchShareBtn).setOnClickListener { shareSelectedFiles() }
        findViewById<View>(R.id.lfBatchMoreBtn).setOnClickListener { showBatchPowerActions() }
        findViewById<View>(R.id.lfBatchDeleteBtn).setOnClickListener { deleteSelectedFiles() }
        findViewById<View>(R.id.lfPasteCancelBtn).setOnClickListener {
            LocalFileOps.clearClipboard()
            updatePasteBar()
        }
        findViewById<View>(R.id.lfPasteHereBtn).setOnClickListener { pasteClipboardHere() }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                handleBackNavigation()
            }
        })

        liveUploadController = LiveUploadBarController(this) {
            adapter.notifyDataSetChanged()
        }
        liveUploadController.attach()
        LocalUploadTracker.addListener(uploadStatusListener)

        buildCategoryChips()
        buildQuickFolderTabs()
        updatePermissionBanner()
        checkInitialPermissions()
        loadEntries()
    }

    override fun onResume() {
        super.onResume()
        updatePermissionBanner()
        updatePasteBar()
        adapter.notifyDataSetChanged()
    }

    override fun onDestroy() {
        super.onDestroy()
        liveUploadController.detach()
        LocalUploadTracker.removeListener(uploadStatusListener)
        iconExecutor.shutdownNow()
    }

    private fun attachFastScroller() {
        me.zhanghai.android.fastscroll.FastScrollerBuilder(gridView).useMd2Style().build()
    }

    private fun attachDragMultiSelect() {
        var lastDragPos = -1
        gridView.addOnItemTouchListener(object : RecyclerView.SimpleOnItemTouchListener() {
            override fun onInterceptTouchEvent(rv: RecyclerView, e: android.view.MotionEvent): Boolean {
                if (!selectMode || e.pointerCount > 1) return false
                when (e.actionMasked) {
                    android.view.MotionEvent.ACTION_MOVE -> {
                        val child = rv.findChildViewUnder(e.x, e.y) ?: return false
                        val pos = rv.getChildAdapterPosition(child)
                        if (pos != RecyclerView.NO_POSITION && pos != lastDragPos) {
                            lastDragPos = pos
                            val item = displayed.getOrNull(pos)
                            if (item != null && !item.isDir && !selectedPaths.contains(item.path)) {
                                selectedPaths.add(item.path)
                                updateSelectionDock()
                                adapter.notifyItemChanged(pos)
                                UiPolish.hapticTick(child)
                            }
                        }
                    }
                    android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                        lastDragPos = -1
                    }
                }
                return false
            }
        })
    }

    private fun buildQuickFolderTabs() {
        val row = findViewById<LinearLayout>(R.id.lfQuickTabsRow) ?: return
        row.removeAllViews()
        val dp = resources.displayMetrics.density
        val light = ThemeHelper.isLight(this)
        val accent = ThemeHelper.accentColor(this)
        val primary = LocalFileScanner.primaryRoot()

        val tabs = mutableListOf<Pair<String, File>>(
            "📱 Internal" to primary,
            "⬇ Downloads" to File(primary, "Download"),
            "📷 DCIM" to File(primary, "DCIM"),
            "📄 Documents" to File(primary, "Documents"),
            "💬 Telegram" to File(primary, "Telegram")
        )
        // Add external SD card if mounted
        try {
            val extDirs = getExternalFilesDirs(null)
            for (d in extDirs) {
                val p = d?.absolutePath ?: continue
                val idx = p.indexOf("/Android/data")
                if (idx > 0) {
                    val root = File(p.substring(0, idx))
                    if (root.exists() && root.absolutePath != primary.absolutePath) {
                        tabs.add("💾 SD Card" to root)
                        break
                    }
                }
            }
        } catch (_: Exception) {}

        for ((label, target) in tabs) {
            if (!target.exists()) continue
            val isCurrent = activeMode == LocalFileScanner.FilterMode.BROWSE &&
                currentDir.absolutePath.equals(target.absolutePath, ignoreCase = true)
            val pill = TextView(this).apply {
                text = label
                textSize = 11.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(
                    when {
                        isCurrent -> Color.WHITE
                        light -> ThemeHelper.TEXT_PRIMARY_LIGHT
                        else -> Color.parseColor("#CBD5E1")
                    }
                )
                background = when {
                    isCurrent -> ThemeHelper.roundedRect(accent, 14f * dp)
                    light -> ThemeHelper.roundedRect(ThemeHelper.SURFACE_TONAL_LIGHT, 14f * dp)
                    else -> ThemeHelper.roundedRect(Color.parseColor("#162232"), 14f * dp)
                }
                setPadding((11 * dp).toInt(), (5 * dp).toInt(), (11 * dp).toInt(), (5 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = (6 * dp).toInt() }
                setOnClickListener {
                    activeMode = LocalFileScanner.FilterMode.BROWSE
                    currentDir = target
                    if (!target.absolutePath.startsWith(activeRoot.absolutePath)) {
                        activeRoot = target
                    }
                    exitSelectMode()
                    buildCategoryChips()
                    buildQuickFolderTabs()
                    loadEntries()
                }
            }
            UiPolish.attachSpringPress(pill, 0.94f)
            row.addView(pill)
        }
    }

    private fun checkInitialPermissions() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            val need = mutableListOf<String>()
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                need.add(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
            ) {
                need.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
            if (need.isNotEmpty()) legacyPermLauncher.launch(need.toTypedArray())
        } else if (!LocalFileScanner.hasAllFilesAccess()) {
            // Request media permissions as immediate fallback so Photos/Videos work even before All Files Access
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val mediaPerms = arrayOf(
                    Manifest.permission.READ_MEDIA_IMAGES,
                    Manifest.permission.READ_MEDIA_VIDEO,
                    Manifest.permission.READ_MEDIA_AUDIO
                ).filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
                if (mediaPerms.isNotEmpty()) legacyPermLauncher.launch(mediaPerms.toTypedArray())
            }
        }
    }

    private fun updatePermissionBanner() {
        permBanner.visibility = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !LocalFileScanner.hasAllFilesAccess()) {
            View.VISIBLE
        } else {
            View.GONE
        }
    }

    private fun requestStorageAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val i = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                    data = Uri.parse("package:$packageName")
                }
                allFilesSettingsLauncher.launch(i)
            } catch (_: Exception) {
                try {
                    allFilesSettingsLauncher.launch(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                } catch (_: Exception) {
                    PremiumToast.make(this, "Open system settings to grant All Files Access", Toast.LENGTH_LONG).show()
                }
            }
        } else {
            legacyPermLauncher.launch(
                arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE)
            )
        }
    }

    private fun handleBackNavigation() {
        if (selectMode) {
            exitSelectMode()
            return
        }
        if (activeMode == LocalFileScanner.FilterMode.BROWSE &&
            currentDir.absolutePath != activeRoot.absolutePath
        ) {
            navigateUpOneLevel()
            return
        }
        if (activeMode != LocalFileScanner.FilterMode.BROWSE) {
            activeMode = LocalFileScanner.FilterMode.BROWSE
            buildCategoryChips()
            loadEntries()
            return
        }
        finish()
    }

    private fun navigateUpOneLevel() {
        val parent = currentDir.parentFile ?: return
        if (currentDir.absolutePath == activeRoot.absolutePath) return
        if (parent.absolutePath.length < activeRoot.absolutePath.length) {
            currentDir = activeRoot
        } else {
            currentDir = parent
        }
        loadEntries()
    }

    private fun updateGridBtnIcon() {
        val btn = findViewById<ImageButton>(R.id.lfColumnsBtn) ?: return
        val iconRes = when (gridCols) {
            2 -> R.drawable.ic_grid_2
            3 -> R.drawable.ic_grid_3
            else -> R.drawable.ic_grid_4
        }
        btn.setImageResource(iconRes)
    }

    private fun setGridColumns(cols: Int) {
        val clamped = cols.coerceIn(2, 5)
        if (clamped == gridCols && gridLm.spanCount == clamped) {
            updateGridBtnIcon()
            return
        }
        gridCols = clamped
        getSharedPreferences("telecloud_local_grid", MODE_PRIVATE).edit().putInt("cols_v2", gridCols).apply()
        gridLm.spanCount = gridCols
        updateGridBtnIcon()
        UiPolish.hapticTick(gridView)
        adapter.notifyDataSetChanged()
        val label = when (gridCols) {
            2 -> "Grid: 2 Columns · Large"
            3 -> "Grid: 3 Columns · Balanced"
            4 -> "Grid: 4 Columns · Compact"
            else -> "Grid: 5 Columns · Ultra Compact"
        }
        PremiumToast.make(this, label, Toast.LENGTH_SHORT).show()
    }

    private fun cycleGridColumns() {
        val next = when (gridCols) {
            2 -> 3
            3 -> 4
            4 -> 5
            else -> 2
        }
        setGridColumns(next)
    }

    private fun showSortSheet() {
        val opts = listOf(
            PremiumSheet.OptionItem("Newest First", if (sortMode == 0) "Active" else "Latest modified first", "🕒"),
            PremiumSheet.OptionItem("Oldest First", if (sortMode == 1) "Active" else "Oldest modified first", "📅"),
            PremiumSheet.OptionItem("Largest First", if (sortMode == 2) "Active" else "Biggest files first", "📊"),
            PremiumSheet.OptionItem("Smallest First", if (sortMode == 3) "Active" else "Smallest files first", "📉"),
            PremiumSheet.OptionItem("Name (A–Z)", if (sortMode == 4) "Active" else "Alphabetical order", "🔤")
        )
        PremiumSheet.showOptions(this, getString(R.string.sort_by), null, "↕️", opts) { which ->
            sortMode = which
            applyFilterAndSort()
        }
    }

    private fun showMoreSheet() {
        val vols = LocalFileScanner.storageVolumes(this)
        val pinned = LocalFileOps.isBookmarked(this, currentDir)
        val opts = mutableListOf(
            PremiumSheet.OptionItem("Storage Analyzer & Cleaner", "Large files, SHA-256 duplicates & Free Up Cloud", "📊"),
            PremiumSheet.OptionItem("Wi-Fi File Share (PC/Browser)", "Transfer wirelessly with QR code & PIN", "📡"),
            PremiumSheet.OptionItem("Remote URL → Cloud", "Fetch direct file URL straight into a Cloud folder", "🌐"),
            PremiumSheet.OptionItem("Local Recycle Bin (Trash)", "${LocalTrashManager.listItems(this).size} item(s) • 30-day recovery", "♻️"),
            PremiumSheet.OptionItem("Bookmarks & Quick Jump", if (pinned) "Current folder is pinned" else "Pin current folder or jump to bookmarks", "🔖"),
            PremiumSheet.OptionItem("Backup Installed Apps (APK)", "Save APK locally or upload straight to Cloud", "📦"),
            PremiumSheet.OptionItem("New Local Folder", "Create folder in current directory", "📁"),
            PremiumSheet.OptionItem("New Text / Note File", "Create & edit a local text/markdown file", "📝"),
            PremiumSheet.OptionItem(
                if (showHidden) "Hide Hidden Files" else "Show Hidden Files",
                "Toggle .dotfiles and hidden folders",
                "👁️"
            ),
            PremiumSheet.OptionItem("Upload Queue Monitor", "View active & completed transfers", "📤"),
            PremiumSheet.OptionItem("Clean Empty Folders", "Find and remove empty folders here", "🧹")
        )
        if (vols.size > 1) {
            opts.add(PremiumSheet.OptionItem("Switch Storage Volume", "Internal Storage / SD Card", "💾"))
        }
        PremiumSheet.showOptions(this, "Local Power Tools", LocalFileScanner.freeSpaceSummary(activeRoot), "⚡", opts) { which ->
            when (which) {
                0 -> startActivity(Intent(this, LocalStorageAnalyzerActivity::class.java))
                1 -> startActivity(Intent(this, WifiShareActivity::class.java))
                2 -> StudioRemoteUrlActivity.open(this)
                3 -> StudioLocalTrashActivity.open(this)
                4 -> showBookmarksSheet()
                5 -> showApkBackupSheet()
                6 -> createNewLocalFolder()
                7 -> createNewTextFile()
                8 -> {
                    showHidden = !showHidden
                    loadEntries()
                }
                9 -> StudioUploadQueueActivity.open(this)
                10 -> cleanEmptyFolders()
                11 -> showVolumeSwitcher(vols)
            }
        }
    }

    private fun cleanEmptyFolders() {
        val root = currentDir
        progressView.visibility = View.VISIBLE
        Thread {
            // Bottom-up, so a folder holding only empty folders counts too.
            val empty = LinkedHashSet<File>()
            fun scan(dir: File): Boolean {
                val children = dir.listFiles() ?: return false
                var allEmpty = true
                for (child in children) {
                    val skip = !child.isDirectory || child.name.startsWith(".") || child.name == "Android" ||
                        java.nio.file.Files.isSymbolicLink(child.toPath())
                    if (skip || !scan(child)) allEmpty = false
                }
                if (allEmpty && dir != root) empty.add(dir)
                return allEmpty
            }
            scan(root)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                progressView.visibility = View.GONE
                if (empty.isEmpty()) {
                    PremiumToast.make(this, "No empty folders found", Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                val names = empty.take(5).joinToString { it.name }
                val opts = listOf(PremiumSheet.OptionItem("Delete ${empty.size} empty folder(s)", names, "🗑️", isDanger = true))
                PremiumSheet.showOptions(this, "Clean Empty Folders", root.name, "🧹", opts) { _ ->
                    // delete() refuses a folder that is no longer empty.
                    val count = empty.count { it.delete() }
                    PremiumToast.make(this, "Removed $count folder(s)", Toast.LENGTH_SHORT).show()
                    loadEntries()
                }
            }
        }.start()
    }

    private fun updatePasteBar() {
        val cb = LocalFileOps.clipboard
        if (cb == null || cb.paths.isEmpty() || activeMode != LocalFileScanner.FilterMode.BROWSE) {
            pasteBar.visibility = View.GONE
        } else {
            pasteBar.visibility = View.VISIBLE
            val verb = if (cb.isCut) "Move" else "Copy"
            pasteText.text = "$verb ${cb.paths.size} item(s) → ${currentDir.name}"
        }
    }

    private fun pasteClipboardHere() {
        PremiumToast.make(this, "Pasting…", Toast.LENGTH_SHORT).show()
        LocalFileOps.executePaste(currentDir) { ok, fail ->
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                updatePasteBar()
                val msg = if (fail == 0) "Pasted $ok item(s)" else "Pasted $ok, failed $fail"
                PremiumToast.make(this, msg, Toast.LENGTH_SHORT).show()
                loadEntries()
            }
        }
    }

    private fun showBatchPowerActions() {
        val files = selectedPaths.map { File(it) }.filter { it.exists() }
        if (files.isEmpty()) return
        val opts = mutableListOf(
            PremiumSheet.OptionItem("Copy", "Copy selected items to another folder", "📋"),
            PremiumSheet.OptionItem("Move (Cut)", "Move selected items to another folder", "✂️"),
            PremiumSheet.OptionItem("Compress to ZIP", "Pack selected files into a .zip archive", "🗜️"),
            PremiumSheet.OptionItem(
                if (files.size == 1) "Rename" else "Batch Rename",
                if (files.size == 1) "Rename this file" else "Rename all with prefix + numbering",
                "✏️"
            )
        )
        if (files.size == 1) {
            val single = files[0]
            if (LocalFileOps.isEditableText(single)) {
                opts.add(PremiumSheet.OptionItem("Edit in Text Editor", "Edit & save directly in-app", "📝"))
            }
            if (single.extension.equals("zip", ignoreCase = true)) {
                opts.add(PremiumSheet.OptionItem("Extract ZIP Here", "Unpack archive into a subfolder", "📂"))
            }
            opts.add(PremiumSheet.OptionItem("Checksums (MD5 / SHA-256)", "Verify file integrity & copy hash", "🔐"))
            opts.add(PremiumSheet.OptionItem("Open With ▸ Device Apps", "Pick any compatible app installed on this device", "📲"))
        }

        PremiumSheet.showOptions(this, "${files.size} Selected • Power Actions", null, "⚡", opts) { which ->
            when (which) {
                0 -> {
                    LocalFileOps.setClipboard(selectedPaths.toList(), isCut = false)
                    exitSelectMode()
                    updatePasteBar()
                    PremiumToast.make(this, "Copied! Navigate to a folder and tap Paste Here", Toast.LENGTH_SHORT).show()
                }
                1 -> {
                    LocalFileOps.setClipboard(selectedPaths.toList(), isCut = true)
                    exitSelectMode()
                    updatePasteBar()
                    PremiumToast.make(this, "Ready to move! Navigate to destination and tap Paste Here", Toast.LENGTH_SHORT).show()
                }
                2 -> promptCompressToZip(files)
                3 -> {
                    if (files.size == 1) promptRenameSingle(files[0]) else promptBatchRename(files)
                }
                else -> {
                    val chosen = opts[which].title
                    val single = files[0]
                    when {
                        chosen.startsWith("Edit") -> {
                            exitSelectMode()
                            LocalTextEditorActivity.open(this, single.absolutePath)
                        }
                        chosen.startsWith("Extract") -> {
                            exitSelectMode()
                            PremiumToast.make(this, "Extracting…", Toast.LENGTH_SHORT).show()
                            LocalFileOps.extractZipHere(single) { ok, outDir, err ->
                                runOnUiThread {
                                    if (isFinishing || isDestroyed) return@runOnUiThread
                                    PremiumToast.make(
                                        this,
                                        if (ok) "Extracted to ${outDir?.name}" else (err ?: "Extract failed"),
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    loadEntries()
                                }
                            }
                        }
                        chosen.startsWith("Checksums") -> {
                            exitSelectMode()
                            LocalFileOps.showChecksumSheet(this, single)
                        }
                        chosen.startsWith("Open With") -> {
                            exitSelectMode()
                            OpenWithHelper.show(this, single, LocalFileScanner.mimeFor(single), single.name)
                        }
                    }
                }
            }
        }
    }

    private fun promptCompressToZip(files: List<File>) {
        val defaultName = if (files.size == 1) "${files[0].nameWithoutExtension}.zip" else "archive_${System.currentTimeMillis() % 10000}.zip"
        PremiumSheet.showInput(
            this,
            "Compress to ZIP",
            "Creates archive in ${currentDir.name}",
            "archive.zip",
            defaultName,
            "Compress"
        ) { name ->
            val clean = name.trim().ifBlank { defaultName }
            val finalName = if (clean.endsWith(".zip", true)) clean else "$clean.zip"
            val destZip = LocalFileOps.uniqueTarget(currentDir, finalName)
            PremiumToast.make(this, "Compressing ${files.size} item(s)…", Toast.LENGTH_SHORT).show()
            LocalFileOps.compressToZip(files, destZip) { ok, err ->
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    exitSelectMode()
                    PremiumToast.make(
                        this,
                        if (ok) "Created ${destZip.name}" else (err ?: "Compression failed"),
                        Toast.LENGTH_SHORT
                    ).show()
                    loadEntries()
                }
            }
        }
    }

    private fun promptRenameSingle(file: File) {
        PremiumSheet.showInput(
            this,
            "Rename File",
            file.name,
            "New name",
            file.name,
            "Rename"
        ) { newName ->
            val clean = newName.trim().replace("/", "_")
            if (clean.isEmpty() || clean == file.name) return@showInput
            val target = File(file.parentFile ?: currentDir, clean)
            if (target.exists() && !clean.equals(file.name, ignoreCase = true)) {
                PremiumToast.make(this, "\"$clean\" already exists. Choose another name.", Toast.LENGTH_SHORT).show()
                return@showInput
            }
            val ok = try { file.renameTo(target) } catch (_: Exception) { false }
            PremiumToast.make(this, if (ok) "Renamed to $clean" else "Rename failed", Toast.LENGTH_SHORT).show()
            exitSelectMode()
            loadEntries()
        }
    }

    private fun promptBatchRename(files: List<File>) {
        val sampleExt = files.firstOrNull()?.extension?.takeIf { it.isNotBlank() }?.let { ".$it" } ?: ""
        val today = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).format(java.util.Date())
        PremiumSheet.showOptions(
            this,
            "Bulk Rename (${files.size} files)",
            "Choose a naming pattern",
            "✏️",
            listOf(
                PremiumSheet.OptionItem("Prefix + Number", "Preview: Trip_01$sampleExt, Trip_02$sampleExt", "🔢"),
                PremiumSheet.OptionItem("Date + Original Name", "Preview: ${today}_${files.firstOrNull()?.name ?: "file$sampleExt"}", "📅")
            )
        ) { which ->
            if (which == 0) {
                PremiumSheet.showInput(
                    this,
                    "Prefix + Number (${files.size} files)",
                    "e.g. Trip -> Trip_01$sampleExt, Trip_02$sampleExt",
                    "Prefix",
                    "File",
                    "Rename All"
                ) { prefix ->
                    val count = LocalFileOps.batchRename(files, prefix)
                    PremiumToast.make(this, "Renamed $count file(s)", Toast.LENGTH_SHORT).show()
                    exitSelectMode()
                    loadEntries()
                }
            } else {
                var renamed = 0
                for (f in files) {
                    val parent = f.parentFile ?: continue
                    val target = LocalFileOps.uniqueTarget(parent, "${today}_${f.name}")
                    if (try { f.renameTo(target) } catch (_: Exception) { false }) renamed++
                }
                PremiumToast.make(this, "Renamed $renamed file(s) with date prefix", Toast.LENGTH_SHORT).show()
                exitSelectMode()
                loadEntries()
            }
        }
    }

    private fun createNewTextFile() {
        if (activeMode != LocalFileScanner.FilterMode.BROWSE) {
            activeMode = LocalFileScanner.FilterMode.BROWSE
            buildCategoryChips()
        }
        PremiumSheet.showInput(
            this,
            "New Text File",
            "Create inside ${currentDir.name}",
            "notes.txt",
            "note.txt",
            getString(R.string.create)
        ) { name ->
            val clean = name.trim().replace("/", "_").ifBlank { "note.txt" }
            val target = LocalFileOps.uniqueTarget(currentDir, clean)
            try {
                target.writeText("")
                loadEntries()
                LocalTextEditorActivity.open(this, target.absolutePath)
            } catch (_: Exception) {
                PremiumToast.make(this, "Could not create file", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showBookmarksSheet() {
        val bms = LocalFileOps.bookmarks(this)
        val pinned = LocalFileOps.isBookmarked(this, currentDir)
        val opts = mutableListOf(
            PremiumSheet.OptionItem(
                if (pinned) "Unpin Current Folder" else "Pin Current Folder (${currentDir.name})",
                currentDir.absolutePath,
                if (pinned) "✖️" else "📌"
            )
        )
        for (p in bms) {
            val f = File(p)
            opts.add(PremiumSheet.OptionItem(f.name, p, "📁"))
        }
        PremiumSheet.showOptions(this, "Local Bookmarks", "1-tap jump to pinned folders", "🔖", opts) { which ->
            if (which == 0) {
                val added = LocalFileOps.toggleBookmark(this, currentDir)
                PremiumToast.make(this, if (added) "Folder pinned" else "Removed from bookmarks", Toast.LENGTH_SHORT).show()
            } else {
                val target = File(bms[which - 1])
                if (target.exists()) {
                    currentDir = target
                    activeMode = LocalFileScanner.FilterMode.BROWSE
                    buildCategoryChips()
                    loadEntries()
                }
            }
        }
    }

    private fun showApkBackupSheet() {
        PremiumToast.make(this, "Loading installed apps…", Toast.LENGTH_SHORT).show()
        Thread {
            val apps = LocalFileOps.listInstalledUserApps(this)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (apps.isEmpty()) {
                    PremiumToast.make(this, "No user apps found", Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                val opts = apps.take(60).map { a ->
                    PremiumSheet.OptionItem(a.label, "${a.packageName} • ${Media.formatBytes(a.sizeBytes)}", "📦")
                }
                PremiumSheet.showOptions(this, "Backup Installed App (APK)", "Tap an app to save or upload to Cloud", "📦", opts) { idx ->
                    val app = apps[idx]
                    val actOpts = listOf(
                        PremiumSheet.OptionItem("Upload APK to Cloud", "Pick a Telegram Cloud folder & upload directly", "☁️"),
                        PremiumSheet.OptionItem("Save APK to Downloads", "Copy to Downloads/TeleCloud_APKs/", "💾")
                    )
                    PremiumSheet.showOptions(this, app.label, Media.formatBytes(app.sizeBytes), "📦", actOpts) { act ->
                        Thread {
                            val saved = LocalFileOps.backupApkToDownloads(app)
                            runOnUiThread {
                                if (isFinishing || isDestroyed) return@runOnUiThread
                                if (saved == null) {
                                    PremiumToast.make(this, "APK backup failed", Toast.LENGTH_SHORT).show()
                                    return@runOnUiThread
                                }
                                if (act == 0) {
                                    CloudFolderPicker.show(this, listOf(saved)) { _, _ -> }
                                } else {
                                    PremiumToast.make(this, "Saved ${saved.name}", Toast.LENGTH_LONG).show()
                                }
                            }
                        }.start()
                    }
                }
            }
        }.start()
    }

    private fun showVolumeSwitcher(vols: List<Pair<String, File>>) {
        val opts = vols.map { (label, dir) ->
            PremiumSheet.OptionItem(label, LocalFileScanner.freeSpaceSummary(dir), "💾")
        }
        PremiumSheet.showOptions(this, "Storage Volumes", null, "💾", opts) { idx ->
            activeRoot = vols[idx].second
            currentDir = activeRoot
            activeMode = LocalFileScanner.FilterMode.BROWSE
            buildCategoryChips()
            loadEntries()
        }
    }

    private fun createNewLocalFolder() {
        if (activeMode != LocalFileScanner.FilterMode.BROWSE) {
            activeMode = LocalFileScanner.FilterMode.BROWSE
            buildCategoryChips()
        }
        PremiumSheet.showInput(
            this,
            "New Local Folder",
            "Create inside ${currentDir.name}",
            getString(R.string.folder_name_hint),
            "",
            getString(R.string.create)
        ) { name ->
            val clean = name.trim().replace("/", "_")
            if (clean.isEmpty()) return@showInput
            val target = File(currentDir, clean)
            if (target.exists()) {
                PremiumToast.make(this, "Folder already exists", Toast.LENGTH_SHORT).show()
            } else if (target.mkdirs()) {
                PremiumToast.make(this, "Folder created", Toast.LENGTH_SHORT).show()
                loadEntries()
            } else {
                PremiumToast.make(this, "Could not create folder (grant All Files Access)", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun buildCategoryChips() {
        chipRow.removeAllViews()
        val dp = resources.displayMetrics.density
        val light = ThemeHelper.isLight(this)
        val accent = ThemeHelper.accentColor(this)
        for (mode in LocalFileScanner.FilterMode.values()) {
            val active = mode == activeMode
            val tv = TextView(this).apply {
                text = mode.label
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setTextColor(
                    when {
                        active -> Color.WHITE
                        light -> ThemeHelper.TEXT_PRIMARY_LIGHT
                        else -> Color.parseColor("#B8C7D9")
                    }
                )
                background = when {
                    active -> ThemeHelper.roundedRect(accent, 18f * dp)
                    light -> ThemeHelper.roundedRect(ThemeHelper.SURFACE_TONAL_LIGHT, 18f * dp, ThemeHelper.BORDER_LIGHT, (1f * dp).toInt())
                    else -> ContextCompat.getDrawable(this@LocalFilesActivity, R.drawable.bg_chip)
                }
                setPadding((13 * dp).toInt(), (7 * dp).toInt(), (13 * dp).toInt(), (7 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = (7 * dp).toInt() }
                setOnClickListener {
                    if (activeMode != mode) {
                        activeMode = mode
                        exitSelectMode()
                        buildCategoryChips()
                        loadEntries()
                    }
                }
            }
            UiPolish.attachSpringPress(tv, 0.94f)
            chipRow.addView(tv)
        }
    }

    private fun renderBreadcrumbs() {
        if (activeMode != LocalFileScanner.FilterMode.BROWSE) {
            breadcrumbBar.visibility = View.GONE
            return
        }
        breadcrumbBar.visibility = View.VISIBLE
        breadcrumbRow.removeAllViews()
        val dp = resources.displayMetrics.density

        val segments = mutableListOf<Pair<String, File>>()
        val rootPath = activeRoot.absolutePath
        val curPath = currentDir.absolutePath
        segments.add("Internal" to activeRoot)
        if (curPath.startsWith(rootPath) && curPath.length > rootPath.length) {
            val rel = curPath.substring(rootPath.length).trim('/')
            var acc = activeRoot
            for (part in rel.split('/')) {
                if (part.isBlank()) continue
                acc = File(acc, part)
                segments.add(part to acc)
            }
        }

        segments.forEachIndexed { idx, (label, dir) ->
            val isLast = idx == segments.lastIndex
            val tv = TextView(this).apply {
                text = label
                textSize = 12f
                setTypeface(null, if (isLast) Typeface.BOLD else Typeface.NORMAL)
                val light = ThemeHelper.isLight(this@LocalFilesActivity)
                setTextColor(
                    when {
                        isLast -> ThemeHelper.accentColor(this@LocalFilesActivity)
                        light -> ThemeHelper.TEXT_SECONDARY_LIGHT
                        else -> Color.parseColor("#B8C7D9")
                    }
                )
                setPadding((6 * dp).toInt(), (4 * dp).toInt(), (6 * dp).toInt(), (4 * dp).toInt())
                setOnClickListener {
                    if (!isLast) {
                        currentDir = dir
                        loadEntries()
                    }
                }
            }
            breadcrumbRow.addView(tv)
            if (!isLast) {
                breadcrumbRow.addView(TextView(this).apply {
                    text = "›"
                    textSize = 13f
                    setTextColor(Color.parseColor("#64748B"))
                    setPadding((2 * dp).toInt(), 0, (2 * dp).toInt(), 0)
                })
            }
        }
        upBtn.visibility = if (currentDir.absolutePath == activeRoot.absolutePath) View.INVISIBLE else View.VISIBLE
        breadcrumbScroll.post { breadcrumbScroll.fullScroll(View.FOCUS_RIGHT) }
    }

    private fun loadEntries() {
        val gen = scanGen.incrementAndGet()
        renderBreadcrumbs()
        updatePasteBar()
        if (rawEntries.isEmpty()) progressView.visibility = View.VISIBLE
        val targetDir = if (activeMode == LocalFileScanner.FilterMode.BROWSE) currentDir else activeRoot
        val mode = activeMode
        val hidden = showHidden

        Thread {
            val freeStr = LocalFileScanner.freeSpaceSummary(activeRoot)
            val scanned = LocalFileScanner.scanCategory(this, mode, targetDir, hidden)
            runOnUiThread {
                if (isFinishing || isDestroyed || gen != scanGen.get()) return@runOnUiThread
                progressView.visibility = View.GONE
                refreshLayout.isRefreshing = false
                rawEntries.clear()
                rawEntries.addAll(scanned)
                val folderBytes = scanned.sumOf { if (it.isDir) 0L else it.size }
                val sizePart = if (folderBytes > 0L) " • ${Media.formatBytes(folderBytes)}" else ""
                subtitleView.text = "${scanned.size} items$sizePart • $freeStr"
                val total = activeRoot.totalSpace
                if (total > 0) findViewById<android.widget.ProgressBar>(R.id.lfStorageBar).progress =
                    ((total - activeRoot.usableSpace) * 100 / total).toInt()
                applyFilterAndSort()
            }
        }.start()
    }

    private fun applyFilterAndSort() {
        val q = searchQuery.lowercase(Locale.US).trim()
        val filtered = if (q.isEmpty()) {
            rawEntries.toMutableList()
        } else {
            rawEntries.filter { entry -> matchesSmartQuery(entry, q) }.toMutableList()
        }

        // Always keep folders grouped before files in Browse mode
        val comparator = Comparator<LocalFileScanner.LocalEntry> { a, b ->
            if (a.isDir != b.isDir) return@Comparator if (a.isDir) -1 else 1
            when (sortMode) {
                0 -> b.lastModified.compareTo(a.lastModified)
                1 -> a.lastModified.compareTo(b.lastModified)
                2 -> b.size.compareTo(a.size)
                3 -> a.size.compareTo(b.size)
                else -> a.name.lowercase(Locale.US).compareTo(b.name.lowercase(Locale.US))
            }
        }
        filtered.sortWith(comparator)

        displayed.clear()
        displayed.addAll(filtered)
        adapter.notifyDataSetChanged()

        if (displayed.isEmpty()) {
            emptyContainer.visibility = View.VISIBLE
            emptyText.text = when {
                searchQuery.isNotEmpty() -> getString(R.string.empty_search)
                activeMode == LocalFileScanner.FilterMode.UPLOADED -> "No uploaded local files found yet."
                else -> getString(R.string.local_empty_folder)
            }
        } else {
            emptyContainer.visibility = View.GONE
        }
    }

    /** Power search supporting ext:pdf, >10mb, <5mb, uploaded, notuploaded, or plain text. */
    private fun matchesSmartQuery(entry: LocalFileScanner.LocalEntry, q: String): Boolean {
        val tokens = q.split(Regex("\\s+")).filter { it.isNotBlank() }
        for (t in tokens) {
            when {
                t.startsWith("ext:") -> {
                    val want = t.removePrefix("ext:").trimStart('.')
                    if (entry.isDir || entry.ext != want) return false
                }
                t.startsWith(">") -> {
                    val minBytes = parseSizeToken(t.removePrefix(">"))
                    if (minBytes > 0L && (entry.isDir || entry.size < minBytes)) return false
                }
                t.startsWith("<") -> {
                    val maxBytes = parseSizeToken(t.removePrefix("<"))
                    if (maxBytes > 0L && (entry.isDir || entry.size > maxBytes)) return false
                }
                t == "uploaded" -> {
                    if (entry.isDir || !LocalUploadTracker.isUploaded(this, entry.file)) return false
                }
                t == "notuploaded" -> {
                    if (entry.isDir || LocalUploadTracker.isUploaded(this, entry.file)) return false
                }
                else -> {
                    if (!entry.name.lowercase(Locale.US).contains(t)) return false
                }
            }
        }
        return true
    }

    private fun parseSizeToken(raw: String): Long {
        val s = raw.lowercase(Locale.US)
        val num = s.takeWhile { it.isDigit() || it == '.' }.toDoubleOrNull() ?: return 0L
        return when {
            s.endsWith("gb") -> (num * 1024.0 * 1024.0 * 1024.0).toLong()
            s.endsWith("mb") -> (num * 1024.0 * 1024.0).toLong()
            s.endsWith("kb") -> (num * 1024.0).toLong()
            else -> num.toLong()
        }
    }

    // ------------------------------------------------------------------
    // Multi-Select & Batch Actions
    // ------------------------------------------------------------------

    private fun toggleSelectMode() {
        if (selectMode) exitSelectMode() else {
            selectMode = true
            updateSelectionDock()
            adapter.notifyDataSetChanged()
        }
    }

    private fun exitSelectMode() {
        selectMode = false
        selectedPaths.clear()
        updateSelectionDock()
        adapter.notifyDataSetChanged()
    }

    private fun toggleItemSelection(entry: LocalFileScanner.LocalEntry) {
        if (entry.isDir) {
            PremiumToast.make(this, "Select individual files to upload or share", Toast.LENGTH_SHORT).show()
            return
        }
        if (!selectedPaths.remove(entry.path)) {
            selectedPaths.add(entry.path)
        }
        if (selectedPaths.isEmpty()) {
            selectMode = false
        }
        updateSelectionDock()
        adapter.notifyDataSetChanged()
    }

    private fun toggleSelectAll() {
        val selectableFiles = displayed.filter { !it.isDir }
        if (selectableFiles.isEmpty()) return
        if (selectedPaths.size >= selectableFiles.size) {
            selectedPaths.clear()
        } else {
            selectedPaths.clear()
            selectableFiles.forEach { selectedPaths.add(it.path) }
            selectMode = true
        }
        updateSelectionDock()
        adapter.notifyDataSetChanged()
    }

    private fun updateSelectionDock() {
        if (!selectMode && selectedPaths.isEmpty()) {
            selectionDock.visibility = View.GONE
        } else {
            selectionDock.visibility = View.VISIBLE
            scrollTopPill.visibility = View.GONE
            val totalBytes = selectedPaths.sumOf { File(it).length() }
            selectCount.text = if (selectedPaths.isEmpty()) {
                "Tap files to select"
            } else {
                "${selectedPaths.size} (${Media.formatBytes(totalBytes)})"
            }
        }
    }

    private fun uploadSelectedFiles() {
        val files = selectedPaths.map { File(it) }.filter { it.exists() && it.isFile }
        if (files.isEmpty()) {
            PremiumToast.make(this, "Select at least one file to upload", Toast.LENGTH_SHORT).show()
            return
        }
        CloudFolderPicker.show(this, files) { _, _ ->
            exitSelectMode()
            adapter.notifyDataSetChanged()
        }
    }

    private fun shareSelectedFiles() {
        val uris = ArrayList<Uri>()
        for (p in selectedPaths) {
            val f = File(p)
            if (f.exists() && f.isFile) {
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
            startActivity(Intent.createChooser(i, getString(R.string.share)))
        } catch (_: Exception) {
            PremiumToast.make(this, "Could not share selected files", Toast.LENGTH_SHORT).show()
        }
    }

    private fun attachPinchZoomGrid() {
        var scaleAccum = 1f
        val detector = android.view.ScaleGestureDetector(
            this,
            object : android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(d: android.view.ScaleGestureDetector): Boolean {
                    scaleAccum *= d.scaleFactor
                    if (scaleAccum > 1.18f && gridCols > 2) {
                        scaleAccum = 1f
                        setGridColumns(gridCols - 1)
                    } else if (scaleAccum < 0.84f && gridCols < 4) {
                        scaleAccum = 1f
                        setGridColumns(gridCols + 1)
                    }
                    return true
                }

                override fun onScaleEnd(d: android.view.ScaleGestureDetector) {
                    scaleAccum = 1f
                }
            }
        )
        gridView.addOnItemTouchListener(object : RecyclerView.SimpleOnItemTouchListener() {
            override fun onInterceptTouchEvent(rv: RecyclerView, e: android.view.MotionEvent): Boolean {
                if (e.pointerCount >= 2) {
                    detector.onTouchEvent(e)
                    return detector.isInProgress
                }
                return false
            }

            override fun onTouchEvent(rv: RecyclerView, e: android.view.MotionEvent) {
                detector.onTouchEvent(e)
            }
        })
    }

    private fun showLocalTrashSheet() {
        val items = LocalTrashManager.listItems(this)
        if (items.isEmpty()) {
            PremiumToast.make(this, "Local Recycle Bin is empty", Toast.LENGTH_SHORT).show()
            return
        }
        val totalSz = items.sumOf { it.sizeBytes }
        val opts = mutableListOf<PremiumSheet.OptionItem>()
        opts.add(PremiumSheet.OptionItem("Restore All (${items.size})", "Recover every item back to original folder", "♻️"))
        opts.add(PremiumSheet.OptionItem("Empty Local Trash", "Free ${Media.formatBytes(totalSz)} permanently", "🗑️", isDanger = true))
        for (it in items.take(25)) {
            opts.add(
                PremiumSheet.OptionItem(
                    it.displayName,
                    "${Media.formatBytes(it.sizeBytes)} • ${it.daysRemaining()}d left • Tap to restore",
                    if (it.isDir) "📁" else "📄"
                )
            )
        }
        PremiumSheet.showOptions(this, "Local Recycle Bin", "${items.size} items • ${Media.formatBytes(totalSz)}", "♻️", opts) { idx ->
            when (idx) {
                0 -> {
                    var ok = 0
                    for (it in items) {
                        if (LocalTrashManager.restore(this, it) != null) ok++
                    }
                    UiPolish.hapticConfirm(gridView)
                    PremiumToast.make(this, "Restored $ok item(s)", Toast.LENGTH_SHORT).show()
                    loadEntries()
                }
                1 -> {
                    PremiumSheet.showConfirm(
                        this,
                        "Empty Local Trash?",
                        "Permanently delete all ${items.size} trashed items (${Media.formatBytes(totalSz)})?",
                        "🗑️",
                        getString(R.string.delete),
                        isDanger = true
                    ) {
                        val n = LocalTrashManager.emptyTrash(this)
                        UiPolish.hapticConfirm(gridView)
                        PremiumToast.make(this, "Emptied $n item(s)", Toast.LENGTH_SHORT).show()
                    }
                }
                else -> {
                    val chosen = items.getOrNull(idx - 2) ?: return@showOptions
                    val restored = LocalTrashManager.restore(this, chosen)
                    if (restored != null) {
                        UiPolish.hapticConfirm(gridView)
                        PremiumToast.make(this, "Restored ${restored.name}", Toast.LENGTH_SHORT).show()
                        loadEntries()
                    } else {
                        PremiumToast.make(this, "Could not restore item", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun deleteSelectedFiles() {
        val files = selectedPaths.map { File(it) }.filter { it.exists() }
        if (files.isEmpty()) return
        val opts = listOf(
            PremiumSheet.OptionItem("Move to Local Trash (${files.size})", "Recoverable for 30 days in Local Recycle Bin", "♻️"),
            PremiumSheet.OptionItem("Delete Permanently", "Remove immediately from device", "🗑️", isDanger = true)
        )
        PremiumSheet.showOptions(this, "Remove ${files.size} Local File(s)?", null, "🗑️", opts) { idx ->
            progressView.visibility = View.VISIBLE
            exitSelectMode()
            Thread {
                var count = 0
                for (f in files) {
                    val ok = try {
                        if (idx == 0) LocalTrashManager.moveToTrash(this, f) else f.deleteRecursively()
                    } catch (_: Exception) { false }
                    if (ok) count++
                }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    progressView.visibility = View.GONE
                    UiPolish.hapticConfirm(gridView)
                    val done = if (idx == 0) "Moved $count to Local Trash" else "Deleted $count item(s)"
                    val failed = files.size - count
                    val msg = if (failed > 0) "$done, $failed failed" else done
                    PremiumToast.make(this, msg, Toast.LENGTH_SHORT).show()
                    loadEntries()
                }
            }.start()
        }
    }

    // ------------------------------------------------------------------
    // Open Any Local File In-App
    // ------------------------------------------------------------------

    private fun openEntry(entry: LocalFileScanner.LocalEntry, sourceView: View? = null) {
        if (entry.isDir) {
            currentDir = entry.file
            activeMode = LocalFileScanner.FilterMode.BROWSE
            searchInput.setText("")
            buildQuickFolderTabs()
            loadEntries()
            return
        }

        // Premium file actions: Open / Upload to Cloud / Share (one-tap cloud backup)
        val sizeLabel = try { Media.formatBytes(entry.file.length()) } catch (_: Exception) { "" }
        PremiumSheet.showOptions(
            this,
            entry.name,
            listOf(entry.category.uppercase(), sizeLabel).filter { it.isNotBlank() }.joinToString(" · "),
            when (entry.category) {
                "image" -> "🖼️"
                "video" -> "🎬"
                "audio" -> "🎵"
                "pdf" -> "📄"
                "archive" -> "📦"
                else -> "📎"
            },
            listOf(
                PremiumSheet.OptionItem("Open", "Preview with TeleCloud viewer", "👁️"),
                PremiumSheet.OptionItem("Upload to Cloud", "Send to a TeleCloud folder now", "☁️"),
                PremiumSheet.OptionItem("Share", "System share sheet", "📤"),
                PremiumSheet.OptionItem("Checksum (MD5 / SHA-256)", "Verify file integrity or compare hash", "🔐"),
                PremiumSheet.OptionItem("Select more", "Multi-select then bulk upload", "☑️")
            )
        ) { which ->
            when (which) {
                0 -> openLocalFile(entry, sourceView)
                1 -> uploadSingleToCloud(entry)
                2 -> shareSingleFile(entry)
                3 -> ChecksumHelper.showChecksumSheet(this, entry.file)
                4 -> {
                    selectMode = true
                    selectedPaths.add(entry.path)
                    updateSelectionDock()
                    adapter.notifyDataSetChanged()
                }
            }
        }
    }

    private fun openLocalFile(entry: LocalFileScanner.LocalEntry, sourceView: View? = null) {
        if (SplitApkInstaller.isInstallableBundle(entry.name)) {
            SplitApkInstaller.showInstallSheet(this, entry.file)
            return
        }
        when (entry.category) {
            "image", "video", "audio" -> {
                val mediaSiblings = displayed.filter {
                    !it.isDir && (it.category == "image" || it.category == "video" || it.category == "audio")
                }
                val paths = mediaSiblings.map { it.path }
                val idx = mediaSiblings.indexOfFirst { it.path == entry.path }.coerceAtLeast(0)
                LocalMediaViewerActivity.open(this, paths, idx, sourceView)
            }
            "pdf" -> PdfViewerActivity.open(this, entry.path, entry.name)
            "archive" -> {
                if (entry.ext == "zip") {
                    ZipViewerActivity.open(this, entry.path, entry.name)
                } else {
                    UniversalFileViewerActivity.open(this, entry.path, entry.name)
                }
            }
            else -> UniversalFileViewerActivity.open(this, entry.path, entry.name)
        }
    }

    private fun uploadSingleToCloud(entry: LocalFileScanner.LocalEntry) {
        val f = entry.file
        if (!f.exists() || !f.isFile) {
            PremiumToast.make(this, "File not found", Toast.LENGTH_SHORT).show()
            return
        }
        CloudFolderPicker.show(this, listOf(f)) { _, _ ->
            PremiumToast.make(this, "Queued for upload", Toast.LENGTH_SHORT).show()
        }
    }

    private fun shareSingleFile(entry: LocalFileScanner.LocalEntry) {
        val f = entry.file
        if (!f.exists()) return
        try {
            val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", f)
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = entry.mime.ifBlank { "*/*" }
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }, getString(R.string.share)))
        } catch (_: Exception) {
            PremiumToast.make(this, "Could not share file", Toast.LENGTH_SHORT).show()
        }
    }

    // ------------------------------------------------------------------
    // Grid Adapter
    // ------------------------------------------------------------------

    inner class LocalGridAdapter : RecyclerView.Adapter<LocalGridAdapter.VH>() {

        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val card: MaterialCardView = v.findViewById(R.id.lfCard)
            val iconSlot: View? = v.findViewById(R.id.lfIconSlot)
            val thumbCard: View? = v.findViewById(R.id.lfThumbCard)
            val thumb: ImageView = v.findViewById(R.id.lfThumb)
            val iconBox: View = v.findViewById(R.id.lfIconBox)
            val iconCircle: View = v.findViewById(R.id.lfIconCircle)
            val icon: ImageView = v.findViewById(R.id.lfIcon)
            val playBadge: View = v.findViewById(R.id.lfPlayBadge)
            val selectScrim: View = v.findViewById(R.id.lfSelectScrim)
            val checkWrap: View = v.findViewById(R.id.lfCheckWrap)
            val checkIcon: View = v.findViewById(R.id.lfCheckIcon)
            val extBadge: TextView = v.findViewById(R.id.lfExtBadge)
            val uploadedBadge: View = v.findViewById(R.id.lfUploadedBadge)
            val uploadedIcon: ImageView = v.findViewById(R.id.lfUploadedIcon)
            val name: TextView = v.findViewById(R.id.lfName)
            val meta: TextView = v.findViewById(R.id.lfMeta)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_local_grid, parent, false))

        override fun getItemCount() = displayed.size

        override fun onBindViewHolder(h: VH, position: Int) {
            val item = displayed[position]
            val isSel = selectedPaths.contains(item.path)

            val dp = resources.displayMetrics.density
            val (slotDp, iconDp, textSp) = when (gridCols) {
                2 -> Triple(112, 88, 13.5f)
                3 -> Triple(76, 60, 12.5f)
                else -> Triple(58, 46, 11f)
            }
            val slotPx = (slotDp * dp).toInt()
            val iconPx = (iconDp * dp).toInt()
            h.iconSlot?.layoutParams?.let { lp ->
                if (lp.width != slotPx || lp.height != slotPx) {
                    lp.width = slotPx
                    lp.height = slotPx
                    h.iconSlot.layoutParams = lp
                }
            }
            h.iconCircle.layoutParams?.let { lp ->
                if (lp.width != slotPx || lp.height != slotPx) {
                    lp.width = slotPx
                    lp.height = slotPx
                    h.iconCircle.layoutParams = lp
                }
            }
            h.icon.layoutParams?.let { lp ->
                if (lp.width != iconPx || lp.height != iconPx) {
                    lp.width = iconPx
                    lp.height = iconPx
                    h.icon.layoutParams = lp
                }
            }
            h.name.textSize = textSp
            h.name.text = item.name
            h.name.setTextColor(
                if (ThemeHelper.isLight(this@LocalFilesActivity)) ThemeHelper.TEXT_PRIMARY_LIGHT
                else ContextCompat.getColor(this@LocalFilesActivity, R.color.text_primary_dark)
            )
            // Only icon and name visible: hide size/count metadata & extension pill completely
            h.meta.visibility = View.GONE
            h.extBadge.visibility = View.GONE

            // Borderless launcher-style grid (zero card border / zero grid lines)
            h.selectScrim.visibility = if (isSel) View.VISIBLE else View.GONE
            h.card.strokeWidth = 0
            h.card.strokeColor = Color.TRANSPARENT
            h.card.setCardBackgroundColor(if (isSel) 0x262AABEE else Color.TRANSPARENT)

            if (selectMode && !item.isDir) {
                h.checkWrap.visibility = View.VISIBLE
                h.checkIcon.visibility = if (isSel) View.VISIBLE else View.GONE
                h.checkWrap.backgroundTintList = ColorStateList.valueOf(
                    if (isSel) ContextCompat.getColor(this@LocalFilesActivity, R.color.primary)
                    else Color.parseColor("#88070B12")
                )
            } else {
                h.checkWrap.visibility = View.GONE
            }

            // Uploaded / Uploading Cloud Icon Badge (top-right)
            if (item.isDir) {
                h.uploadedBadge.visibility = View.GONE
            } else {
                when (LocalUploadTracker.statusOf(this@LocalFilesActivity, item.file)) {
                    is LocalUploadTracker.Status.Uploaded -> {
                        h.uploadedBadge.visibility = View.VISIBLE
                        h.uploadedBadge.setBackgroundResource(R.drawable.bg_uploaded_badge)
                        h.uploadedIcon.setImageResource(R.drawable.ic_cloud_done)
                    }
                    is LocalUploadTracker.Status.Uploading,
                    is LocalUploadTracker.Status.Queued -> {
                        h.uploadedBadge.visibility = View.VISIBLE
                        h.uploadedBadge.setBackgroundResource(R.drawable.bg_uploading_badge)
                        h.uploadedIcon.setImageResource(R.drawable.ic_cloud_upload)
                    }
                    else -> {
                        h.uploadedBadge.visibility = View.GONE
                    }
                }
            }

            // Thumbnail or Category Icon
            h.playBadge.visibility = if (item.category == "video") View.VISIBLE else View.GONE
            if (item.category == "image" || item.category == "video") {
                h.thumbCard?.visibility = View.VISIBLE
                h.thumb.visibility = View.VISIBLE
                h.iconBox.visibility = View.GONE
                Glide.with(this@LocalFilesActivity)
                    .load(item.file)
                    .override(260, 260)
                    .centerCrop()
                    .placeholder(R.color.thumb_placeholder)
                    .diskCacheStrategy(DiskCacheStrategy.AUTOMATIC)
                    .dontAnimate()
                    .into(h.thumb)
            } else {
                Glide.with(this@LocalFilesActivity).clear(h.thumb)
                h.thumb.setImageDrawable(null)
                h.thumb.visibility = View.GONE
                h.thumbCard?.visibility = View.GONE
                h.iconBox.visibility = View.VISIBLE

                h.iconCircle.background = null
                h.iconCircle.backgroundTintList = null
                if (item.category == "apk") {
                    val cached = apkIconCache.get(item.path)
                    if (cached != null) {
                        h.icon.imageTintList = null
                        h.icon.setImageDrawable(cached)
                    } else {
                        h.icon.imageTintList = ColorStateList.valueOf(Color.parseColor("#22C55E"))
                        h.icon.setImageResource(R.drawable.ic_attachment)
                        loadApkIconAsync(item.path, h)
                    }
                } else {
                    // Dedicated big borderless premium icon per file type (zero squircle box)
                    val (iconRes, tintHex) = when (item.category) {
                        "folder" -> Pair(R.drawable.ic_folder, "#2AABEE")
                        "audio" -> Pair(R.drawable.ic_audio, "#FFB300")
                        "pdf" -> Pair(R.drawable.ic_doc, "#EF4444")
                        "archive" -> Pair(R.drawable.ic_zip, "#818CF8")
                        "apk" -> Pair(R.drawable.ic_attachment, "#22C55E")
                        "doc" -> when (item.ext) {
                            "txt", "md", "markdown", "log" -> Pair(R.drawable.ic_txt, "#84CC16")
                            "csv", "tsv" -> Pair(R.drawable.ic_sheet, "#26A69A")
                            "xls", "xlsx", "ods" -> Pair(R.drawable.ic_sheet, "#16A34A")
                            "ppt", "pptx", "odp" -> Pair(R.drawable.ic_doc, "#F97316")
                            "html", "htm", "json", "xml" -> Pair(R.drawable.ic_globe, "#38BDF8")
                            "kt", "java", "py", "js", "ts", "css", "sql" -> Pair(R.drawable.ic_code, "#818CF8")
                            else -> Pair(R.drawable.ic_doc, "#38BDF8")
                        }
                        else -> Pair(R.drawable.ic_unknown, "#94A3B8")
                    }
                    h.icon.setImageResource(iconRes)
                    h.icon.imageTintList = ColorStateList.valueOf(Color.parseColor(tintHex))
                }
            }

            UiPolish.attachSpringPress(h.itemView, 0.96f)
            h.itemView.setOnClickListener {
                if (selectMode && !item.isDir) {
                    toggleItemSelection(item)
                } else {
                    openEntry(item, h.itemView)
                }
            }
            h.itemView.setOnLongClickListener {
                if (item.isDir) {
                    showFolderLongPressOptions(item)
                } else {
                    if (!selectMode) {
                        selectMode = true
                        toggleItemSelection(item)
                    } else {
                        toggleItemSelection(item)
                    }
                }
                true
            }
        }

        private fun loadApkIconAsync(apkPath: String, holder: VH) {
            holder.icon.tag = apkPath
            iconExecutor.execute {
                try {
                    val dr = if (SplitApkInstaller.isSplitBundle(apkPath)) {
                        SplitApkInstaller.inspectBundle(this@LocalFilesActivity, File(apkPath))?.icon
                    } else {
                        val pm = packageManager
                        val info = pm.getPackageArchiveInfo(apkPath, 0)
                        info?.applicationInfo?.sourceDir = apkPath
                        info?.applicationInfo?.publicSourceDir = apkPath
                        info?.applicationInfo?.loadIcon(pm)
                    } ?: return@execute
                    apkIconCache.put(apkPath, dr)
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed && holder.icon.tag == apkPath) {
                            holder.icon.imageTintList = null
                            holder.icon.setImageDrawable(dr)
                        }
                    }
                } catch (_: Exception) {}
            }
        }
    }

    private fun invertSelection() {
        val selectable = displayed.filter { !it.isDir }.map { it.path }
        if (selectable.isEmpty()) return
        val next = LinkedHashSet<String>()
        for (p in selectable) {
            if (!selectedPaths.contains(p)) next.add(p)
        }
        selectedPaths.clear()
        selectedPaths.addAll(next)
        if (selectedPaths.isEmpty()) exitSelectMode()
        else {
            updateSelectionDock()
            adapter.notifyDataSetChanged()
        }
    }

    private fun showFolderLongPressOptions(entry: LocalFileScanner.LocalEntry) {
        val opts = listOf(
            PremiumSheet.OptionItem("Open Folder", "Browse inside ${entry.name}", "📂"),
            PremiumSheet.OptionItem("Upload All Files Inside", "Pick a Cloud folder and upload contents", "☁️"),
            PremiumSheet.OptionItem("Zip & Upload Folder", "Auto-compress into ${entry.name}.zip & upload", "📦"),
            PremiumSheet.OptionItem("Delete Folder", "Remove folder & its files from device", "🗑️", isDanger = true)
        )
        PremiumSheet.showOptions(this, entry.name, "${entry.childCount} items", "📁", opts) { which ->
            when (which) {
                0 -> openEntry(entry)
                1 -> {
                    val inside = entry.file.listFiles()?.filter { it.isFile }.orEmpty()
                    if (inside.isEmpty()) {
                        PremiumToast.make(this, "No files directly inside this folder", Toast.LENGTH_SHORT).show()
                    } else {
                        CloudFolderPicker.show(this, inside) { _, _ -> adapter.notifyDataSetChanged() }
                    }
                }
                2 -> {
                    val zipOut = File(cacheDir, "${entry.name}_${System.currentTimeMillis() % 10000}.zip")
                    PremiumToast.make(this, "Zipping ${entry.name}…", Toast.LENGTH_SHORT).show()
                    LocalFileOps.compressToZip(listOf(entry.file), zipOut) { ok, err ->
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            if (ok && zipOut.exists()) {
                                CloudFolderPicker.show(this, listOf(zipOut)) { _, _ -> adapter.notifyDataSetChanged() }
                            } else {
                                PremiumToast.make(this, err ?: "Could not zip folder", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
                3 -> {
                    PremiumSheet.showConfirm(
                        this,
                        "Delete Folder?",
                        "Permanently delete \"${entry.name}\" and everything inside it?",
                        "🗑️",
                        getString(R.string.delete),
                        isDanger = true
                    ) {
                        val ok = try { entry.file.deleteRecursively() } catch (_: Exception) { false }
                        PremiumToast.make(
                            this,
                            if (ok) "Folder deleted" else "Could not delete folder",
                            Toast.LENGTH_SHORT
                        ).show()
                        loadEntries()
                    }
                }
            }
        }
    }
}
