package com.md.clouddrive

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.*
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.google.android.material.bottomsheet.BottomSheetDialog
import org.drinkless.tdlib.TdApi
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Premium folder browser: category chips at the top
 * (All / Media / Albums / Photos / Videos / Audio / Archive / Docs)
 * + Google-Photos-style grid with selection, album stacking with
 * tap-to-expand, inline download progress and premium file type tiles.
 *
 * v34.6 adds: search, selection action bar (save/share/delete/all),
 * long-press context sheet, file details sheet, pull-to-refresh and
 * oldest-first sorting.
 */
class FolderTabsActivity : AppCompatActivity() {

    companion object {
        const val PAGE = 60
        // extra keys
        const val X_CHAT = "chatId"
        const val X_TITLE = "title"
        const val X_CATEGORY = "category"
        const val SHARE_CAP = 20
    }

    private var chatId = 0L
    private var title_ = ""
    private var category: Media.Category? = null
    private var currentTab: Media.Category? = null   // null = ALL (any file)

    private lateinit var adapter: MediaAdapter
    private lateinit var lm: GridLayoutManager
    private val items = mutableListOf<Media.Item>()          // flat, anti-chronological
    private val displayItems = mutableListOf<Media.Item>()   // sorted + filtered view
    private val rows = mutableListOf<Row>()                  // display rows (stacks expanded/collapsed)
    private val expandedAlbums = HashSet<Long>()
    private val recoveredAlbums = HashSet<Long>()
    private var loading = false
    private var endReached = false
    private val thumbCache = ConcurrentHashMap<Long, String>()
    private val downloadProgress = ConcurrentHashMap<Int, Int>() // fileId -> percent

    // search
    private var searchQuery: String? = null

    // selection mode
    private var selectionMode = false
    private val selected = HashSet<Long>()

    // pending background jobs: save / share / open-with
    private val pendingSaves = ConcurrentHashMap<Int, String>()     // fileId -> name
    private val pendingShares = ConcurrentHashMap<Int, PendingShare>() // fileId -> batch
    private var pendingOpenWithFileId = 0
    private var pendingOpenWithName: String? = null

    inner class PendingShare {
        val files = mutableListOf<Pair<String, String>>() // (path, name) when ready
        val waiting = ConcurrentHashMap.newKeySet<Int>()   // fileIds still downloading
    }

    private val fileListener: (TdApi.File) -> Unit = { f -> onFileUpdate(f) }

    private lateinit var chipRow: LinearLayout
    private lateinit var loadingView: View
    private lateinit var emptyView: View
    private lateinit var emptyTitle: TextView
    private lateinit var searchBar: View
    private lateinit var searchInput: EditText
    private lateinit var selectionBar: View
    private lateinit var selCount: TextView
    private lateinit var swipeRefresh: androidx.swiperefreshlayout.widget.SwipeRefreshLayout

    /** Display row: plain media tile, premium file tile, or album stack. */
    sealed class Row {
        data class Cell(val item: Media.Item, val collapseFor: Long?) : Row()
        data class Doc(val item: Media.Item, val collapseFor: Long?) : Row()
        data class Stack(val members: List<Media.Item>) : Row()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_folder_tabs)
        window.statusBarColor = Color.TRANSPARENT

        chatId = intent.getLongExtra(X_CHAT, 0L)
        title_ = intent.getStringExtra(X_TITLE) ?: ""
        category = try {
            Media.Category.valueOf(intent.getStringExtra(X_CATEGORY) ?: "")
        } catch (_: Exception) { null }
        currentTab = category

