package com.md.clouddrive

import android.content.Intent
import android.os.Bundle
import android.view.*
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import org.drinkless.tdlib.TdApi
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Native photo grid (Google-Photos style 3 columns, 2dp gap).
 * Thumbnails come from TDLib's own downloaded thumbnail files — no web.
 */
class GalleryActivity : AppCompatActivity() {

    companion object {
        const val PAGE = 50
    }

    private var chatId = 0L
    private var title_ = ""
    private lateinit var adapter: MediaAdapter
    private val items = mutableListOf<MediaItem>()
    private var loading = false
    private var endReached = false
    private val thumbCache = ConcurrentHashMap<Int, String>() // msgId -> local thumb path

    data class MediaItem(
        val messageId: Long,
        val date: Int,
        val photo: TdApi.Photo?,
        val video: TdApi.Video?
    ) {
        val isVideo: Boolean get() = video != null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_gallery)
        setSupportActionBar(findViewById(R.id.toolbar))
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        chatId = intent.getLongExtra("chatId", 0L)
        title_ = intent.getStringExtra("title") ?: ""
        title = title_

        val recycler = findViewById<RecyclerView>(R.id.mediaRecycler)
        adapter = MediaAdapter()
        val lm = GridLayoutManager(this, 3)
        recycler.layoutManager = lm
        recycler.adapter = adapter
        recycler.addItemDecoration(GridSpacing(2))

        recycler.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                if (dy <= 0 || loading || endReached) return
                val visible = lm.childCount
                val total = lm.itemCount
                val first = lm.findFirstVisibleItemPosition()
                if (first + visible + 9 >= total) loadMore()
            }
        })

        Td.init(applicationContext)
        loadMore()
    }

    override fun onSupportNavigateUp(): Boolean { finish(); return true }

    private fun loadMore() {
        if (loading || endReached) return
        loading = true
        val from = items.lastOrNull()?.messageId ?: 0L
        Thread {
            val req = TdApi.SearchChatMessages()
            req.chatId = chatId
            req.query = ""
            req.fromMessageId = from
            req.offset = 0
            req.limit = PAGE
            req.filter = TdApi.SearchMessagesFilterPhotoAndVideo()
            val res = Td.cast<TdApi.FoundChatMessages>(Td.sendSync(req, 60))
            runOnUiThread {
                loading = false
                if (res == null) { endReached = true; return@runOnUiThread }
                if (res.messages.isEmpty()) { endReached = true; return@runOnUiThread }
                val start = items.size
                for (m in res.messages) {
                    when (val c = m.content) {
                        is TdApi.MessagePhoto -> items.add(MediaItem(m.id, m.date, c.photo, null))
                        is TdApi.MessageVideo -> items.add(MediaItem(m.id, m.date, null, c.video))
                    }
                }
                // dedupe by id (album grouping may repeat)
                val seen = HashSet<Long>()
                items.removeAll { !seen.add(it.messageId) }
                adapter.notifyDataSetChanged()
                if (res.messages.size < PAGE) endReached = true
            }
        }.start()
    }

    /** Ask TDLib to download the small thumbnail into its file cache. */
    private fun requestThumb(item: MediaItem): String? {
        thumbCache[item.messageId.toInt()]?.let { return it }
        val sizes = item.photo?.sizes ?: item.video?.thumbnail?.let { listOf(it) }
        // pick smallest photo size >= 90px, or the video thumbnail
        var best: TdApi.File? = null
        if (item.photo != null) {
            var bestW = Int.MAX_VALUE
            for (s in item.photo.sizes) {
                if (s.photo != null && s.width >= 90 && s.width < bestW) { bestW = s.width; best = s.photo }
            }
            if (best == null) item.photo.sizes.lastOrNull()?.let { best = it.photo }
        } else {
            best = item.video?.thumbnail?.file
        }
        val file = best ?: return null
        if (file.local.isDownloadingCompleted) {
            thumbCache[item.messageId.toInt()] = file.local.path
            return file.local.path
        }
        // async download, adapter will refresh via update
        val dl = TdApi.DownloadFile()
        dl.fileId = file.id
        dl.priority = 4
        dl.offset = 0
        dl.limit = 0
        dl.synchronous = false
        Td.send(dl) { obj -> if (obj is TdApi.File) onThumbReady(obj) }
        return null
    }

    private fun onThumbReady(f: TdApi.File) {
        if (!f.local.isDownloadingCompleted) return
        // find which message this file belongs to; simplest: refresh visible
        runOnUiThread { adapter.notifyDataSetChanged() }
    }

    // ---- Adapter ----
    inner class MediaAdapter : RecyclerView.Adapter<MediaAdapter.VH>() {
        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val image: android.widget.ImageView = v.findViewById(R.id.thumb)
            val videoBadge: TextView = v.findViewById(R.id.videoBadge)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(layoutInflater.inflate(R.layout.item_media, parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            val path = requestThumb(item)
            if (path != null) {
                Glide.with(this@GalleryActivity)
                    .load(File(path))
                    .override(300, 300)
                    .centerCrop()
                    .into(holder.image)
            } else {
                holder.image.setImageResource(R.color.thumb_placeholder)
            }
            holder.videoBadge.visibility = if (item.isVideo) View.VISIBLE else View.GONE
            holder.itemView.setOnClickListener {
                startActivity(Intent(this@GalleryActivity, ViewerActivity::class.java).apply {
                    putExtra("chatId", chatId)
                    putExtra("fromId", item.messageId)
                })
            }
        }
    }
}
