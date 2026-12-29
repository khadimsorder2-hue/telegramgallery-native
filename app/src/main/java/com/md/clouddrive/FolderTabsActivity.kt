package com.md.clouddrive

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.*
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import org.drinkless.tdlib.TdApi
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Premium folder browser: category chips at the top
 * (All / Media / Albums / Photos / Videos / Audio / Archive / Docs)
 * + Google-Photos-style grid with selection, album stacking with
 * tap-to-expand, inline download progress and premium file type tiles.
 */
class FolderTabsActivity : AppCompatActivity() {

    companion object {
        const val PAGE = 60
        // extra keys
        const val X_CHAT = "chatId"
        const val X_TITLE = "title"
        const val X_CATEGORY = "category"
    }

    private var chatId = 0L
    private var title_ = ""
    private var category: Media.Category? = null
    private var currentTab: Media.Category? = null   // null = ALL (any file)

    private lateinit var adapter: MediaAdapter
    private lateinit var lm: GridLayoutManager
    private val items = mutableListOf<Media.Item>()          // flat, anti-chronological
    private val rows = mutableListOf<Row>()                  // display rows (stacks expanded/collapsed)
    private val expandedAlbums = HashSet<Long>()
    private val recoveredAlbums = HashSet<Long>()
    private var loading = false
    private var endReached = false
    private val thumbCache = ConcurrentHashMap<Long, String>()
    private val downloadProgress = ConcurrentHashMap<Int, Int>() // fileId -> percent

    // selection mode
    private var selectionMode = false
    private val selected = HashSet<Long>()

    private val fileListener: (TdApi.File) -> Unit = { f -> onFileUpdate(f) }

    private lateinit var chipRow: LinearLayout
    private lateinit var loadingView: View
    private lateinit var emptyView: TextView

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

        chipRow = findViewById(R.id.chipRow)
        loadingView = findViewById(R.id.loadingView)
        emptyView = findViewById(R.id.emptyView)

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

        Td.init(applicationContext)
        Td.addFileListener(fileListener)

        loadMore()
    }

    private fun onFileUpdate(f: TdApi.File) {
        val pct = if (f.size > 0) (f.local.downloadedSize * 100 / f.size).toInt() else 0
        downloadProgress[f.id] = pct
        runOnUiThread { adapter.updateProgress(f.id, pct) }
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
        emptyView.visibility = if (rows.isEmpty() && endReached) View.VISIBLE else View.GONE
    }

    // ------------------------------------------------------------------
    // display rows (album stacking + expansion)
    // ------------------------------------------------------------------

    private fun rebuildRows() {
        synchronized(items) {
            rows.clear()
            var i = 0
            while (i < items.size) {
                val it = items[i]
                if (it.albumId != 0L && it.albumId !in expandedAlbums) {
                    var j = i
                    while (j < items.size && items[j].albumId == it.albumId) j++
                    rows.add(Row.Stack(items.subList(i, j).toList()))
                    i = j
                } else {
                    val collapseFor = if (it.albumId != 0L &&
                        (i == 0 || items[i - 1].albumId != it.albumId)) it.albumId else null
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
                        val run = items.count { it.albumId == item.albumId }
                        holderIn.countBadge.text = getString(R.string.n_files_fmt, run)
                    }

                    holderIn.collapseChip.visibility = if (row.collapseFor != null) View.VISIBLE else View.GONE
                    if (row.collapseFor != null) {
                        holderIn.collapseChip.text = getString(R.string.n_files_fmt, items.count { it.albumId == row.collapseFor })
                        holderIn.collapseChip.setOnClickListener { v ->
                            v.setOnClickListener(null)
                            collapseAlbum(row.collapseFor)
                        }
                    }

                    bindSelection(holderIn, item)
                    holderIn.itemView.setOnClickListener {
                        if (selectionMode) toggleSelect(item, position)
                        else openViewerFor(item)
                    }
                    holderIn.itemView.setOnLongClickListener {
                        if (!selectionMode) startSelection(item) else false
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
                        holderIn.collapseChip.text = getString(R.string.n_files_fmt, items.count { it.albumId == row.collapseFor })
                        holderIn.collapseChip.setOnClickListener { v ->
                            v.setOnClickListener(null)
                            collapseAlbum(row.collapseFor)
                        }
                    }

                    bindSelection(holderIn, item)
                    holderIn.itemView.setOnClickListener {
                        if (selectionMode) toggleSelect(item, position)
                        else openViewerFor(item)
                    }
                    holderIn.itemView.setOnLongClickListener {
                        if (!selectionMode) startSelection(item) else false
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

        private fun startSelection(item: Media.Item): Boolean {
            selectionMode = true
            selected.clear()
            selected.add(item.messageId)
            notifySelection()
            adapter.notifyDataSetChanged()
            return true
        }
    }

    private fun performHapticSafe() {
        if (Prefs.haptics(this)) {
            try { window.decorView.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY) } catch (_: Exception) {}
        }
    }

    /**
     * Open the premium viewer on the FLAT list (all files, album members
     * included), so prev/next keeps working inside AND beyond the album.
     */
    private fun openViewerFor(item: Media.Item) {
        val ids = synchronized(items) { items.map { it.messageId }.toLongArray() }
        startActivity(Intent(this, ViewerActivity::class.java).apply {
            putExtra("chatId", chatId)
            putExtra("startId", item.messageId)
            putExtra("ids", ids)
            putExtra("tab", currentTab?.name ?: "")
        })
    }

    private fun notifySelection() {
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
        super.onBackPressed()
    }
}
