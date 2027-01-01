package com.md.clouddrive

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * Google Drive <-> Telegram Bridge Browser (v35.6):
 * - Borderless big-icon file/folder browser
 * - Quota overview, search, folder breadcrumbs, multi-select
 * - Copy / Move to Telegram (with automatic >1.95 GB split into 1.90 GB `.tcpartNNN` chunks)
 * - 1-Tap Whole Drive -> Telegram migration (preserving nested subfolders as `[dir:/...]`)
 * - 1-Tap Telegram Folder -> Google Drive Copy / Move (auto-merging `.tcpartNNN` split files)
 */
class GoogleDriveActivity : AppCompatActivity() {

    companion object {
        fun open(ctx: Context) {
            if (!GoogleDriveClient.isConnected(ctx)) {
                GoogleDriveSetupActivity.open(ctx)
            } else {
                ctx.startActivity(Intent(ctx, GoogleDriveActivity::class.java))
            }
        }
    }

    private val folderStack = ArrayDeque<Pair<String, String>>() // (folderId, displayName)
    private var activeFilterMode = "" // "", "shared", "starred", "recent"
    private val items = mutableListOf<GoogleDriveClient.DriveItem>()
    private val selectedIds = LinkedHashSet<String>()

    private lateinit var quotaTv: TextView
    private lateinit var breadcrumbTv: TextView
    private lateinit var searchInput: EditText
    private lateinit var recycler: RecyclerView
    private lateinit var loadingBar: ProgressBar
    private lateinit var emptyTv: TextView
    private lateinit var selectionBar: View
    private lateinit var selCountTv: TextView
    private lateinit var transferBanner: View
    private lateinit var transferTitleTv: TextView
    private lateinit var transferDetailTv: TextView
    private lateinit var transferProgress: ProgressBar
    private lateinit var adapter: DriveAdapter

