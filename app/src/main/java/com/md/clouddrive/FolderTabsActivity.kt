package com.md.clouddrive

import android.content.ContentValues
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.text.Editable
import android.text.TextWatcher
import android.view.*
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import org.drinkless.tdlib.TdApi
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * Flagship Native Android Gallery UI (v4.5):
 * - Pinch-to-Zoom live grid density (2..5 columns) + quick column switcher
 * - Right-edge Fast Scroller with floating Date Pill Bubble
 * - Favorites tab & Starred badges + Offline-cached green dots + File extension & GIF pills
 * - Date-grouped gallery with tap-date-header multi-select + Monthly Calendar upload-count filter
 * - Live Gallery Stats bar (count, total size, offline count) + Batch Star/Download/Delete
 */
class FolderTabsActivity : AppCompatActivity() {

    companion object {
        const val PAGE = 60
        const val X_CHAT = "chatId"
        const val X_TITLE = "title"
        const val X_CATEGORY = "category"
        const val X_QUERY = "query"
        const val X_FAV_ONLY = "favoritesOnly"
        const val X_GLOBAL_SEARCH = "globalSearch"
        const val X_TRASH_MODE = "trash_mode"
    }

    sealed class GalleryRow {
        data class DateHeader(val label: String, val dayKey: String, val count: Int) : GalleryRow()
        data class AlbumHeader(val albumId: Long, val count: Int, val dateLabel: String) : GalleryRow()
        data class MediaCell(val item: Media.Item, val albumIndex: Int = 0, val albumTotal: Int = 0) : GalleryRow()
        data class SubfolderCell(val subPath: String, val name: String, val fileCount: Int, val totalBytes: Long, val hasChildren: Boolean) : GalleryRow()
    }

    private var chatId = 0L
    private var isSaved = false
    private var title_ = ""
    private var currentTab: Media.Category? = null // null = ALL files
    private var favoritesMode = false
    private var offlineMode = false
    private var largeFilesMode = false
    private var globalSearchMode = false
    private var trashMode = false
    private var miniPlayerBar: View? = null
    private var miniTrackTitle: TextView? = null
    private var miniPlayPauseBtn: ImageButton? = null
    private var miniShuffleBtn: TextView? = null
    private var miniRepeatBtn: TextView? = null
    private val musicListener: (MusicQueueManager.State) -> Unit = { st ->
        miniPlayerBar?.visibility = if (st.active) View.VISIBLE else View.GONE
        miniTrackTitle?.text = "${st.trackTitle} (${st.trackIndex + 1}/${st.queueSize})"
        miniPlayPauseBtn?.setImageResource(if (st.playing) R.drawable.ic_pause else R.drawable.ic_play)
        miniShuffleBtn?.alpha = if (st.shuffle) 1f else 0.4f
        miniRepeatBtn?.text = when (st.repeatMode) {
            MusicQueueManager.REPEAT_ONE -> "🔂"
            MusicQueueManager.REPEAT_ALL -> "🔁"
            else -> "➡️"
        }
    }
    private val itemChatByMsgId = ConcurrentHashMap<Long, Long>()
    private var currentCols = 3
    private var lastPinchAt = 0L

    private lateinit var recycler: RecyclerView
    private lateinit var refreshLayout: SwipeRefreshLayout
    private lateinit var fastScroller: GalleryFastScroller
    private lateinit var adapter: GalleryAdapter
    private lateinit var lm: GridLayoutManager

    private val rawItems = mutableListOf<Media.Item>()
    private val displayRows = mutableListOf<GalleryRow>()
    private val filteredMediaList = mutableListOf<Media.Item>()

    private var cursorMsgId = 0L
    private var loading = false
    private var endReached = false
    private var loadGeneration = 0

    // Sort & Filters
    private var sortMode = 0 // 0 newest, 1 oldest, 2 largest, 3 smallest, 4 name
    private var selectedDayKey: String? = null
    private var activeTagFilter: String? = null
    private var dragSelectActive = false
    private var lastDragSelectPos = -1
    private var activeSubFolder: String? = null
    private var searchQuery: String = ""

    // Live thumbnail cache keyed by TDLib fileId
    private val thumbPathByFileId = ConcurrentHashMap<Int, String>()
    private val requestedThumbs = ConcurrentHashMap.newKeySet<Int>()

    // Multi-selection & in-place album expansion
    private var selectionMode = false
    private val albumSizeMap = HashMap<Long, Int>()
    private val expandedAlbumIds = HashSet<Long>()
    private val selected = HashSet<Long>()

    private lateinit var chipRow: LinearLayout
    private lateinit var galleryStatsBar: TextView
    private lateinit var loadingView: View
    private lateinit var emptyView: TextView
    private lateinit var emptyContainer: View
    private var subfolderBreadcrumbScroll: android.widget.HorizontalScrollView? = null
    private var subfolderBreadcrumbRow: LinearLayout? = null
    private lateinit var folderSub: TextView
    private lateinit var searchBar: View
    private lateinit var searchInput: EditText
    private lateinit var activeDateFilterBar: View
    private lateinit var activeDateFilterText: TextView
    private lateinit var selectionBar: View
    private lateinit var selCountText: TextView

    private val fileListener: (TdApi.File) -> Unit = { f ->
        if (f.local != null && f.local.isDownloadingCompleted && !f.local.path.isNullOrEmpty()) {
            thumbPathByFileId[f.id] = f.local.path
            runOnUiThread { if (!isFinishing && !isDestroyed) refreshVisibleThumb(f.id) }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        setContentView(R.layout.activity_folder_tabs)
        window.statusBarColor = Color.parseColor("#0B121B")
        window.navigationBarColor = Color.parseColor("#070B12")

        chatId = intent.getLongExtra(X_CHAT, 0L)
        isSaved = intent.getBooleanExtra("isSaved", chatId == 0L || Td.isMyChat(chatId))
        title_ = intent.getStringExtra(X_TITLE) ?: getString(R.string.saved_messages)
        favoritesMode = intent.getBooleanExtra(X_FAV_ONLY, false)
        globalSearchMode = intent.getBooleanExtra(X_GLOBAL_SEARCH, false)
        trashMode = intent.getBooleanExtra(X_TRASH_MODE, false)
        miniPlayerBar = findViewById(R.id.miniPlayerBar)
        miniTrackTitle = findViewById(R.id.miniTrackTitle)
        miniPlayPauseBtn = findViewById(R.id.miniPlayPauseBtn)
        miniShuffleBtn = findViewById(R.id.miniShuffleBtn)
        miniRepeatBtn = findViewById(R.id.miniRepeatBtn)
        findViewById<View>(R.id.miniPrevBtn)?.setOnClickListener { MusicQueueManager.prev() }
        miniPlayPauseBtn?.setOnClickListener { MusicQueueManager.togglePlayPause() }
        findViewById<View>(R.id.miniNextBtn)?.setOnClickListener { MusicQueueManager.next() }
        miniShuffleBtn?.setOnClickListener { MusicQueueManager.toggleShuffle() }
        miniRepeatBtn?.setOnClickListener { MusicQueueManager.cycleRepeat() }
        findViewById<View>(R.id.miniCloseBtn)?.setOnClickListener { MusicQueueManager.stop() }
        MusicQueueManager.addListener(musicListener)
        currentTab = if (favoritesMode) null else try {
            Media.Category.valueOf(intent.getStringExtra(X_CATEGORY) ?: "")
        } catch (_: Exception) { null }
        sortMode = Prefs.sortOrder(this)
        currentCols = Prefs.grid(this).coerceIn(2, 5)

        val initialQuery = intent.getStringExtra(X_QUERY)?.trim() ?: ""

        findViewById<TextView>(R.id.folderTitle).text = title_
        folderSub = findViewById(R.id.folderSub)
        chipRow = findViewById(R.id.chipRow)
        galleryStatsBar = findViewById(R.id.galleryStatsBar)
        loadingView = findViewById(R.id.loadingView)
        emptyView = findViewById(R.id.emptyView)
        emptyContainer = findViewById(R.id.emptyContainer)
        subfolderBreadcrumbScroll = findViewById(R.id.subfolderBreadcrumbScroll)
        subfolderBreadcrumbRow = findViewById(R.id.subfolderBreadcrumbRow)
        findViewById<View>(R.id.emptyUploadBtn)?.setOnClickListener {
            it.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
            pickFiles()
        }
        findViewById<View>(R.id.emptyNewSubBtn)?.setOnClickListener {
            it.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
            promptCreateSubfolder()
        }
        searchBar = findViewById(R.id.searchBar)
        searchInput = findViewById(R.id.searchInput)
        activeDateFilterBar = findViewById(R.id.activeDateFilterBar)
        activeDateFilterText = findViewById(R.id.activeDateFilterText)
        selectionBar = findViewById(R.id.selectionBar)
        selCountText = findViewById(R.id.selCountText)
        refreshLayout = findViewById(R.id.galleryRefresh)
        recycler = findViewById(R.id.mediaRecycler)
        fastScroller = findViewById(R.id.fastScroller)

        findViewById<ImageButton>(R.id.backBtn).setOnClickListener {
            if (selectionMode) exitSelection() else finish()
        }
        findViewById<ImageButton>(R.id.uploadHereBtn).setOnClickListener { pickFiles() }
        findViewById<ImageButton>(R.id.columnsBtn)?.setImageResource(
            when (currentCols) {
                2 -> R.drawable.ic_grid_2
                3 -> R.drawable.ic_grid_3
                else -> R.drawable.ic_grid_4
            }
        )
        findViewById<ImageButton>(R.id.columnsBtn).setOnClickListener {
            val next = if (currentCols >= 5) 2 else currentCols + 1
            applyGridColumns(next)
        }
        findViewById<ImageButton>(R.id.sortBtn).setOnClickListener { showSortDialog() }
        findViewById<ImageButton>(R.id.calendarBtn).setOnClickListener { showCalendarDialog() }
        findViewById<ImageButton>(R.id.searchBtn).setOnClickListener { toggleSearch() }
        findViewById<ImageButton>(R.id.searchClearBtn).setOnClickListener {
            searchInput.setText("")
            searchBar.visibility = View.GONE
            searchQuery = ""
            rebuildDisplay()
        }
        findViewById<View>(R.id.clearDateFilterBtn).setOnClickListener {
            selectedDayKey = null
            activeDateFilterBar.visibility = View.GONE
            rebuildDisplay()
        }

        // Multi-select bar buttons
        findViewById<View>(R.id.selAllBtn).setOnClickListener {
            if (selected.size == filteredMediaList.size) selected.clear()
            else filteredMediaList.forEach { selected.add(it.messageId) }
            if (selected.isEmpty()) exitSelection() else updateSelectionUi()
            adapter.notifyDataSetChanged()
        }
        findViewById<View>(R.id.selFavBtn).setOnClickListener { batchToggleFavoriteSelected() }
        findViewById<View>(R.id.selForwardBtn).setOnClickListener { batchForwardSelected() }
        findViewById<View>(R.id.selDownloadBtn).setOnClickListener { batchDownloadSelected() }
        findViewById<View>(R.id.selDeleteBtn).setOnClickListener { batchDeleteSelected() }
        findViewById<View>(R.id.selCloseBtn).setOnClickListener { exitSelection() }
        findViewById<View>(R.id.selComparePill)?.setOnClickListener {
            val chosen = filteredMediaList.filter { selected.contains(it.messageId) && (it.isPhoto || it.isImageDocument) }
            if (chosen.size == 2) {
                val a = chosen[0]
                val b = chosen[1]
                exitSelection()
                PhotoCompareActivity.open(this, if (a.chatId != 0L) a.chatId else chatId, a.messageId, if (b.chatId != 0L) b.chatId else chatId, b.messageId)
            }
        }
        findViewById<View>(R.id.selCollagePill)?.setOnClickListener {
            val chosen = filteredMediaList.filter { selected.contains(it.messageId) && (it.isPhoto || it.isImageDocument) }
            if (chosen.size in 2..4) {
                val idsArr = chosen.map { it.messageId }.toLongArray()
                exitSelection()
                PhotoCollageActivity.open(this, chatId, idsArr)
            }
        }

        if (initialQuery.isNotEmpty()) {
            searchQuery = initialQuery
            searchBar.visibility = View.VISIBLE
        }

        buildChips()

        adapter = GalleryAdapter()
        lm = buildLayoutManager(currentCols)
        recycler.layoutManager = lm
        recycler.adapter = adapter
        recycler.setHasFixedSize(true)
        recycler.setItemViewCacheSize(24)
        recycler.recycledViewPool.setMaxRecycledViews(1, 32) // MediaCell pool
        recycler.itemAnimator = null // smoother fling while loading thumbs
        recycler.addItemDecoration(GridSpacing(2))
        // Google-Photos-style Drag-to-Multi-Select when in selection mode (v28.0)
        recycler.addOnItemTouchListener(object : RecyclerView.SimpleOnItemTouchListener() {
            override fun onInterceptTouchEvent(rv: RecyclerView, e: android.view.MotionEvent): Boolean {
                if (!selectionMode) {
                    dragSelectActive = false
                    return false
                }
                when (e.actionMasked) {
                    android.view.MotionEvent.ACTION_MOVE -> {
                        if (e.pointerCount == 1 && dragSelectActive) return true
                    }
                    android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                        dragSelectActive = false
                        lastDragSelectPos = -1
                    }
                }
                return false
            }
            override fun onTouchEvent(rv: RecyclerView, e: android.view.MotionEvent) {
                if (!selectionMode) return
                when (e.actionMasked) {
                    android.view.MotionEvent.ACTION_MOVE -> {
                        val child = rv.findChildViewUnder(e.x, e.y) ?: return
                        val pos = rv.getChildAdapterPosition(child)
                        if (pos != RecyclerView.NO_POSITION && pos != lastDragSelectPos && pos in displayRows.indices) {
                            lastDragSelectPos = pos
                            val row = displayRows[pos]
                            if (row is GalleryRow.MediaCell) {
                                if (selected.add(row.item.messageId)) {
                                    adapter.notifyItemChanged(pos)
                                    updateSelectionUi()
                                }
                            }
                        }
                    }
                    android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                        dragSelectActive = false
                        lastDragSelectPos = -1
                    }
                }
            }
        })

