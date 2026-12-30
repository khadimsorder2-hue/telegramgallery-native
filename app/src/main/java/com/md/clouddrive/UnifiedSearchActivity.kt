package com.md.clouddrive

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.drinkless.tdlib.TdApi
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Global Unified Search (v35.3):
 * Searches simultaneously across Telegram Cloud folders, Local Device storage, and #Color Tags.
 */
class UnifiedSearchActivity : AppCompatActivity() {

    companion object {
        const val X_QUERY = "query"
        fun open(ctx: Context, initialQuery: String = "") {
            ctx.startActivity(Intent(ctx, UnifiedSearchActivity::class.java).apply {
                putExtra(X_QUERY, initialQuery)
            })
        }
    }

    enum class Filter(val label: String) {
        ALL("All"),
        CLOUD("Cloud"),
        LOCAL("Local"),
        PHOTOS("Photos"),
        VIDEOS("Videos"),
        DOCS("Docs"),
        TAGS("#Tags")
    }

    data class SearchResult(
        val isCloud: Boolean,
        val title: String,
        val subtitle: String,
        val emoji: String,
        val category: String, // photo, video, doc, audio, tag
        val chatId: Long = 0L,
        val messageId: Long = 0L,
        val localPath: String = ""
    )

    private lateinit var searchInput: EditText
    private lateinit var clearBtn: ImageButton
    private lateinit var chipRow: LinearLayout
    private lateinit var progress: ProgressBar
    private lateinit var statusText: TextView
    private lateinit var recycler: RecyclerView
    private lateinit var emptyText: TextView

    private var activeFilter = Filter.ALL
    private var allResults = listOf<SearchResult>()
    private var visibleResults = listOf<SearchResult>()
    private val uiHandler = Handler(Looper.getMainLooper())
    private val searchGen = AtomicInteger(0)
    private val bgExecutor = Executors.newSingleThreadExecutor()
    private val adapter = ResultAdapter()
    private var debounceRunnable: Runnable? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        setContentView(R.layout.activity_unified_search)

        searchInput = findViewById(R.id.usSearchInput)
        clearBtn = findViewById(R.id.usClearBtn)
        chipRow = findViewById(R.id.usChipRow)
        progress = findViewById(R.id.usProgress)
        statusText = findViewById(R.id.usStatusText)
        recycler = findViewById(R.id.usRecycler)
        emptyText = findViewById(R.id.usEmptyText)

        findViewById<View>(R.id.usBackBtn).setOnClickListener { finish() }
        clearBtn.setOnClickListener {
            searchInput.setText("")
            allResults = emptyList()
            applyFilter()
        }

        recycler.layoutManager = LinearLayoutManager(this)
        recycler.adapter = adapter

