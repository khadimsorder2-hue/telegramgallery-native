package com.md.clouddrive

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.drinkless.tdlib.TdApi
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Telegram-Drive-inspired Saved Links / Bookmarks Hub (v35.4):
 * Extracts all web URLs saved in Saved Messages & Cloud Folders for 1-tap Open / Copy / Stream.
 */
class SavedLinksActivity : AppCompatActivity() {

    companion object {
        fun open(ctx: Context) {
            ctx.startActivity(Intent(ctx, SavedLinksActivity::class.java))
        }
    }

    data class LinkItem(
        val url: String,
        val domain: String,
        val snippet: String,
        val folderTitle: String,
        val dateSec: Int
    )

    private lateinit var subtitleView: TextView
    private lateinit var progress: ProgressBar
    private lateinit var recycler: RecyclerView
    private lateinit var emptyView: TextView
    private val links = mutableListOf<LinkItem>()
    private val adapter = LinkAdapter()
    private val urlRegex = Regex("""https?://[^\s<>"]+""", RegexOption.IGNORE_CASE)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        setContentView(R.layout.activity_saved_links)

        subtitleView = findViewById(R.id.slSubtitle)
        progress = findViewById(R.id.slProgress)
        recycler = findViewById(R.id.slRecycler)
        emptyView = findViewById(R.id.slEmpty)

        findViewById<View>(R.id.slBackBtn).setOnClickListener { finish() }
        recycler.layoutManager = LinearLayoutManager(this)
        recycler.adapter = adapter

        ThemeHelper.applyActivitySkin(this)
        loadLinksAsync()
    }

    private fun loadLinksAsync() {
        Thread {
            val found = mutableListOf<LinkItem>()
            val seen = HashSet<String>()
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
                    for ((cid, folderTitle) in chats.take(10)) {
                        val req = TdApi.SearchChatMessages().apply {
                            this.chatId = cid
                            this.query = ""
                            this.fromMessageId = 0L
                            this.offset = 0
                            this.limit = 50
                            this.filter = TdApi.SearchMessagesFilterUrl()
                        }
                        val res = Td.cast<TdApi.FoundChatMessages>(Td.sendSync(req, 10)) ?: continue
                        for (m in res.messages) {
                            val text = extractMessageText(m)
                            for (match in urlRegex.findAll(text)) {
                                val u = match.value.trimEnd('.', ',', ')', ']')
                                if (seen.add(u)) {
                                    val host = try { Uri.parse(u).host?.removePrefix("www.") ?: "Web" } catch (_: Exception) { "Web" }
                                    val cleanSnippet = text.replace(u, "").trim().ifBlank { u }
                                    found.add(LinkItem(u, host, cleanSnippet, folderTitle, m.date))
                                }
                            }
                        }
                    }
                }
            } catch (_: Exception) {}

            found.sortByDescending { it.dateSec }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                progress.visibility = View.GONE
                links.clear()
                links.addAll(found)
                subtitleView.text = "${links.size} saved link(s)"
                emptyView.visibility = if (links.isEmpty()) View.VISIBLE else View.GONE
                adapter.notifyDataSetChanged()
            }
        }.start()
    }

    private fun extractMessageText(m: TdApi.Message): String {
        return when (val c = m.content) {
            is TdApi.MessageText -> c.text?.text ?: ""
            is TdApi.MessagePhoto -> c.caption?.text ?: ""
            is TdApi.MessageVideo -> c.caption?.text ?: ""
            is TdApi.MessageDocument -> c.caption?.text ?: ""
            else -> ""
        }
    }

    inner class LinkAdapter : RecyclerView.Adapter<LinkAdapter.VH>() {
        inner class VH(val row: LinearLayout, val domain: TextView, val snippet: TextView, val meta: TextView) : RecyclerView.ViewHolder(row)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val dp = resources.displayMetrics.density
            val light = ThemeHelper.isLight(this@SavedLinksActivity)
            val accent = ThemeHelper.accentColor(this@SavedLinksActivity)
            val row = LinearLayout(this@SavedLinksActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((8 * dp).toInt(), (12 * dp).toInt(), (8 * dp).toInt(), (12 * dp).toInt())
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            val icon = TextView(this@SavedLinksActivity).apply {
                text = "🔗"
                textSize = 24f
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams((42 * dp).toInt(), (42 * dp).toInt()).apply {
                    marginEnd = (12 * dp).toInt()
                }
            }
            val col = LinearLayout(this@SavedLinksActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val dom = TextView(this@SavedLinksActivity).apply {
                textSize = 14.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(accent)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
            val snip = TextView(this@SavedLinksActivity).apply {
                textSize = 13f
                setTextColor(if (light) ThemeHelper.TEXT_PRIMARY_LIGHT else Color.WHITE)
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
            val met = TextView(this@SavedLinksActivity).apply {
                textSize = 11f
                setTextColor(if (light) ThemeHelper.TEXT_SECONDARY_LIGHT else Color.parseColor("#8FA0B5"))
                maxLines = 1
            }
            col.addView(dom); col.addView(snip); col.addView(met)
            row.addView(icon); row.addView(col)
            return VH(row, dom, snip, met)
        }

        override fun getItemCount(): Int = links.size

        override fun onBindViewHolder(h: VH, position: Int) {
            val item = links[position]
            val dateStr = SimpleDateFormat("dd MMM", Locale.getDefault()).format(Date(item.dateSec.toLong() * 1000L))
            h.domain.text = item.domain
            h.snippet.text = item.snippet
            h.meta.text = "${item.folderTitle}  •  $dateStr  •  ${item.url}"
            UiPolish.attachSpringPress(h.row, 0.97f)
            h.row.setOnClickListener {
                val opts = mutableListOf(
                    PremiumSheet.OptionItem("Open in Browser", item.domain, "🌐"),
                    PremiumSheet.OptionItem("Copy Link", "Copy URL to clipboard", "📋"),
                    PremiumSheet.OptionItem("Stream in Video Player", "Play if direct video / M3U8 link", "🎬")
                )
                PremiumSheet.showOptions(this@SavedLinksActivity, item.domain, item.url, "🔗", opts) { which ->
                    when (which) {
                        0 -> try {
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(item.url)))
                        } catch (_: Exception) {
                            PremiumToast.make(this@SavedLinksActivity, "No browser found", Toast.LENGTH_SHORT).show()
                        }
                        1 -> {
                            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("url", item.url))
                            PremiumToast.make(this@SavedLinksActivity, "Link copied", Toast.LENGTH_SHORT).show()
                        }
                        2 -> StreamUrlPlayerActivity.open(this@SavedLinksActivity, item.url, item.domain)
                    }
                }
            }
        }
    }
}
