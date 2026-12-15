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
 * + Google-Photos-style grid with selection, album stacking,
 * inline download progress and doc overlays.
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
    private val items = mutableListOf<Media.Item>()
    private var loading = false
    private var endReached = false
    private val thumbCache = ConcurrentHashMap<Long, String>()
    private val downloadProgress = ConcurrentHashMap<Int, Int>() // fileId -> percent

    // selection mode
    private var selectionMode = false
    private val selected = HashSet<Long>()

    private lateinit var chipRow: LinearLayout
    private lateinit var loadingView: View
    private lateinit var emptyView: TextView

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
        Td.fileProgressListener = { f ->
            val pct = if (f.size > 0) (f.local.downloadedSize * 100 / f.size).toInt() else 0
            downloadProgress[f.id] = pct
            runOnUiThread { adapter.updateProgress(f.id, pct) }
        }

        loadMore()
    }

    override fun onDestroy() {
        super.onDestroy()
        Td.fileProgressListener = null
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
                buildChips()
                switchTab()
            }
            chipRow.addView(chip)
            (chip.layoutParams as LinearLayout.LayoutParams).marginEnd = 12
        }
    }

    private fun styleChip(chip: TextView, active: Boolean) {
        chip.background = ContextCompat.getDrawable(this, if (active) R.drawable.bg_chip_active else R.drawable.bg_chip)
        chip.setTextColor(if (active) 0xFF0E1621.toInt() else 0xCCFFFFFF.toInt())
    }

    private fun switchTab() {
        items.clear()
        adapter.notifyDataSetChanged()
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

            runOnUiThread {
                loading = false
                loadingView.visibility = View.GONE
                if (res == null) { endReached = true; checkEmpty(); return@runOnUiThread }
                val seen = items.map { it.messageId }.toHashSet()
                for (m in fetched) {
                    val it = Media.Item.fromMessage(m) ?: continue
                    if (!itemMatches(it)) continue
                    if (seen.add(it.messageId)) items.add(it)
                }
                adapter.notifyDataSetChanged()
                if (fetched.isEmpty() || fetched.size < PAGE) endReached = true
                checkEmpty()
            }
        }.start()
    }

    private fun checkEmpty() {
        emptyView.visibility = if (items.isEmpty() && endReached) View.VISIBLE else View.GONE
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
    // adapter
    // ------------------------------------------------------------------

    inner class MediaAdapter : RecyclerView.Adapter<MediaAdapter.VH>() {

        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val image: ImageView = v.findViewById(R.id.thumb)
            val videoBadge: View = v.findViewById(R.id.videoBadge)
            val duration: TextView = v.findViewById(R.id.durationText)
            val albumBadge: View = v.findViewById(R.id.albumBadge)
            val docOverlay: View = v.findViewById(R.id.docOverlay)
            val docName: TextView = v.findViewById(R.id.docName)
            val docSize: TextView = v.findViewById(R.id.docSize)
            val selectBox: View = v.findViewById(R.id.selectBox)
            val selectCheck: View = v.findViewById(R.id.selectCheck)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(layoutInflater.inflate(R.layout.item_media, parent, false))

        override fun getItemCount() = items.size

        fun updateProgress(fileId: Int, pct: Int) {
            // lightweight: refresh visible children only (low RAM)
            val rv = findViewById<RecyclerView>(R.id.mediaRecycler)
            for (i in 0 until rv.childCount) {
                val pos = rv.getChildAdapterPosition(rv.getChildAt(i))
                if (pos < 0) continue
                val holder = rv.getChildViewHolder(rv.getChildAt(i)) as? VH ?: continue
                // docs show percent inside name row
                if (pos < items.size) {
                    val it = items[pos]
                    val f = it.mainFile()
                    if (f != null && f.id == fileId && it.isDocument) {
                        holder.docSize.text = getString(R.string.downloading_pct, pct)
                    }
                }
            }
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]

            // square cell
            val side = lm.width / lm.spanCount
            holder.image.layoutParams.height = side

            val path = requestThumb(item)
            val thumbDim = if (Prefs.hqThumbs(this@FolderTabsActivity)) 360 else 220
            if (path != null) {
                Glide.with(this@FolderTabsActivity)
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
                else holder.image.setImageResource(R.color.thumb_placeholder)
            }

            holder.videoBadge.visibility = if (item.isVideo) View.VISIBLE else View.GONE
            if (item.isVideo) {
                val dur = item.video?.duration ?: item.animation?.duration ?: 0
                holder.duration.text = Media.formatDuration(dur)
            }

            val hasAlbumNeighbors = item.albumId != 0L &&
                (position > 0 && items[position - 1].albumId == item.albumId ||
                 position < items.size - 1 && items[position + 1].albumId == item.albumId)
            holder.albumBadge.visibility = if (hasAlbumNeighbors) View.VISIBLE else View.GONE

            val showDoc = item.isDocument || item.isAudio
            holder.docOverlay.visibility = if (showDoc) View.VISIBLE else View.GONE
            if (showDoc) {
                holder.docName.text = item.fileName()
                holder.docSize.text = Media.formatBytes(item.sizeBytes())
            }

            // selection
            holder.selectBox.visibility = if (selectionMode) View.VISIBLE else View.GONE
            holder.selectCheck.visibility = if (selected.contains(item.messageId)) View.VISIBLE else View.INVISIBLE
            if (selectionMode) holder.selectBox.setBackgroundColor(
                if (selected.contains(item.messageId)) 0xCC2AABEE.toInt() else 0x66000000
            )

            holder.itemView.setOnClickListener {
                if (selectionMode) {
                    if (selected.contains(item.messageId)) selected.remove(item.messageId)
                    else selected.add(item.messageId)
                    if (selected.isEmpty()) exitSelection()
                    else notifySelection()
                    adapter.notifyItemChanged(position)
                } else {
                    openViewer(position)
                }
            }
            holder.itemView.setOnLongClickListener {
                if (!selectionMode) {
                    selectionMode = true
                    selected.clear()
                    selected.add(item.messageId)
                    notifySelection()
                    adapter.notifyDataSetChanged()
                }
                true
            }
        }
    }

    private fun openViewer(position: Int) {
        val ids = items.map { it.messageId }.toLongArray()
        startActivity(Intent(this, ViewerActivity::class.java).apply {
            putExtra("chatId", chatId)
            putExtra("startId", ids[position])
            putExtra("ids", ids)
            putExtra("tab", currentTab?.name ?: "")
        })
    }

    private fun notifySelection() {
        title = if (selected.isEmpty()) title_
        else getString(R.string.selected_count, selected.size)
        // action bar area: use folder title text
        findViewById<TextView>(R.id.folderTitle).text =
            if (selected.isEmpty()) title_ else getString(R.string.selected_count, selected.size)
    }

    private fun exitSelection() {
        selectionMode = false
        selected.clear()
        notifySelection()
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
