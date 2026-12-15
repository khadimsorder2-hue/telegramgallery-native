package com.md.clouddrive

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.bumptech.glide.Glide
import org.drinkless.tdlib.TdApi
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Full-screen media viewer with swipe paging.
 * Downloads full-size files via TDLib directly from Telegram.
 */
class ViewerActivity : AppCompatActivity() {

    private var chatId = 0L
    private var fromId = 0L
    private lateinit var pager: ViewPager2
    private lateinit var counter: TextView
    private lateinit var adapter: ViewerAdapter
    private val items = mutableListOf<GalleryActivity.MediaItem>()
    private val fullPaths = ConcurrentHashMap<Long, String>()
    @Volatile private var pageCbRegistered = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_viewer)
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION)

        chatId = intent.getLongExtra("chatId", 0L)
        fromId = intent.getLongExtra("fromId", 0L)
        pager = findViewById(R.id.pager)
        counter = findViewById(R.id.counter)
        adapter = ViewerAdapter()
        pager.adapter = adapter

        Thread { loadItems() }.start()
    }

    private fun loadItems() {
        val req = TdApi.SearchChatMessages()
        req.chatId = chatId
        req.fromMessageId = fromId
        req.limit = 40
        req.filter = TdApi.SearchMessagesFilterPhotoAndVideo()
        val res = Td.cast<TdApi.FoundChatMessages>(Td.sendSync(req, 60))
        runOnUiThread {
            if (res == null) {
                Toast.makeText(this, R.string.err_td, Toast.LENGTH_SHORT).show()
                finish(); return@runOnUiThread
            }
            items.clear()
            for (m in res.messages) {
                when (val c = m.content) {
                    is TdApi.MessagePhoto -> items.add(GalleryActivity.MediaItem(m.id, m.date, c.photo, null))
                    is TdApi.MessageVideo -> items.add(GalleryActivity.MediaItem(m.id, m.date, null, c.video))
                }
            }
            adapter.notifyDataSetChanged()
            counter.text = getString(R.string.counter, 1, items.size)
            if (!pageCbRegistered) {
                pageCbRegistered = true
                pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                    override fun onPageSelected(position: Int) {
                        counter.text = getString(R.string.counter, position + 1, items.size)
                        downloadFull(items.getOrNull(position))
                    }
                })
            }
            downloadFull(items.firstOrNull())
        }
    }

    /** Download the full-quality file for viewing. */
    private fun downloadFull(item: GalleryActivity.MediaItem?) {
        item ?: return
        val file: TdApi.File? = when {
            item.photo != null -> {
                var best: TdApi.PhotoSize? = null
                for (s in item.photo.sizes) {
                    if (s.type == "x") best = s
                }
                best?.photo ?: item.photo.sizes.lastOrNull()?.photo
            }
            item.video != null -> item.video.video
            else -> null
        }
        file ?: return
        if (file.local.isDownloadingCompleted) {
            fullPaths[item.messageId] = file.local.path
            runOnUiThread { adapter.notifyDataSetChanged() }
            return
        }
        if (file.local.isDownloadingActive) return
        val dl = TdApi.DownloadFile()
        dl.fileId = file.id
        dl.priority = 16
        dl.limit = 0
        dl.synchronous = false
        Td.send(dl) { obj ->
            if (obj is TdApi.File && obj.local.isDownloadingCompleted) {
                fullPaths[item.messageId] = obj.local.path
                runOnUiThread { adapter.notifyDataSetChanged() }
            }
        }
    }

    inner class ViewerAdapter : RecyclerView.Adapter<ViewerAdapter.VH>() {
        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val image: ImageView = v.findViewById(R.id.fullImage)
            val videoNote: TextView = v.findViewById(R.id.videoNote)
            val videoView: VideoView = v.findViewById(R.id.videoView)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(layoutInflater.inflate(R.layout.item_viewer, parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            val path = fullPaths[item.messageId]
            if (path != null && item.photo != null) {
                holder.videoView.visibility = View.GONE
                holder.videoNote.visibility = View.GONE
                holder.image.visibility = View.VISIBLE
                Glide.with(this@ViewerActivity).load(File(path)).fitCenter().into(holder.image)
            } else if (path != null && item.video != null) {
                holder.image.visibility = View.GONE
                holder.videoNote.visibility = View.GONE
                holder.videoView.visibility = View.VISIBLE
                holder.videoView.setVideoPath(path)
                holder.videoView.start()
            } else {
                holder.image.visibility = View.VISIBLE
                holder.videoView.visibility = View.GONE
                holder.image.setImageResource(R.color.thumb_placeholder)
                holder.videoNote.visibility = if (item.isVideo) View.VISIBLE else View.GONE
            }
        }
    }
}