        findViewById<TextView>(R.id.folderTitle).text = title_
        findViewById<ImageButton>(R.id.backBtn).setOnClickListener { finish() }
        findViewById<ImageButton>(R.id.uploadHereBtn).setOnClickListener { pickFiles() }
        findViewById<ImageButton>(R.id.searchBtn).setOnClickListener {
            val bar = searchBar
            bar.visibility = if (bar.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            if (bar.visibility == View.VISIBLE) searchInput.requestFocus() else clearSearch()
        }

        searchBar = findViewById(R.id.searchBar)
        searchInput = findViewById(R.id.searchInput)
        findViewById<ImageButton>(R.id.searchClear).setOnClickListener {
            searchInput.setText(""); clearSearch()
        }
        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                searchQuery = s?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                rebuildRows()
                adapter.notifyDataSetChanged()
                checkEmpty()
            }
        })

        // selection bar
        selectionBar = findViewById(R.id.selectionBar)
        selCount = findViewById(R.id.selCount)
        findViewById<ImageButton>(R.id.selClose).setOnClickListener { exitSelection() }
        findViewById<ImageButton>(R.id.selAll).setOnClickListener {
            performHapticSafe()
            synchronized(displayItems) {
                for (it in displayItems) selected.add(it.messageId)
            }
            notifySelection()
            adapter.notifyDataSetChanged()
        }
        findViewById<ImageButton>(R.id.selDownload).setOnClickListener {
            performHapticSafe(); saveSelected()
        }
        findViewById<ImageButton>(R.id.selShare).setOnClickListener {
            performHapticSafe(); shareSelected()
        }
        findViewById<ImageButton>(R.id.selDelete).setOnClickListener {
            performHapticSafe(); deleteSelected()
        }

        chipRow = findViewById(R.id.chipRow)
        loadingView = findViewById(R.id.loadingView)
        emptyView = findViewById(R.id.emptyView)
        emptyTitle = findViewById(R.id.emptyTitle)
        swipeRefresh = findViewById(R.id.swipeRefresh)

        buildChips()

        val recycler = findViewById<RecyclerView>(R.id.mediaRecycler)
        adapter = MediaAdapter()
        lm = GridLayoutManager(this, Prefs.grid(this))
        recycler.layoutManager = lm
        recycler.adapter = adapter
        recycler.addItemDecoration(GridSpacing(2))

        recycler.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                if (dy <= 0 || loading || endReached) return
                val visible = lm.childCount
                val total = lm.itemCount
                val first = lm.findFirstVisibleItemPosition()
                if (first + visible + 12 >= total) loadMore()
            }
        })

        swipeRefresh.setColorSchemeColors(ContextCompat.getColor(this, R.color.primary))
        swipeRefresh.setOnRefreshListener {
            performHapticSafe()
            synchronized(items) { items.clear() }
            thumbCache.clear()
            expandedAlbums.clear()
            endReached = false
            loading = false
            rebuildRows()
            adapter.notifyDataSetChanged()
            loadMore()
        }

        Td.init(applicationContext)
        Td.addFileListener(fileListener)

        loadMore()
    }

    private fun clearSearch() {
        searchQuery = null
        rebuildRows()
        adapter.notifyDataSetChanged()
        checkEmpty()
    }

    private fun onFileUpdate(f: TdApi.File) {
        val pct = if (f.size > 0) (f.local.downloadedSize * 100 / f.size).toInt() else 0
        downloadProgress[f.id] = pct
        runOnUiThread { adapter.updateProgress(f.id, pct) }

        if (f.local.isDownloadingCompleted) {
            // finished "save to phone" job?
            val saveName = pendingSaves.remove(f.id)
            if (saveName != null) {
                val ok = saveToDownloads(f.local.path, saveName)
                runOnUiThread {
                    Toast.makeText(this,
                        if (ok) R.string.saved_to_downloads else R.string.err_td,
                        Toast.LENGTH_SHORT).show()
                }
            }
            // finished member of a share batch?
            val batch = pendingShares.remove(f.id)
            if (batch != null) {
                batch.files.add(f.local.path to "file")
                batch.waiting.remove(f.id)
                if (batch.waiting.isEmpty()) runOnUiThread { launchShare(batch) }
            }
            // pending open-with?
            if (pendingOpenWithFileId == f.id) {
                pendingOpenWithFileId = 0
                val name = pendingOpenWithName
                pendingOpenWithName = null
                runOnUiThread { showOpenWithSheet(f.local.path, name) }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        Td.removeFileListener(fileListener)
    }

    // ------------------------------------------------------------------
    // chips
    // ------------------------------------------------------------------

    private fun chipLabel(cat: Media.Category?): String = when (cat) {
        null -> getString(R.string.tab_all)
        Media.Category.ALL_MEDIA -> getString(R.string.cat_media)
        else -> getString(cat.title())
    }

    private fun buildChips() {
        chipRow.removeAllViews()
        val tabs = listOf<Media.Category?>(null, Media.Category.ALL_MEDIA, Media.Category.PHOTOS,
            Media.Category.VIDEOS, Media.Category.AUDIO, Media.Category.ARCHIVE, Media.Category.DOCS)
        for (t in tabs) {
            val chip = TextView(this).apply {
                text = chipLabel(t)
                setTextIsSelectable(false)
                setPadding(28, 12, 28, 12)
                textSize = 13f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setSingleLine()
            }
            styleChip(chip, t == currentTab)
            chip.setOnClickListener {
                if (currentTab == t) return@setOnClickListener
                currentTab = t
                expandedAlbums.clear()
                buildChips()
                switchTab()
            }
            chipRow.addView(chip)
            (chip.layoutParams as LinearLayout.LayoutParams).marginEnd = 12
        }
    }

    private fun styleChip(chip: TextView, active: Boolean) {
        chip.background = ContextCompat.getDrawable(this, if (active) R.drawable.bg_chip_active else R.drawable.bg_chip)
        chip.setTextColor(
            if (active) ContextCompat.getColor(this, R.color.appChipTextOnActive)
            else ContextCompat.getColor(this, R.color.appTextSecondary)
        )
    }

    private fun switchTab() {
        items.clear()
        rebuildRows()
        endReached = false
        loading = false
        loadingView.visibility = View.VISIBLE
        emptyView.visibility = View.GONE
        loadMore()
    }

    // ------------------------------------------------------------------
    // data loading
    // ------------------------------------------------------------------

    private fun tdFilter(): TdApi.SearchMessagesFilter = when (currentTab) {
        null -> TdApi.SearchMessagesFilterEmpty()
        Media.Category.ALL_MEDIA -> TdApi.SearchMessagesFilterPhotoAndVideo()
        Media.Category.PHOTOS -> TdApi.SearchMessagesFilterPhoto()
        Media.Category.VIDEOS -> TdApi.SearchMessagesFilterVideo()
        Media.Category.AUDIO -> TdApi.SearchMessagesFilterAudio()
        Media.Category.ARCHIVE, Media.Category.DOCS -> TdApi.SearchMessagesFilterDocument()
    }

    private fun itemMatches(item: Media.Item): Boolean = when (currentTab) {
        null -> true
        Media.Category.ALL_MEDIA, Media.Category.PHOTOS, Media.Category.VIDEOS, Media.Category.AUDIO -> true
        Media.Category.ARCHIVE -> item.isArchive
        Media.Category.DOCS -> !item.isArchive && item.isDocument
    }

    private fun loadMore() {
        if (loading || endReached) return
        loading = true
        if (items.isEmpty()) loadingView.visibility = View.VISIBLE
        val from = items.lastOrNull()?.messageId ?: 0L
        Thread {
            val req = TdApi.SearchChatMessages()
            req.chatId = chatId
            req.query = ""
            req.fromMessageId = from
            req.offset = 0
            req.limit = PAGE
            req.filter = tdFilter()
            var res = Td.cast<TdApi.FoundChatMessages>(Td.sendSync(req, 60))

            // docs tab needs client-side filtering -> fetch extra pages
            val fetched = mutableListOf<TdApi.Message>()
            while (res != null) {
                fetched.addAll(res.messages)
                val matches = res.messages.mapNotNull { Media.Item.fromMessage(it) }.count { itemMatches(it) }
                if (matches >= PAGE || res.messages.isEmpty() || res.nextFromMessageId == 0L) break
                if (fetched.size > 600) break // safety cap for low RAM
                val q2 = TdApi.SearchChatMessages()
                q2.chatId = chatId; q2.query = ""; q2.fromMessageId = res.nextFromMessageId
                q2.offset = 0; q2.limit = PAGE; q2.filter = tdFilter()
                res = Td.cast<TdApi.FoundChatMessages>(Td.sendSync(q2, 60))
            }

            var needRebuild = false
            runOnUiThread {
                loading = false
                loadingView.visibility = View.GONE
                swipeRefresh.isRefreshing = false
                if (res == null) { endReached = true; checkEmpty(); return@runOnUiThread }
                synchronized(items) {
                    val seen = items.map { it.messageId }.toHashSet()
                    for (m in fetched) {
                        val it = Media.Item.fromMessage(m) ?: continue
                        if (!itemMatches(it)) continue
                        if (seen.add(it.messageId)) { items.add(it); needRebuild = true }
                    }
                }
                if (needRebuild) {
                    rebuildRows()
                    adapter.notifyDataSetChanged()
                }
                if (fetched.isEmpty() || fetched.size < PAGE) endReached = true
                checkEmpty()
            }

            // Telegram API limitation: chat search may not return every album
            // member (tdlib/td#3443). Recover missing album siblings so albums
            // can be stacked/expanded properly.
            recoverAlbums()
        }.start()
    }

    /** Fetch and merge album members that chat search did not return. */
    private fun recoverAlbums() {
        var changed = false
        synchronized(items) {
            var i = 0
            while (i < items.size) {
                val it = items[i]
                if (it.albumId == 0L) { i++; continue }
                // find existing run of the same album
                var j = i
                while (j < items.size && items[j].albumId == it.albumId) j++
                val runSize = j - i
                if (runSize == 1 && recoveredAlbums.add(it.albumId)) {
                    val members = fetchAlbumMembers(it)
                    if (members.size > runSize) {
                        items.removeAll { m -> m.albumId == it.albumId }
                        val sorted = members.sortedByDescending { m -> m.messageId }
                        items.addAll(i.coerceAtMost(items.size), sorted)
                        changed = true
                        // stay at i and re-scan the inserted block
                    } else {
                        i = j
                    }
                } else {
                    i = j
                }
            }
        }
        if (changed) runOnUiThread { rebuildRows(); adapter.notifyDataSetChanged() }
    }

    private fun fetchAlbumMembers(seed: Media.Item): List<Media.Item> {
        val out = LinkedHashMap<Long, Media.Item>()
        out[seed.messageId] = seed
        val idx = items.indexOfFirst { m -> m.messageId == seed.messageId }
        // members sent BEFORE the seed (older side)
        addHistoryMembers(seed.messageId, seed.albumId, out)
        // members sent AFTER the seed (newer side): scan history older than the
        // next-newer item (or from the very top when seed is the newest)
        val newerAnchor = if (idx > 0) items[idx - 1].messageId else 0L
        addHistoryMembers(newerAnchor, seed.albumId, out)
        return out.values.toList()
    }

    private fun addHistoryMembers(fromMessageId: Long, albumId: Long, out: MutableMap<Long, Media.Item>) {
        try {
            val h = TdApi.GetChatHistory()
            h.chatId = chatId
            h.fromMessageId = fromMessageId
            h.offset = 0
            h.limit = 15
            h.onlyLocal = false
            val res = Td.cast<TdApi.Messages>(Td.sendSync(h, 20)) ?: return
            for (m in res.messages) {
                if (m.mediaAlbumId == albumId) {
                    Media.Item.fromMessage(m)?.let { out.putIfAbsent(m.id, it) }
                }
            }
        } catch (_: Exception) {}
    }

    private fun checkEmpty() {
        val show = rows.isEmpty() && endReached
        emptyView.visibility = if (show) View.VISIBLE else View.GONE
        if (show) {
            emptyTitle.text = if (searchQuery != null)
                getString(R.string.search_none, searchQuery)
            else getString(R.string.empty_title)
        }
    }

    // ------------------------------------------------------------------
    // display rows (album stacking + expansion + sort + search filter)
    // ------------------------------------------------------------------

    private fun rebuildRows() {
        synchronized(items) {
            displayItems.clear()
            // sort order: 0 = newest first (as loaded), 1 = oldest first
            val src = if (Prefs.sortOrder(this) == 1) items.asReversed() else items
            displayItems.addAll(src)
            if (searchQuery != null) {
                val q = searchQuery!!.lowercase()
                displayItems.removeAll {
                    (it.fileName() ?: "").lowercase().let { n -> !n.contains(q) }
                }
            }
            rows.clear()
            var i = 0
            while (i < displayItems.size) {
                val it = displayItems[i]
                if (it.albumId != 0L && it.albumId !in expandedAlbums) {
                    var j = i
                    while (j < displayItems.size && displayItems[j].albumId == it.albumId) j++
                    rows.add(Row.Stack(displayItems.subList(i, j).toList()))
                    i = j
                } else {
                    val collapseFor = if (it.albumId != 0L &&
                        (i == 0 || displayItems[i - 1].albumId != it.albumId)) it.albumId else null
                    val row = if (it.isDocument || it.isAudio) Row.Doc(it, collapseFor)
                              else Row.Cell(it, collapseFor)
                    rows.add(row)
                    i++
                }
            }
        }
    }

    /** Tap on a stack: expand the album right where it is. */
    private fun expandAlbum(albumId: Long) {
        expandedAlbums.add(albumId)
        rebuildRows()
        adapter.notifyDataSetChanged()
    }

    private fun collapseAlbum(albumId: Long) {
        expandedAlbums.remove(albumId)
        rebuildRows()
        adapter.notifyDataSetChanged()
    }

    // ------------------------------------------------------------------
    // thumbs
    // ------------------------------------------------------------------

    private fun requestThumb(item: Media.Item): String? {
        thumbCache[item.messageId]?.let { return it }
        val file = item.thumbFile() ?: return null
        if (file.local.isDownloadingCompleted) {
            thumbCache[item.messageId] = file.local.path
            return file.local.path
        }
        val dl = TdApi.DownloadFile()
        dl.fileId = file.id
        dl.priority = 4
        dl.offset = 0
        dl.limit = 0
        dl.synchronous = false
        Td.send(dl) { }
        return null
    }

    private fun bindThumb(holder: MediaVH, item: Media.Item) {
        val path = requestThumb(item)
        val thumbDim = if (Prefs.hqThumbs(this)) 360 else 220
        if (path != null) {
            Glide.with(this)
                .load(File(path))
                .override(thumbDim, thumbDim)
                .centerCrop()
                .diskCacheStrategy(DiskCacheStrategy.RESOURCE)
                .into(holder.image)
        } else {
            // instant minithumbnail while full thumb downloads
            val mini = when {
                item.photo != null -> item.photo.minithumbnail
                item.video != null -> item.video.minithumbnail
                item.animation != null -> item.animation.minithumbnail
                else -> null
            }
            val bmp = Td.minithumbnail(mini?.data)
            if (bmp != null) holder.image.setImageBitmap(bmp)
            else holder.image.setImageResource(R.color.appThumb)
        }
    }

    // ------------------------------------------------------------------
    // upload into this folder
    // ------------------------------------------------------------------

    private fun pickFiles() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        startActivityForResult(Intent.createChooser(intent, getString(R.string.pick_media)), 3001)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 3001 && resultCode == RESULT_OK) {
            val uris = data?.clipData?.let { cd -> (0 until cd.itemCount).map { cd.getItemAt(it).uri } }
                ?: listOf(data?.data).filterNotNull()
            if (uris.isNotEmpty()) {
                UploadActivity.start(this, ArrayList(uris))
            }
        }
    }

    // ------------------------------------------------------------------
    // file ops used by context sheet + selection bar
    // ------------------------------------------------------------------

    private fun startDownload(f: TdApi.File) {
        if (f.local.isDownloadingCompleted || f.local.isDownloadingActive) return
        val dl = TdApi.DownloadFile()
        dl.fileId = f.id
        dl.priority = 16
        dl.offset = 0
        dl.limit = 0
        dl.synchronous = false
        Td.send(dl) { }
    }

    private fun saveToDownloads(path: String, name: String): Boolean {
        return try {
            val values = android.content.ContentValues().apply {
                put(android.provider.MediaStore.Downloads.DISPLAY_NAME, name)
                put(android.provider.MediaStore.Downloads.MIME_TYPE,
                    FileTypeIcons.mimeFor(name).takeIf { it != "*/*" } ?: "application/octet-stream")
            }
            val uri = contentResolver.insert(
                android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values
            ) ?: return false
            contentResolver.openOutputStream(uri)?.use { out ->
                File(path).inputStream().use { it.copyTo(out) }
            } ?: return false
            true
        } catch (_: Exception) {
            false
        }
    }

    /** FileProvider URI covering TDLib storage too (falls back to cache copy). */
    private fun shareableUri(path: String, displayName: String?): Uri {
        val f = File(path)
        return try {
            FileProvider.getUriForFile(this, "$packageName.fileprovider", f)
        } catch (_: Exception) {
            val dir = File(cacheDir, "share").apply { mkdirs() }
            val target = File(dir, displayName ?: f.name)
            try {
                if (!target.exists() || target.length() != f.length()) {
                    f.inputStream().use { input -> target.outputStream().use { input.copyTo(it) } }
                }
                FileProvider.getUriForFile(this, "$packageName.fileprovider", target)
            } catch (_: Exception) {
                FileProvider.getUriForFile(this, "$packageName.fileprovider", f)
            }
        }
    }

    private fun cleanShareDir() {
        try {
            val dir = File(cacheDir, "share")
            val cutoff = System.currentTimeMillis() - 24L * 60 * 60 * 1000
            dir.listFiles()?.forEach { if (it.lastModified() < cutoff) it.delete() }
        } catch (_: Exception) {}
    }

    private fun saveSingle(item: Media.Item) {
        val f = item.mainFile() ?: return
        val name = item.fileName() ?: "telecloud_file"
        if (f.local.isDownloadingCompleted) {
            val ok = saveToDownloads(f.local.path, name)
            Toast.makeText(this,
                if (ok) R.string.saved_to_downloads else R.string.err_td, Toast.LENGTH_SHORT).show()
        } else {
            pendingSaves[f.id] = name
            startDownload(f)
            Toast.makeText(this, R.string.wait_download, Toast.LENGTH_SHORT).show()
        }
    }

    private fun saveSelected() {
        val list = synchronized(displayItems) {
            displayItems.filter { it.messageId in selected }
        }
        if (list.isEmpty()) return
        var queued = 0
        var saved = 0
        for (item in list) {
            val f = item.mainFile() ?: continue
            val name = item.fileName() ?: "telecloud_file"
            if (f.local.isDownloadingCompleted) {
                if (saveToDownloads(f.local.path, name)) saved++
            } else {
                pendingSaves[f.id] = name
                startDownload(f)
                queued++
            }
        }
        exitSelection()
        val msg = when {
            saved > 0 && queued > 0 -> getString(R.string.saved_n_fmt, saved) +
                " + " + getString(R.string.preparing_share)
            saved > 0 -> getString(R.string.saved_n_fmt, saved)
            queued > 0 -> getString(R.string.preparing_share)
            else -> getString(R.string.nothing_saved)
        }
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }

    private fun shareSingle(item: Media.Item) {
        val f = item.mainFile() ?: return
        if (f.local.isDownloadingCompleted) {
            launchShare(listOf(f.local.path to (item.fileName() ?: "file")))
        } else {
            val batch = PendingShare()
            batch.waiting.add(f.id)
            pendingShares[f.id] = batch
            startDownload(f)
            Toast.makeText(this, R.string.wait_download, Toast.LENGTH_SHORT).show()
        }
    }

    private fun shareSelected() {
        val list = synchronized(displayItems) {
            displayItems.filter { it.messageId in selected }
        }
        if (list.isEmpty()) return
        val batch = PendingShare()
        var ready = 0
        for (item in list) {
            val f = item.mainFile() ?: continue
            if (f.local.isDownloadingCompleted) {
                batch.files.add(f.local.path to (item.fileName() ?: "file"))
                ready++
            } else {
                batch.waiting.add(f.id)
                pendingShares[f.id] = batch
                startDownload(f)
            }
        }
        exitSelection()
        if (batch.waiting.isEmpty()) {
            launchShare(batch)
        } else {
            Toast.makeText(this, R.string.preparing_share, Toast.LENGTH_SHORT).show()
        }
    }

    private fun launchShare(batch: PendingShare) {
        if (batch.files.isEmpty()) {
            Toast.makeText(this, R.string.nothing_saved, Toast.LENGTH_SHORT).show()
            return
        }
        launchShare(batch.files)
    }

    private fun launchShare(filesIn: List<Pair<String, String>>) {
        if (filesIn.isEmpty()) {
            Toast.makeText(this, R.string.nothing_saved, Toast.LENGTH_SHORT).show()
            return
        }
        cleanShareDir()
        val files = filesIn.take(SHARE_CAP)
        val uris = ArrayList<Uri>(files.size)
        for ((path, name) in files) uris.add(shareableUri(path, name))
        val intent = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).apply {
                type = FileTypeIcons.mimeFor(files[0].second)
                putExtra(Intent.EXTRA_STREAM, uris[0])
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "*/*"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        try {
            if (uris.size == SHARE_CAP && filesIn.size > SHARE_CAP) {
                Toast.makeText(this, getString(R.string.share_ready_capped, SHARE_CAP),
                    Toast.LENGTH_SHORT).show()
            }
            startActivity(Intent.createChooser(intent, getString(R.string.share)))
        } catch (_: Exception) {
            Toast.makeText(this, R.string.err_td, Toast.LENGTH_SHORT).show()
        }
    }

    private fun deleteSingle(item: Media.Item) {
        AlertDialog.Builder(this)
            .setTitle(R.string.delete)
            .setMessage(getString(R.string.delete_file_q, item.fileName() ?: ""))
            .setPositiveButton(R.string.delete) { _, _ ->
                Td.send(TdApi.DeleteMessages().apply {
                    chatId = this@FolderTabsActivity.chatId
                    messageIds = longArrayOf(item.messageId)
                    revoke = true
                }) { obj ->
                    runOnUiThread {
                        if (obj is TdApi.Error) {
                            Toast.makeText(this, R.string.err_td, Toast.LENGTH_SHORT).show()
                        } else {
                            synchronized(items) { items.removeAll { it.messageId == item.messageId } }
                            rebuildRows()
                            adapter.notifyDataSetChanged()
                            checkEmpty()
                        }
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun deleteSelected() {
        val ids = selected.toLongArray()
        if (ids.isEmpty()) return
        AlertDialog.Builder(this)
            .setTitle(R.string.delete)
            .setMessage(getString(R.string.delete_selected_q, ids.size))
            .setPositiveButton(R.string.delete) { _, _ ->
                Td.send(TdApi.DeleteMessages().apply {
                    chatId = this@FolderTabsActivity.chatId
                    messageIds = ids
                    revoke = true
                }) { obj ->
                    runOnUiThread {
                        if (obj is TdApi.Error) {
                            Toast.makeText(this, R.string.err_td, Toast.LENGTH_SHORT).show()
                        } else {
                            val n = ids.size
                            synchronized(items) {
                                val gone = ids.toHashSet()
                                items.removeAll { it.messageId in gone }
                            }
                            exitSelection()
                            rebuildRows()
                            adapter.notifyDataSetChanged()
                            checkEmpty()
                            Toast.makeText(this, getString(R.string.deleted_n_fmt, n),
                                Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun openWithItem(item: Media.Item) {
        val f = item.mainFile() ?: return
        if (f.local.isDownloadingCompleted) {
            showOpenWithSheet(f.local.path, item.fileName())
        } else {
            pendingOpenWithFileId = f.id
            pendingOpenWithName = item.fileName()
            startDownload(f)
            Toast.makeText(this, R.string.wait_download, Toast.LENGTH_SHORT).show()
        }
    }

    // ------------------------------------------------------------------
    // premium sheets: open-with / context / details
    // ------------------------------------------------------------------

    private fun showOpenWithSheet(path: String, displayName: String?) {
        val mime = FileTypeIcons.mimeFor(displayName)
        val uri = shareableUri(path, displayName)
        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        val pm = packageManager
        val apps = try {
            pm.queryIntentActivities(viewIntent, 0)
        } catch (_: Exception) { emptyList() }
        val self = packageName
        val matches = apps.filter { it.activityInfo.packageName != self }
            .distinctBy { it.activityInfo.packageName }

        val sheet = BottomSheetDialog(this, R.style.Theme_TeleCloud)
        val v = layoutInflater.inflate(R.layout.sheet_open_with, null as ViewGroup?)
        sheet.setContentView(v)
        sheet.behavior.peekHeight = resources.displayMetrics.heightPixels / 2 + 200
        cleanShareDir()
        sheet.show()

        val icon = v.findViewById<ImageView>(R.id.owFileIcon)
        icon.setImageResource(FileTypeIcons.iconFor(displayName))
        icon.setColorFilter(FileTypeIcons.tintFor(this, displayName))
        icon.background = FileTypeIcons.iconBackground(this, displayName)
        v.findViewById<TextView>(R.id.owFileName).text = displayName ?: "file"

        val grid = v.findViewById<android.widget.GridLayout>(R.id.owGrid)
        val empty = v.findViewById<TextView>(R.id.owEmpty)
        val more = v.findViewById<TextView>(R.id.owMore)
        grid.removeAllViews()

        if (matches.isEmpty()) empty.visibility = View.VISIBLE
        val density = resources.displayMetrics.density
        for (ai in matches.take(11)) {
            val tile = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding((6 * density).toInt(), (10 * density).toInt(), (6 * density).toInt(), (4 * density).toInt())
            }
            val img = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams((48 * density).toInt(), (48 * density).toInt())
                setImageDrawable(ai.loadIcon(pm))
                background = ContextCompat.getDrawable(this@FolderTabsActivity, R.drawable.bg_app_tile)
                val pad = (10 * density).toInt()
                setPadding(pad, pad, pad, pad)
                clipToOutline = true
            }
            val label = TextView(this).apply {
                text = ai.loadLabel(pm)
                textSize = 10f
                maxLines = 2
                gravity = Gravity.CENTER
                setTextColor(ContextCompat.getColor(this@FolderTabsActivity, R.color.appTextSecondary))
                setPadding(0, (5 * density).toInt(), 0, 0)
            }
            tile.addView(img)
            tile.addView(label, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
            tile.setOnClickListener {
                sheet.dismiss()
                try {
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, mime)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        setPackage(ai.activityInfo.packageName)
                    }
                    grantUriPermission(ai.activityInfo.packageName, uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    startActivity(intent)
                } catch (_: Exception) {
                    Toast.makeText(this, R.string.no_app_open, Toast.LENGTH_SHORT).show()
                }
            }
            val lp = android.widget.GridLayout.LayoutParams()
            lp.width = 0
            lp.columnSpec = android.widget.GridLayout.spec(
                android.widget.GridLayout.UNDEFINED, 1, android.widget.GridLayout.FILL, 1f)
            grid.addView(tile, lp)
        }

        more.setOnClickListener {
            sheet.dismiss()
            try {
                startActivity(Intent.createChooser(viewIntent, displayName ?: getString(R.string.open_with)))
            } catch (_: Exception) {
                Toast.makeText(this, R.string.no_app_open, Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** One tappable row inside a premium action sheet. */
    private fun actionRow(iconRes: Int, title: String, value: String? = null,
                          tint: Int? = null, onClick: (() -> Unit)? = null): View {
        val v = layoutInflater.inflate(R.layout.item_action_row, null)
        v.findViewById<ImageView>(R.id.rowIcon).apply {
            setImageResource(iconRes)
            setColorFilter(tint ?: ContextCompat.getColor(this@FolderTabsActivity, R.color.primary))
        }
        v.findViewById<TextView>(R.id.rowTitle).text = title
        value?.let { v.findViewById<TextView>(R.id.rowValue).text = it }
        if (onClick != null) v.setOnClickListener { onClick() }
        return v
    }

    private fun sheetHeader(v: View, item: Media.Item, sub: String) {
        val icon = v.findViewById<ImageView>(R.id.actionHeadIcon)
        icon.setImageResource(FileTypeIcons.iconFor(item.fileName()))
        icon.setColorFilter(FileTypeIcons.tintFor(this, item.fileName()))
        icon.background = FileTypeIcons.iconBackground(this, item.fileName())
        v.findViewById<TextView>(R.id.actionHeadTitle).text = item.fileName() ?: "file"
        v.findViewById<TextView>(R.id.actionHeadSub).text = sub
    }

    private fun showContextSheet(item: Media.Item) {
        performHapticSafe()
        val sheet = BottomSheetDialog(this, R.style.Theme_TeleCloud)
        val v = layoutInflater.inflate(R.layout.sheet_actions, null as ViewGroup?)
        sheet.setContentView(v)
        sheet.behavior.peekHeight = resources.displayMetrics.heightPixels / 2
        sheet.show()

        val f = item.mainFile()
        sheetHeader(v, item, Media.formatBytes(item.sizeBytes()) +
            (if (f != null && f.local.isDownloadingCompleted) "" else " • " + getString(R.string.preparing_share)))

        val rowsBox = v.findViewById<LinearLayout>(R.id.actionRows)
        rowsBox.addView(actionRow(R.drawable.ic_view, getString(R.string.ctx_view)) {
            sheet.dismiss(); openViewerFor(item)
        })
        rowsBox.addView(actionRow(R.drawable.ic_open_with, getString(R.string.ctx_open_with)) {
            sheet.dismiss(); openWithItem(item)
        })
        rowsBox.addView(actionRow(R.drawable.ic_info, getString(R.string.ctx_details)) {
            sheet.dismiss(); showInfoSheet(item)
        })
        rowsBox.addView(actionRow(R.drawable.ic_download, getString(R.string.ctx_save)) {
            sheet.dismiss(); saveSingle(item)
        })
        rowsBox.addView(actionRow(R.drawable.ic_share, getString(R.string.ctx_share)) {
            sheet.dismiss(); shareSingle(item)
        })
        rowsBox.addView(actionRow(R.drawable.ic_select_all, getString(R.string.ctx_select)) {
            sheet.dismiss()
            selectionMode = true
            selected.clear()
            selected.add(item.messageId)
            notifySelection()
            adapter.notifyDataSetChanged()
        })
        rowsBox.addView(actionRow(R.drawable.ic_delete, getString(R.string.ctx_delete),
            tint = ContextCompat.getColor(this, R.color.cat_album)) {
            sheet.dismiss(); deleteSingle(item)
        })
    }

    private fun showInfoSheet(item: Media.Item) {
        val sheet = BottomSheetDialog(this, R.style.Theme_TeleCloud)
        val v = layoutInflater.inflate(R.layout.sheet_actions, null as ViewGroup?)
        sheet.setContentView(v)
        sheet.behavior.peekHeight = resources.displayMetrics.heightPixels / 2
        sheet.show()

        sheetHeader(v, item, FileTypeIcons.mimeOf(item))

        val rowsBox = v.findViewById<LinearLayout>(R.id.actionRows)
        val labelColor = ContextCompat.getColor(this, R.color.appTextSecondary)
        fun infoRow(title: String, value: String) =
            actionRow(R.drawable.ic_info, title, value, tint = labelColor)
        rowsBox.addView(infoRow(getString(R.string.info_name), item.fileName() ?: "—"))
        rowsBox.addView(infoRow(getString(R.string.info_type), FileTypeIcons.mimeOf(item)))
        rowsBox.addView(infoRow(getString(R.string.info_size), Media.formatBytes(item.sizeBytes())))
        // resolution
        val res = when {
            item.photo != null -> item.photo.sizes.lastOrNull()?.let { "${it.width}×${it.height}" }
            item.video != null -> "${item.video.width}×${item.video.height}"
            item.animation != null -> "${item.animation.width}×${item.animation.height}"
            else -> null
        }
        if (res != null) rowsBox.addView(infoRow(getString(R.string.info_res), res))
        // duration
        val dur = when {
            item.video != null -> item.video.duration
            item.animation != null -> item.animation.duration
            item.audio != null -> item.audio.duration
            item.voice != null -> item.voice.duration
            else -> 0
        }
        if (dur > 0) rowsBox.addView(infoRow(getString(R.string.info_dur), Media.formatDuration(dur)))
        rowsBox.addView(infoRow(getString(R.string.info_date), Media.formatDate(item.date)))
        if (item.albumId != 0L) {
            val n = synchronized(items) { items.count { it.albumId == item.albumId } }
            rowsBox.addView(infoRow(getString(R.string.info_album), getString(R.string.n_files_fmt, n)))
        }
        // quick actions at the bottom of the details sheet
        rowsBox.addView(actionRow(R.drawable.ic_open_with, getString(R.string.ctx_open_with)) {
            sheet.dismiss(); openWithItem(item)
        })
    }

    // ------------------------------------------------------------------
    // view holders (activity level — Kotlin forbids nested classes in inner)
    // ------------------------------------------------------------------

    abstract class VH(v: View) : RecyclerView.ViewHolder(v) {
        open val selectBox: View? = v.findViewById(R.id.selectBox)
        open val selectCheck: View? = v.findViewById(R.id.selectCheck)
    }

    class MediaVH(v: View) : VH(v) {
        val image: ImageView = v.findViewById(R.id.thumb)
        val videoBadge: View = v.findViewById(R.id.videoBadge)
        val duration: TextView = v.findViewById(R.id.durationText)
        val countBadge: TextView = v.findViewById(R.id.countBadge)
        val collapseChip: TextView = v.findViewById(R.id.collapseChip)
    }

    class DocVH(v: View) : VH(v) {
        val icon: ImageView = v.findViewById(R.id.fileIcon)
        val name: TextView = v.findViewById(R.id.fileName)
        val collapseChip: TextView = v.findViewById(R.id.collapseChip)
    }

    class StackVH(v: View) : VH(v) {
        val cover: ImageView = v.findViewById(R.id.stackCover)
        val docIcon: ImageView = v.findViewById(R.id.stackDocIcon)
        val count: TextView = v.findViewById(R.id.stackCount)
    }

    // ------------------------------------------------------------------
    // adapter
    // ------------------------------------------------------------------

    inner class MediaAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        override fun getItemViewType(position: Int): Int = when (rows[position]) {
            is Row.Stack -> 2
            is Row.Doc -> 1
            else -> 0
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            return when (viewType) {
                2 -> StackVH(layoutInflater.inflate(R.layout.item_album_stack, parent, false))
                1 -> DocVH(layoutInflater.inflate(R.layout.item_file, parent, false))
                else -> MediaVH(layoutInflater.inflate(R.layout.item_media, parent, false))
            }
        }

        override fun getItemCount() = rows.size

        fun updateProgress(fileId: Int, pct: Int) {
            // lightweight: refresh visible children only (low RAM)
            val rv = findViewById<RecyclerView>(R.id.mediaRecycler)
            for (i in 0 until rv.childCount) {
                val pos = rv.getChildAdapterPosition(rv.getChildAt(i))
                if (pos < 0 || pos >= rows.size) continue
                val row = rows[pos]
                val it = (row as? Row.Doc)?.item ?: continue
                val f = it.mainFile()
                if (f != null && f.id == fileId) {
                    rv.getChildViewHolder(rv.getChildAt(i))?.let { vh ->
                        (vh as? DocVH)?.name?.text = "${it.fileName()} · $pct%"
                    }
                }
            }
        }

        override fun onBindViewHolder(holderIn: RecyclerView.ViewHolder, position: Int) {
            val row = rows[position]
            when {
                holderIn is MediaVH && row is Row.Cell -> {
                    val item = row.item
                    // square cell
                    val side = lm.width / lm.spanCount
                    holderIn.image.layoutParams.height = side

                    bindThumb(holderIn, item)

                    holderIn.videoBadge.visibility = if (item.isVideo) View.VISIBLE else View.GONE
                    if (item.isVideo) {
                        val dur = item.video?.duration ?: item.animation?.duration ?: 0
                        holderIn.duration.text = Media.formatDuration(dur)
                    }

                    // album count badge when this tile sits inside a visible album run
                    val hasAlbumNeighbors = item.albumId != 0L &&
                        (position > 0 && rows[position - 1] is Row.Cell && (rows[position - 1] as Row.Cell).item.albumId == item.albumId ||
                         position < rows.size - 1 && rows[position + 1] is Row.Cell && (rows[position + 1] as Row.Cell).item.albumId == item.albumId)
                    holderIn.countBadge.visibility = if (hasAlbumNeighbors) View.VISIBLE else View.GONE
                    if (hasAlbumNeighbors) {
                        val run = synchronized(items) { items.count { it.albumId == item.albumId } }
                        holderIn.countBadge.text = getString(R.string.n_files_fmt, run)
                    }

                    holderIn.collapseChip.visibility = if (row.collapseFor != null) View.VISIBLE else View.GONE
                    if (row.collapseFor != null) {
                        holderIn.collapseChip.text = getString(R.string.n_files_fmt, synchronized(items) { items.count { it.albumId == row.collapseFor } })
                        holderIn.collapseChip.setOnClickListener { v ->
                            collapseAlbum(row.collapseFor)
                        }
                    }

                    bindSelection(holderIn, item)
                    holderIn.itemView.setOnClickListener {
                        if (selectionMode) toggleSelect(item, position)
                        else openViewerFor(item)
                    }
                    holderIn.itemView.setOnLongClickListener {
                        if (!selectionMode) showContextSheet(item)
                        true
                    }
                }
                holderIn is DocVH && row is Row.Doc -> {
                    val item = row.item
                    val tint = FileTypeIcons.tintFor(this@FolderTabsActivity, item.fileName())
                    holderIn.icon.setImageResource(FileTypeIcons.iconFor(item.fileName()))
                    holderIn.icon.clearColorFilter()
                    holderIn.icon.setColorFilter(tint)
                    holderIn.name.text = item.fileName() ?: "file"

                    holderIn.collapseChip.visibility = if (row.collapseFor != null) View.VISIBLE else View.GONE
                    if (row.collapseFor != null) {
                        holderIn.collapseChip.text = getString(R.string.n_files_fmt, synchronized(items) { items.count { it.albumId == row.collapseFor } })
                        holderIn.collapseChip.setOnClickListener { v ->
                            collapseAlbum(row.collapseFor)
                        }
                    }

                    bindSelection(holderIn, item)
                    holderIn.itemView.setOnClickListener {
                        if (selectionMode) toggleSelect(item, position)
                        else openViewerFor(item)
                    }
                    holderIn.itemView.setOnLongClickListener {
                        if (!selectionMode) showContextSheet(item)
                        true
                    }
                }
                holderIn is StackVH && row is Row.Stack -> {
                    val members = row.members
                    val cover = members.firstOrNull()
                    val side = lm.width / lm.spanCount
                    holderIn.itemView.layoutParams.height = side
                    holderIn.itemView.requestLayout()

                    if (cover != null && !cover.isDocument) {
                        holderIn.cover.visibility = View.VISIBLE
                        holderIn.docIcon.visibility = View.GONE
                        val path = requestThumb(cover)
                        val thumbDim = if (Prefs.hqThumbs(this@FolderTabsActivity)) 360 else 220
                        if (path != null) {
                            Glide.with(this@FolderTabsActivity)
                                .load(File(path))
                                .override(thumbDim, thumbDim)
                                .centerCrop()
                                .diskCacheStrategy(DiskCacheStrategy.RESOURCE)
                                .into(holderIn.cover)
                        } else {
                            val mini = cover.photo?.minithumbnail ?: cover.video?.minithumbnail
                            val bmp = Td.minithumbnail(mini?.data)
                            if (bmp != null) holderIn.cover.setImageBitmap(bmp)
                            else holderIn.cover.setImageResource(R.color.appThumb)
                        }
                    } else if (cover != null) {
                        holderIn.cover.visibility = View.GONE
                        holderIn.docIcon.visibility = View.VISIBLE
                        val tint = FileTypeIcons.tintFor(this@FolderTabsActivity, cover.fileName())
                        holderIn.docIcon.setImageResource(FileTypeIcons.iconFor(cover.fileName()))
                        holderIn.docIcon.setColorFilter(tint)
                    }

                    holderIn.count.text = getString(R.string.n_files_fmt, members.size)

                    holderIn.itemView.setOnClickListener {
                        performHapticSafe()
                        expandAlbum(cover?.albumId ?: 0L)
                    }
                    holderIn.itemView.setOnLongClickListener {
                        if (!selectionMode) {
                            performHapticSafe()
                            selectionMode = true
                            selected.clear()
                            for (m in members) selected.add(m.messageId)
                            notifySelection()
                            adapter.notifyDataSetChanged()
                            true
                        } else false
                    }
                }
            }
        }

        private fun bindSelection(holder: VH, item: Media.Item) {
            holder.selectBox?.visibility = if (selectionMode) View.VISIBLE else View.GONE
            holder.selectCheck?.visibility = if (selected.contains(item.messageId)) View.VISIBLE else View.INVISIBLE
            if (selectionMode) holder.selectBox?.setBackgroundColor(
                if (selected.contains(item.messageId)) 0xCC2AABEE.toInt() else 0x66000000
            )
        }

        private fun toggleSelect(item: Media.Item, position: Int) {
            if (selected.contains(item.messageId)) selected.remove(item.messageId)
            else selected.add(item.messageId)
            if (selected.isEmpty()) exitSelection()
            else notifySelection()
            adapter.notifyItemChanged(position)
        }
    }

    private fun performHapticSafe() {
        if (Prefs.haptics(this)) {
            try { window.decorView.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY) } catch (_: Exception) {}
        }
    }

    /**
     * Open the premium viewer on the FLAT display list (album members
     * included, current sort + search order), so prev/next keeps working.
     */
    private fun openViewerFor(item: Media.Item) {
        val ids = synchronized(displayItems) { displayItems.map { it.messageId }.toLongArray() }
        startActivity(Intent(this, ViewerActivity::class.java).apply {
            putExtra("chatId", chatId)
            putExtra("startId", item.messageId)
            putExtra("ids", ids)
            putExtra("tab", currentTab?.name ?: "")
        })
    }

    private fun notifySelection() {
        selectionBar.visibility = if (selectionMode) View.VISIBLE else View.GONE
        selCount.text = getString(R.string.selected_count, selected.size)
        findViewById<TextView>(R.id.folderTitle).text =
            if (selected.isEmpty()) title_ else getString(R.string.selected_count, selected.size)
    }

    private fun exitSelection() {
        selectionMode = false
        selected.clear()
        notifySelection()
        rebuildRows()
        adapter.notifyDataSetChanged()
    }

    override fun onBackPressed() {
        if (selectionMode) {
            exitSelection()
            return
        }
        if (searchBar.visibility == View.VISIBLE) {
            searchBar.visibility = View.GONE
            clearSearch()
            return
        }
        super.onBackPressed()
    }
}