        if (initialQuery.isNotEmpty()) {
            searchInput.setText(initialQuery)
        }
        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                searchQuery = s?.toString()?.trim() ?: ""
                rebuildDisplay()
            }
        })

        // Pinch-to-Zoom live column density (Google Photos style)
        val pinchDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val now = System.currentTimeMillis()
                if (now - lastPinchAt < 320L) return true
                val f = detector.scaleFactor
                if (f > 1.16f && currentCols > 2) {
                    lastPinchAt = now
                    applyGridColumns(currentCols - 1)
                    return true
                } else if (f < 0.86f && currentCols < 5) {
                    lastPinchAt = now
                    applyGridColumns(currentCols + 1)
                    return true
                }
                return false
            }
        })
        recycler.setOnTouchListener { _, ev ->
            if (ev.pointerCount >= 2) pinchDetector.onTouchEvent(ev)
            false
        }

        val scrollTopPill = findViewById<View>(R.id.ftScrollTopPill)
        UiPolish.attachSpringPress(scrollTopPill, 0.94f)
        scrollTopPill.setOnClickListener { recycler.smoothScrollToPosition(0) }

        recycler.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(rv: RecyclerView, newState: Int) {
                // Pause Glide decode during fling for 60fps scroll (Google Photos pattern)
                if (newState == RecyclerView.SCROLL_STATE_SETTLING || newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                    if (newState == RecyclerView.SCROLL_STATE_SETTLING) {
                        Glide.with(this@FolderTabsActivity).pauseRequests()
                    }
                } else {
                    Glide.with(this@FolderTabsActivity).resumeRequests()
                }
                if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                    Glide.with(this@FolderTabsActivity).resumeRequests()
                }
            }
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                val first = lm.findFirstVisibleItemPosition()
                scrollTopPill.visibility = if (first >= 15 && selected.isEmpty()) View.VISIBLE else View.GONE
                if (dy <= 0 || loading || endReached) return
                val visible = lm.childCount
                val total = lm.itemCount
                // Prefetch earlier for smoother lazy load
                if (first + visible + 28 >= total) loadMore()
            }
        })

        // Fast scroller with floating date bubble
        fastScroller.attach(recycler) { pos ->
            val row = displayRows.getOrNull(pos) ?: return@attach null
            when (row) {
                is GalleryRow.DateHeader -> row.label
                is GalleryRow.AlbumHeader -> row.dateLabel
                is GalleryRow.MediaCell -> Media.formatDate(row.item.date)
                is GalleryRow.SubfolderCell -> row.name
            }
        }

        refreshLayout.setColorSchemeColors(
            ThemeHelper.accentColor(this),
            ContextCompat.getColor(this, R.color.accent)
        )
        refreshLayout.setProgressBackgroundColorSchemeColor(if (ThemeHelper.isLight(this)) ThemeHelper.SURFACE_LIGHT else Color.parseColor("#182330"))
        refreshLayout.setOnRefreshListener { resetAndLoad() }

        Td.init(applicationContext)
        Td.addFileListener(fileListener)

        resetAndLoad()
    }

    override fun onResume() {
        super.onResume()
        SecurityHelper.applyScreenSecurity(this)
        if (displayRows.isNotEmpty()) {
            if (favoritesMode) rebuildDisplay() else adapter.notifyDataSetChanged()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        MusicQueueManager.removeListener(musicListener)
        Td.removeFileListener(fileListener)
        if (chatId != 0L) Td.closeChat(chatId)
    }

    private fun buildLayoutManager(cols: Int): GridLayoutManager {
        return GridLayoutManager(this, cols).apply {
            spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int): Int {
                    val row = displayRows.getOrNull(position)
                    return if (row is GalleryRow.DateHeader || row is GalleryRow.AlbumHeader) cols else 1
                }
            }
        }
    }

    private fun applyGridColumns(cols: Int) {
        val clamped = cols.coerceIn(2, 5)
        if (clamped == currentCols) return
        val firstVisible = lm.findFirstVisibleItemPosition().coerceAtLeast(0)
        currentCols = clamped
        Prefs.setGrid(this, clamped)
        lm = buildLayoutManager(clamped)
        recycler.layoutManager = lm
        findViewById<ImageButton>(R.id.columnsBtn)?.setImageResource(
            when (currentCols) {
                2 -> R.drawable.ic_grid_2
                3 -> R.drawable.ic_grid_3
                else -> R.drawable.ic_grid_4
            }
        )
        adapter.notifyDataSetChanged()
        recycler.scrollToPosition(firstVisible)
        if (Prefs.haptics(this)) {
            try { recycler.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY) } catch (_: Exception) {}
        }
        PremiumToast.make(this, getString(R.string.pinch_cols_toast, clamped), Toast.LENGTH_SHORT).show()
    }

    // ------------------------------------------------------------------
    // Chips (All, ★ Favorites, Photos, Videos, Docs, Audio, Archives)
    // ------------------------------------------------------------------

    private fun chipLabel(cat: Media.Category?): String = when (cat) {
        null -> getString(R.string.tab_all)
        else -> getString(cat.title())
    }

    private fun buildChips() {
        chipRow.removeAllViews()
        // 1. All chip
        addChip(getString(R.string.tab_all), !favoritesMode && !offlineMode && !largeFilesMode && currentTab == null && activeSubFolder == null) {
            if (!favoritesMode && !offlineMode && !largeFilesMode && currentTab == null && activeSubFolder == null) return@addChip
            favoritesMode = false; offlineMode = false; largeFilesMode = false; currentTab = null; activeSubFolder = null
            buildChips()
            resetAndLoad()
        }
        // 2. ★ Favorites chip
        addChip("★ " + getString(R.string.cat_favorites), favoritesMode) {
            if (favoritesMode) return@addChip
            favoritesMode = true; offlineMode = false; largeFilesMode = false
            val needReload = currentTab != null
            currentTab = null
            buildChips()
            if (needReload || rawItems.isEmpty()) resetAndLoad() else rebuildDisplay()
        }
        // 3. Offline chip
        addChip(getString(R.string.cat_offline), offlineMode) {
            if (offlineMode) return@addChip
            offlineMode = true; favoritesMode = false; largeFilesMode = false
            val needReload = currentTab != null
            currentTab = null
            buildChips()
            if (needReload || rawItems.isEmpty()) resetAndLoad() else rebuildDisplay()
        }
        // 4. Large Files (> 50 MB) chip
        addChip(getString(R.string.cat_large_files), largeFilesMode) {
            if (largeFilesMode) return@addChip
            largeFilesMode = true; favoritesMode = false; offlineMode = false
            val needReload = currentTab != null
            currentTab = null
            buildChips()
            if (needReload || rawItems.isEmpty()) resetAndLoad() else rebuildDisplay()
        }
        // 5. Category chips
        val tabs = listOf(
            Media.Category.PHOTOS, Media.Category.VIDEOS,
            Media.Category.DOCS, Media.Category.AUDIO, Media.Category.ARCHIVE
        )
        for (t in tabs) {
            addChip(chipLabel(t), !favoritesMode && !offlineMode && !largeFilesMode && activeSubFolder == null && currentTab == t) {
                if (!favoritesMode && !offlineMode && !largeFilesMode && activeSubFolder == null && currentTab == t) return@addChip
                favoritesMode = false; offlineMode = false; largeFilesMode = false; activeSubFolder = null; currentTab = t
                buildChips()
                resetAndLoad()
            }
        }
        // 6. Nested Cloud Sub-Folders (v35.6): [dir:/Parent/Child] auto-discovered from Telegram captions!
        if (!globalSearchMode && !trashMode) {
            val allSubs = CloudSubfolderHelper.discoverAllSubfolders(this, chatId, rawItems)
            if (!activeSubFolder.isNullOrBlank()) {
                val parent = CloudSubfolderHelper.parentPath(activeSubFolder)
                val upLabel = if (parent == null) "⬅️ Root" else "⬅️ ${CloudSubfolderHelper.leafName(parent)}"
                addChip(upLabel, false) {
                    activeSubFolder = parent
                    buildChips()
                    rebuildDisplay()
                }
                addChip("📂 /$activeSubFolder", true) {
                    // Stay here; tap Back chip to go up
                }
            }
            val childSubs = CloudSubfolderHelper.directChildren(allSubs, activeSubFolder)
            for (subPath in childSubs) {
                val leaf = CloudSubfolderHelper.leafName(subPath)
                val chip = addChip("📁 $leaf", false) {
                    activeSubFolder = subPath
                    favoritesMode = false; offlineMode = false; largeFilesMode = false; currentTab = null
                    buildChips()
                    rebuildDisplay()
                }
                chip.setOnLongClickListener {
                    PremiumSheet.showConfirm(
                        this,
                        "Remove Subfolder \"$subPath\"?",
                        "Files stay safe in Telegram. Only the saved subfolder entry will be removed.",
                        "📁",
                        "Remove",
                        isDanger = true
                    ) {
                        Prefs.removeSubFolder(this, chatId, subPath)
                        if (activeSubFolder.equals(subPath, ignoreCase = true)) activeSubFolder = CloudSubfolderHelper.parentPath(subPath)
                        buildChips()
                        rebuildDisplay()
                    }
                    true
                }
            }
            val addLabel = if (activeSubFolder.isNullOrBlank()) "+ Subfolder" else "+ Inside ${CloudSubfolderHelper.leafName(activeSubFolder!!)}"
            addChip(addLabel, false) {
                val hintParent = activeSubFolder?.let { "Inside /$it • " } ?: ""
                PremiumSheet.showInput(
                    this,
                    "New Cloud Subfolder",
                    "${hintParent}Creates a nested virtual subfolder synced via Telegram caption [dir:/...].",
                    "e.g. Trips or 2027/CoxsBazar",
                    "",
                    getString(R.string.create)
                ) { nm ->
                    val fullPath = CloudSubfolderHelper.childPath(activeSubFolder, nm)
                    if (fullPath.isNotEmpty()) {
                        Prefs.addSubFolder(this, chatId, fullPath)
                        activeSubFolder = fullPath
                        buildChips()
                        rebuildDisplay()
                    }
                }
            }
        }
    }

    private fun addChip(label: String, active: Boolean, onClick: () -> Unit): TextView {
        val light = ThemeHelper.isLight(this)
        val accent = ThemeHelper.accentColor(this)
        val dp = resources.displayMetrics.density
        val chip = TextView(this).apply {
            text = label
            setPadding(28, 12, 28, 12)
            textSize = 12.5f
            typeface = Typeface.DEFAULT_BOLD
            setSingleLine()
            background = when {
                active -> ThemeHelper.roundedRect(accent, 18f * dp)
                light -> ThemeHelper.roundedRect(ThemeHelper.SURFACE_TONAL_LIGHT, 18f * dp, ThemeHelper.BORDER_LIGHT, (1f * dp).toInt())
                else -> ContextCompat.getDrawable(this@FolderTabsActivity, R.drawable.bg_chip)
            }
            setTextColor(
                when {
                    active -> Color.WHITE
                    light -> ThemeHelper.TEXT_PRIMARY_LIGHT
                    else -> 0xCCFFFFFF.toInt()
                }
            )
            setOnClickListener { onClick() }
        }
        chipRow.addView(chip)
        (chip.layoutParams as LinearLayout.LayoutParams).marginEnd = 10
        return chip
    }

    private fun toggleSearch() {
        if (searchBar.visibility == View.VISIBLE) {
            searchBar.visibility = View.GONE
            searchInput.setText("")
            searchQuery = ""
            rebuildDisplay()
        } else {
            searchBar.visibility = View.VISIBLE
            searchInput.requestFocus()
        }
    }

    private fun showSortDialog() {
        val opts = arrayOf(
            getString(R.string.sort_newest),
            getString(R.string.sort_oldest),
            getString(R.string.sort_largest),
            getString(R.string.sort_smallest),
            getString(R.string.sort_name)
        )
        PremiumSheet.showSingleChoice(
            this,
            getString(R.string.sort_by),
            "Choose how items are ordered",
            opts.toList(),
            sortMode
        ) { which ->
            sortMode = which
            Prefs.setSortOrder(this, which)
            rebuildDisplay()
        }
    }

    private fun showCalendarDialog() {
        val counts = HashMap<String, Int>()
        for (it in rawItems) {
            val key = it.dayKey()
            counts[key] = (counts[key] ?: 0) + 1
        }
        CalendarFilterDialog.show(this, counts, selectedDayKey) { chosenKey ->
            selectedDayKey = chosenKey
            if (chosenKey != null) {
                val cnt = counts[chosenKey] ?: 0
                activeDateFilterBar.visibility = View.VISIBLE
                activeDateFilterText.text = "$chosenKey  •  $cnt files"
            } else {
                activeDateFilterBar.visibility = View.GONE
            }
            rebuildDisplay()
        }
    }

    // ------------------------------------------------------------------
    // Data Loading
    // ------------------------------------------------------------------

    private fun resetAndLoad() {
        loadGeneration++
        rawItems.clear()
        displayRows.clear()
        filteredMediaList.clear()
        adapter.notifyDataSetChanged()
        cursorMsgId = 0L
        endReached = false
        loading = false
        loadingView.visibility = View.VISIBLE
        emptyContainer.visibility = View.GONE
        emptyView.visibility = View.GONE
        loadMore()
    }

    private fun tdFilter(): TdApi.SearchMessagesFilter? = when (currentTab) {
        null -> null
        Media.Category.ALL_MEDIA -> TdApi.SearchMessagesFilterPhotoAndVideo()
        Media.Category.PHOTOS -> TdApi.SearchMessagesFilterPhoto()
        Media.Category.VIDEOS -> TdApi.SearchMessagesFilterVideo()
        Media.Category.AUDIO -> TdApi.SearchMessagesFilterAudio()
        Media.Category.ARCHIVE, Media.Category.DOCS -> TdApi.SearchMessagesFilterDocument()
    }

    private fun itemMatchesTab(item: Media.Item): Boolean = when (currentTab) {
        null -> true
        Media.Category.ARCHIVE -> item.isArchive
        Media.Category.DOCS -> item.isDocument && !item.isArchive
        else -> true
    }

    private fun loadMore() {
        if (loading || endReached) return
        loading = true
        val gen = loadGeneration
        if (rawItems.isEmpty()) loadingView.visibility = View.VISIBLE

        Thread {
            var targetChat = chatId
            if (targetChat == 0L || isSaved) {
                val saved = Td.ensureSavedMessagesChat()
                if (saved != 0L) {
                    targetChat = saved
                    chatId = saved
                }
            } else {
                Td.ensureReady(15)
            }

            if (targetChat == 0L) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (gen != loadGeneration) return@runOnUiThread
                    loading = false
                    refreshLayout.isRefreshing = false
                    loadingView.visibility = View.GONE
                    emptyContainer.visibility = View.VISIBLE
                    emptyView.visibility = View.VISIBLE
                    emptyView.text = getString(R.string.err_td)
                }
                return@Thread
            }

            if (globalSearchMode) {
                val locked = Prefs.lockedFolderIds(this)
                val allChats = LinkedHashSet<Long>()
                if (!locked.contains(targetChat)) allChats.add(targetChat)
                Prefs.folders(this).filter { !locked.contains(it.chatId) }.forEach { allChats.add(it.chatId) }
                val collected = mutableListOf<Media.Item>()
                for (cid in allChats) {
                    try {
                        val req = TdApi.SearchChatMessages().apply {
                            this.chatId = cid
                            this.query = searchQuery
                            this.fromMessageId = 0L
                            this.offset = 0
                            this.limit = 50
                            this.filter = TdApi.SearchMessagesFilterEmpty()
                        }
                        val res = Td.cast<TdApi.FoundChatMessages>(Td.sendSync(req, 15))
                        res?.messages?.forEach { m ->
                            Media.Item.fromMessage(m)?.let { it ->
                                itemChatByMsgId[it.messageId] = cid
                                collected.add(it)
                            }
                        }
                    } catch (_: Exception) {}
                }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (gen != loadGeneration) return@runOnUiThread
                    loading = false
                    endReached = true
                    refreshLayout.isRefreshing = false
                    loadingView.visibility = View.GONE
                    rawItems.addAll(collected)
                    buildChips()
                    val snap = ArrayList(rawItems)
                    Thread { CloudIndexCache.saveChannelItems(this@FolderTabsActivity, if (isSaved) 0L else chatId, snap) }.start()
                    rebuildDisplay()
                }
                return@Thread
            }
            if (cursorMsgId == 0L) {
                Td.openChat(targetChat)
            }

            val filter = tdFilter()
            val newlyCollected = mutableListOf<Media.Item>()
            var curFrom = cursorMsgId
            var reachedEnd = false

            if (filter == null) {
                var emptyStreak = 0
                var pages = 0
                while (newlyCollected.size < PAGE && pages < 12) {
                    pages++
                    val req = TdApi.GetChatHistory().apply {
                        this.chatId = targetChat
                        this.fromMessageId = curFrom
                        this.offset = 0
                        this.limit = 100
                        this.onlyLocal = false
                    }
                    val res = Td.cast<TdApi.Messages>(Td.sendSync(req, 45))
                    val msgs = res?.messages
                    if (msgs == null || msgs.isEmpty()) {
                        emptyStreak++
                        if (emptyStreak >= 2) {
                            reachedEnd = true
                            break
                        }
                        try { Thread.sleep(350) } catch (_: InterruptedException) {}
                        continue
                    }
                    emptyStreak = 0
                    for (m in msgs) {
                        Media.Item.fromMessage(m)?.let { newlyCollected.add(it) }
                    }
                    val lastId = msgs.last().id
                    if (lastId == curFrom) {
                        reachedEnd = true
                        break
                    }
                    curFrom = lastId
                }
            } else {
                var pages = 0
                while (newlyCollected.size < PAGE && pages < 10) {
                    pages++
                    val req = TdApi.SearchChatMessages().apply {
                        this.chatId = targetChat
                        this.query = ""
                        this.fromMessageId = curFrom
                        this.offset = 0
                        this.limit = 80
                        this.filter = filter
                    }
                    val res = Td.cast<TdApi.FoundChatMessages>(Td.sendSync(req, 45))
                    if (res == null || res.messages.isEmpty()) {
                        reachedEnd = true
                        break
                    }
                    for (m in res.messages) {
                        val it = Media.Item.fromMessage(m) ?: continue
                        if (itemMatchesTab(it)) newlyCollected.add(it)
                    }
                    val nextId = res.nextFromMessageId
                    if (nextId == 0L || nextId == curFrom) {
                        reachedEnd = true
                        break
                    }
                    curFrom = nextId
                }
            }

            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (gen != loadGeneration) return@runOnUiThread
                loading = false
                refreshLayout.isRefreshing = false
                loadingView.visibility = View.GONE
                cursorMsgId = curFrom
                if (reachedEnd) endReached = true

                val seen = rawItems.map { it.messageId }.toHashSet()
                for (it in newlyCollected) {
                    if (seen.add(it.messageId)) rawItems.add(it)
                }
                rebuildDisplay()
            }
        }.start()
    }

    private fun rebuildDisplay() {
        if (!::adapter.isInitialized) return
        val q = searchQuery.lowercase()
        val favIds = if (favoritesMode) Prefs.favoriteIdsForChat(this, chatId) else emptySet()

        var list = rawItems.filter { item ->
            val favOk = !favoritesMode || favIds.contains(item.messageId)
            val offOk = !offlineMode || item.isCachedLocally()
            val largeOk = !largeFilesMode || item.sizeBytes() >= 50L * 1024L * 1024L
            val dayOk = selectedDayKey == null || item.dayKey() == selectedDayKey
            val tagOk = activeTagFilter.isNullOrBlank() || item.caption.contains(activeTagFilter!!, ignoreCase = true)
            val subOk = CloudSubfolderHelper.matchesFolder(item, activeSubFolder, includeDescendants = true)
            val qOk = q.isEmpty() ||
                item.fileName().lowercase().contains(q) ||
                item.caption.lowercase().contains(q) ||
                item.fileExtension().lowercase().contains(q) ||
                Media.formatDate(item.date).lowercase().contains(q)
            favOk && offOk && largeOk && dayOk && tagOk && subOk && qOk
        }

        list = when (sortMode) {
            1 -> list.sortedBy { it.date }
            2 -> list.sortedByDescending { it.sizeBytes() }
            3 -> list.sortedBy { it.sizeBytes() }
            4 -> list.sortedBy { it.fileName().lowercase() }
            else -> list.sortedByDescending { it.date }
        }

        filteredMediaList.clear()
        filteredMediaList.addAll(list) // full list so viewer can swipe every media in an album
        rebuildAlbumSizeMap(list)

        // Group members by albumId so collapsed albums show 1 tile with count badge,
        // and clicking expands the full album right in-place inside Cloud Gallery.
        val albumMembersMap = LinkedHashMap<Long, MutableList<Media.Item>>()
        for (it in list) {
            if (it.albumId != 0L) {
                albumMembersMap.getOrPut(it.albumId) { mutableListOf() }.add(it)
            }
        }

        fun appendDisplayItem(it: Media.Item) {
            val aid = it.albumId
            val members = if (aid != 0L) albumMembersMap[aid] else null
            if (aid != 0L && members != null && members.size > 1 && expandedAlbumIds.contains(aid)) {
                displayRows.add(GalleryRow.AlbumHeader(aid, members.size, Media.formatDate(it.date)))
                members.forEachIndexed { idx, member ->
                    displayRows.add(GalleryRow.MediaCell(member, idx + 1, members.size))
                }
            } else {
                displayRows.add(GalleryRow.MediaCell(it))
            }
        }

        fun collapseAlbums(src: List<Media.Item>): List<Media.Item> {
            val out = ArrayList<Media.Item>(src.size)
            val seenAlbum = HashSet<Long>()
            for (it in src) {
                if (it.albumId != 0L) {
                    if (!seenAlbum.add(it.albumId)) continue
                }
                out.add(it)
            }
            return out
        }
        val displayList = collapseAlbums(list)

        displayRows.clear()
        // Visual 3-column Subfolder Cards (v36.0) shown above files when browsing normally
        if (!globalSearchMode && !trashMode && !favoritesMode && !offlineMode && !largeFilesMode &&
            currentTab == null && searchQuery.isEmpty() && selectedDayKey == null && activeTagFilter.isNullOrBlank()) {
            val allSubs = CloudSubfolderHelper.discoverAllSubfolders(this, chatId, rawItems)
            val directKids = CloudSubfolderHelper.directChildren(allSubs, activeSubFolder)
            for (subPath in directKids) {
                val (cnt, bytes) = CloudSubfolderHelper.statsForSubfolder(rawItems, subPath)
                val hasKids = CloudSubfolderHelper.directChildren(allSubs, subPath).isNotEmpty()
                displayRows.add(
                    GalleryRow.SubfolderCell(
                        subPath = subPath,
                        name = CloudSubfolderHelper.leafName(subPath),
                        fileCount = cnt,
                        totalBytes = bytes,
                        hasChildren = hasKids
                    )
                )
            }
        }
        renderSubfolderBreadcrumb()
        // Telegram-style gallery: same-day uploads sit together under one date
        // header, in any sort order (headers appear where the day changes, so the
        // active sort is never re-ordered). Toggle lives in Settings > Gallery
        // ("Show dates").
        val groupByDate = Prefs.showDates(this)
        if (groupByDate && displayList.isNotEmpty()) {
            var lastKey: String? = null
            for (it in displayList) {
                val dayKey = it.dayKey()
                if (dayKey != lastKey) {
                    lastKey = dayKey
                    // Header count = real items that day (including hidden album members)
                    val realCount = list.count { m -> m.dayKey() == dayKey }
                    val label = Media.formatDateHeader(this, it.date)
                    displayRows.add(GalleryRow.DateHeader(label, dayKey, realCount))
                }
                appendDisplayItem(it)
            }
        } else {
            for (it in displayList) {
                appendDisplayItem(it)
            }
        }

        adapter.notifyDataSetChanged()
        folderSub.text = if (!activeSubFolder.isNullOrBlank()) {
            "📂 /$activeSubFolder · " + getString(R.string.items_count, filteredMediaList.size)
        } else {
            getString(R.string.items_count, filteredMediaList.size)
        }
        renderMemoriesStrip()
        renderSmartTagChips()

        // Update Gallery Stats Bar (count • total size • offline count)
        if (filteredMediaList.isNotEmpty()) {
            val totalSize = filteredMediaList.sumOf { it.sizeBytes() }
            val offlineCnt = filteredMediaList.count { it.isCachedLocally() }
            galleryStatsBar.visibility = View.VISIBLE
            galleryStatsBar.text = getString(
                R.string.gallery_stats_fmt,
                filteredMediaList.size,
                Media.formatBytes(totalSize),
                offlineCnt
            )
        } else {
            galleryStatsBar.visibility = View.GONE
        }

        val showEmpty = displayRows.isEmpty() && !loading
        emptyContainer.visibility = if (showEmpty) View.VISIBLE else View.GONE
        emptyView.visibility = if (showEmpty) View.VISIBLE else View.GONE
        emptyView.text = if (searchQuery.isNotEmpty() || selectedDayKey != null || favoritesMode) {
            getString(R.string.empty_search)
        } else if (!activeSubFolder.isNullOrBlank()) {
            "Subfolder /$activeSubFolder is empty"
        } else {
            getString(R.string.empty_folder)
        }
        findViewById<View>(R.id.emptyActionRow)?.visibility =
            if (!globalSearchMode && !trashMode && searchQuery.isEmpty()) View.VISIBLE else View.GONE
    }

    // ------------------------------------------------------------------
    // Thumbnails
    // ------------------------------------------------------------------

    private fun resolveThumbPath(item: Media.Item): String? {
        val file = item.thumbFile() ?: return null
        thumbPathByFileId[file.id]?.let { return it }
        if (file.local != null && file.local.isDownloadingCompleted && !file.local.path.isNullOrEmpty()) {
            thumbPathByFileId[file.id] = file.local.path
            return file.local.path
        }
        if (requestedThumbs.add(file.id)) {
            val dl = TdApi.DownloadFile().apply {
                fileId = file.id
                priority = 8
                offset = 0
                limit = 0
                synchronous = false
            }
            Td.send(dl) { obj ->
                val f = obj as? TdApi.File
                if (f != null && f.local != null && f.local.isDownloadingCompleted && !f.local.path.isNullOrEmpty()) {
                    thumbPathByFileId[f.id] = f.local.path
                    refreshVisibleThumb(f.id)
                }
            }
        }
        return null
    }

    private fun refreshVisibleThumb(fileId: Int) {
        for (i in 0 until recycler.childCount) {
            val pos = recycler.getChildAdapterPosition(recycler.getChildAt(i))
            if (pos in displayRows.indices) {
                val row = displayRows[pos]
                if (row is GalleryRow.MediaCell && row.item.thumbFile()?.id == fileId) {
                    adapter.notifyItemChanged(pos)
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // Batch Actions & Upload
    // ------------------------------------------------------------------

    private fun pickFiles() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        @Suppress("DEPRECATION")
        startActivityForResult(Intent.createChooser(intent, getString(R.string.pick_media)), 3001)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 3001 && resultCode == RESULT_OK) {
            val uris = data?.clipData?.let { cd -> (0 until cd.itemCount).map { cd.getItemAt(it).uri } }
                ?: listOfNotNull(data?.data)
            if (uris.isNotEmpty()) {
                val subTag = CloudSubfolderHelper.buildDirTag(activeSubFolder)
                UploadActivity.start(this, ArrayList(uris), if (isSaved) 0L else chatId, defaultCaption = subTag)
            }
        }
    }

    private fun batchToggleFavoriteSelected() {
        val targets = filteredMediaList.filter { selected.contains(it.messageId) }
        if (targets.isEmpty()) return
        val allAlreadyFav = targets.all { Prefs.isFavorite(this, chatId, it.messageId) }
        val newFav = !allAlreadyFav
        for (it in targets) {
            Prefs.setFavorite(this, chatId, it.messageId, newFav)
        }
        PremiumToast.make(
            this,
            if (newFav) R.string.added_favorite else R.string.removed_favorite,
            Toast.LENGTH_SHORT
        ).show()
        exitSelection()
        if (favoritesMode) rebuildDisplay() else adapter.notifyDataSetChanged()
    }

    private fun batchForwardSelected() {
        val targets = filteredMediaList.filter { selected.contains(it.messageId) }
        if (targets.isEmpty()) return
        val folders = Prefs.folders(this)
        val dests = mutableListOf<Pair<Long, String>>()
        val savedId = Td.savedChatId()
        if (chatId != savedId) dests.add(Pair(savedId, getString(R.string.saved_messages)))
        for (f in folders) {
            if (f.chatId != chatId) dests.add(Pair(f.chatId, f.title))
        }
        if (dests.isEmpty()) {
            PremiumToast.make(this, R.string.no_other_folders, Toast.LENGTH_SHORT).show()
            return
        }
        val modeOpts = listOf(
            PremiumSheet.OptionItem("Send to Telegram User", "Search by phone number or @username", "✈️"),
            PremiumSheet.OptionItem(getString(R.string.forward_to_folder), "Keep originals in current folder", "📤"),
            PremiumSheet.OptionItem(getString(R.string.move_to_folder), "Move & delete from current folder", "📦"),
            PremiumSheet.OptionItem("Move to Subfolder (Instant)", "0-byte caption move inside this channel", "📂"),
            PremiumSheet.OptionItem("Copy / Move to Google Drive", "Transfer selected files to Google Drive", "☁️")
        )
        PremiumSheet.showOptions(this, "Send, Copy or Move", "${targets.size} selected item(s)", "📁", modeOpts) { modeIdx ->
            if (modeIdx == 0) {
                val targetIds = targets.map { it.messageId }.toLongArray()
                exitSelection()
                TelegramUserSendHelper.promptAndSend(this, chatId, targetIds, "${targetIds.size} file(s)")
                return@showOptions
            }
            if (modeIdx == 3) {
                val allSubs = CloudSubfolderHelper.discoverAllSubfolders(this, chatId, rawItems)
                val subOpts = mutableListOf(
                    PremiumSheet.OptionItem("Root (Main Channel)", "Remove from subfolder", "🏠"),
                    PremiumSheet.OptionItem("＋ Create New Subfolder", "e.g. Trips/2027", "➕")
                )
                allSubs.forEach { sp -> subOpts.add(PremiumSheet.OptionItem("/$sp", "Move ${targets.size} file(s) here", "📁")) }
                PremiumSheet.showOptions(this, "Move to Subfolder", "${targets.size} selected item(s)", "📂", subOpts) { sIdx ->
                    val doMove: (String?) -> Unit = { destPath ->
                        exitSelection()
                        CloudSubfolderHelper.moveMessagesToSubfolder(this, chatId, targets, destPath) { okCnt, updatedCaps ->
                            for (i in rawItems.indices) {
                                val nc = updatedCaps[rawItems[i].messageId]
                                if (nc != null) rawItems[i] = rawItems[i].copy(caption = nc)
                            }
                            buildChips()
                            rebuildDisplay()
                            val label = destPath?.let { "/$it" } ?: "Root"
                            PremiumToast.make(this, "Moved $okCnt item(s) to $label", Toast.LENGTH_SHORT).show()
                        }
                    }
                    when (sIdx) {
                        0 -> doMove(null)
                        1 -> PremiumSheet.showInput(
                            this, "New Subfolder Path",
                            "Use / for nested folders (e.g. Trips/2027)",
                            "Subfolder name", activeSubFolder ?: "", "Move Here"
                        ) { nm ->
                            val clean = CloudSubfolderHelper.normalizePath(nm)
                            if (clean.isNotEmpty()) doMove(clean)
                        }
                        else -> doMove(allSubs[sIdx - 2])
                    }
                }
                return@showOptions
            }
            if (modeIdx == 4) {
                if (!GoogleDriveClient.isConnected(this)) {
                    GoogleDriveSetupActivity.open(this)
                    return@showOptions
                }
                PremiumSheet.showOptions(
                    this, "Telegram → Google Drive", "${targets.size} selected item(s)", "☁️",
                    listOf(
                        PremiumSheet.OptionItem("Copy to Google Drive", "Keeps files in Telegram", "📥"),
                        PremiumSheet.OptionItem("Move to Google Drive", "Deletes from Telegram after upload", "📦", isDanger = true)
                    )
                ) { gIdx ->
                    exitSelection()
                    GDriveTransferEngine.startTelegramToDrive(
                        this, chatId, title_, driveParentId = "root",
                        moveMode = (gIdx == 1), specificItems = targets
                    )
                    GoogleDriveActivity.open(this)
                }
                return@showOptions
            }
            val isMove = modeIdx == 2
            PremiumSheet.showOptions(
                this,
                if (isMove) getString(R.string.move_to_folder) else getString(R.string.forward_to_folder),
                "${targets.size} selected item(s)",
                if (isMove) "📦" else "📤",
                dests.map { PremiumSheet.OptionItem(it.second, null, "📁") }
            ) { which ->
                val destId = dests[which].first
                val destName = dests[which].second
                val targetIds = targets.map { it.messageId }.toLongArray()
                exitSelection()
                Thread {
                    val req = TdApi.ForwardMessages().apply {
                        this.chatId = destId
                        this.fromChatId = this@FolderTabsActivity.chatId
                        this.messageIds = targetIds
                        this.sendCopy = true
                    }
                    val res = Td.sendSync(req, 30)
                    if (isMove && res != null && res !is TdApi.Error) {
                        Td.sendSync(TdApi.DeleteMessages().apply {
                            this.chatId = this@FolderTabsActivity.chatId
                            this.messageIds = targetIds
                            this.revoke = true
                        }, 20)
                    }
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        if (res is TdApi.Error) {
                            PremiumToast.make(this, res.message ?: getString(R.string.err_td), Toast.LENGTH_SHORT).show()
                        } else {
                            if (isMove) {
                                val idSet = targetIds.toHashSet()
                                rawItems.removeAll { it.messageId in idSet }
                                rebuildDisplay()
                                PremiumToast.make(this, getString(R.string.moved_done, destName), Toast.LENGTH_SHORT).show()
                            } else {
                                PremiumToast.make(this, getString(R.string.forwarded_done, destName), Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }.start()
            }
        }
    }

    private fun batchDownloadSelected() {
        val targets = filteredMediaList.filter { selected.contains(it.messageId) }
        if (targets.isEmpty()) return
        PremiumToast.make(this, getString(R.string.batch_download_started, targets.size), Toast.LENGTH_SHORT).show()
        exitSelection()
        Thread {
            var saved = 0
            val total = targets.size
            for ((index, item) in targets.withIndex()) {
                val f = item.mainFile() ?: continue
                DownloadTracker.begin(this, f.id, item.fileName(), item.sizeBytes(), index, total)
                val done = Td.downloadFileBlocking(chatId, item.messageId, f.id, 180)
                val path = done?.local?.path
                val ok = !path.isNullOrEmpty() && saveToDeviceStorage(item, File(path))
                if (ok) saved++
                DownloadTracker.finish(this, f.id, ok, item.fileName(), saved, showDoneNotif = (index == total - 1))
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                PremiumToast.make(this, getString(R.string.batch_download_done, saved), Toast.LENGTH_LONG).show()
            }
        }.start()
    }

    private fun saveToDeviceStorage(item: Media.Item, src: File): Boolean {
        return try {
            val name = item.fileName()
            val mime = item.mimeType()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val (collection, relPath) = when {
                    item.isPhoto -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI to "${Environment.DIRECTORY_PICTURES}/TeleCloud"
                    item.isVideo -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI to "${Environment.DIRECTORY_MOVIES}/TeleCloud"
                    item.isAudio -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI to "${Environment.DIRECTORY_MUSIC}/TeleCloud"
                    else -> MediaStore.Downloads.EXTERNAL_CONTENT_URI to "${Environment.DIRECTORY_DOWNLOADS}/TeleCloud"
                }
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
                }
                val uri = contentResolver.insert(collection, values) ?: return false
                contentResolver.openOutputStream(uri)?.use { out ->
                    src.inputStream().use { it.copyTo(out) }
                }
                true
            } else {
                @Suppress("DEPRECATION")
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "TeleCloud")
                dir.mkdirs()
                val dst = File(dir, name)
                src.inputStream().use { inp -> FileOutputStream(dst).use { out -> inp.copyTo(out) } }
                true
            }
        } catch (_: Exception) { false }
    }

    private fun batchDeleteSelected() {
        val idsToDelete = selected.toLongArray()
        if (idsToDelete.isEmpty()) return
        val doPermanent = {
            Td.send(TdApi.DeleteMessages().apply {
                this.chatId = this@FolderTabsActivity.chatId
                this.messageIds = idsToDelete
                this.revoke = true
            }) { obj ->
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (obj is TdApi.Error) {
                        PremiumToast.make(this, R.string.err_td, Toast.LENGTH_SHORT).show()
                    } else {
                        val delSet = idsToDelete.toHashSet()
                        rawItems.removeAll { delSet.contains(it.messageId) }
                        exitSelection()
                        rebuildDisplay()
                    }
                }
            }
        }
        if (trashMode) {
            PremiumSheet.showOptions(
                this,
                getString(R.string.recycle_bin_title),
                getString(R.string.batch_delete_q, idsToDelete.size),
                "🗑️",
                listOf(
                    PremiumSheet.OptionItem(getString(R.string.restore_from_trash), "Move back to Saved Messages", "♻️"),
                    PremiumSheet.OptionItem(getString(R.string.delete_permanently), "Cannot be undone", "🗑️", isDanger = true)
                )
            ) { which ->
                if (which == 0) {
                    Thread {
                        val ok = TrashHelper.restoreFromTrash(this, 0L, idsToDelete)
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            if (ok) {
                                val delSet = idsToDelete.toHashSet()
                                rawItems.removeAll { delSet.contains(it.messageId) }
                                exitSelection()
                                rebuildDisplay()
                                PremiumToast.make(this, R.string.restored_toast, Toast.LENGTH_SHORT).show()
                            }
                        }
                    }.start()
                } else {
                    doPermanent()
                }
            }
        } else {
            PremiumSheet.showOptions(
                this,
                getString(R.string.delete),
                getString(R.string.batch_delete_q, idsToDelete.size),
                "🗑️",
                listOf(
                    PremiumSheet.OptionItem(getString(R.string.move_to_trash), "Keep for 30 days in Recycle Bin", "♻️"),
                    PremiumSheet.OptionItem(getString(R.string.delete_permanently), "Delete immediately from Telegram", "🗑️", isDanger = true)
                )
            ) { which ->
                if (which == 0) {
                    Thread {
                        val ok = TrashHelper.moveToTrash(this, chatId, idsToDelete)
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            if (ok) {
                                val delSet = idsToDelete.toHashSet()
                                rawItems.removeAll { delSet.contains(it.messageId) }
                                exitSelection()
                                rebuildDisplay()
                                PremiumToast.make(this, R.string.moved_to_trash_toast, Toast.LENGTH_SHORT).show()
                            } else {
                                doPermanent()
                            }
                        }
                    }.start()
                } else {
                    doPermanent()
                }
            }
        }
    }

    private fun promptMergeSplitParts(item: Media.Item) {
        val orig = LargeFileSplitter.originalNameFromPart(item.fileName()) ?: return
        val matching = rawItems.filter { LargeFileSplitter.originalNameFromPart(it.fileName()) == orig }
            .sortedBy { LargeFileSplitter.partNumberFromName(it.fileName()) }
        PremiumSheet.showConfirm(
            this,
            getString(R.string.merge_split_title),
            getString(R.string.merge_split_msg, orig, matching.size),
            "🧩",
            getString(R.string.merge_now),
            isDanger = false
        ) {
                PremiumToast.make(this, "Downloading & merging ${matching.size} parts…", Toast.LENGTH_LONG).show()
                Thread {
                    try {
                        val ready = mutableListOf<Pair<Int, java.io.File>>()
                        for (m in matching) {
                            val partNum = LargeFileSplitter.partNumberFromName(m.fileName())
                            var lp = m.mainFile()?.local?.path
                            if (lp.isNullOrEmpty() || !java.io.File(lp).exists()) {
                                val dlReq = TdApi.DownloadFile().apply {
                                    fileId = m.mainFile()?.id ?: 0
                                    priority = 32
                                    offset = 0
                                    limit = 0
                                    synchronous = true
                                }
                                val dl = Td.cast<TdApi.File>(Td.sendSync(dlReq, 600))
                                lp = dl?.local?.path
                            }
                            if (!lp.isNullOrEmpty() && java.io.File(lp).exists()) {
                                ready.add(Pair(partNum, java.io.File(lp)))
                            }
                        }
                        if (ready.size != matching.size) {
                            runOnUiThread { if (!isFinishing && !isDestroyed) PremiumToast.make(this, "Some split parts could not be downloaded", Toast.LENGTH_LONG).show() }
                            return@Thread
                        }
                        val out = LargeFileSplitter.mergePartsToDownloads(orig, ready)
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            PremiumToast.make(this, "Merged to Downloads/TeleCloud/${out.name}", Toast.LENGTH_LONG).show()
                        }
                    } catch (e: Exception) {
                        runOnUiThread { if (!isFinishing && !isDestroyed) PremiumToast.make(this, "Merge failed: ${e.message}", Toast.LENGTH_LONG).show() }
                    }
                }.start()
            }
    }

    // ------------------------------------------------------------------

    private fun rebuildAlbumSizeMap(list: List<Media.Item>) {
        albumSizeMap.clear()
        for (it in list) {
            if (it.albumId != 0L) {
                albumSizeMap[it.albumId] = (albumSizeMap[it.albumId] ?: 0) + 1
            }
        }
    }

    // Adapter (Date Headers + Flagship Gallery Grid Cells)
    // ------------------------------------------------------------------



    /** Auto-discovered #Hashtag filter chips from captions (v28.0). */
    private fun renderSmartTagChips() {
        val scroll = findViewById<View>(R.id.tagFilterScroll) ?: return
        val row = findViewById<LinearLayout>(R.id.tagFilterRow) ?: return
        if (trashMode || selectionMode) {
            scroll.visibility = View.GONE
            return
        }
        val tagRegex = Regex("#[A-Za-z0-9_]+")
        val tagCounts = LinkedHashMap<String, Int>()
        for (it in rawItems) {
            if (it.caption.isBlank()) continue
            val seen = HashSet<String>()
            for (m in tagRegex.findAll(it.caption)) {
                val t = m.value
                if (t.startsWith("#sub_", ignoreCase = true)) continue
                if (seen.add(t.lowercase())) {
                    tagCounts[t] = (tagCounts[t] ?: 0) + 1
                }
            }
        }
        if (tagCounts.isEmpty()) {
            scroll.visibility = View.GONE
            return
        }
        row.removeAllViews()
        val dp = resources.displayMetrics.density
        val itemsList = mutableListOf<Pair<String?, String>>(null to "🏷️ All Tags")
        tagCounts.entries.sortedByDescending { it.value }.take(12).forEach { (tag, cnt) ->
            itemsList.add(tag to "$tag ($cnt)")
        }
        for ((tagVal, label) in itemsList) {
            val active = activeTagFilter.equals(tagVal, ignoreCase = true) || (tagVal == null && activeTagFilter == null)
            val chip = TextView(this).apply {
                text = label
                textSize = 11.5f
                setTypeface(null, if (active) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
                setTextColor(if (active) Color.WHITE else Color.parseColor("#B3FFFFFF"))
                setBackgroundResource(if (active) R.drawable.bg_chip_active else R.drawable.bg_chip)
                setPadding((12 * dp).toInt(), (6 * dp).toInt(), (12 * dp).toInt(), (6 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = (7 * dp).toInt() }
                setOnClickListener {
                    activeTagFilter = tagVal
                    rebuildDisplay()
                }
            }
            UiPolish.attachSpringPress(chip, 0.95f)
            row.addView(chip)
        }
        scroll.visibility = View.VISIBLE
    }

    /** Curated horizontal Memories & Highlights story strip (v27.0). */
    private fun renderMemoriesStrip() {
        val scroll = findViewById<View>(R.id.memoriesStripScroll) ?: return
        val row = findViewById<LinearLayout>(R.id.memoriesStripRow) ?: return
        if (trashMode || selectionMode || searchQuery.isNotBlank() || selectedDayKey != null) {
            scroll.visibility = View.GONE
            return
        }
        val photos = rawItems.filter { it.isPhoto || it.isImageDocument }
        if (photos.size < 4) {
            scroll.visibility = View.GONE
            return
        }

        val stories = mutableListOf<Triple<String, String, List<Media.Item>>>()
        val nowCal = java.util.Calendar.getInstance()
        val todayM = nowCal.get(java.util.Calendar.MONTH)
        val todayD = nowCal.get(java.util.Calendar.DAY_OF_MONTH)

        val onThisDay = photos.filter {
            if (it.date <= 0) false else {
                val c = java.util.Calendar.getInstance().apply { timeInMillis = it.date * 1000L }
                c.get(java.util.Calendar.MONTH) == todayM && c.get(java.util.Calendar.DAY_OF_MONTH) == todayD
            }
        }
        if (onThisDay.isNotEmpty()) {
            stories.add(Triple("✨ On This Day", "${onThisDay.size} photos", onThisDay))
        }

        val recent = photos.take(15)
        stories.add(Triple("🔥 Highlights", "${recent.size} recent", recent))

        val monthFmt = java.text.SimpleDateFormat("MMM yyyy", java.util.Locale.getDefault())
        val byMonth = photos.filter { it.date > 0 }.groupBy {
            monthFmt.format(java.util.Date(it.date * 1000L))
        }.maxByOrNull { it.value.size }
        if (byMonth != null && byMonth.value.size >= 3) {
            stories.add(Triple("📅 ${byMonth.key}", "${byMonth.value.size} shots", byMonth.value))
        }

        val favSet = Prefs.favoriteIdsForChat(this, chatId)
        val favPhotos = photos.filter { favSet.contains(it.messageId) }
        if (favPhotos.isNotEmpty()) {
            stories.add(Triple("⭐ Favorites", "${favPhotos.size} starred", favPhotos))
        }

        row.removeAllViews()
        val dp = resources.displayMetrics.density
        val palette = intArrayOf(0xFF2AABEE.toInt(), 0xFF8B5CF6.toInt(), 0xFF00D4A8.toInt(), 0xFFF59E0B.toInt())

        for ((idx, story) in stories.withIndex()) {
            val (title, sub, list) = story
            val accent = palette[idx % palette.size]
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_glass_card)
                setPadding((13 * dp).toInt(), (9 * dp).toInt(), (13 * dp).toInt(), (9 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = (8 * dp).toInt() }
            }
            card.addView(TextView(this).apply {
                text = title
                textSize = 12.5f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setTextColor(Color.WHITE)
            })
            card.addView(TextView(this).apply {
                text = sub
                textSize = 11f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setTextColor(accent)
            })
            card.setOnClickListener {
                val idsArr = list.map { it.messageId }.toLongArray()
                val chatArr = list.map { if (it.chatId != 0L) it.chatId else chatId }.toLongArray()
                val i = Intent(this, ViewerActivity::class.java).apply {
                    putExtra("chatId", chatId)
                    putExtra("startId", idsArr.first())
                    putExtra("ids", idsArr)
                    putExtra("chatIds", chatArr)
                }
                startActivity(i)
            }
            UiPolish.attachSpringPress(card, 0.95f)
            row.addView(card)
        }
        scroll.visibility = if (stories.isNotEmpty()) View.VISIBLE else View.GONE
    }

    inner class GalleryAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        private val TYPE_HEADER = 0
        private val TYPE_CELL = 1
        private val TYPE_ALBUM_HEADER = 2
        private val TYPE_SUBFOLDER = 3

        inner class SubfolderVH(v: View) : RecyclerView.ViewHolder(v) {
            val icon: TextView = v.findViewById(R.id.subCardIcon)
            val name: TextView = v.findViewById(R.id.subCardName)
            val meta: TextView = v.findViewById(R.id.subCardMeta)
            val more: TextView = v.findViewById(R.id.subCardMore)
        }

        inner class HeaderVH(v: View) : RecyclerView.ViewHolder(v) {
            val title: TextView = v.findViewById(R.id.dateHeaderTitle)
            val count: TextView = v.findViewById(R.id.dateHeaderCount)
        }

        inner class AlbumHeaderVH(v: View) : RecyclerView.ViewHolder(v) {
            val title: TextView = v.findViewById(R.id.albumHeaderTitle)
            val selectBtn: TextView = v.findViewById(R.id.albumSelectAllBtn)
            val downloadBtn: TextView = v.findViewById(R.id.albumDownloadAllBtn)
            val collapseBtn: TextView = v.findViewById(R.id.albumCollapseBtn)
        }

        inner class CellVH(v: View) : RecyclerView.ViewHolder(v) {
            init {
                val r = 6f * v.resources.displayMetrics.density
                v.clipToOutline = true
                v.outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: android.graphics.Outline) {
                        outline.setRoundRect(0, 0, view.width, view.height, r)
                    }
                }
            }
            val image: ImageView = v.findViewById(R.id.thumb)
            val offlineDot: View = v.findViewById(R.id.offlineDot)
            val starBadge: View = v.findViewById(R.id.starBadge)
            val videoBadge: View = v.findViewById(R.id.videoBadge)
            val duration: TextView = v.findViewById(R.id.durationText)
            val gifBadge: View = v.findViewById(R.id.gifBadge)
            val extBadge: TextView = v.findViewById(R.id.extBadge)
            val albumBadge: View = v.findViewById(R.id.albumBadge)
            val albumCount: TextView = v.findViewById(R.id.albumCount)
            val docOverlay: View = v.findViewById(R.id.docOverlay)
            val docName: TextView = v.findViewById(R.id.docName)
            val docSize: TextView = v.findViewById(R.id.docSize)
            val selectBox: View = v.findViewById(R.id.selectBox)
            val selectCheck: View = v.findViewById(R.id.selectCheck)
            val selectOverlay: View = v.findViewById(R.id.selectOverlay)
        }

        override fun getItemViewType(position: Int) = when (displayRows[position]) {
            is GalleryRow.DateHeader -> TYPE_HEADER
            is GalleryRow.AlbumHeader -> TYPE_ALBUM_HEADER
            is GalleryRow.SubfolderCell -> TYPE_SUBFOLDER
            is GalleryRow.MediaCell -> TYPE_CELL
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            return when (viewType) {
                TYPE_HEADER -> HeaderVH(layoutInflater.inflate(R.layout.item_date_header, parent, false))
                TYPE_ALBUM_HEADER -> AlbumHeaderVH(layoutInflater.inflate(R.layout.item_album_header, parent, false))
                TYPE_SUBFOLDER -> SubfolderVH(layoutInflater.inflate(R.layout.item_subfolder_card, parent, false))
                else -> CellVH(layoutInflater.inflate(R.layout.item_media, parent, false))
            }
        }

        override fun getItemCount() = displayRows.size

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val row = displayRows[position]) {
                is GalleryRow.SubfolderCell -> {
                    val h = holder as SubfolderVH
                    h.icon.text = if (row.hasChildren) "🗂️" else "📂"
                    h.name.text = row.name
                    h.meta.text = if (row.fileCount == 0) "Empty" else "${row.fileCount} · ${Media.formatBytes(row.totalBytes)}"
                    h.itemView.setOnClickListener {
                        it.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
                        activeSubFolder = row.subPath
                        buildChips()
                        rebuildDisplay()
                    }
                    h.itemView.setOnLongClickListener {
                        it.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                        showSubfolderActions(row)
                        true
                    }
                    h.more.setOnClickListener {
                        it.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
                        showSubfolderActions(row)
                    }
                }
                is GalleryRow.DateHeader -> {
                    val h = holder as HeaderVH
                    h.title.text = row.label
                    h.count.text = getString(R.string.items_count, row.count)
                    // Tapping a date header during multi-select toggles all items on that date!
                    h.itemView.setOnClickListener {
                        if (!selectionMode) return@setOnClickListener
                        val dayIds = filteredMediaList.filter { it.dayKey() == row.dayKey }.map { it.messageId }
                        val allSelected = dayIds.isNotEmpty() && dayIds.all { selected.contains(it) }
                        if (allSelected) selected.removeAll(dayIds.toSet()) else selected.addAll(dayIds)
                        if (selected.isEmpty()) exitSelection() else updateSelectionUi()
                        adapter.notifyDataSetChanged()
                    }
                }
                is GalleryRow.AlbumHeader -> {
                    val h = holder as AlbumHeaderVH
                    h.title.text = "Gallery  •  ${row.count} items"
                    val collapseAction = View.OnClickListener {
                        expandedAlbumIds.remove(row.albumId)
                        rebuildDisplay()
                    }
                    h.collapseBtn.setOnClickListener(collapseAction)
                    h.itemView.setOnClickListener(collapseAction)
                    h.selectBtn.setOnClickListener {
                        val ids = filteredMediaList.filter { it.albumId == row.albumId }.map { it.messageId }
                        if (ids.isNotEmpty()) {
                            selectionMode = true
                            val allSel = ids.all { selected.contains(it) }
                            if (allSel) selected.removeAll(ids.toSet()) else selected.addAll(ids)
                            if (selected.isEmpty()) exitSelection() else updateSelectionUi()
                            adapter.notifyDataSetChanged()
                        }
                    }
                    h.downloadBtn.setOnClickListener {
                        val ids = filteredMediaList.filter { it.albumId == row.albumId }.map { it.messageId }
                        if (ids.isNotEmpty()) {
                            selected.clear()
                            selected.addAll(ids)
                            selectionMode = true
                            batchDownloadSelected()
                        }
                    }
                }
                is GalleryRow.MediaCell -> {
                    val h = holder as CellVH
                    val item = row.item
                    val side = (recycler.width / lm.spanCount).coerceAtLeast(140)
                    h.image.layoutParams.height = side

                    val path = resolveThumbPath(item)
                    val thumbDim = if (Prefs.hqThumbs(this@FolderTabsActivity)) 380 else 240
                    if (path != null) {
                        val mini = Td.minithumbnail(item.miniBytes())
                        val req = Glide.with(this@FolderTabsActivity)
                            .load(File(path))
                            .override(thumbDim, thumbDim)
                            .centerCrop()
                            .diskCacheStrategy(DiskCacheStrategy.AUTOMATIC)
                            .dontAnimate()
                        if (mini != null) {
                            req.thumbnail(Glide.with(this@FolderTabsActivity).load(mini).centerCrop().override(48, 48))
                                .into(h.image)
                        } else {
                            req.placeholder(R.color.thumb_placeholder).into(h.image)
                        }
                    } else {
                        val bmp = Td.minithumbnail(item.miniBytes())
                        if (bmp != null) h.image.setImageBitmap(bmp)
                        else h.image.setImageResource(R.color.thumb_placeholder)
                    }

                    // GIF vs Video duration badge
                    if (item.isGif) {
                        h.videoBadge.visibility = View.GONE
                        h.gifBadge.visibility = View.VISIBLE
                    } else if (item.isVideo) {
                        h.gifBadge.visibility = View.GONE
                        h.videoBadge.visibility = View.VISIBLE
                        h.duration.text = Media.formatDuration(item.durationSec())
                    } else {
                        h.videoBadge.visibility = View.GONE
                        h.gifBadge.visibility = View.GONE
                    }

                    // Extension badge for docs/audio vs album badge for photos
                    val showDoc = item.isDocument || item.isAudio
                    h.docOverlay.visibility = if (showDoc) View.VISIBLE else View.GONE
                    if (showDoc) {
                        h.docName.text = item.fileName()
                        h.docSize.text = Media.formatBytes(item.sizeBytes())
                        val ext = item.fileExtension()
                        h.extBadge.visibility = if (ext.isNotEmpty()) View.VISIBLE else View.GONE
                        h.extBadge.text = ext
                        h.albumBadge.visibility = View.GONE
                    } else {
                        h.extBadge.visibility = View.GONE
                        if (row.albumTotal > 1) {
                            h.albumBadge.visibility = View.VISIBLE
                            h.albumCount.text = "${row.albumIndex}/${row.albumTotal}"
                        } else if (item.albumId != 0L) {
                            val count = albumSizeMap[item.albumId] ?: 1
                            if (count > 1) {
                                h.albumBadge.visibility = View.VISIBLE
                                h.albumCount.text = if (count > 99) "99+" else count.toString()
                            } else {
                                h.albumBadge.visibility = View.GONE
                            }
                        } else {
                            h.albumBadge.visibility = View.GONE
                        }
                    }

                    // Favorite star & offline dot
                    val isFav = Prefs.isFavorite(this@FolderTabsActivity, chatId, item.messageId)
                    h.starBadge.visibility = if (isFav && !showDoc) View.VISIBLE else View.GONE
                    h.offlineDot.visibility = if (!selectionMode && item.isCachedLocally()) View.VISIBLE else View.GONE

                    // Selection state (for collapsed albums, reflects full album selection)
                    val isCollapsedAlbum = item.albumId != 0L && (albumSizeMap[item.albumId] ?: 1) > 1 && row.albumTotal == 0
                    val albumMemberIds = if (isCollapsedAlbum) {
                        filteredMediaList.filter { it.albumId == item.albumId }.map { it.messageId }
                    } else emptyList()
                    val isSel = if (isCollapsedAlbum && albumMemberIds.isNotEmpty()) {
                        albumMemberIds.all { selected.contains(it) }
                    } else {
                        selected.contains(item.messageId)
                    }
                    h.selectBox.visibility = if (selectionMode) View.VISIBLE else View.GONE
                    h.selectCheck.visibility = if (isSel) View.VISIBLE else View.INVISIBLE
                    h.selectOverlay.visibility = if (selectionMode && isSel) View.VISIBLE else View.GONE
                    if (selectionMode) {
                        // Keep circular check style; highlight via overlay + stroke
                        h.selectBox.setBackgroundResource(R.drawable.bg_select_circle)
                        if (isSel) {
                            h.selectBox.background?.setTint(0xFF2AABEE.toInt())
                        } else {
                            h.selectBox.background?.setTint(0x88000000.toInt())
                        }
                    }

                    h.itemView.setOnClickListener {
                        if (selectionMode) {
                            if (isCollapsedAlbum && albumMemberIds.isNotEmpty()) {
                                if (isSel) selected.removeAll(albumMemberIds.toSet()) else selected.addAll(albumMemberIds)
                            } else {
                                if (isSel) selected.remove(item.messageId) else selected.add(item.messageId)
                            }
                            if (selected.isEmpty()) exitSelection() else updateSelectionUi()
                            adapter.notifyItemChanged(position)
                        } else {
                            when {
                                item.isAudio -> {
                                    val audioItems = filteredMediaList.filter { it.isAudio }
                                    val tracks = MusicQueueManager.tracksFromMediaItems(itemChatByMsgId[item.messageId] ?: chatId, audioItems)
                                    val startIdx = audioItems.indexOfFirst { it.messageId == item.messageId }.coerceAtLeast(0)
                                    MusicQueueManager.playQueue(this@FolderTabsActivity, tracks, startIdx)
                                }
                                LargeFileSplitter.isSplitPartName(item.fileName()) -> {
                                    promptMergeSplitParts(item)
                                }
                                item.albumId != 0L && (albumSizeMap[item.albumId] ?: 1) > 1 && row.albumTotal == 0 -> {
                                    // Expand Telegram album right in-place inside Cloud Gallery
                                    expandedAlbumIds.add(item.albumId)
                                    rebuildDisplay()
                                }
                                row.albumTotal > 1 && item.albumId != 0L -> {
                                    // Open full screen scoped strictly to this album's items
                                    val albumIds = filteredMediaList
                                        .filter { it.albumId == item.albumId }
                                        .map { it.messageId }
                                        .toLongArray()
                                    openViewer(item.messageId, customIds = albumIds, albumScoped = true, sourceView = h.itemView)
                                }
                                else -> openViewer(item.messageId, sourceView = h.itemView)
                            }
                        }
                    }
                    h.itemView.setOnLongClickListener {
                        if (!selectionMode) {
                            selectionMode = true
                            dragSelectActive = true
                            selected.clear()
                            if (isCollapsedAlbum && albumMemberIds.isNotEmpty()) {
                                selected.addAll(albumMemberIds)
                            } else {
                                selected.add(item.messageId)
                            }
                            updateSelectionUi()
                            adapter.notifyDataSetChanged()
                        }
                        true
                    }
                }
            }
        }
    }

    private fun openViewer(
        startMsgId: Long,
        customIds: LongArray? = null,
        albumScoped: Boolean = false,
        sourceView: View? = null
    ) {
        val ids = customIds ?: filteredMediaList.map { it.messageId }.toLongArray()
        val intent = Intent(this, ViewerActivity::class.java).apply {
            putExtra("chatId", itemChatByMsgId[startMsgId] ?: chatId)
            putExtra("startId", startMsgId)
            putExtra("ids", ids)
            putExtra("tab", currentTab?.name ?: "")
            putExtra("albumScoped", albumScoped)
        }
        val opts = if (sourceView != null && sourceView.width > 0 && sourceView.height > 0) {
            android.app.ActivityOptions.makeScaleUpAnimation(sourceView, 0, 0, sourceView.width, sourceView.height).toBundle()
        } else null
        startActivity(intent, opts)
    }

    private fun updateSelectionUi() {
        val chosenPhotos = filteredMediaList.count { selected.contains(it.messageId) && (it.isPhoto || it.isImageDocument) }
        val showCompare = selectionMode && selected.size == 2 && chosenPhotos == 2 && !trashMode
        val showCollage = selectionMode && selected.size in 2..4 && chosenPhotos == selected.size && !trashMode
        findViewById<View>(R.id.selComparePill)?.visibility = if (showCompare) View.VISIBLE else View.GONE
        findViewById<View>(R.id.selCollagePill)?.visibility = if (showCollage) View.VISIBLE else View.GONE
        findViewById<View>(R.id.selSmartActionsRow)?.visibility = if (showCompare || showCollage) View.VISIBLE else View.GONE
        selectionBar.visibility = View.VISIBLE
        selCountText.text = getString(R.string.selected_count, selected.size)
    }

    private fun exitSelection() {
        selectionMode = false
        selected.clear()
        selectionBar.visibility = View.GONE
        adapter.notifyDataSetChanged()
    }

    @Deprecated("Deprecated in Java")
    private fun renderSubfolderBreadcrumb() {
        val scroll = subfolderBreadcrumbScroll ?: return
        val row = subfolderBreadcrumbRow ?: return
        if (globalSearchMode || trashMode) {
            scroll.visibility = View.GONE
            return
        }
        val active = activeSubFolder
        if (active.isNullOrBlank()) {
            scroll.visibility = View.GONE
            return
        }
        scroll.visibility = View.VISIBLE
        row.removeAllViews()
        val dp = resources.displayMetrics.density
        val dark = !ThemeHelper.isLight(this)
        val primaryCol = if (dark) android.graphics.Color.WHITE else android.graphics.Color.parseColor("#0F172A")
        val mutedCol = if (dark) android.graphics.Color.parseColor("#94A3B8") else android.graphics.Color.parseColor("#64748B")
        val accentCol = android.graphics.Color.parseColor("#38BDF8")

        fun addCrumb(label: String, isLast: Boolean, onTap: () -> Unit) {
            val tv = TextView(this).apply {
                text = label
                textSize = 12.5f
                setTypeface(null, if (isLast) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
                setTextColor(if (isLast) accentCol else primaryCol)
                setPadding((10 * dp).toInt(), (5 * dp).toInt(), (10 * dp).toInt(), (5 * dp).toInt())
                setBackgroundResource(R.drawable.bg_subfolder_card)
                setOnClickListener {
                    it.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
                    onTap()
                }
            }
            row.addView(tv)
        }

        fun addSep() {
            val sep = TextView(this).apply {
                text = " › "
                textSize = 13f
                setTextColor(mutedCol)
            }
            row.addView(sep)
        }

        addCrumb("🏠 ${title_.ifBlank { "Root" }}", false) {
            activeSubFolder = null
            buildChips()
            rebuildDisplay()
        }
        val parts = CloudSubfolderHelper.normalizePath(active).split('/').filter { it.isNotEmpty() }
        var acc = ""
        parts.forEachIndexed { idx, part ->
            addSep()
            acc = if (acc.isEmpty()) part else "$acc/$part"
            val targetPath = acc
            addCrumb(part, idx == parts.lastIndex) {
                if (activeSubFolder != targetPath) {
                    activeSubFolder = targetPath
                    buildChips()
                    rebuildDisplay()
                }
            }
        }
        addSep()
        addCrumb("+ Folder", false) { promptCreateSubfolder() }
        scroll.post { scroll.fullScroll(View.FOCUS_RIGHT) }
    }

    private fun promptCreateSubfolder(parentOverride: String? = activeSubFolder) {
        val hintParent = parentOverride?.let { "Inside /$it • " } ?: ""
        PremiumSheet.showInput(
            this,
            "New Subfolder",
            "${hintParent}Supports nested paths like Trips/2027",
            "Subfolder name",
            "",
            "Create"
        ) { name ->
            val fullPath = CloudSubfolderHelper.childPath(parentOverride, name)
            if (fullPath.isNotEmpty()) {
                Prefs.addSubFolder(this, chatId, fullPath)
                activeSubFolder = fullPath
                buildChips()
                rebuildDisplay()
                PremiumToast.make(this, "Created /$fullPath", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showSubfolderActions(cell: GalleryRow.SubfolderCell) {
        val opts = listOf(
            PremiumSheet.OptionItem("Upload to /${cell.name}", "Pick files to upload directly inside this subfolder", "📤"),
            PremiumSheet.OptionItem("Rename Subfolder (0-byte)", "Instantly updates all file paths inside without re-uploading", "✏️"),
            PremiumSheet.OptionItem("Create Nested Subfolder", "Add a child folder inside /${cell.name}", "📁"),
            PremiumSheet.OptionItem("Remove Subfolder Grouping", "Removes folder tag from list (files stay safe in channel)", "🗑️")
        )
        PremiumSheet.showOptions(
            this,
            "📂 /${cell.subPath}",
            "${cell.fileCount} files · ${Media.formatBytes(cell.totalBytes)}",
            "📂",
            opts
        ) { idx ->
            when (idx) {
                0 -> {
                    activeSubFolder = cell.subPath
                    buildChips()
                    rebuildDisplay()
                    pickFiles()
                }
                1 -> {
                    PremiumSheet.showInput(
                        this,
                        "Rename Subfolder",
                        "0-byte instant rename for /${cell.subPath}",
                        "New folder name",
                        cell.name,
                        "Rename"
                    ) { newName ->
                        PremiumToast.make(this, "Renaming subfolder…", Toast.LENGTH_SHORT).show()
                        CloudSubfolderHelper.renameSubfolder(this, chatId, cell.subPath, newName, rawItems) { cnt, newPath ->
                            runOnUiThread {
                                if (activeSubFolder.equals(cell.subPath, ignoreCase = true)) {
                                    activeSubFolder = newPath
                                }
                                PremiumToast.make(this, "Renamed to /$newPath ($cnt files updated)", Toast.LENGTH_SHORT).show()
                                resetAndLoad()
                            }
                        }
                    }
                }
                2 -> promptCreateSubfolder(cell.subPath)
                3 -> {
                    Prefs.removeSubFolder(this, chatId, cell.subPath)
                    if (activeSubFolder.equals(cell.subPath, ignoreCase = true)) {
                        activeSubFolder = CloudSubfolderHelper.parentPath(cell.subPath)
                    }
                    buildChips()
                    rebuildDisplay()
                    PremiumToast.make(this, "Removed /${cell.name} from subfolder list", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    override fun onBackPressed() {
        if (selectionMode) {
            exitSelection()
        } else if (expandedAlbumIds.isNotEmpty()) {
            expandedAlbumIds.clear()
            rebuildDisplay()
        } else if (searchBar.visibility == View.VISIBLE) {
            toggleSearch()
        } else if (!activeSubFolder.isNullOrBlank()) {
            activeSubFolder = CloudSubfolderHelper.parentPath(activeSubFolder)
            buildChips()
            rebuildDisplay()
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }
}
