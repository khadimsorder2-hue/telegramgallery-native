package com.md.clouddrive

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import android.widget.ImageButton
import android.widget.ImageView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import com.bumptech.glide.Glide
import com.bumptech.glide.load.model.GlideUrl
import com.bumptech.glide.load.model.LazyHeaders
import java.io.File
import androidx.recyclerview.widget.RecyclerView
import java.util.concurrent.Executors

/**
 * Dedicated Unified Cloud Sync Hub (v36.3):
 * Google Drive + TeraBox + Telegram Copy / Move / Whole Drive Sync + TeraBox Share Link Importer.
 */
class CloudBridgeHubActivity : AppCompatActivity() {

    companion object {
        fun open(ctx: Context, initialShareUrl: String? = null, initialTab: Int = 0) {
            ctx.startActivity(Intent(ctx, CloudBridgeHubActivity::class.java).apply {
                putExtra("initial_tab", initialTab)
                if (!initialShareUrl.isNullOrBlank()) putExtra("share_url", initialShareUrl)
            })
        }
    }

    private val io = Executors.newSingleThreadExecutor()
    private var activeTab = 0 // 0=Sync, 1=TeraBox, 2=TB Link
    private var moveMode = false
    private var tbGridMode = true

    private var currentTbDir = "/"
    private val tbAllItems = ArrayList<TeraBoxClient.TbItem>()
    private val tbItems = ArrayList<TeraBoxClient.TbItem>()
    private var tbSearchQuery = ""
    private val tbSelected = LinkedHashSet<Long>()
    private lateinit var tbAdapter: HubFileAdapter

    private var lastShareResult: TeraBoxClient.ShareResult? = null
    private val shareSelected = LinkedHashSet<Long>()
    private lateinit var shareAdapter: HubFileAdapter

    private lateinit var tbStatusTv: TextView
    private lateinit var tbPctBadge: TextView
    private lateinit var tbHeroBar: ProgressBar
    private lateinit var tbUsageTv: TextView
    private lateinit var syncPane: View
    private lateinit var tbPane: View
    private lateinit var linkPane: View
    private lateinit var tabSyncBtn: TextView
    private lateinit var tabTbBtn: TextView
    private lateinit var tabLinkBtn: TextView
    private lateinit var modeCopyBtn: TextView
    private lateinit var modeMoveBtn: TextView

    private lateinit var tbPathTv: TextView
    private lateinit var tbRecycler: RecyclerView
    private lateinit var tbEmptyTv: TextView

    private lateinit var linkInput: EditText
    private lateinit var linkPwdInput: EditText
    private lateinit var linkSummaryTv: TextView
    private lateinit var linkRecycler: RecyclerView
    private lateinit var linkUploadBtn: TextView

    private lateinit var transferDock: View
    private lateinit var transferTitle: TextView
    private lateinit var transferBar: ProgressBar
    private lateinit var transferDetail: TextView

