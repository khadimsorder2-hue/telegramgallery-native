package com.md.clouddrive

import android.content.Context
import android.content.Intent
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import com.bumptech.glide.Glide
import org.drinkless.tdlib.TdApi
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Immich-inspired "On This Day" Cloud Memories + Ken Burns Slideshow (v35.4):
 * - Matches photos from today's Month/Day in prior years (or falls back to Cloud Highlights)
 * - Smooth Ken Burns zoom animation + subtle ambient blurred backdrop (API 31+ RenderEffect)
 */
class MemoriesActivity : AppCompatActivity() {

    companion object {
        fun open(ctx: Context) {
            ctx.startActivity(Intent(ctx, MemoriesActivity::class.java))
        }
    }

    data class MemoryItem(
        val chatId: Long,
        val messageId: Long,
        val fileId: Int,
        val dateSec: Int,
        val folderTitle: String,
        val isOnThisDay: Boolean
    )

    private lateinit var backdrop: ImageView
    private lateinit var photoView: ImageView
    private lateinit var titleView: TextView
    private lateinit var subtitleView: TextView
    private lateinit var counterView: TextView
    private lateinit var playPauseBtn: ImageButton
    private lateinit var progress: ProgressBar
    private lateinit var emptyView: TextView

    private val items = mutableListOf<MemoryItem>()
    private var idx = 0
    private var playing = true
    private val uiHandler = Handler(Looper.getMainLooper())
    private val slideRunnable = Runnable {
        if (playing && items.size > 1) {
            idx = (idx + 1) % items.size
            showCurrent()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_memories)

        backdrop = findViewById(R.id.memBackdrop)
        photoView = findViewById(R.id.memPhoto)
        titleView = findViewById(R.id.memTitle)
        subtitleView = findViewById(R.id.memSubtitle)
        counterView = findViewById(R.id.memCounter)
        playPauseBtn = findViewById(R.id.memPlayPauseBtn)
        progress = findViewById(R.id.memProgress)
        emptyView = findViewById(R.id.memEmpty)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                backdrop.setRenderEffect(RenderEffect.createBlurEffect(48f, 48f, Shader.TileMode.CLAMP))
            } catch (_: Exception) {}
        }

        findViewById<View>(R.id.memBackBtn).setOnClickListener { finish() }
        findViewById<View>(R.id.memPrevBtn).setOnClickListener {
            if (items.isNotEmpty()) {
                idx = (idx - 1 + items.size) % items.size
                showCurrent()
            }
        }
        findViewById<View>(R.id.memNextBtn).setOnClickListener {
            if (items.isNotEmpty()) {
                idx = (idx + 1) % items.size
                showCurrent()
            }
        }
        playPauseBtn.setOnClickListener {
            playing = !playing
            playPauseBtn.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
            if (playing) scheduleNext() else uiHandler.removeCallbacks(slideRunnable)
        }

        loadMemoriesAsync()
    }

    override fun onDestroy() {
        super.onDestroy()
        uiHandler.removeCallbacks(slideRunnable)
    }

    private fun loadMemoriesAsync() {
        Thread {
            val todayCal = Calendar.getInstance()
            val tMonth = todayCal.get(Calendar.MONTH)
            val tDay = todayCal.get(Calendar.DAY_OF_MONTH)
            val tYear = todayCal.get(Calendar.YEAR)

            val exactMatches = mutableListOf<MemoryItem>()
            val highlights = mutableListOf<MemoryItem>()

            try {
                if (Td.ensureReady(10)) {
                    val chats = mutableListOf<Pair<Long, String>>()
                    val savedId = Td.savedChatId()
                    if (savedId != 0L) chats.add(savedId to getString(R.string.saved_messages))
                    for (f in Prefs.folders(this)) {
                        if (f.chatId != 0L && chats.none { it.first == f.chatId }) {
                            chats.add(f.chatId to f.title)
                        }
                    }
                    val cal = Calendar.getInstance()
                    for ((cid, name) in chats.take(10)) {
                        val req = TdApi.SearchChatMessages().apply {
                            this.chatId = cid
                            this.query = ""
                            this.fromMessageId = 0L
                            this.offset = 0
                            this.limit = 50
                            this.filter = TdApi.SearchMessagesFilterPhoto()
                        }
                        val res = Td.cast<TdApi.FoundChatMessages>(Td.sendSync(req, 10)) ?: continue
                        for (m in res.messages) {
                            val photo = (m.content as? TdApi.MessagePhoto)?.photo ?: continue
                            val best = photo.sizes.maxByOrNull { it.width * it.height }?.photo ?: continue
                            cal.timeInMillis = m.date.toLong() * 1000L
                            val sameDayPastYear =
                                cal.get(Calendar.MONTH) == tMonth &&
                                cal.get(Calendar.DAY_OF_MONTH) == tDay &&
                                cal.get(Calendar.YEAR) < tYear
                            val item = MemoryItem(cid, m.id, best.id, m.date, name, sameDayPastYear)
                            if (sameDayPastYear) exactMatches.add(item)
                            else if (highlights.size < 25) highlights.add(item)
                        }
                    }
                }
            } catch (_: Exception) {}

            val chosen = if (exactMatches.isNotEmpty()) exactMatches else highlights
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                progress.visibility = View.GONE
                items.clear()
                items.addAll(chosen)
                if (items.isEmpty()) {
                    emptyView.visibility = View.VISIBLE
                    subtitleView.text = "Upload photos to Cloud to unlock memories"
                } else {
                    titleView.text = if (exactMatches.isNotEmpty()) "✨ On This Day" else "✨ Cloud Highlights"
                    idx = 0
                    showCurrent()
                }
            }
        }.start()
    }

    private fun showCurrent() {
        uiHandler.removeCallbacks(slideRunnable)
        val item = items.getOrNull(idx) ?: return
        counterView.text = "${idx + 1} / ${items.size}"
        val dateStr = SimpleDateFormat("dd MMM yyyy", Locale.getDefault()).format(Date(item.dateSec.toLong() * 1000L))
        subtitleView.text = "$dateStr  •  ${item.folderTitle}"

        Thread {
            val file = Td.downloadFileBlocking(item.chatId, item.messageId, item.fileId, 15)
            val path = file?.local?.path
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (!path.isNullOrBlank() && File(path).exists()) {
                    val f = File(path)
                    Glide.with(this).load(f).into(backdrop)
                    Glide.with(this).load(f).into(photoView)
                    // Smooth Ken Burns zoom animation
                    photoView.animate().cancel()
                    photoView.scaleX = 1.0f
                    photoView.scaleY = 1.0f
                    photoView.animate().scaleX(1.10f).scaleY(1.10f).setDuration(4600L).start()
                }
                if (playing) scheduleNext()
            }
        }.start()
    }

    private fun scheduleNext() {
        uiHandler.removeCallbacks(slideRunnable)
        if (items.size > 1) {
            uiHandler.postDelayed(slideRunnable, 4800L)
        }
    }
}