    private val transferListener: (GDriveTransferEngine.TransferState) -> Unit = { st ->
        if (st.running || st.title.isNotBlank()) {
            transferBanner.visibility = View.VISIBLE
            transferTitleTv.text = st.title
            transferDetailTv.text = st.detail.ifBlank { "${st.doneFiles}/${st.totalFiles} files" }
            transferProgress.progress = st.currentFilePct.coerceIn(0, 100)
            findViewById<View>(R.id.transferCancelBtn).visibility = if (st.running) View.VISIBLE else View.GONE
            if (!st.running && st.doneFiles > 0) {
                loadCurrentFolder()
            }
        } else {
            transferBanner.visibility = View.GONE
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        setContentView(R.layout.activity_gdrive_browser)
        ThemeHelper.applyActivitySkin(this)

        folderStack.addLast("root" to "My Drive")

        quotaTv = findViewById(R.id.quotaTv)
        breadcrumbTv = findViewById(R.id.breadcrumbTv)
        searchInput = findViewById(R.id.searchInput)
        recycler = findViewById(R.id.recycler)
        loadingBar = findViewById(R.id.loadingBar)
        emptyTv = findViewById(R.id.emptyTv)
        selectionBar = findViewById(R.id.selectionBar)
        selCountTv = findViewById(R.id.selCountTv)
        transferBanner = findViewById(R.id.transferBanner)
        transferTitleTv = findViewById(R.id.transferTitleTv)
        transferDetailTv = findViewById(R.id.transferDetailTv)
        transferProgress = findViewById(R.id.transferProgress)

        findViewById<ImageButton>(R.id.backBtn).setOnClickListener { handleBackNav() }
        findViewById<View>(R.id.transferCancelBtn).setOnClickListener { GDriveTransferEngine.cancel() }
        findViewById<View>(R.id.refreshBtn).setOnClickListener {
            PremiumSheet.showOptions(
                this, "Google Drive View", "Switch Drive section", "☁️",
                listOf(
                    PremiumSheet.OptionItem("My Drive", "Browse your folders & files", "📁"),
                    PremiumSheet.OptionItem("Shared with Me", "Files shared by other people", "🤝"),
                    PremiumSheet.OptionItem("Starred", "Your starred Drive files", "⭐"),
                    PremiumSheet.OptionItem("Recent Files", "Recently modified Drive files", "🕒")
                )
            ) { idx ->
                activeFilterMode = when (idx) { 1 -> "shared"; 2 -> "starred"; 3 -> "recent"; else -> "" }
                folderStack.clear()
                folderStack.addLast("root" to when (idx) { 1 -> "Shared with Me"; 2 -> "Starred"; 3 -> "Recent"; else -> "My Drive" })
                loadCurrentFolder()
            }
        }

        findViewById<View>(R.id.newFolderBtn).setOnClickListener {
            PremiumSheet.showInput(
                this, "New Google Drive Folder",
                "Creates a folder inside ${folderStack.last().second}",
                "Folder name", "", "Create"
            ) { nm ->
                val curId = folderStack.last().first
                Thread {
                    val created = GoogleDriveClient.findOrCreateFolder(this, nm, curId)
                    runOnUiThread {
                        if (created != null) {
                            PremiumToast.make(this, "Folder \"$nm\" created", Toast.LENGTH_SHORT).show()
                            loadCurrentFolder()
                        } else {
                            PremiumToast.make(this, "Could not create folder", Toast.LENGTH_SHORT).show()
                        }
                    }
                }.start()
            }
        }

        findViewById<View>(R.id.moreBtn).setOnClickListener {
            PremiumSheet.showOptions(
                this, "Google Drive Options",
                GoogleDriveClient.savedEmail(this).ifBlank { "Connected" },
                "☁️",
                listOf(
                    PremiumSheet.OptionItem("Setup / Reconnect OAuth", "Edit Client ID or switch account", "⚙️"),
                    PremiumSheet.OptionItem("Disconnect Google Drive", "Sign out & remove local tokens", "🚪", isDanger = true)
                )
            ) { idx ->
                if (idx == 0) {
                    GoogleDriveSetupActivity.open(this)
                } else {
                    GoogleDriveClient.disconnect(this)
                    PremiumToast.make(this, "Google Drive disconnected", Toast.LENGTH_SHORT).show()
                    finish()
                }
            }
        }

        findViewById<View>(R.id.wholeDriveToTgBtn).setOnClickListener {
            promptTelegramChannelForDriveImport(wholeDrive = true, moveMode = false)
        }
        findViewById<View>(R.id.tgToDriveBtn).setOnClickListener {
            promptTelegramChannelToExportToDrive()
        }
        findViewById<View>(R.id.copyToTgBtn).setOnClickListener {
            promptTelegramChannelForDriveImport(wholeDrive = false, moveMode = false)
        }
        findViewById<View>(R.id.moveToTgBtn).setOnClickListener {
            promptTelegramChannelForDriveImport(wholeDrive = false, moveMode = true)
        }

        searchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                loadCurrentFolder()
                true
            } else false
        }

        adapter = DriveAdapter()
        recycler.layoutManager = LinearLayoutManager(this)
        recycler.adapter = adapter