    private val tbLoginLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        refreshCloudStatuses()
        if (TeraBoxClient.isConnected(this)) {
            loadTeraBoxDir("/")
        }
    }

    private val transferListener: (TeraBoxClient.TransferState) -> Unit = { st ->
        if (!st.active && st.error.isNullOrBlank() && st.doneFiles == 0) {
            transferDock.visibility = View.GONE
        } else {
            transferDock.visibility = View.VISIBLE
            transferTitle.text = if (st.active) {
                "${st.title} (${st.doneFiles}/${st.totalFiles}) · ${st.currentFile}"
            } else {
                st.error ?: st.detail
            }
            transferBar.visibility = if (st.active) View.VISIBLE else View.GONE
            transferBar.progress = st.filePct
            val spd = if (st.bytesPerSec > 0L) " · ${Media.formatSpeed(st.bytesPerSec.toDouble())}" else ""
            transferDetail.text = if (st.active) "${st.detail}$spd" else "Tap to dismiss"
            findViewById<View>(R.id.hubTransferCancelBtn).visibility = if (st.active) View.VISIBLE else View.GONE
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_cloud_bridge_hub)
        ThemeHelper.applyActivitySkin(this)

        tbStatusTv = findViewById(R.id.hubTeraBoxStatus)
        tbPctBadge = findViewById(R.id.hubTbPctBadge)
        tbHeroBar = findViewById(R.id.hubTbHeroBar)
        tbUsageTv = findViewById(R.id.hubTbUsageTv)
        syncPane = findViewById(R.id.hubSyncPane)
        tbPane = findViewById(R.id.hubTeraBoxPane)
        linkPane = findViewById(R.id.hubLinkPane)
        tabSyncBtn = findViewById(R.id.hubTabSync)
        tabTbBtn = findViewById(R.id.hubTabTeraBox)
        tabLinkBtn = findViewById(R.id.hubTabLink)
        modeCopyBtn = findViewById(R.id.hubModeCopyBtn)
        modeMoveBtn = findViewById(R.id.hubModeMoveBtn)

        tbPathTv = findViewById(R.id.hubTbPathTv)
        tbRecycler = findViewById(R.id.hubTbRecycler)
        tbEmptyTv = findViewById(R.id.hubTbEmptyTv)

        linkInput = findViewById(R.id.hubLinkInput)
        linkPwdInput = findViewById(R.id.hubLinkPwdInput)
        linkSummaryTv = findViewById(R.id.hubLinkSummaryTv)
        linkRecycler = findViewById(R.id.hubLinkRecycler)
        linkUploadBtn = findViewById(R.id.hubLinkUploadBtn)

        transferDock = findViewById(R.id.hubTransferDock)
        transferTitle = findViewById(R.id.hubTransferTitle)
        transferBar = findViewById(R.id.hubTransferBar)
        transferDetail = findViewById(R.id.hubTransferDetail)

        findViewById<View>(R.id.hubBackBtn).setOnClickListener { finish() }
        findViewById<View>(R.id.hubRefreshBtn).setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            refreshCloudStatuses()
            if (activeTab == 1 && TeraBoxClient.isConnected(this)) loadTeraBoxDir(currentTbDir)
        }
        findViewById<View>(R.id.hubCardTeraBox).setOnClickListener {
            if (TeraBoxClient.isConnected(this)) {
                showTeraBoxAccountOptions()
            } else {
                tbLoginLauncher.launch(Intent(this, TeraBoxWebLoginActivity::class.java))
            }
        }

        tabSyncBtn.setOnClickListener { switchTab(0) }
        tabTbBtn.setOnClickListener {
            switchTab(1)
            if (TeraBoxClient.isConnected(this) && tbItems.isEmpty()) loadTeraBoxDir("/")
        }
        tabLinkBtn.setOnClickListener { switchTab(2) }

        modeCopyBtn.setOnClickListener { moveMode = false; renderModePills() }
        modeMoveBtn.setOnClickListener { moveMode = true; renderModePills() }

        findViewById<View>(R.id.hubRouteTbWhole).setOnClickListener { startWholeTeraBoxSync() }
        findViewById<View>(R.id.hubRouteDualPane).setOnClickListener { DualPaneTransferActivity.open(this) }
        findViewById<View>(R.id.hubRouteLinkQuick).setOnClickListener { switchTab(2) }
        findViewById<View>(R.id.hubRouteTgToTb)?.setOnClickListener { startTelegramToTeraBoxFlow() }

        // TeraBox Recycler (Premium 3-Column Visual Gallery by default!)
        applyTbLayoutMode()
        findViewById<View>(R.id.hubTbNewFolderBtn)?.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            promptCreateTeraBoxFolder()
        }
        findViewById<ImageButton>(R.id.hubTbViewToggleBtn)?.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            tbGridMode = !tbGridMode
            applyTbLayoutMode()
        }

        findViewById<View>(R.id.hubTbUpBtn).setOnClickListener {
            if (currentTbDir != "/") {
                val parent = currentTbDir.trimEnd('/').substringBeforeLast('/', "")
                loadTeraBoxDir(if (parent.isBlank()) "/" else parent)
            }
        }
        findViewById<View>(R.id.hubTbCopyBtn).setOnClickListener { triggerSelectedTeraBoxTransfer(move = false) }
        findViewById<View>(R.id.hubTbMoveBtn).setOnClickListener { triggerSelectedTeraBoxTransfer(move = true) }
        findViewById<View>(R.id.hubTbDeleteBtn)?.setOnClickListener { confirmDeleteSelectedTeraBox() }
        findViewById<View>(R.id.hubTbSelectAllBtn)?.setOnClickListener {
            val fileIds = tbItems.filter { !it.isDir }.map { it.fsId }
            val allSel = fileIds.isNotEmpty() && fileIds.all { tbSelected.contains(it) }
            if (allSel) tbSelected.clear() else tbSelected.addAll(fileIds)
            tbAdapter.notifyDataSetChanged()
            (it as? TextView)?.text = if (allSel) "Select All" else "Clear"
        }
        findViewById<EditText>(R.id.hubTbSearchInput)?.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                tbSearchQuery = s?.toString()?.trim().orEmpty()
                applyTbFilter()
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
        findViewById<View>(R.id.hubLinkSelectAllBtn)?.setOnClickListener {
            val items = lastShareResult?.items.orEmpty()
            val allSel = items.isNotEmpty() && items.all { shareSelected.contains(it.fsId) }
            if (allSel) shareSelected.clear() else items.forEach { shareSelected.add(it.fsId) }
            shareAdapter.notifyDataSetChanged()
            (it as? TextView)?.text = if (allSel) "All" else "Clear"
        }
        io.execute { cleanPreviewCache() }

        // Link Recycler
        linkRecycler.layoutManager = LinearLayoutManager(this)
        shareAdapter = HubFileAdapter(ArrayList(), shareSelected, isGrid = false, allowRemoteActions = false, onOpen = { item ->
            openTeraBoxItem(item)
        }, onToggleSelect = { item ->
            if (!shareSelected.add(item.fsId)) shareSelected.remove(item.fsId)
            shareAdapter.notifyDataSetChanged()
        })
        linkRecycler.adapter = shareAdapter

        findViewById<View>(R.id.hubLinkFetchBtn).setOnClickListener { fetchShareLinkNow() }
        linkUploadBtn.setOnClickListener { uploadFetchedShareToTelegram() }

        findViewById<View>(R.id.hubTransferCancelBtn).setOnClickListener { TeraBoxClient.TransferEngine.cancel() }
        transferDock.setOnClickListener {
            if (!TeraBoxClient.TransferEngine.state.active) transferDock.visibility = View.GONE
        }

        TeraBoxClient.TransferEngine.addListener(transferListener)
        refreshCloudStatuses()
        renderModePills()
        val startTab = intent?.getIntExtra("initial_tab", 0) ?: 0
        switchTab(startTab.coerceIn(0, 2))
        if (startTab == 1 && TeraBoxClient.isConnected(this)) loadTeraBoxDir("/")

        // Handle incoming Android Share Sheet (ACTION_SEND) or direct share_url extra
        handleIncomingShareIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingShareIntent(intent)
    }

    private fun handleIncomingShareIntent(i: Intent?) {
        if (i == null) return
        val rawText = i.getStringExtra("share_url")
            ?: if (i.action == Intent.ACTION_SEND && i.type == "text/plain") i.getStringExtra(Intent.EXTRA_TEXT) else null
        val url = TeraBoxClient.extractTeraBoxUrl(rawText) ?: return
        linkInput.setText(url)
        switchTab(2)
        fetchShareLinkNow()
    }

    override fun onDestroy() {
        TeraBoxClient.TransferEngine.removeListener(transferListener)
        super.onDestroy()
    }

    private fun refreshCloudStatuses() {
        fun paintHero() {
            if (TeraBoxClient.isConnected(this)) {
                val used = TeraBoxClient.savedUsedBytes(this)
                val total = TeraBoxClient.savedTotalBytes(this)
                val hostLabel = TeraBoxClient.activeHost(this).removePrefix("https://www.").removePrefix("https://")
                tbStatusTv.text = "● ${TeraBoxClient.savedUserName(this)} · $hostLabel"
                if (total > 0L) {
                    val pct = ((used * 100L) / total).toInt().coerceIn(0, 100)
                    val free = (total - used).coerceAtLeast(0L)
                    tbPctBadge.text = "$pct%"
                    tbHeroBar.progress = pct
                    tbUsageTv.text = "${Media.formatBytes(used)} / ${Media.formatBytes(total)} · ${Media.formatBytes(free)} free"
                } else {
                    tbPctBadge.text = "LIVE"
                    tbHeroBar.progress = 0
                    tbUsageTv.text = TeraBoxClient.savedQuotaSummary(this)
                }
            } else {
                tbStatusTv.text = "Tap to sign in (multi-mirror)"
                tbPctBadge.text = "Connect"
                tbHeroBar.progress = 0
                tbUsageTv.text = "1024 GB Free Tier · Ad-Free"
            }
        }
        paintHero()
        if (TeraBoxClient.isConnected(this)) {
            io.execute {
                TeraBoxClient.fetchQuotaAndUser(this)
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) paintHero()
                }
            }
        }
    }

    private fun showTeraBoxAccountOptions() {
        val opts = listOf(
            PremiumSheet.OptionItem("Browse TeraBox Files", "Open ad-free folder explorer", "📦"),
            PremiumSheet.OptionItem("Re-Sign in with Google", "Refresh persistent WebView session", "🔑"),
            PremiumSheet.OptionItem("Disconnect TeraBox", "Clear saved session cookie", "🚪")
        )
        PremiumSheet.showOptions(this, "TeraBox Account", TeraBoxClient.savedQuotaSummary(this), "📦", opts) { idx ->
            when (idx) {
                0 -> { switchTab(1); loadTeraBoxDir(currentTbDir) }
                1 -> tbLoginLauncher.launch(Intent(this, TeraBoxWebLoginActivity::class.java))
                2 -> {
                    TeraBoxClient.disconnect(this)
                    tbItems.clear()
                    tbAdapter.notifyDataSetChanged()
                    refreshCloudStatuses()
                    PremiumToast.make(this, "TeraBox disconnected", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun switchTab(tab: Int) {
        activeTab = tab
        syncPane.visibility = if (tab == 0) View.VISIBLE else View.GONE
        tbPane.visibility = if (tab == 1) View.VISIBLE else View.GONE
        linkPane.visibility = if (tab == 2) View.VISIBLE else View.GONE

        val white = android.graphics.Color.WHITE
        val muted = getColor(R.color.text_secondary_dark)
        val buttons = listOf(tabSyncBtn, tabTbBtn, tabLinkBtn)
        buttons.forEachIndexed { idx, btn ->
            btn.setBackgroundResource(if (idx == tab) R.drawable.bg_tb_pill_active else R.drawable.bg_tb_pill_idle)
            btn.setTextColor(if (idx == tab) white else muted)
        }
    }

    private fun renderModePills() {
        val white = android.graphics.Color.WHITE
        val muted = getColor(R.color.text_secondary_dark)
        modeCopyBtn.setBackgroundResource(if (!moveMode) R.drawable.bg_tb_pill_active else R.drawable.bg_tb_pill_idle)
        modeCopyBtn.setTextColor(if (!moveMode) white else muted)
        modeMoveBtn.setBackgroundResource(if (moveMode) R.drawable.bg_tb_pill_active else R.drawable.bg_tb_pill_idle)
        modeMoveBtn.setTextColor(if (moveMode) white else muted)
    }

    private fun loadTeraBoxDir(dir: String) {
        if (!TeraBoxClient.isConnected(this)) {
            tbRecycler.visibility = View.GONE
            tbEmptyTv.visibility = View.VISIBLE
            tbEmptyTv.text = "Tap 📦 TeraBox above to Sign in with Google"
            return
        }
        currentTbDir = dir
        tbPathTv.text = "📂 $dir"
        tbSelected.clear()
        tbEmptyTv.visibility = View.VISIBLE
        tbEmptyTv.text = "Loading $dir…"
        tbRecycler.visibility = View.GONE
        io.execute {
            val list = TeraBoxClient.listDir(this, dir)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                tbAllItems.clear()
                tbAllItems.addAll(list)
                applyTbFilter()
            }
        }
    }

    private fun pickTargetChannelAndRun(defaultSub: String, onPicked: (Long, String) -> Unit) {
        val folders = Prefs.folders(this)
        val opts = ArrayList<PremiumSheet.OptionItem>()
        opts.add(PremiumSheet.OptionItem("⭐ Saved Messages", "Subfolder: /$defaultSub", "⭐"))
        folders.forEach { f ->
            opts.add(PremiumSheet.OptionItem(f.title, "Subfolder: /$defaultSub", "📁"))
        }
        PremiumSheet.showOptions(this, "Choose Telegram Destination", "Files preserve nested subfolders", "✈️", opts) { idx ->
            if (idx == 0) {
                onPicked(0L, defaultSub)
            } else {
                val f = folders.getOrNull(idx - 1)
                onPicked(f?.chatId ?: 0L, defaultSub)
            }
        }
    }

    private fun startTelegramToTeraBoxFlow() {
        if (!TeraBoxClient.isConnected(this)) {
            tbLoginLauncher.launch(Intent(this, TeraBoxWebLoginActivity::class.java))
            return
        }
        pickTargetChannelAndRun("TeleCloud_Backup") { chatId, _ ->
            TeraBoxClient.TransferEngine.startTelegramToTeraBox(this, chatId, "TeleCloud_Backup")
            PremiumToast.make(this, "Started Telegram → TeraBox backup", Toast.LENGTH_SHORT).show()
        }
    }


    private fun startWholeTeraBoxSync() {
        if (!TeraBoxClient.isConnected(this)) {
            tbLoginLauncher.launch(Intent(this, TeraBoxWebLoginActivity::class.java))
            return
        }
        pickTargetChannelAndRun("TeraBox_Sync") { chatId, sub ->
            val rootStub = listOf(
                TeraBoxClient.TbItem(0L, "/", "TeraBox", 0L, isDir = true, modifiedSec = 0L)
            )
            TeraBoxClient.TransferEngine.startTeraBoxItemsToTelegram(this, rootStub, chatId, sub, moveMode)
            PremiumToast.make(this, "Started TeraBox Whole Drive → Telegram", Toast.LENGTH_SHORT).show()
        }
    }

    private fun triggerSelectedTeraBoxTransfer(move: Boolean) {
        val chosen = if (tbSelected.isEmpty()) tbItems.toList() else tbItems.filter { tbSelected.contains(it.fsId) }
        if (chosen.isEmpty()) {
            PremiumToast.make(this, "No files selected", Toast.LENGTH_SHORT).show()
            return
        }
        val sub = if (currentTbDir == "/") "TeraBox_Sync" else "TeraBox_Sync/${currentTbDir.trim('/')}"
        pickTargetChannelAndRun(sub) { chatId, targetSub ->
            TeraBoxClient.TransferEngine.startTeraBoxItemsToTelegram(this, chosen, chatId, targetSub, move)
            tbSelected.clear()
            tbAdapter.notifyDataSetChanged()
        }
    }

    private fun fetchShareLinkNow() {
        val url = linkInput.text?.toString()?.trim().orEmpty()
        if (url.isBlank()) {
            PremiumToast.make(this, "Paste a TeraBox share link first", Toast.LENGTH_SHORT).show()
            return
        }
        val pwd = linkPwdInput.text?.toString()?.trim().orEmpty()
        linkSummaryTv.text = "Fetching link ad-free…"
        linkUploadBtn.visibility = View.GONE
        io.execute {
            val res = TeraBoxClient.resolveShareLink(this, url, pwd)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (!res.ok) {
                    linkSummaryTv.text = "⚠️ ${res.error}"
                    shareAdapter.replaceData(emptyList())
                } else {
                    lastShareResult = res
                    shareSelected.clear()
                    res.items.forEach { shareSelected.add(it.fsId) }
                    shareAdapter.replaceData(res.items)
                    val totalSize = res.items.sumOf { it.size }
                    linkSummaryTv.text = "📂 ${res.title} · ${res.items.size} file(s) · ${Media.formatBytes(totalSize)}\nTarget: ⭐ Saved Messages › /TeraBox_Fetched/${res.title}"
                    linkUploadBtn.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun uploadFetchedShareToTelegram() {
        val res = lastShareResult ?: return
        val chosen = res.items.filter { shareSelected.contains(it.fsId) }
        if (chosen.isEmpty()) {
            PremiumToast.make(this, "Select at least 1 file", Toast.LENGTH_SHORT).show()
            return
        }
        val defaultSub = "TeraBox_Fetched/${res.title}"
        pickTargetChannelAndRun(defaultSub) { chatId, targetSub ->
            TeraBoxClient.TransferEngine.startShareItemsToTelegram(this, chosen, chatId, targetSub)
            PremiumToast.make(this, "Uploading ${chosen.size} file(s) to /$targetSub", Toast.LENGTH_SHORT).show()
        }
    }

    private fun applyTbFilter() {
        val q = tbSearchQuery.lowercase()
        tbItems.clear()
        if (q.isEmpty()) tbItems.addAll(tbAllItems)
        else tbItems.addAll(tbAllItems.filter { it.name.lowercase().contains(q) })
        if (::tbAdapter.isInitialized) tbAdapter.notifyDataSetChanged()
        if (tbItems.isEmpty()) {
            tbEmptyTv.visibility = View.VISIBLE
            tbEmptyTv.text = when {
                TeraBoxClient.lastListError.isNotBlank() -> "⚠️ ${TeraBoxClient.lastListError}"
                tbSearchQuery.isNotBlank() -> "No matches for \"$tbSearchQuery\""
                else -> "Folder is empty"
            }
            tbRecycler.visibility = View.GONE
        } else {
            tbEmptyTv.visibility = View.GONE
            tbRecycler.visibility = View.VISIBLE
        }
    }

    private fun confirmDeleteSelectedTeraBox() {
        val chosen = tbItems.filter { tbSelected.contains(it.fsId) }
        if (chosen.isEmpty()) {
            PremiumToast.make(this, "Select file(s) using ○ badge first", Toast.LENGTH_SHORT).show()
            return
        }
        PremiumSheet.showConfirm(
            this,
            "Delete from TeraBox?",
            "Move ${chosen.size} selected item(s) to TeraBox Recycle Bin?",
            "🗑️",
            "Delete",
            isDanger = true
        ) {
            io.execute {
                val ok = TeraBoxClient.deleteRemotePaths(this, chosen.map { it.path })
                runOnUiThread {
                    if (ok) {
                        tbSelected.clear()
                        PremiumToast.make(this, "Deleted ${chosen.size} item(s)", Toast.LENGTH_SHORT).show()
                        loadTeraBoxDir(currentTbDir)
                    } else {
                        PremiumToast.make(this, "Delete failed — check connection or re-login", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun cleanPreviewCache() {
        try {
            val dir = File(cacheDir, "tb_preview_cache")
            if (!dir.exists()) return
            val files = dir.listFiles()?.filter { it.isFile }?.sortedBy { it.lastModified() } ?: return
            val cutoff = System.currentTimeMillis() - 24L * 60L * 60L * 1000L
            var total = files.sumOf { it.length() }
            val maxBytes = 250L * 1024L * 1024L
            for (f in files) {
                if (f.lastModified() < cutoff || total > maxBytes) {
                    total -= f.length()
                    f.delete()
                }
            }
        } catch (_: Exception) {}
    }

    private fun promptCreateTeraBoxFolder() {
        if (!TeraBoxClient.isConnected(this)) {
            tbLoginLauncher.launch(Intent(this, TeraBoxWebLoginActivity::class.java))
            return
        }
        PremiumSheet.showInput(
            this,
            "New TeraBox Folder",
            "Inside $currentTbDir",
            "Folder name",
            "",
            "Create"
        ) { name ->
            io.execute {
                val ok = TeraBoxClient.createRemoteFolder(this, currentTbDir, name)
                runOnUiThread {
                    if (ok) {
                        PremiumToast.make(this, "Created folder $name", Toast.LENGTH_SHORT).show()
                        loadTeraBoxDir(currentTbDir)
                    } else {
                        PremiumToast.make(this, "Failed to create folder", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun showTeraBoxItemOptions(item: TeraBoxClient.TbItem) {
        val opts = listOf(
            PremiumSheet.OptionItem("Rename", "Rename directly on TeraBox", "✏️"),
            PremiumSheet.OptionItem("Copy → Telegram", "Keep in TeraBox & save copy to Telegram", "📤"),
            PremiumSheet.OptionItem("Move → Telegram", "Upload to Telegram then remove from TeraBox", "✂️"),
            PremiumSheet.OptionItem("Delete", "Move to TeraBox Recycle Bin", "🗑️")
        )
        PremiumSheet.showOptions(this, item.name, if (item.isDir) "Folder" else Media.formatBytes(item.size), "📦", opts) { idx ->
            when (idx) {
                0 -> PremiumSheet.showInput(this, "Rename Item", item.path, "New name", item.name, "Rename") { newName ->
                    io.execute {
                        val ok = TeraBoxClient.renameRemotePath(this, item.path, newName)
                        runOnUiThread {
                            if (ok) {
                                PremiumToast.make(this, "Renamed to $newName", Toast.LENGTH_SHORT).show()
                                loadTeraBoxDir(currentTbDir)
                            } else {
                                PremiumToast.make(this, "Rename failed", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
                1 -> {
                    val sub = if (currentTbDir == "/") "TeraBox_Sync" else "TeraBox_Sync/${currentTbDir.trim('/')}"
                    pickTargetChannelAndRun(sub) { chatId, targetSub ->
                        TeraBoxClient.TransferEngine.startTeraBoxItemsToTelegram(this, listOf(item), chatId, targetSub, moveMode = false)
                    }
                }
                2 -> {
                    val sub = if (currentTbDir == "/") "TeraBox_Sync" else "TeraBox_Sync/${currentTbDir.trim('/')}"
                    pickTargetChannelAndRun(sub) { chatId, targetSub ->
                        TeraBoxClient.TransferEngine.startTeraBoxItemsToTelegram(this, listOf(item), chatId, targetSub, moveMode = true)
                    }
                }
                3 -> io.execute {
                    val ok = TeraBoxClient.deleteRemotePaths(this, listOf(item.path))
                    runOnUiThread {
                        if (ok) {
                            PremiumToast.make(this, "Deleted ${item.name}", Toast.LENGTH_SHORT).show()
                            loadTeraBoxDir(currentTbDir)
                        } else {
                            PremiumToast.make(this, "Delete failed", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        }
    }

    private fun showShareItemOptions(item: TeraBoxClient.TbItem) {
        val opts = listOf(
            PremiumSheet.OptionItem("Open / Preview", "Stream video or preview file ad-free", "👁️"),
            PremiumSheet.OptionItem("Copy → Telegram Saved", "Save into /TeraBox_Fetched", "✈️")
        )
        PremiumSheet.showOptions(this, item.name, Media.formatBytes(item.size), "🔗", opts) { idx ->
            when (idx) {
                0 -> openTeraBoxItem(item)
                1 -> pickTargetChannelAndRun("TeraBox_Fetched") { chatId, targetSub ->
                    TeraBoxClient.TransferEngine.startShareItemsToTelegram(this, listOf(item), chatId, targetSub)
                }
            }
        }
    }

    override fun onBackPressed() {
        if (activeTab == 1 && currentTbDir != "/") {
            val parent = currentTbDir.trimEnd('/').substringBeforeLast('/', "")
            loadTeraBoxDir(if (parent.isBlank()) "/" else parent)
        } else if (activeTab != 0) {
            switchTab(0)
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    private fun applyTbLayoutMode() {
        val toggleBtn = findViewById<ImageButton>(R.id.hubTbViewToggleBtn)
        toggleBtn?.setImageResource(if (tbGridMode) R.drawable.ic_grid_3 else R.drawable.ic_view)
        tbRecycler.layoutManager = if (tbGridMode) GridLayoutManager(this, 3) else LinearLayoutManager(this)
        tbAdapter = HubFileAdapter(
            tbItems,
            tbSelected,
            isGrid = tbGridMode,
            onOpen = { item ->
                if (item.isDir) loadTeraBoxDir(item.path) else openTeraBoxItem(item)
            },
            onToggleSelect = { item ->
                if (!tbSelected.add(item.fsId)) tbSelected.remove(item.fsId)
                tbAdapter.notifyDataSetChanged()
            }
        )
        tbRecycler.adapter = tbAdapter
    }

    private fun openTeraBoxItem(item: TeraBoxClient.TbItem) {
        val ext = item.name.substringAfterLast('.', "").lowercase()
        val isVideo = ext in setOf("mp4", "mkv", "mov", "webm", "avi", "m4v", "3gp", "ts")
        if (isVideo) {
            TeraBoxVideoPlayerActivity.open(this, item.fsId, item.name, item.path, item.size, item.dlink)
            return
        }
        // Photos / Audio / PDF / Docs / ZIP / APKS -> download to cache & open in native TeleCloud viewer
        PremiumToast.make(this, "Opening ${item.name}…", Toast.LENGTH_SHORT).show()
        val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
        io.execute {
            val dlink = item.dlink.ifBlank { TeraBoxClient.fetchDownloadLink(this, item.fsId).orEmpty() }
            if (dlink.isBlank()) {
                runOnUiThread { PremiumToast.make(this, "Could not resolve file link", Toast.LENGTH_SHORT).show() }
                return@execute
            }
            val dir = File(cacheDir, "tb_preview_cache").apply { mkdirs() }
            val safe = item.name.replace(Regex("[\\\\/:*?\"<>|]"), "_")
            val outFile = File(dir, "${item.fsId}_$safe")
            var ok = if (outFile.exists() && outFile.length() > 0L) true
            else TeraBoxClient.downloadToFile(this, dlink, outFile, cancelled) { _, _, _ -> }
            if (!ok && item.dlink.isNotBlank() && item.fsId != 0L) {
                val fresh = TeraBoxClient.fetchDownloadLink(this, item.fsId).orEmpty()
                if (fresh.isNotBlank() && fresh != dlink) {
                    ok = TeraBoxClient.downloadToFile(this, fresh, outFile, cancelled) { _, _, _ -> }
                }
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (!ok) {
                    PremiumToast.make(this, "Download failed — check connection or re-login", Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                when {
                    SplitApkInstaller.isInstallableBundle(item.name) -> SplitApkInstaller.showInstallSheet(this, outFile)
                    ext == "pdf" -> PdfViewerActivity.open(this, outFile.absolutePath, item.name)
                    ext == "zip" -> ZipViewerActivity.open(this, outFile.absolutePath, item.name)
                    ext in setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "mp3", "m4a", "flac", "wav", "ogg") -> {
                        LocalMediaViewerActivity.open(this, listOf(outFile.absolutePath), 0)
                    }
                    else -> UniversalFileViewerActivity.open(this, outFile.absolutePath, item.name)
                }
            }
        }
    }

    private fun buildGlideThumbModel(url: String): GlideUrl {
        val cookie = TeraBoxClient.savedCookieHeader(this)
        val host = TeraBoxClient.activeHost(this)
        val b = LazyHeaders.Builder()
            .addHeader("User-Agent", TeraBoxClient.REAL_ANDROID_UA)
            .addHeader("Referer", "$host/")
        if (cookie.isNotBlank()) b.addHeader("Cookie", cookie)
        return GlideUrl(url, b.build())
    }

    inner class HubFileAdapter(
        private val data: MutableList<TeraBoxClient.TbItem>,
        private val selectedIds: MutableSet<Long>,
        private val isGrid: Boolean,
        private val onOpen: (TeraBoxClient.TbItem) -> Unit,
        private val onToggleSelect: (TeraBoxClient.TbItem) -> Unit,
        private val allowRemoteActions: Boolean = true
    ) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        inner class ListVH(v: View) : RecyclerView.ViewHolder(v) {
            val emoji: TextView = v.findViewById(R.id.hubFileEmoji)
            val name: TextView = v.findViewById(R.id.hubFileName)
            val meta: TextView = v.findViewById(R.id.hubFileMeta)
            val check: TextView = v.findViewById(R.id.hubFileCheck)
        }

        inner class GridVH(v: View) : RecyclerView.ViewHolder(v) {
            val thumb: ImageView = v.findViewById(R.id.tbGridThumb)
            val emoji: TextView = v.findViewById(R.id.tbGridEmoji)
            val play: View = v.findViewById(R.id.tbGridPlay)
            val check: TextView = v.findViewById(R.id.tbGridCheck)
            val name: TextView = v.findViewById(R.id.tbGridName)
            val meta: TextView = v.findViewById(R.id.tbGridMeta)
        }

        fun replaceData(next: List<TeraBoxClient.TbItem>) {
            data.clear()
            data.addAll(next)
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
            if (isGrid) GridVH(layoutInflater.inflate(R.layout.item_tb_grid_card, parent, false))
            else ListVH(layoutInflater.inflate(R.layout.item_cloud_hub_file, parent, false))

        override fun getItemCount() = data.size

        private fun emojiFor(it: TeraBoxClient.TbItem): String {
            val ext = it.name.substringAfterLast('.', "").lowercase()
            return when {
                it.isDir -> "📂"
                ext in setOf("mp4", "mkv", "mov", "webm", "avi") -> "🎬"
                ext in setOf("jpg", "jpeg", "png", "webp", "gif") -> "🖼️"
                ext in setOf("mp3", "m4a", "flac", "wav") -> "🎵"
                ext in setOf("apk", "apks", "xapk", "apkm") -> "🤖"
                ext == "pdf" -> "📕"
                ext in setOf("zip", "rar", "7z") -> "📦"
                else -> "📄"
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val it = data[position]
            val ext = it.name.substringAfterLast('.', "").lowercase()
            val isVid = ext in setOf("mp4", "mkv", "mov", "webm", "avi", "m4v")
            val isSel = selectedIds.contains(it.fsId)

            if (holder is GridVH) {
                holder.name.text = it.name
                holder.meta.text = if (it.isDir) "Folder" else Media.formatBytes(it.size)
                holder.play.visibility = if (isVid) View.VISIBLE else View.GONE
                holder.check.visibility = if (it.isDir) View.GONE else View.VISIBLE
                holder.check.text = if (isSel) "●" else "○"
                holder.check.setTextColor(if (isSel) android.graphics.Color.parseColor("#38BDF8") else android.graphics.Color.WHITE)

                if (!it.isDir && it.thumbUrl.isNotBlank()) {
                    holder.thumb.visibility = View.VISIBLE
                    holder.emoji.visibility = View.GONE
                    Glide.with(this@CloudBridgeHubActivity)
                        .load(buildGlideThumbModel(it.thumbUrl))
                        .override(320, 320)
                        .centerCrop()
                        .into(holder.thumb)
                } else {
                    Glide.with(this@CloudBridgeHubActivity).clear(holder.thumb)
                    holder.thumb.setImageDrawable(null)
                    holder.thumb.visibility = View.GONE
                    holder.emoji.visibility = View.VISIBLE
                    holder.emoji.text = emojiFor(it)
                }

                holder.check.setOnClickListener { v ->
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    onToggleSelect(it)
                }
                holder.itemView.setOnClickListener { v ->
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    onOpen(it)
                }
                holder.itemView.setOnLongClickListener { v ->
                    v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    if (allowRemoteActions) showTeraBoxItemOptions(it) else showShareItemOptions(it)
                    true
                }
            } else {
                val h = holder as ListVH
                h.emoji.text = emojiFor(it)
                h.name.text = it.name
                h.meta.text = if (it.isDir) {
                    "Folder · tap to open"
                } else {
                    val sub = if (it.relativeSubPath.isNotBlank()) "/${it.relativeSubPath} · " else ""
                    "$sub${Media.formatBytes(it.size)}"
                }
                h.check.text = if (it.isDir) "›" else if (isSel) "●" else "○"
                h.check.setOnClickListener { v ->
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    if (it.isDir) onOpen(it) else onToggleSelect(it)
                }
                h.itemView.setOnClickListener { v ->
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    onOpen(it)
                }
                h.itemView.setOnLongClickListener { v ->
                    v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    if (allowRemoteActions) showTeraBoxItemOptions(it) else showShareItemOptions(it)
                    true
                }
            }
        }
    }
}