        buildSmartAlbumsRow()
        buildChips()

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val q = s?.toString()?.trim().orEmpty()
                clearBtn.visibility = if (q.isNotEmpty()) View.VISIBLE else View.GONE
                debounceRunnable?.let { uiHandler.removeCallbacks(it) }
                val r = Runnable { runUnifiedSearch(q) }
                debounceRunnable = r
                uiHandler.postDelayed(r, 260L)
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        searchInput.setOnEditorActionListener { v, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                debounceRunnable?.let { uiHandler.removeCallbacks(it) }
                runUnifiedSearch(v.text.toString().trim())
                true
            } else false
        }

        val initQ = intent.getStringExtra(X_QUERY)?.trim().orEmpty()
        if (initQ.isNotEmpty()) {
            searchInput.setText(initQ)
            searchInput.setSelection(initQ.length)
            runUnifiedSearch(initQ)
        } else {
            searchInput.requestFocus()
        }
        ThemeHelper.applyActivitySkin(this)
    }

    override fun onDestroy() {
        super.onDestroy()
        bgExecutor.shutdownNow()
    }

    private fun buildSmartAlbumsRow() {
        val row = findViewById<LinearLayout>(R.id.usSmartAlbumsRow) ?: return
        row.removeAllViews()
        val dp = resources.displayMetrics.density
        val light = ThemeHelper.isLight(this)
        val accent = ThemeHelper.accentColor(this)

        for (alb in DynamicAlbumManager.all(this)) {
            val pill = TextView(this).apply {
                text = alb.name
                textSize = 11.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(if (light) ThemeHelper.TEXT_PRIMARY_LIGHT else Color.parseColor("#E2E8F0"))
                background = ThemeHelper.roundedRect(
                    if (light) ThemeHelper.SURFACE_TONAL_LIGHT else Color.parseColor("#182538"),
                    14f * dp
                )
                setPadding((11 * dp).toInt(), (5 * dp).toInt(), (11 * dp).toInt(), (5 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = (6 * dp).toInt() }
                setOnClickListener {
                    activeFilter = Filter.values().firstOrNull { it.name == alb.filterName } ?: Filter.ALL
                    buildChips()
                    searchInput.setText(alb.query)
                    searchInput.setSelection(alb.query.length)
                    runUnifiedSearch(alb.query)
                }
            }
            row.addView(pill)
        }

        // "+ Save Album" button
        val savePill = TextView(this).apply {
            text = "＋ Save Smart Album"
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(accent)
            setPadding((10 * dp).toInt(), (5 * dp).toInt(), (10 * dp).toInt(), (5 * dp).toInt())
            setOnClickListener {
                val curQ = searchInput.text?.toString()?.trim().orEmpty()
                PremiumSheet.showInput(
                    this@UnifiedSearchActivity,
                    "Save Dynamic Smart Album",
                    "Saves filter (${activeFilter.label}) + query (${curQ.ifBlank { "All" }})",
                    "Album name (e.g. Receipts)",
                    "",
                    "Save"
                ) { name ->
                    DynamicAlbumManager.save(this@UnifiedSearchActivity, name, curQ, activeFilter.name)
                    buildSmartAlbumsRow()
                }
            }
        }
        row.addView(savePill)
    }

    private fun matchesQueryOrRegex(target: String, query: String): Boolean {
        if (query.isEmpty()) return true
        if (query.length >= 3 && query.startsWith("/") && query.endsWith("/")) {
            val pat = query.substring(1, query.length - 1)
            return try {
                Regex(pat, RegexOption.IGNORE_CASE).containsMatchIn(target)
            } catch (_: Exception) {
                target.contains(query, ignoreCase = true)
            }
        }
        return target.contains(query, ignoreCase = true)
    }

    private fun buildChips() {
        chipRow.removeAllViews()
        val dp = resources.displayMetrics.density
        val light = ThemeHelper.isLight(this)
        val accent = ThemeHelper.accentColor(this)
        for (f in Filter.values()) {
            val active = f == activeFilter
            val tv = TextView(this).apply {
                text = f.label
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
                    light -> ThemeHelper.roundedRect(ThemeHelper.SURFACE_TONAL_LIGHT, 18f * dp)
                    else -> ThemeHelper.roundedRect(Color.parseColor("#162232"), 18f * dp)
                }
                setPadding((13 * dp).toInt(), (7 * dp).toInt(), (13 * dp).toInt(), (7 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = (7 * dp).toInt() }
                setOnClickListener {
                    activeFilter = f
                    buildChips()
                    applyFilter()
                }
            }
            chipRow.addView(tv)
        }
    }

    private fun runUnifiedSearch(query: String) {
        val gen = searchGen.incrementAndGet()
        if (query.isEmpty() && activeFilter != Filter.TAGS) {
            progress.visibility = View.GONE
            statusText.text = "Type to search across Telegram Cloud, Device Files & #Tags"
            allResults = emptyList()
            applyFilter()
            return
        }
        progress.visibility = View.VISIBLE
        statusText.text = "Searching Cloud, Device & #Tags…"

        bgExecutor.execute {
            val found = mutableListOf<SearchResult>()

            // 1. Tag matches
            try {
                for (t in TagManager.searchTagged(this, query)) {
                    found.add(
                        SearchResult(
                            isCloud = true,
                            title = t.title,
                            subtitle = "Cloud  •  ${t.tags.joinToString(" ")}",
                            emoji = "🏷️",
                            category = "tag",
                            chatId = t.chatId,
                            messageId = t.messageId
                        )
                    )
                }
            } catch (_: Exception) {}

            // 2. Local device quick scan (top user directories, capped for speed)
            if (query.isNotEmpty()) {
                val qLow = query.lowercase()
                val root = Environment.getExternalStorageDirectory()
                val scanDirs = listOf("Download", "DCIM", "Documents", "Pictures", "Movies", "Music", "Telegram")
                    .map { File(root, it) }
                    .filter { it.exists() && it.isDirectory }
                var localCount = 0
                fun walk(dir: File, depth: Int) {
                    if (depth > 3 || localCount >= 60 || searchGen.get() != gen) return
                    val children = dir.listFiles() ?: return
                    for (f in children) {
                        if (localCount >= 60 || searchGen.get() != gen) return
                        if (f.name.startsWith(".")) continue
                        if (f.isDirectory) {
                            walk(f, depth + 1)
                        } else if (matchesQueryOrRegex(f.name, query)) {
                            val ext = f.extension.lowercase()
                            val (cat, em) = when (ext) {
                                "jpg", "jpeg", "png", "webp", "gif", "heic" -> "photo" to "🖼️"
                                "mp4", "mkv", "mov", "webm", "avi" -> "video" to "🎬"
                                "mp3", "m4a", "wav", "ogg", "flac" -> "audio" to "🎵"
                                else -> "doc" to "📄"
                            }
                            found.add(
                                SearchResult(
                                    isCloud = false,
                                    title = f.name,
                                    subtitle = "Local  •  ${f.parentFile?.name ?: "Device"}  •  ${Media.formatBytes(f.length())}",
                                    emoji = em,
                                    category = cat,
                                    localPath = f.absolutePath
                                )
                            )
                            localCount++
                        }
                    }
                }
                for (d in scanDirs) walk(d, 0)
            }

            // 3. Telegram Cloud search across Saved Messages + Cloud Folders
            if (query.isNotEmpty() && Td.ensureReady(4)) {
                try {
                    val chatIds = mutableListOf<Pair<Long, String>>()
                    val savedId = Td.savedChatId()
                    if (savedId != 0L) chatIds.add(savedId to getString(R.string.saved_messages))
                    for (f in Prefs.folders(this)) {
                        if (f.chatId != 0L && chatIds.none { it.first == f.chatId }) {
                            chatIds.add(f.chatId to f.title)
                        }
                    }
                    for ((cid, folderTitle) in chatIds.take(12)) {
                        if (searchGen.get() != gen) break
                        val req = TdApi.SearchChatMessages().apply {
                            this.chatId = cid
                            this.query = query
                            this.fromMessageId = 0L
                            this.offset = 0
                            this.limit = 20
                            this.filter = TdApi.SearchMessagesFilterEmpty()
                        }
                        val res = Td.sendSync(req, 6)
                        val msgs = Td.cast<TdApi.FoundChatMessages>(res)?.messages ?: continue
                        for (m in msgs) {
                            val item = parseCloudItem(m, folderTitle) ?: continue
                            found.add(item)
                        }
                    }
                } catch (_: Exception) {}
            }

            if (searchGen.get() != gen) return@execute
            runOnUiThread {
                progress.visibility = View.GONE
                allResults = found
                applyFilter()
            }
        }
    }

    private fun parseCloudItem(m: TdApi.Message, folderTitle: String): SearchResult? {
        return when (val c = m.content) {
            is TdApi.MessagePhoto -> SearchResult(
                true,
                c.caption?.text?.takeIf { it.isNotBlank() } ?: "Photo_${m.id}.jpg",
                "Cloud  •  $folderTitle",
                "🖼️",
                "photo",
                chatId = m.chatId,
                messageId = m.id
            )
            is TdApi.MessageVideo -> SearchResult(
                true,
                c.video.fileName.ifBlank { c.caption?.text?.takeIf { it.isNotBlank() } ?: "Video_${m.id}.mp4" },
                "Cloud  •  $folderTitle  •  ${Media.formatBytes(c.video.video.expectedSize)}",
                "🎬",
                "video",
                chatId = m.chatId,
                messageId = m.id
            )
            is TdApi.MessageDocument -> SearchResult(
                true,
                c.document.fileName.ifBlank { "Document_${m.id}" },
                "Cloud  •  $folderTitle  •  ${Media.formatBytes(c.document.document.expectedSize)}",
                "📄",
                "doc",
                chatId = m.chatId,
                messageId = m.id
            )
            is TdApi.MessageAudio -> SearchResult(
                true,
                c.audio.title.ifBlank { c.audio.fileName.ifBlank { "Audio_${m.id}" } },
                "Cloud  •  $folderTitle",
                "🎵",
                "audio",
                chatId = m.chatId,
                messageId = m.id
            )
            else -> null
        }
    }

    private fun applyFilter() {
        visibleResults = when (activeFilter) {
            Filter.ALL -> allResults
            Filter.CLOUD -> allResults.filter { it.isCloud }
            Filter.LOCAL -> allResults.filter { !it.isCloud }
            Filter.PHOTOS -> allResults.filter { it.category == "photo" }
            Filter.VIDEOS -> allResults.filter { it.category == "video" }
            Filter.DOCS -> allResults.filter { it.category == "doc" }
            Filter.TAGS -> allResults.filter { it.category == "tag" }
        }
        statusText.text = if (visibleResults.isEmpty()) {
            if (searchInput.text.isNullOrBlank()) "Type to search across Telegram Cloud, Device Files & #Tags"
            else "0 results in ${activeFilter.label}"
        } else {
            "${visibleResults.size} result(s) found"
        }
        emptyText.visibility = if (visibleResults.isEmpty() && !searchInput.text.isNullOrBlank()) View.VISIBLE else View.GONE
        adapter.notifyDataSetChanged()
    }

    private fun openResult(r: SearchResult) {
        if (r.isCloud) {
            startActivity(Intent(this, ViewerActivity::class.java).apply {
                putExtra("chatId", r.chatId)
                putExtra("startId", r.messageId)
                putExtra("ids", longArrayOf(r.messageId))
            })
        } else if (r.localPath.isNotEmpty()) {
            when (r.category) {
                "photo", "video", "audio" -> LocalMediaViewerActivity.open(this, listOf(r.localPath), 0)
                else -> {
                    val ext = r.localPath.substringAfterLast('.', "").lowercase()
                    if (ext == "pdf") PdfViewerActivity.open(this, r.localPath, r.title)
                    else if (ext == "zip") ZipViewerActivity.open(this, r.localPath, r.title)
                    else UniversalFileViewerActivity.open(this, r.localPath, r.title)
                }
            }
        }
    }

    inner class ResultAdapter : RecyclerView.Adapter<ResultAdapter.VH>() {
        inner class VH(val row: LinearLayout, val emoji: TextView, val title: TextView, val sub: TextView) : RecyclerView.ViewHolder(row)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val dp = resources.displayMetrics.density
            val light = ThemeHelper.isLight(this@UnifiedSearchActivity)
            val row = LinearLayout(this@UnifiedSearchActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((10 * dp).toInt(), (11 * dp).toInt(), (10 * dp).toInt(), (11 * dp).toInt())
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            val em = TextView(this@UnifiedSearchActivity).apply {
                textSize = 24f
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams((42 * dp).toInt(), (42 * dp).toInt()).apply {
                    marginEnd = (12 * dp).toInt()
                }
            }
            val col = LinearLayout(this@UnifiedSearchActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val t = TextView(this@UnifiedSearchActivity).apply {
                textSize = 14.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(if (light) ThemeHelper.TEXT_PRIMARY_LIGHT else Color.WHITE)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            }
            val s = TextView(this@UnifiedSearchActivity).apply {
                textSize = 11.5f
                setTextColor(if (light) ThemeHelper.TEXT_SECONDARY_LIGHT else Color.parseColor("#8FA0B5"))
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
            col.addView(t)
            col.addView(s)
            row.addView(em)
            row.addView(col)
            return VH(row, em, t, s)
        }

        override fun getItemCount(): Int = visibleResults.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = visibleResults[position]
            holder.emoji.text = item.emoji
            holder.title.text = item.title
            holder.sub.text = item.subtitle
            UiPolish.attachSpringPress(holder.row, 0.97f)
            holder.row.setOnClickListener { openResult(item) }
        }
    }
}