        loadQuota()
        loadCurrentFolder()
    }

    override fun onStart() {
        super.onStart()
        GDriveTransferEngine.addListener(transferListener)
    }

    override fun onStop() {
        super.onStop()
        GDriveTransferEngine.removeListener(transferListener)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        handleBackNav()
    }

    private fun handleBackNav() {
        if (selectedIds.isNotEmpty()) {
            selectedIds.clear()
            updateSelectionBar()
            adapter.notifyDataSetChanged()
            return
        }
        if (folderStack.size > 1) {
            folderStack.removeLast()
            searchInput.setText("")
            loadCurrentFolder()
        } else {
            finish()
        }
    }

    private fun loadQuota() {
        Thread {
            val about = GoogleDriveClient.fetchAbout(this)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (about != null) {
                    val lim = if (about.limitBytes > 0) Media.formatBytes(about.limitBytes) else "Unlimited"
                    quotaTv.text = "${about.email} • ${Media.formatBytes(about.usageBytes)} / $lim"
                } else {
                    quotaTv.text = GoogleDriveClient.savedEmail(this).ifBlank { "Google Drive Connected" }
                }
            }
        }.start()
    }

    private fun loadCurrentFolder() {
        val cur = folderStack.last()
        val q = searchInput.text.toString().trim()
        breadcrumbTv.text = if (q.isNotEmpty()) "Search: \"$q\"" else folderStack.joinToString(" › ") { it.second }
        loadingBar.visibility = View.VISIBLE
        emptyTv.visibility = View.GONE
        selectedIds.clear()
        updateSelectionBar()

        Thread {
            val res = GoogleDriveClient.listFiles(this, folderId = cur.first, searchQuery = q, specialFilter = if (folderStack.size == 1) activeFilterMode else "")
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                loadingBar.visibility = View.GONE
                items.clear()
                items.addAll(res.items)
                adapter.notifyDataSetChanged()
                if (res.error != null) {
                    emptyTv.visibility = View.VISIBLE
                    emptyTv.text = res.error
                } else if (items.isEmpty()) {
                    emptyTv.visibility = View.VISIBLE
                    emptyTv.text = "No files in this folder"
                }
            }
        }.start()
    }

    private fun updateSelectionBar() {
        if (selectedIds.isEmpty()) {
            selectionBar.visibility = View.GONE
        } else {
            selectionBar.visibility = View.VISIBLE
            selCountTv.text = "${selectedIds.size} selected"
        }
    }

    private fun promptTelegramChannelForDriveImport(wholeDrive: Boolean, moveMode: Boolean) {
        val chosen = if (wholeDrive) emptyList() else items.filter { selectedIds.contains(it.id) }
        if (!wholeDrive && chosen.isEmpty()) return

        val folders = Prefs.folders(this)
        val targets = mutableListOf(0L to getString(R.string.saved_messages))
        folders.forEach { targets.add(it.chatId to it.title) }

        val actionLabel = when {
            wholeDrive -> "Whole Google Drive → Telegram"
            moveMode -> "Move ${chosen.size} item(s) → Telegram"
            else -> "Copy ${chosen.size} item(s) → Telegram"
        }
        val subtitle = "Files > 1.95 GB auto-split into 1.90 GB parts • Subfolders preserved as [dir:/...]"

        PremiumSheet.showOptions(
            this,
            actionLabel,
            subtitle,
            "☁️",
            targets.map { PremiumSheet.OptionItem(it.second, "Telegram Cloud Channel", "📁") }
        ) { idx ->
            val (chatId, title) = targets[idx]
            if (wholeDrive) {
                PremiumSheet.showOptions(
                    this, "Choose Mode", "Destination: $title", "☁️",
                    listOf(
                        PremiumSheet.OptionItem("Copy Whole Drive (Safe)", "Keeps all originals in Google Drive", "📥"),
                        PremiumSheet.OptionItem("Move Whole Drive", "Moves to Drive Trash after Telegram upload", "📦", isDanger = true)
                    )
                ) { mIdx ->
                    GDriveTransferEngine.startDriveToTelegram(
                        this, emptyList(), chatId, baseSubPath = "GoogleDrive",
                        moveMode = (mIdx == 1), wholeDriveRoot = true
                    )
                }
            } else {
                selectedIds.clear()
                updateSelectionBar()
                adapter.notifyDataSetChanged()
                GDriveTransferEngine.startDriveToTelegram(
                    this, chosen, chatId, baseSubPath = "", moveMode = moveMode, wholeDriveRoot = false
                )
            }
        }
    }

    private fun promptTelegramChannelToExportToDrive() {
        val folders = Prefs.folders(this)
        val sources = mutableListOf(0L to getString(R.string.saved_messages))
        folders.forEach { sources.add(it.chatId to it.title) }

        PremiumSheet.showOptions(
            this,
            "Telegram → Google Drive",
            "Will save into: ${folderStack.last().second}",
            "📤",
            sources.map { PremiumSheet.OptionItem(it.second, "Auto-merges split files & preserves subfolders", "📁") }
        ) { idx ->
            val (chatId, title) = sources[idx]
            PremiumSheet.showOptions(
                this, title, "Choose transfer mode", "📤",
                listOf(
                    PremiumSheet.OptionItem("Copy to Google Drive", "Keeps files in Telegram", "📥"),
                    PremiumSheet.OptionItem("Move to Google Drive", "Deletes from Telegram after Drive upload", "📦", isDanger = true)
                )
            ) { mIdx ->
                GDriveTransferEngine.startTelegramToDrive(
                    this, chatId, title, driveParentId = folderStack.last().first, moveMode = (mIdx == 1)
                )
            }
        }
    }

    private inner class DriveAdapter : RecyclerView.Adapter<DriveAdapter.VH>() {
        inner class VH(val row: LinearLayout, val icon: TextView, val name: TextView, val sub: TextView, val check: TextView) :
            RecyclerView.ViewHolder(row)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val dp = resources.displayMetrics.density
            val isLight = ThemeHelper.isLight(this@GoogleDriveActivity)
            val row = LinearLayout(this@GoogleDriveActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((10 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt())
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            val icon = TextView(this@GoogleDriveActivity).apply {
                textSize = 26f
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams((42 * dp).toInt(), (42 * dp).toInt()).apply {
                    marginEnd = (12 * dp).toInt()
                }
            }
            val col = LinearLayout(this@GoogleDriveActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val name = TextView(this@GoogleDriveActivity).apply {
                setTextColor(if (isLight) ThemeHelper.TEXT_PRIMARY_LIGHT else Color.WHITE)
                textSize = 14.5f
                setTypeface(null, Typeface.BOLD)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            }
            val sub = TextView(this@GoogleDriveActivity).apply {
                setTextColor(if (isLight) ThemeHelper.TEXT_SECONDARY_LIGHT else Color.parseColor("#94A3B8"))
                textSize = 11.5f
                maxLines = 1
            }
            col.addView(name)
            col.addView(sub)
            val check = TextView(this@GoogleDriveActivity).apply {
                textSize = 18f
                setPadding((8 * dp).toInt(), 0, (4 * dp).toInt(), 0)
            }
            row.addView(icon)
            row.addView(col)
            row.addView(check)
            return VH(row, icon, name, sub, check)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(h: VH, pos: Int) {
            val doc = items[pos]
            val sel = selectedIds.contains(doc.id)
            h.icon.text = when {
                doc.isFolder -> "📁"
                doc.mimeType.startsWith("image/") -> "🖼️"
                doc.mimeType.startsWith("video/") -> "🎬"
                doc.mimeType.startsWith("audio/") -> "🎵"
                doc.mimeType.contains("pdf") -> "📕"
                doc.isGoogleWorkspaceDoc -> "📄"
                else -> "📦"
            }
            h.name.text = doc.name
            val sizeTxt = when {
                doc.isFolder -> "Folder"
                doc.isGoogleWorkspaceDoc -> "Google Doc (exports automatically)"
                doc.size > LargeFileSplitter.MAX_SINGLE_BYTES -> "${Media.formatBytes(doc.size)} • Auto-split >2GB"
                else -> Media.formatBytes(doc.size)
            }
            h.sub.text = sizeTxt
            h.check.text = if (sel) "✅" else ""
            h.row.setBackgroundColor(if (sel) Color.parseColor("#1A38BDF8") else Color.TRANSPARENT)

            h.row.setOnClickListener {
                if (selectedIds.isNotEmpty()) {
                    if (sel) selectedIds.remove(doc.id) else selectedIds.add(doc.id)
                    updateSelectionBar()
                    notifyItemChanged(pos)
                } else if (doc.isFolder) {
                    folderStack.addLast(doc.id to doc.name)
                    searchInput.setText("")
                    loadCurrentFolder()
                } else {
                    selectedIds.add(doc.id)
                    updateSelectionBar()
                    notifyItemChanged(pos)
                }
            }
            h.row.setOnLongClickListener {
                if (sel) selectedIds.remove(doc.id) else selectedIds.add(doc.id)
                updateSelectionBar()
                notifyItemChanged(pos)
                true
            }
        }
    }
}
