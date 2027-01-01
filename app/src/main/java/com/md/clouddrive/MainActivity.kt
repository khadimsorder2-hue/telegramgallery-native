package com.md.clouddrive

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.net.Uri
import android.os.Bundle
import android.view.*
import android.view.inputmethod.EditorInfo
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.bumptech.glide.Glide
import com.google.android.material.floatingactionbutton.FloatingActionButton
import org.drinkless.tdlib.TdApi
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Clean Material 3 Homepage (v4.5):
 * - Global Search Pill -> instant jump to filtered Gallery
 * - Quick Action Strip (Upload, Sync Now, New Folder)
 * - Recently Saved horizontal carousel (tap to open directly in Viewer)
 * - Saved Messages hero vault + symmetrical 3-cards-per-row Grid (or List toggle) including Favorites vault
 * - Live Upload/Sync telemetry card + Shimmer skeleton + App Lock & FLAG_SECURE enforcement
 */
class MainActivity : AppCompatActivity() {

    private lateinit var recycler: RecyclerView
    private lateinit var recentRecycler: RecyclerView
    private lateinit var galleryTabRecycler: RecyclerView
    private lateinit var menuTabRecycler: RecyclerView
    private lateinit var recentEmptyText: TextView
    private lateinit var refreshLayout: SwipeRefreshLayout
    private lateinit var shimmerView: View
    private var layoutToggleBtn: ImageButton? = null
    private lateinit var homeSearchBar: View
    private lateinit var homeSearchInput: EditText
    private lateinit var adapter: HomeAdapter
    private lateinit var recentAdapter: RecentAdapter
    private lateinit var galleryTabAdapter: HomeAdapter
    private lateinit var menuTabAdapter: MenuGridAdapter
    private lateinit var gridLm: GridLayoutManager
    private var currentNavTab = 0
    private var lastBackPressAt = 0L

    private lateinit var liveCard: View
    private lateinit var liveTitle: TextView
    private lateinit var livePct: TextView
    private lateinit var liveBar: ProgressBar
    private lateinit var liveMeta: TextView

    private val rows = mutableListOf<Row>()
    private val galleryRows = mutableListOf<Row>()
    private val menuFeatures = mutableListOf<MenuFeature>()
    private val recentItems = mutableListOf<Media.Item>()
    private val recentDisplayed = mutableListOf<Media.Item>()
    private var recentFilterMode = 0 // 0=All, 1=Photos, 2=Videos, 3=Docs, 4=Audio
    private val tbHomeTransferListener: (TeraBoxClient.TransferState) -> Unit = { st ->
        if (st.active) {
            liveCard.visibility = View.VISIBLE
            liveTitle.text = "${st.title} (${st.doneFiles}/${st.totalFiles}) · ${st.currentFile}"
            livePct.text = "${st.filePct}%"
            liveBar.progress = st.filePct
            val spd = if (st.bytesPerSec > 0L) " · ${Media.formatSpeed(st.bytesPerSec.toDouble())}" else ""
            liveMeta.text = "${st.detail}$spd"
        } else if (!UploadQueue.currentStats.isRunning && !DownloadTracker.currentStats.isActive && !GDriveTransferEngine.state.running) {
            liveCard.visibility = View.GONE
        }
    }
    private val gdHomeTransferListener: (GDriveTransferEngine.TransferState) -> Unit = { st ->
        if (st.running) {
            liveCard.visibility = View.VISIBLE
            liveTitle.text = "${st.title} (${st.doneFiles}/${st.totalFiles})"
            livePct.text = "${st.currentFilePct}%"
            liveBar.progress = st.currentFilePct
            liveMeta.text = st.detail
        } else if (!UploadQueue.currentStats.isRunning && !DownloadTracker.currentStats.isActive && !TeraBoxClient.TransferEngine.state.active) {
            liveCard.visibility = View.GONE
        }
    }
    private val recentThumbPaths = ConcurrentHashMap<Int, String>()
    private val folderPhotoFileId = ConcurrentHashMap<Long, Int>()
    private val folderPhotoPath = ConcurrentHashMap<Long, String>()
    private var savedChatId: Long = 0L
    private var pendingUploadDestChatId: Long = 0L
    private var pendingVaultFolder: Prefs.CloudFolder? = null
    private var pendingIconFolderId: Long = 0L
    private val folderIconPicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val cid = pendingIconFolderId
        pendingIconFolderId = 0L
        if (uri == null || cid == 0L) return@registerForActivityResult
        Thread {
            try {
                val iconDir = File(filesDir, "folder_icons").apply { mkdirs() }
                val out = File(iconDir, "icon_$cid.jpg")
                contentResolver.openInputStream(uri)?.use { inp ->
                    java.io.FileOutputStream(out).use { fos -> inp.copyTo(fos) }
                }
                Prefs.updateFolderStyle(this, cid, emoji = "", customIconPath = out.absolutePath)
                syncFolderPhotoToTelegram(cid, out.absolutePath)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    PremiumToast.make(this, "Folder icon saved & synced to Telegram", Toast.LENGTH_SHORT).show()
                    load(silent = true)
                }
            } catch (_: Exception) {}
        }.start()
    }
    private val vaultUnlockLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        val f = pendingVaultFolder
        pendingVaultFolder = null
        if (res.resultCode == RESULT_OK && f != null) {
            openFolder(f.chatId, f.title, false)
        }
    }
    private val loading = AtomicBoolean(false)
    private var speedOpen = false
    private var isListMode = false

    private var fab: FloatingActionButton? = null
    private var speedDial: LinearLayout? = null
    private var fabGlassBackdrop: View? = null
    private var mainContentRoot: View? = null
    private var floatingNavBar: View? = null
    private var miniAudioController: MiniAudioBarController? = null

    private val tdUpdateHandler: (TdApi.Object) -> Unit = { obj ->
        if (obj is TdApi.UpdateNewMessage && obj.message.isOutgoing) {
            load(silent = true)
        }
    }

    private val fileListener: (TdApi.File) -> Unit = { f ->
        if (f.local != null && f.local.isDownloadingCompleted && !f.local.path.isNullOrEmpty()) {
            recentThumbPaths[f.id] = f.local.path
            var matchedFolderChatId = 0L
            for ((cid, fid) in folderPhotoFileId) {
                if (fid == f.id) {
                    folderPhotoPath[cid] = f.local.path
                    matchedFolderChatId = cid
                    break
                }
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                val idx = recentDisplayed.indexOfFirst { it.thumbFile()?.id == f.id }
                if (idx >= 0) recentAdapter.notifyItemChanged(idx)
                if (matchedFolderChatId != 0L) {
                    val rIdx = rows.indexOfFirst { it is Row.FolderRow && it.f.chatId == matchedFolderChatId }
                    if (rIdx >= 0) adapter.notifyItemChanged(rIdx)
                }
            }
        }
    }

    private val transferListener: (UploadQueue.TransferStats) -> Unit = { stats ->
        renderTransferBanner(stats)
    }

    private val downloadListener: (DownloadTracker.DownloadStats) -> Unit = { _ ->
        renderTransferBanner(UploadQueue.currentStats)
    }

    sealed class Row {
        data class Hero(val chatId: Long, val title: String, val count: Int) : Row()
        data class LocalStorageRow(val freeSummary: String) : Row()
        data class DeviceShortcutRow(val title: String, val sub: String, val iconRes: Int, val colorHex: String, val path: String) : Row()
        data class FavoritesRow(val count: Int) : Row()
        data class CategoryRow(val cat: Media.Category, val count: Int) : Row()
        data class FolderRow(val f: Prefs.CloudFolder, val count: Int) : Row()
    }

    data class MenuFeature(
        val emoji: String,
        val title: String,
        val subtitle: String,
        val colorHex: String,
        val onClick: () -> Unit
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        // Android 13+: transfer / sync / music notifications are silently dropped
        // unless the runtime notification permission is granted — ask once here.
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            androidx.core.app.ActivityCompat.requestPermissions(
                this,
                arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),
                421
            )
        }
        setContentView(R.layout.activity_main)
        window.decorView.post { UiPolish.polishTree(window.decorView) }
        window.statusBarColor = Color.parseColor("#070B12")
        window.navigationBarColor = Color.parseColor("#070B12")

        recycler = findViewById(R.id.folderRecycler)
        recycler.setHasFixedSize(true)
        recycler.setItemViewCacheSize(20)
        recycler.itemAnimator = null
        recentRecycler = findViewById(R.id.recentRecycler)
        galleryTabRecycler = findViewById(R.id.galleryTabRecycler)
        menuTabRecycler = findViewById(R.id.menuTabRecycler)
        recentEmptyText = findViewById(R.id.recentEmptyText)
        refreshLayout = findViewById(R.id.homeRefresh)
        shimmerView = findViewById(R.id.homeShimmer)
        // layoutToggleBtn moved into Menu tabs; view id no longer exists in layout
        homeSearchBar = findViewById(R.id.homeSearchBar)
        homeSearchInput = findViewById(R.id.homeSearchInput)

        liveCard = findViewById(R.id.liveTransferCard)
        liveTitle = findViewById(R.id.liveTransferTitle)
        livePct = findViewById(R.id.liveTransferPct)
        liveBar = findViewById(R.id.liveTransferBar)
        liveMeta = findViewById(R.id.liveTransferMeta)

        liveCard.setOnClickListener { UploadActivity.openMonitor(this) }

        findViewById<View>(R.id.searchToggleBtn).setOnClickListener {
            UnifiedSearchActivity.open(this)
        }
        findViewById<View>(R.id.homeSearchCloseBtn).setOnClickListener {
            homeSearchInput.setText("")
            homeSearchBar.visibility = View.GONE
        }

        // Global search pill submits directly into FolderTabsActivity Global Search
        homeSearchInput.setOnEditorActionListener { v, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                val q = v.text.toString().trim()
                if (q.isNotEmpty()) {
                    startActivity(Intent(this, FolderTabsActivity::class.java).apply {
                        putExtra(FolderTabsActivity.X_CHAT, savedChatId)
                        putExtra(FolderTabsActivity.X_TITLE, getString(R.string.global_search_title))
                        putExtra("isSaved", true)
                        putExtra(FolderTabsActivity.X_QUERY, q)
                        putExtra(FolderTabsActivity.X_GLOBAL_SEARCH, true)
                    })
                    homeSearchInput.setText("")
                    homeSearchBar.visibility = View.GONE
                }
                true
            } else false
        }

        findViewById<View>(R.id.aiGalleryBanner)?.setOnClickListener {
            startActivity(Intent(this, AiGalleryActivity::class.java))
        }
        findViewById<View>(R.id.homeStorageSummaryCard)?.apply {
            UiPolish.attachSpringPress(this, 0.98f)
            setOnClickListener { startActivity(Intent(this@MainActivity, LocalStorageAnalyzerActivity::class.java)) }
        }
        refreshHomeSummaryCard()
        refreshConnectedCloudsCards(forceRefresh = false)
        findViewById<View>(R.id.recentSeeAll).setOnClickListener {
            openFolder(savedChatId, getString(R.string.saved_messages), true)
        }

        recentAdapter = RecentAdapter()
        recentRecycler.layoutManager = GridLayoutManager(this, 3)
        recentRecycler.adapter = recentAdapter
        buildRecentFilterChips()
        TeraBoxClient.TransferEngine.addListener(tbHomeTransferListener)
        GDriveTransferEngine.addListener(gdHomeTransferListener)
        findViewById<View>(R.id.homeDriveStorageCard)?.setOnClickListener { GoogleDriveActivity.open(this) }
        findViewById<View>(R.id.homeTeraBoxStorageCard)?.setOnClickListener { CloudBridgeHubActivity.open(this, initialTab = 1) }
        findViewById<View>(R.id.homeConnectCloudsPill)?.setOnClickListener { CloudBridgeHubActivity.open(this, initialTab = 0) }
        if (Prefs.animations(this)) {
            recentRecycler.layoutAnimation =
                android.view.animation.AnimationUtils.loadLayoutAnimation(this, R.anim.layout_item_enter)
        }

        isListMode = Prefs.homeLayout(this) == 1
        adapter = HomeAdapter(rows)
        applyLayoutManager()
        recycler.adapter = adapter
        if (Prefs.animations(this)) {
            recycler.layoutAnimation =
                android.view.animation.AnimationUtils.loadLayoutAnimation(this, R.anim.layout_item_enter)
        }

        galleryTabAdapter = HomeAdapter(galleryRows)
        galleryTabRecycler.layoutManager = GridLayoutManager(this, 2)
        galleryTabRecycler.adapter = galleryTabAdapter

        buildMenuFeatures("Ready")
        menuTabAdapter = MenuGridAdapter()
        menuTabRecycler.layoutManager = GridLayoutManager(this, 3)
        menuTabRecycler.adapter = menuTabAdapter

        val navHomeBtn = findViewById<View>(R.id.navHome)
        val navRecentBtn = findViewById<View>(R.id.navRecent)
        val navGalleryBtn = findViewById<View>(R.id.navGallery)
        val navStorageBtn = findViewById<View>(R.id.navStorage)
        val navMenuBtn = findViewById<View>(R.id.navMenu)
        navHomeBtn.setOnClickListener { switchNavTab(0) }
        navRecentBtn.setOnClickListener { switchNavTab(1) }
        navGalleryBtn.setOnClickListener { switchNavTab(2) }
        navStorageBtn.setOnClickListener { switchNavTab(3) }
        navMenuBtn.setOnClickListener { switchNavTab(4) }
        val savedStartTab = getSharedPreferences("telecloud_prefs_v355", MODE_PRIVATE).getInt("default_start_tab", 0)
        if (savedStartTab in 1..4) {
            navHomeBtn.post { switchNavTab(savedStartTab) }
        }
        listOf(navHomeBtn, navRecentBtn, navGalleryBtn, navStorageBtn, navMenuBtn).forEach {
            UiPolish.attachSpringPress(it, 0.93f)
        }
        findViewById<View>(R.id.storageActClean).apply {
            UiPolish.attachSpringPress(this)
            setOnClickListener { StudioSmartCleanerActivity.open(this@MainActivity) }
        }
        findViewById<View>(R.id.storageActOffline).apply {
            UiPolish.attachSpringPress(this)
            setOnClickListener { startActivity(Intent(this@MainActivity, OfflineHubActivity::class.java)) }
        }
        findViewById<View>(R.id.storageActDuplicates).apply {
            UiPolish.attachSpringPress(this)
            setOnClickListener { StudioDuplicatesActivity.open(this@MainActivity) }
        }
        findViewById<View>(R.id.storageActQueue).apply {
            UiPolish.attachSpringPress(this)
            setOnClickListener { StudioUploadQueueActivity.open(this@MainActivity) }
        }
        val initialTab = savedInstanceState?.getInt("activeNavTab", intent.getIntExtra("startNavTab", 0))
            ?: intent.getIntExtra("startNavTab", 0)
        switchNavTab(initialTab.coerceIn(0, 4))

        findViewById<SwipeRefreshLayout>(R.id.recentRefresh).apply {
            setColorSchemeColors(ThemeHelper.accentColor(this@MainActivity))
            setProgressBackgroundColorSchemeColor(if (ThemeHelper.isLight(this@MainActivity)) ThemeHelper.SURFACE_LIGHT else Color.parseColor("#101A26"))
            setOnRefreshListener {
                load(silent = false)
                postDelayed({ isRefreshing = false }, 900)
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (speedOpen) {
                    closeSpeed()
                    return
                }
                if (homeSearchBar.visibility == View.VISIBLE) {
                    homeSearchInput.setText("")
                    homeSearchBar.visibility = View.GONE
                    return
                }
                if (currentNavTab != 0) {
                    switchNavTab(0)
                    return
                }
                val now = System.currentTimeMillis()
                if (now - lastBackPressAt > 2500L) {
                    lastBackPressAt = now
                    performHaptic()
                    PremiumToast.make(this@MainActivity, "Press back again to exit TeleCloud", Toast.LENGTH_SHORT).show()
                } else {
                    lastBackPressAt = 0L
                    performHaptic()
                    val activeUp = UploadQueue.all(this@MainActivity).count {
                        it.state == UploadQueue.STATE_UPLOADING || it.state == UploadQueue.STATE_PENDING
                    }
                    val sub = if (activeUp > 0)
                        "$activeUp upload(s) in queue. Exit TeleCloud anyway?"
                    else
                        "Double-back confirmed. Ready to close TeleCloud?"
                    PremiumSheet.showConfirm(
                        this@MainActivity,
                        "Exit TeleCloud?",
                        sub,
                        "👋",
                        "Exit App",
                        isDanger = true
                    ) {
                        finishAffinity()
                    }
                }
            }
        })

        layoutToggleBtn?.setOnClickListener {
            isListMode = !isListMode
            Prefs.setHomeLayout(this, if (isListMode) 1 else 0)
            applyLayoutManager()
            adapter.notifyDataSetChanged()
            performHaptic()
        }

        refreshLayout.setColorSchemeColors(
            ContextCompat.getColor(this, R.color.primary),
            ContextCompat.getColor(this, R.color.accent)
        )
        refreshLayout.setColorSchemeColors(ThemeHelper.accentColor(this), ContextCompat.getColor(this, R.color.accent))
        refreshLayout.setProgressBackgroundColorSchemeColor(if (ThemeHelper.isLight(this)) ThemeHelper.SURFACE_LIGHT else Color.parseColor("#121C2A"))
        refreshLayout.setOnRefreshListener {
            load(silent = false)
            refreshConnectedCloudsCards(forceRefresh = true)
        }

        
        findViewById<View>(R.id.profileAvatarBtn)?.setOnClickListener {
            showHomeAccountSheet()
            performHaptic()
        }

        fab = findViewById(R.id.fab)
        speedDial = findViewById(R.id.speedDial)
        fabGlassBackdrop = findViewById(R.id.fabGlassBackdrop)
        mainContentRoot = findViewById(R.id.mainContentRoot)
        floatingNavBar = findViewById(R.id.floatingNavBar)
        miniAudioController = MiniAudioBarController(this).also { it.attach() }
        fabGlassBackdrop?.setOnClickListener { if (speedOpen) closeSpeed() }

        findViewById<ImageButton>(R.id.settingsBtn).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        fab?.backgroundTintList = ColorStateList.valueOf(ThemeHelper.accentColor(this))
        fab?.setOnClickListener { toggleSpeed() }
        findViewById<View>(R.id.actionUploadFile).setOnClickListener { closeSpeed(); pickFiles() }
        findViewById<View>(R.id.actionSyncFolder).setOnClickListener { closeSpeed(); pickSyncFolder() }
        findViewById<View>(R.id.actionNewFolder).setOnClickListener { closeSpeed(); createCloudFolder() }
        findViewById<View>(R.id.actionImportChannel).setOnClickListener {
            closeSpeed()
            ImportChannelDialog.show(this) { load(silent = false) }
        }

        Td.init(applicationContext)
        SyncEngine.startRealtimeWatcher(applicationContext)
        TrashHelper.purgeExpiredAsync(applicationContext)
        Td.addUpdateHandler(tdUpdateHandler)
        Td.addFileListener(fileListener)
        UploadQueue.addListener(transferListener)
        DownloadTracker.addListener(downloadListener)

        refreshBadge()
        if (rows.isEmpty()) shimmerView.visibility = View.VISIBLE
        load(silent = false)
        maybeShowWhatsNew()
    }

    /** Show a one-time "What's New" sheet when the user opens a new version. */
    private fun maybeShowWhatsNew() {
        val current = "31.0"
        if (Prefs.lastSeenVersion(this) == current) return
        Prefs.setLastSeenVersion(this, current)
        // Delay so home UI settles first
        window.decorView.postDelayed({
            if (isFinishing || isDestroyed) return@postDelayed
            PremiumSheet.showConfirm(
                this,
                getString(R.string.whats_new_title),
                getString(R.string.whats_new_body),
                iconEmoji = "✨",
                positiveText = getString(R.string.got_it),
                isDanger = false
            ) {}
        }, 600)
    }

    private fun applyLayoutManager() {
        val span = if (isListMode) 1 else if (resources.configuration.screenWidthDp >= 600) 4 else 3 // clean 3-grid / 4-grid icons
        layoutToggleBtn?.setImageResource(if (isListMode) R.drawable.ic_grid else R.drawable.ic_list)
        gridLm = GridLayoutManager(this, span)
        recycler.layoutManager = gridLm
    }

    private fun switchNavTab(tab: Int) {
        currentNavTab = tab
        val containers = intArrayOf(
            R.id.tabHomeContainer, R.id.tabRecentContainer, R.id.tabGalleryContainer,
            R.id.tabStorageContainer, R.id.tabMenuContainer
        )
        for (i in containers.indices) {
            val v = findViewById<View>(containers[i])
            if (i == tab) {
                if (v.visibility != View.VISIBLE) {
                    v.alpha = 0f
                    v.translationY = 12f
                    v.visibility = View.VISIBLE
                    v.animate().alpha(1f).translationY(0f).setDuration(160L).start()
                }
            } else {
                v.visibility = View.GONE
            }
        }
        layoutToggleBtn?.visibility = View.GONE // grid/list lives in Menu after Settings

        val navIds = intArrayOf(R.id.navHome, R.id.navRecent, R.id.navGallery, R.id.navStorage, R.id.navMenu)
        val iconIds = intArrayOf(R.id.navHomeIcon, R.id.navRecentIcon, R.id.navGalleryIcon, R.id.navStorageIcon, R.id.navMenuIcon)
        val labelIds = intArrayOf(R.id.navHomeLabel, R.id.navRecentLabel, R.id.navGalleryLabel, R.id.navStorageLabel, R.id.navMenuLabel)
        val activeColor = ThemeHelper.accentColor(this)
        val inactiveColor = if (ThemeHelper.isLight(this)) ThemeHelper.TEXT_SECONDARY_LIGHT
            else ContextCompat.getColor(this, R.color.text_secondary_dark)
        for (i in navIds.indices) {
            val isSel = i == tab
            findViewById<View>(navIds[i]).setBackgroundResource(if (isSel) R.drawable.bg_nav_pill_active else 0)
            findViewById<ImageView>(iconIds[i]).setColorFilter(if (isSel) activeColor else inactiveColor)
            findViewById<TextView>(labelIds[i]).setTextColor(if (isSel) activeColor else inactiveColor)
        }
        performHaptic()
    }


    private fun showHomeAccountSheet() {
        Thread {
            val me = Td.cast<TdApi.User>(Td.sendSync(TdApi.GetMe(), 10))
            val curSlot = Prefs.activeAccountSlot(this)
            if (me != null) {
                val fullName = listOfNotNull(me.firstName, me.lastName).filter { it.isNotBlank() }.joinToString(" ")
                Prefs.upsertAccountSlot(this, Prefs.AccountSlot(curSlot, fullName.ifBlank { "Account ${curSlot + 1}" }, me.phoneNumber ?: "", me.id))
            }
            val slots = Prefs.accountSlots(this)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                val opts = mutableListOf<PremiumSheet.OptionItem>()
                for (sl in slots) {
                    val isActive = sl.slotId == curSlot
                    val ph = if (sl.phone.isNotBlank()) "+${sl.phone}" else "Telegram"
                    opts.add(PremiumSheet.OptionItem(
                        title = sl.displayName + if (isActive) "  · Active" else "",
                        subtitle = ph,
                        icon = if (isActive) "✅" else "👤"
                    ))
                }
                opts.add(PremiumSheet.OptionItem("Add / Login account", "Sign in another Telegram number", "➕"))
                opts.add(PremiumSheet.OptionItem("Open Settings", "Theme, backup & more", "⚙️"))
                PremiumSheet.showOptions(this, "Telegram Account", "Switch account or login", "👤", opts) { which ->
                    when {
                        which < slots.size -> {
                            val sl = slots[which]
                            if (sl.slotId != curSlot) {
                                Td.switchAccount(this, sl.slotId)
                                val i = Intent(this, LoginActivity::class.java)
                                i.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                                startActivity(i)
                                finish()
                            }
                        }
                        which == slots.size -> {
                            val target = Prefs.nextFreeAccountSlot(this)
                            Prefs.setActiveAccountSlot(this, target)
                            Td.switchAccount(this, target)
                            val i = Intent(this, LoginActivity::class.java)
                            i.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                            startActivity(i)
                            finish()
                        }
                        else -> startActivity(Intent(this, SettingsActivity::class.java))
                    }
                }
            }
        }.start()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("activeNavTab", currentNavTab)
    }

    private fun toggleAppThemeFromMenu() {
        val nextMode = if (ThemeHelper.isLight(this)) 2 else 1
        Prefs.setTheme(this, nextMode)
        ThemeHelper.applyNightMode(this)
        performHaptic()
        intent.putExtra("startNavTab", 4)
        recreate()
    }

    private fun buildMenuFeatures(cacheInfo: String) {
        menuFeatures.clear()
        val isLightNow = ThemeHelper.isLight(this)
        menuFeatures.add(MenuFeature(
            if (isLightNow) "🌙" else "☀️",
            if (isLightNow) "Dark Mode" else "Light Mode",
            if (isLightNow) "Switch to Dark Theme" else "Switch to Light Theme",
            if (isLightNow) "#3B82F6" else "#F59E0B"
        ) {
            toggleAppThemeFromMenu()
        })
        menuFeatures.add(MenuFeature("📱", "Local Storage", "Browse device files & upload", "#00D4A8") {
            startActivity(Intent(this, LocalFilesActivity::class.java))
        })
        menuFeatures.add(MenuFeature("📊", "Storage Analyzer", "Duplicates, large & free up", "#10B981") {
            startActivity(Intent(this, LocalStorageAnalyzerActivity::class.java))
        })
        menuFeatures.add(MenuFeature("📡", "Wi-Fi File Share", "PC & browser wireless transfer", "#0EA5E9") {
            startActivity(Intent(this, WifiShareActivity::class.java))
        })
        menuFeatures.add(MenuFeature("☁️", "Google Drive Bridge", "Copy/Move TG ↔ Drive & >2GB split", "#4285F4") {
            GoogleDriveActivity.open(this)
        })
        menuFeatures.add(MenuFeature("🌉", "Cloud Sync Hub", "Drive + TeraBox + TG (Ad-Free)", "#38BDF8") {
            CloudBridgeHubActivity.open(this)
        })
        menuFeatures.add(MenuFeature("🔀", "Dual-Pane Transfer", "Local ↔ Telegram ↔ Drive side-by-side", "#0EA5E9") {
            DualPaneTransferActivity.open(this)
        })
        menuFeatures.add(MenuFeature("🧠", "Smart Media & Privacy", "Free Up, dHash, EXIF, PDF & OCR", "#10B981") {
            SmartMediaToolsActivity.open(this)
        })
        menuFeatures.add(MenuFeature("📈", "Cloud Analytics", "Channel, Subfolder & Type breakdown", "#F59E0B") {
            CloudAnalyticsActivity.open(this)
        })
        menuFeatures.add(MenuFeature("🛡️", "Telegram Proxy", "MTProto / SOCKS5 proxy switcher", "#8B5CF6") {
            TelegramProxyActivity.open(this)
        })
        menuFeatures.add(MenuFeature("🌐", "Remote URL → Cloud", "Fetch direct links to Cloud", "#38BDF8") {
            StudioRemoteUrlActivity.open(this)
        })
        menuFeatures.add(MenuFeature("📦", "Installed Apps", "Backup APK to Cloud or Wi-Fi", "#22C55E") {
            AppManagerActivity.open(this)
        })
        menuFeatures.add(MenuFeature("📝", "Cloud Notes", "Markdown notes synced to TG", "#F59E0B") {
            CloudNotesActivity.open(this)
        })
        menuFeatures.add(MenuFeature("🖼️", "Screenshots", "Organizer & duplicate cleaner", "#00D4A8") {
            ScreenshotManagerActivity.open(this)
        })
        menuFeatures.add(MenuFeature("📍", "Places Map", "Photos grouped by GPS city", "#3B82F6") {
            PlacesGalleryActivity.open(this)
        })
        menuFeatures.add(MenuFeature("✨", "On This Day", "Cloud memories & slideshow", "#EC4899") {
            MemoriesActivity.open(this)
        })
        menuFeatures.add(MenuFeature("🔗", "Saved Links", "Bookmarks from Telegram", "#38BDF8") {
            SavedLinksActivity.open(this)
        })
        menuFeatures.add(MenuFeature("🎬", "Stream Video URL", "Play MP4 / M3U8 links", "#8B5CF6") {
            PremiumSheet.showInput(
                this,
                "Stream Video URL",
                "Paste any direct HTTP/HTTPS MP4, MKV, or M3U8 stream link",
                "https://...",
                "",
                "Play Now"
            ) { url ->
                val clean = url.trim()
                if (clean.startsWith("http://", true) || clean.startsWith("https://", true)) {
                    StreamUrlPlayerActivity.open(this, clean)
                } else {
                    PremiumToast.make(this, "Enter a valid http:// or https:// URL", Toast.LENGTH_SHORT).show()
                }
            }
        })
        menuFeatures.add(MenuFeature("✨", "AI Smart Gallery", "People, OCR & Duplicates", "#6C5CE7") {
            startActivity(Intent(this, AiGalleryActivity::class.java))
        })
        menuFeatures.add(MenuFeature("📄", "Scan to PDF", "Multi-page Camera PDF", "#00D4A8") {
            startActivity(Intent(this, DocScannerActivity::class.java))
        })
        menuFeatures.add(MenuFeature("📥", "Offline Hub", "Cached files & downloads", "#2AABEE") {
            startActivity(Intent(this, OfflineHubActivity::class.java))
        })
        menuFeatures.add(MenuFeature("🔄", "Auto-Sync", syncMenuSubtitle(), "#22C55E") {
            startActivity(Intent(this, SyncHubActivity::class.java))
        })
        menuFeatures.add(MenuFeature("📁", "New Folder", "Create Telegram folder", "#38BDF8") {
            createCloudFolder()
        })
        menuFeatures.add(MenuFeature("📢", "Import Channel", "Add existing chat/group", "#F59E0B") {
            ImportChannelDialog.show(this) { load(silent = false) }
        })
        menuFeatures.add(MenuFeature("🧹", "Smart Cleaner", "Cache, large files & temp APKs", "#F97316") {
            StudioSmartCleanerActivity.open(this)
        })
        menuFeatures.add(MenuFeature("📤", "Upload Queue", "Active & failed retries", "#38BDF8") {
            StudioUploadQueueActivity.open(this)
        })
        menuFeatures.add(MenuFeature("🗑️", "Recycle Bin", "30-day deleted items", "#EF4444") {
            Thread {
                val tid = TrashHelper.ensureTrashChat(this)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (tid != 0L) {
                        startActivity(Intent(this, FolderTabsActivity::class.java).apply {
                            putExtra(FolderTabsActivity.X_CHAT, tid)
                            putExtra(FolderTabsActivity.X_TITLE, getString(R.string.recycle_bin_title))
                            putExtra(FolderTabsActivity.X_TRASH_MODE, true)
                        })
                    }
                }
            }.start()
        })
        menuFeatures.add(MenuFeature("🛡️", "Anti-Ban Shield", TelegramSafetyGuard.statusSummary(this), "#10B981") {
            StudioSafetyShieldActivity.open(this)
        })
        menuFeatures.add(MenuFeature("🔒", "App Lock", "Biometric & screenshot guard", "#38BDF8") {
            StudioAppLockActivity.open(this)
        })
        menuFeatures.add(MenuFeature("♻️", "Local Trash", "30-day device recycle bin", "#EF4444") {
            StudioLocalTrashActivity.open(this)
        })
        menuFeatures.add(MenuFeature("⬆️", "App Update", "Check for the latest TeleCloud", "#0EA5E9") {
            AppUpdater.checkAndOfferUpdate(this)
        })
        menuFeatures.add(MenuFeature("💾", "Storage & Cache", cacheInfo, "#8B5CF6") {
            startActivity(Intent(this, StorageCacheActivity::class.java))
        })
        menuFeatures.add(MenuFeature("🛠️", "On-Device Studio", "Duplicates, blurry, faces, OCR, vault", "#38BDF8") {
            OnDeviceStudioActivity.open(this)
        })
        menuFeatures.add(MenuFeature("📍", "Photo Places", "GPS-grouped photo locations & map", "#14B8A6") {
            StudioPhotoMapActivity.open(this)
        })
        menuFeatures.add(MenuFeature("🕰️", "Memories", "On This Day & monthly flashbacks", "#EC4899") {
            StudioMemoriesActivity.open(this)
        })
        menuFeatures.add(MenuFeature("🗜️", "Photo Optimizer", "Batch compress, WebP & strip EXIF", "#22C55E") {
            StudioImageToolsActivity.open(this)
        })
        menuFeatures.add(MenuFeature("🧪", "Premium Labs", "Quick experiments & shortcuts", "#A78BFA") {
            PremiumLabsActivity.open(this)
        })
        menuFeatures.add(MenuFeature("⚙️", "Settings", "Accounts, Theme & Backup", "#64748B") {
            startActivity(Intent(this, SettingsActivity::class.java))
        })
        menuFeatures.add(MenuFeature(
            if (isListMode) "▦" else "☰",
            if (isListMode) "Grid layout" else "List layout",
            "Homepage folder view mode",
            "#94A3B8"
        ) {
            isListMode = !isListMode
            Prefs.setHomeLayout(this, if (isListMode) 1 else 0)
            applyLayoutManager()
            if (::adapter.isInitialized) adapter.notifyDataSetChanged()
            buildMenuFeatures(cacheInfoForMenu())
            performHaptic()
        })
        if (::menuTabAdapter.isInitialized) menuTabAdapter.notifyDataSetChanged()
    }

    private fun syncMenuSubtitle(): String {
        val on = Prefs.syncOn(this)
        val n = Prefs.syncFolders(this).size
        return if (on) "ON · $n folder${if (n == 1) "" else "s"} · tap to manage" else "OFF · tap to enable"
    }

    /** Premium Auto-Sync control sheet from the menu: master ON/OFF + quick actions. */
    private fun openSyncSheet() {
        val n = Prefs.syncFolders(this).size
        val on = Prefs.syncOn(this)
        Thread {
            var remaining = 0
            for (f in SyncEngine.folders(this)) {
                if (!f.autoUpload) continue
                try { remaining += SyncEngine.computeFolderStats(this, f).remainingFiles } catch (_: Exception) {}
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                val sub = if (on) {
                    if (n == 0) "Sync is ON but no folder is set yet"
                    else "ON · $n folder${if (n == 1) "" else "s"} · $remaining file(s) waiting to upload"
                } else "Sync is currently OFF"
                val opts = mutableListOf(
                    PremiumSheet.OptionItem(
                        if (on) "Turn Sync OFF" else "Turn Sync ON",
                        if (on) "Stop watching folders (queue is kept)" else "Watch selected folders & auto-upload new files",
                        if (on) "⭕" else "✅"
                    ),
                    PremiumSheet.OptionItem(
                        "Sync all folders now",
                        "Re-scan and upload every file not yet in Telegram",
                        "⬆️"
                    ),
                    PremiumSheet.OptionItem(
                        if (n == 0) "Choose a folder to sync" else "Add another folder",
                        "Pick any device folder to keep backed up",
                        "📁"
                    ),
                    PremiumSheet.OptionItem(
                        "Manage sync folders",
                        "Per-folder progress, auto-upload & remove",
                        "📂"
                    )
                )
                PremiumSheet.showOptions(this, "🔄 Auto-Sync", sub, "🔄", opts) { which ->
                    when (which) {
                        0 -> {
                            val newOn = !Prefs.syncOn(this)
                            Prefs.setSyncOn(this, newOn)
                            if (newOn) SyncEngine.schedule(this)
                            else {
                                val wm = androidx.work.WorkManager.getInstance(this)
                                wm.cancelUniqueWork(SyncEngine.WORK_TAG)
                                wm.cancelUniqueWork(SyncEngine.WORK_TAG_INSTANT)
                            }
                            PremiumToast.make(this, if (newOn) "Auto-Sync ON" else "Auto-Sync OFF", Toast.LENGTH_SHORT).show()
                            refreshBadge()
                            buildMenuFeatures(cacheInfoForMenu())
                        }
                        1 -> {
                            if (!Prefs.syncOn(this)) Prefs.setSyncOn(this, true)
                            SyncEngine.schedule(this)
                            SyncEngine.syncNow(this, forceAll = true)
                            PremiumToast.make(this, R.string.sync_started, Toast.LENGTH_SHORT).show()
                            UploadActivity.openMonitor(this)
                        }
                        2 -> pickSyncFolder()
                        3 -> SyncHubActivity.open(this)
                    }
                }
            }
        }.start()
    }

    private var lastKnownCloudFiles = -1
    private var lastKnownFolderCount = -1

    private fun refreshHomeSummaryCard(totalCloudFiles: Int = lastKnownCloudFiles, folderCount: Int = lastKnownFolderCount) {
        if (totalCloudFiles >= 0) lastKnownCloudFiles = totalCloudFiles
        if (folderCount >= 0) lastKnownFolderCount = folderCount
        val storageTv = findViewById<TextView>(R.id.homeSummaryStorageText) ?: return
        val storageBar = findViewById<ProgressBar>(R.id.homeSummaryStorageBar)
        val filesTv = findViewById<TextView>(R.id.homeSummaryFilesCount)

        val fCount = if (lastKnownFolderCount >= 0) lastKnownFolderCount else (Prefs.folders(this).size + 1)
        filesTv?.text = if (lastKnownCloudFiles >= 0) "$lastKnownCloudFiles files · $fCount folders" else "$fCount folders"

        Thread {
            try {
                val stat = android.os.StatFs(android.os.Environment.getDataDirectory().path)
                val total = stat.totalBytes.coerceAtLeast(1L)
                val avail = stat.availableBytes.coerceAtLeast(0L)
                val used = (total - avail).coerceAtLeast(0L)
                val pct = ((used * 100L) / total).toInt().coerceIn(0, 100)
                val summary = "Phone: ${Media.formatBytes(used)} / ${Media.formatBytes(total)}"
                val freeStr = "${Media.formatBytes(avail)} free"
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    storageTv.text = summary
                    storageBar?.progress = pct
                    findViewById<TextView>(R.id.homeSummaryPctBadge)?.text = "$pct%"
                    findViewById<TextView>(R.id.homeSummaryFreeText)?.text = freeStr
                }
            } catch (_: Exception) {}
        }.start()
    }

    private fun cacheInfoForMenu(): String = try {
        val dir = cacheDir
        var sz = 0L
        dir.walkTopDown().filter { it.isFile }.forEach { sz += it.length() }
        "Cached: ${Media.formatBytes(sz)}"
    } catch (_: Exception) { "Storage & Cache" }

    private fun refreshConnectedCloudsCards(forceRefresh: Boolean) {
        val driveConnected = GoogleDriveClient.isConnected(this)
        val tbConnected = TeraBoxClient.isConnected(this)

        val driveCard = findViewById<View>(R.id.homeDriveStorageCard) ?: return
        val tbCard = findViewById<View>(R.id.homeTeraBoxStorageCard) ?: return
        val connectPill = findViewById<TextView>(R.id.homeConnectCloudsPill) ?: return

        driveCard.visibility = if (driveConnected) View.VISIBLE else View.GONE
        tbCard.visibility = if (tbConnected) View.VISIBLE else View.GONE
        connectPill.visibility = if (driveConnected && tbConnected) View.GONE else View.VISIBLE
        connectPill.text = when {
            !driveConnected && !tbConnected -> "+ Connect Google Drive / TeraBox"
            !driveConnected -> "+ Connect Google Drive"
            else -> "+ Connect TeraBox (Ad-Free)"
        }

        fun paintCard(
            used: Long,
            total: Long,
            accountLabel: String,
            accountTv: TextView?,
            pctBadge: TextView?,
            bar: ProgressBar?,
            usageTv: TextView?,
            freeTv: TextView?
        ) {
            accountTv?.text = accountLabel
            if (total > 0L) {
                val pct = ((used * 100L) / total).toInt().coerceIn(0, 100)
                val free = (total - used).coerceAtLeast(0L)
                pctBadge?.text = "$pct%"
                bar?.progress = pct
                usageTv?.text = "${Media.formatBytes(used)} / ${Media.formatBytes(total)}"
                val warnColor = when {
                    pct >= 95 -> android.graphics.Color.parseColor("#EF4444")
                    pct >= 85 -> android.graphics.Color.parseColor("#F59E0B")
                    else -> android.graphics.Color.parseColor("#22C55E")
                }
                freeTv?.text = if (pct >= 85) "${Media.formatBytes(free)} free · Move → TG" else "${Media.formatBytes(free)} free"
                freeTv?.setTextColor(warnColor)
                pctBadge?.setTextColor(if (pct >= 85) warnColor else android.graphics.Color.parseColor("#38BDF8"))
                bar?.progressTintList = android.content.res.ColorStateList.valueOf(
                    if (pct >= 85) warnColor else android.graphics.Color.parseColor("#38BDF8")
                )
            } else {
                pctBadge?.text = "LIVE"
                bar?.progress = 0
                usageTv?.text = "Syncing storage quota…"
                freeTv?.text = "Tap to open"
                freeTv?.setTextColor(android.graphics.Color.parseColor("#38BDF8"))
            }
        }

        if (driveConnected) {
            paintCard(
                GoogleDriveClient.savedUsageBytes(this),
                GoogleDriveClient.savedLimitBytes(this),
                GoogleDriveClient.savedEmail(this).ifBlank { "Google Account" },
                findViewById(R.id.homeDriveAccountTv),
                findViewById(R.id.homeDrivePctBadge),
                findViewById(R.id.homeDriveStorageBar),
                findViewById(R.id.homeDriveStorageText),
                findViewById(R.id.homeDriveFreeText)
            )
            if (forceRefresh || GoogleDriveClient.isQuotaStale(this)) {
                Thread {
                    val about = GoogleDriveClient.fetchAbout(this)
                    if (about != null) {
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed) {
                                paintCard(
                                    about.usageBytes,
                                    about.limitBytes,
                                    about.email.ifBlank { "Google Account" },
                                    findViewById(R.id.homeDriveAccountTv),
                                    findViewById(R.id.homeDrivePctBadge),
                                    findViewById(R.id.homeDriveStorageBar),
                                    findViewById(R.id.homeDriveStorageText),
                                    findViewById(R.id.homeDriveFreeText)
                                )
                            }
                        }
                    }
                }.start()
            }
        }

        if (tbConnected) {
            paintCard(
                TeraBoxClient.savedUsedBytes(this),
                TeraBoxClient.savedTotalBytes(this),
                "${TeraBoxClient.savedUserName(this)} · Ad-Free",
                findViewById(R.id.homeTeraBoxAccountTv),
                findViewById(R.id.homeTeraBoxPctBadge),
                findViewById(R.id.homeTeraBoxStorageBar),
                findViewById(R.id.homeTeraBoxStorageText),
                findViewById(R.id.homeTeraBoxFreeText)
            )
            if (forceRefresh || TeraBoxClient.isQuotaStale(this)) {
                Thread {
                    val q = TeraBoxClient.fetchQuotaAndUser(this)
                    if (q != null) {
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed) {
                                paintCard(
                                    q.usedBytes,
                                    q.totalBytes,
                                    "${q.displayName} · Ad-Free",
                                    findViewById(R.id.homeTeraBoxAccountTv),
                                    findViewById(R.id.homeTeraBoxPctBadge),
                                    findViewById(R.id.homeTeraBoxStorageBar),
                                    findViewById(R.id.homeTeraBoxStorageText),
                                    findViewById(R.id.homeTeraBoxFreeText)
                                )
                            }
                        }
                    }
                }.start()
            }
        }
    }

    override fun onDestroy() {
        TeraBoxClient.TransferEngine.removeListener(tbHomeTransferListener)
        GDriveTransferEngine.removeListener(gdHomeTransferListener)
        super.onDestroy()
        miniAudioController?.detach()
        Td.removeUpdateHandler(tdUpdateHandler)
        Td.removeFileListener(fileListener)
        UploadQueue.removeListener(transferListener)
        DownloadTracker.removeListener(downloadListener)
    }

    override fun onResume() {
        super.onResume()
        SecurityHelper.applyScreenSecurity(this)
        SecurityHelper.requireUnlockIfNeeded(this)
        refreshBadge()
        renderTransferBanner(UploadQueue.currentStats)
        load(silent = true)
        refreshHomeSummaryCard()
        Thread {
            val info = cacheInfoForMenu()
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    buildMenuFeatures(info)
                }
            }
        }.start()
    }

    private fun renderTransferBanner(stats: UploadQueue.TransferStats) {
        val dl = DownloadTracker.currentStats
        if (!stats.isRunning && UploadQueue.pending(this).isEmpty()) {
            if (dl.isActive) {
                liveCard.visibility = View.VISIBLE
                val countStr = if (dl.totalFiles > 1) " ${dl.completedFiles}/${dl.totalFiles}" else ""
                liveTitle.text = "Downloading$countStr • ${dl.fileName}"
                livePct.text = "${dl.percent}%"
                liveBar.progress = dl.percent
                liveMeta.text = "${Media.formatSpeed(dl.speedBytesPerSec)}  •  ETA ${Media.formatEta(dl.etaSeconds)}  •  ${Media.formatBytes(dl.bytesDone)} / ${Media.formatBytes(dl.bytesTotal)}"
                return
            }
            liveCard.visibility = View.GONE
            return
        }
        liveCard.visibility = View.VISIBLE
        val modeLabel = if (stats.isSync) "Syncing" else "Uploading"
        if (!stats.isRunning && !stats.blockedReason.isNullOrBlank()) {
            // Safety guard / cooldown / caps — show WHY sync is waiting
            liveTitle.text = "Sync waiting • ${stats.completedFiles}/${stats.totalFiles}"
            livePct.text = "${stats.overallPercent}%"
            liveBar.progress = stats.overallPercent
            liveMeta.text = stats.blockedReason
            return
        }
        liveTitle.text = if (stats.isPaused) {
            "$modeLabel paused • ${stats.completedFiles}/${stats.totalFiles}"
        } else {
            "$modeLabel ${stats.completedFiles}/${stats.totalFiles} • ${stats.currentFileName}"
        }
        val pct = stats.overallPercent
        livePct.text = "$pct%"
        liveBar.progress = pct
        liveMeta.text = "${Media.formatSpeed(stats.speedBytesPerSec)}  •  ETA ${Media.formatEta(stats.etaSeconds)}  •  ${Media.formatBytes(stats.totalBytesDone)} / ${Media.formatBytes(stats.totalBytesAll)}"
    }

    private fun refreshBadge() {
        val status = findViewById<TextView>(R.id.statusLine)
        val syncOn = Prefs.syncOn(this)
        val n = Prefs.syncFolders(this).size
        status.text = if (syncOn && n > 0) "Auto-Sync ON ($n)" else getString(R.string.status_ready)
    }

    private fun applyFabGlassBlur(enable: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val fx = if (enable) RenderEffect.createBlurEffect(22f, 22f, Shader.TileMode.CLAMP) else null
            mainContentRoot?.setRenderEffect(fx)
            floatingNavBar?.setRenderEffect(fx)
        }
    }

    private fun styleSpeedDialForTheme() {
        val sd = speedDial ?: return
        val light = ThemeHelper.isLight(this)
        val density = resources.displayMetrics.density
        fabGlassBackdrop?.setBackgroundColor(
            if (light) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) 0xA8F4F7FB.toInt() else 0xCCF0F4FA.toInt()
            } else {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) 0x8C060A12.toInt() else 0xC4060A12.toInt()
            }
        )
        for (i in 0 until sd.childCount) {
            val row = sd.getChildAt(i) as? ViewGroup ?: continue
            val label = row.getChildAt(0) as? TextView ?: continue
            if (light) {
                label.background = ThemeHelper.roundedRect(0xFFFFFFFF.toInt(), 24f * density, 0xFFDCE4EF.toInt(), (1f * density).toInt())
                label.setTextColor(ThemeHelper.TEXT_PRIMARY_LIGHT)
            } else {
                label.setBackgroundResource(R.drawable.bg_speed_label)
                label.setTextColor(0xFFF8FAFC.toInt())
            }
            label.elevation = 6f * density
        }
    }

    private fun toggleSpeed() {
        speedOpen = !speedOpen
        val sd = speedDial ?: return
        if (speedOpen) {
            styleSpeedDialForTheme()
            applyFabGlassBlur(true)
            fabGlassBackdrop?.let { bg ->
                bg.animate().cancel()
                bg.visibility = View.VISIBLE
                bg.alpha = 0f
                bg.animate().alpha(1f).setDuration(200).setListener(null).start()
            }
            sd.animate().cancel()
            sd.visibility = View.VISIBLE
            sd.alpha = 1f
            sd.translationY = 0f
            val childCount = sd.childCount
            for (i in 0 until childCount) {
                val child = sd.getChildAt(i)
                val reverseIdx = (childCount - 1 - i).coerceAtLeast(0)
                child.animate().cancel()
                child.alpha = 0f
                child.translationY = 28f
                child.scaleX = 0.92f
                child.scaleY = 0.92f
                child.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setStartDelay((reverseIdx * 28).toLong())
                    .setDuration(190)
                    .start()
            }
            fab?.animate()?.rotation(135f)?.setDuration(200)?.start()
        } else {
            closeSpeed()
        }
        performHaptic()
    }

    private fun closeSpeed() {
        speedOpen = false
        val sd = speedDial ?: return
        applyFabGlassBlur(false)
        fabGlassBackdrop?.let { bg ->
            bg.animate().cancel()
            bg.animate().alpha(0f).setDuration(160)
                .setListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(a: Animator) {
                        if (!speedOpen) bg.visibility = View.GONE
                    }
                }).start()
        }
        sd.animate().cancel()
        sd.animate().alpha(0f).translationY(28f).setDuration(150)
            .setListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: Animator) {
                    if (!speedOpen) sd.visibility = View.GONE
                }
            }).start()
        fab?.animate()?.rotation(0f)?.setDuration(200)?.start()
    }

    private fun performHaptic() {
        if (Prefs.haptics(this)) {
            try { fab?.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY) } catch (_: Exception) {}
        }
    }

    // ------------------------------------------------------------------
    // Data loading
    // ------------------------------------------------------------------

    private fun load(silent: Boolean) {
        if (!loading.compareAndSet(false, true)) return
        if (!silent && rows.isEmpty()) shimmerView.visibility = View.VISIBLE

        Thread {
            try {
                val cid = Td.ensureSavedMessagesChat()
                if (cid == 0L) {
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        loading.set(false)
                        refreshLayout.isRefreshing = false
                        shimmerView.visibility = View.GONE
                        findViewById<TextView>(R.id.statusLine).text = getString(R.string.err_td)
                    }
                    return@Thread
                }
                savedChatId = cid

                val meUser = Td.cast<TdApi.User>(Td.sendSync(TdApi.GetMe(), 15))

                val photoCnt = countMsg(savedChatId, TdApi.SearchMessagesFilterPhoto())
                val videoCnt = countMsg(savedChatId, TdApi.SearchMessagesFilterVideo())
                val audioCnt = countMsg(savedChatId, TdApi.SearchMessagesFilterAudio()) +
                    countMsg(savedChatId, TdApi.SearchMessagesFilterVoiceNote())
                val docAllCnt = countMsg(savedChatId, TdApi.SearchMessagesFilterDocument())
                val animCnt = countMsg(savedChatId, TdApi.SearchMessagesFilterAnimation())
                val totalSaved = photoCnt + videoCnt + audioCnt + docAllCnt + animCnt
                val favCnt = Prefs.favoriteIdsForChat(this, savedChatId).size

                val folders = Prefs.folders(this).sortedByDescending { it.pinned }
                val folderCounts = HashMap<Long, Int>()
                var allPhotos = photoCnt
                var allVideos = videoCnt + animCnt
                var allDocs = docAllCnt
                var allAudio = audioCnt

                // Aggregate Recently Saved across Saved Messages + ALL unlocked cloud folders (v23.0)
                val recentMap = LinkedHashMap<String, Media.Item>()
                fun collectRecentFrom(targetChatId: Long, maxTake: Int) {
                    val h = Td.cast<TdApi.Messages>(Td.sendSync(TdApi.GetChatHistory().apply {
                        chatId = targetChatId
                        fromMessageId = 0L
                        offset = 0
                        limit = maxTake
                        onlyLocal = false
                    }, 12)) ?: return
                    for (m in h.messages) {
                        val item = Media.Item.fromMessage(m) ?: continue
                        recentMap["${item.chatId}_${item.messageId}"] = item
                    }
                }
                collectRecentFrom(savedChatId, 20)

                for (f in folders) {
                    val fp = countMsg(f.chatId, TdApi.SearchMessagesFilterPhoto())
                    val fv = countMsg(f.chatId, TdApi.SearchMessagesFilterVideo()) +
                        countMsg(f.chatId, TdApi.SearchMessagesFilterAnimation())
                    val fd = countMsg(f.chatId, TdApi.SearchMessagesFilterDocument())
                    val fa = countMsg(f.chatId, TdApi.SearchMessagesFilterAudio()) +
                        countMsg(f.chatId, TdApi.SearchMessagesFilterVoiceNote())
                    val fc = fp + fv + fd + fa
                    folderCounts[f.chatId] = fc
                    allPhotos += fp
                    allVideos += fv
                    allDocs += fd
                    allAudio += fa
                    if (!Prefs.isFolderLocked(this, f.chatId)) {
                        collectRecentFrom(f.chatId, 10)
                    }
                    // Fetch real Telegram channel/group profile photo for Homepage card
                    val chat = Td.cast<TdApi.Chat>(Td.sendSync(TdApi.GetChat(f.chatId), 6))
                    val small = chat?.photo?.small
                    if (small != null) {
                        folderPhotoFileId[f.chatId] = small.id
                        val loc = small.local
                        if (loc != null && loc.isDownloadingCompleted && !loc.path.isNullOrEmpty()) {
                            folderPhotoPath[f.chatId] = loc.path
                        } else {
                            Td.send(TdApi.DownloadFile(small.id, 16, 0, 0, false), null)
                        }
                    }
                }

                val recents = recentMap.values.sortedByDescending { it.date }.take(30)
                val totalAllCloud = allPhotos + allVideos + allDocs + allAudio

                val stats = Td.cast<TdApi.StorageStatisticsFast>(
                    Td.sendSync(TdApi.GetStorageStatisticsFast(), 15)
                )
                val offlineDir = File(
                    android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS),
                    "TeleCloud"
                )
                val offlineBytes = try {
                    if (offlineDir.exists()) offlineDir.walkTopDown().filter { it.isFile }.sumOf { it.length() } else 0L
                } catch (_: Exception) { 0L }

                val newHomeRows = mutableListOf<Row>()
                // Device Storage Shortcuts on Homepage: Phone Memory, SD Card (if mounted), Download folder
                val volumes = LocalFileScanner.storageVolumes(this)
                val primaryVol = volumes.firstOrNull()?.second ?: LocalFileScanner.primaryRoot()
                newHomeRows.add(
                    Row.DeviceShortcutRow(
                        title = "Phone Memory",
                        sub = LocalFileScanner.freeSpaceSummary(primaryVol),
                        iconRes = R.drawable.ic_phone_storage,
                        colorHex = "#0EA5E9",
                        path = primaryVol.absolutePath
                    )
                )
                volumes.drop(1).forEach { (_, sdDir) ->
                    newHomeRows.add(
                        Row.DeviceShortcutRow(
                            title = "SD Card",
                            sub = LocalFileScanner.freeSpaceSummary(sdDir),
                            iconRes = R.drawable.ic_sd_card,
                            colorHex = "#8B5CF6",
                            path = sdDir.absolutePath
                        )
                    )
                }
                val dlDir = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)
                if (dlDir.exists()) {
                    newHomeRows.add(
                        Row.DeviceShortcutRow(
                            title = "Download",
                            sub = "Phone Downloads",
                            iconRes = R.drawable.ic_download_folder,
                            colorHex = "#10B981",
                            path = dlDir.absolutePath
                        )
                    )
                }
                newHomeRows.add(Row.Hero(savedChatId, getString(R.string.saved_messages), totalSaved))
                for (f in folders) {
                    newHomeRows.add(Row.FolderRow(f, folderCounts[f.chatId] ?: 0))
                }
                val totalCloudFiles = totalSaved + folderCounts.values.sum()

                val newGalleryRows = mutableListOf<Row>()
                newGalleryRows.add(Row.CategoryRow(Media.Category.PHOTOS, photoCnt))
                newGalleryRows.add(Row.CategoryRow(Media.Category.VIDEOS, videoCnt + animCnt))
                newGalleryRows.add(Row.CategoryRow(Media.Category.DOCS, docAllCnt))
                newGalleryRows.add(Row.CategoryRow(Media.Category.AUDIO, audioCnt))
                newGalleryRows.add(Row.CategoryRow(Media.Category.ARCHIVE, 0))
                newGalleryRows.add(Row.FavoritesRow(favCnt))

                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    loading.set(false)
                    refreshLayout.isRefreshing = false
                    shimmerView.visibility = View.GONE

                    rows.clear()
                    rows.addAll(newHomeRows)
                    adapter.notifyDataSetChanged()
                    refreshHomeSummaryCard(totalCloudFiles, newHomeRows.size)

                    galleryRows.clear()
                    galleryRows.addAll(newGalleryRows)
                    galleryTabAdapter.notifyDataSetChanged()

                    recentItems.clear()
                    recentItems.addAll(recents)
                    applyRecentFilter()

                    if (meUser != null) {
                        val hr = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
                        val gRes = when {
                            hr < 12 -> R.string.greeting_morning
                            hr < 17 -> R.string.greeting_afternoon
                            else -> R.string.greeting_evening
                        }
                        findViewById<TextView>(R.id.greetingText).text = getString(gRes, meUser.firstName)
                    }
                    findViewById<TextView>(R.id.statusLine).text = getString(R.string.status_ready)
                    // Homepage corner profile avatar
                    try {
                        val letter = meUser?.firstName?.firstOrNull()?.uppercaseChar()?.toString() ?: "T"
                        findViewById<TextView>(R.id.profileAvatarLetter)?.apply {
                            text = letter
                            visibility = android.view.View.VISIBLE
                        }
                        val photo = meUser?.profilePhoto?.small
                        if (photo != null) {
                            val path = photo.local?.path
                            if (!path.isNullOrEmpty() && java.io.File(path).exists()) {
                                com.bumptech.glide.Glide.with(this@MainActivity)
                                    .load(java.io.File(path))
                                    .circleCrop()
                                    .into(findViewById(R.id.profileAvatarImage))
                                findViewById<TextView>(R.id.profileAvatarLetter)?.visibility = android.view.View.GONE
                            } else {
                                Td.send(TdApi.DownloadFile(photo.id, 32, 0, 0, false), null)
                            }
                        }
                    } catch (_: Exception) {}

                    val cacheBytes = stats?.filesSize ?: 0L
                    val cacheLabel = if (stats != null) getString(R.string.cache_used, Media.formatBytes(cacheBytes)) else "Tap to manage"
                    buildMenuFeatures(cacheLabel)

                    // Populate dedicated Storage & Live Summary tab (v23.0)
                    findViewById<TextView>(R.id.storageCloudCount).text = totalAllCloud.toString()
                    findViewById<TextView>(R.id.storageCacheSize).text = Media.formatBytes(cacheBytes)
                    findViewById<TextView>(R.id.storageOfflineSize).text = Media.formatBytes(offlineBytes)
                    val bar = findViewById<StorageBreakdownBar>(R.id.storageBreakdownBar)
                    bar.setSegments(listOf(
                        StorageBreakdownBar.Segment(allPhotos.toFloat(), 0xFF38BDF8.toInt()),
                        StorageBreakdownBar.Segment(allVideos.toFloat(), 0xFFA855F7.toInt()),
                        StorageBreakdownBar.Segment(allDocs.toFloat(), 0xFF22C55E.toInt()),
                        StorageBreakdownBar.Segment(allAudio.toFloat(), 0xFFF59E0B.toInt()),
                        StorageBreakdownBar.Segment((cacheBytes / (1024f * 1024f)).coerceAtMost(500f) / 10f, 0xFFEC4899.toInt())
                    ))
                    findViewById<TextView>(R.id.storageLegendText).text =
                        "🔵 Photos: $allPhotos    🟣 Videos: $allVideos\n" +
                        "🟢 Docs: $allDocs    🟡 Audio: $allAudio    🩷 Cache: ${Media.formatBytes(cacheBytes)}"
                }
            } catch (_: Exception) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    loading.set(false)
                    refreshLayout.isRefreshing = false
                    shimmerView.visibility = View.GONE
                }
            }
        }.start()
    }

    private fun countMsg(chatId: Long, filter: TdApi.SearchMessagesFilter): Int {
        val c = TdApi.GetChatMessageCount().apply {
            this.chatId = chatId
            this.filter = filter
            this.returnLocal = false
        }
        return Td.cast<TdApi.Count>(Td.sendSync(c, 15))?.count ?: 0
    }

    // ------------------------------------------------------------------
    // Actions
    // ------------------------------------------------------------------

    private fun pickFiles(destChatId: Long = 0L) {
        pendingUploadDestChatId = destChatId
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("*/*"))
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        @Suppress("DEPRECATION")
        startActivityForResult(Intent.createChooser(intent, getString(R.string.pick_media)), 2001)
    }

    private fun pickSyncFolder() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        @Suppress("DEPRECATION")
        startActivityForResult(intent, 2002)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == SecurityHelper.REQ_APP_LOCK) {
            if (resultCode == RESULT_OK) SecurityHelper.markUnlocked() else finish()
            return
        }
        if (resultCode != RESULT_OK) return
        when (requestCode) {
            2001 -> {
                val uris = data?.clipData?.let { cd -> (0 until cd.itemCount).map { cd.getItemAt(it).uri } }
                    ?: listOfNotNull(data?.data)
                if (uris.isNotEmpty()) UploadActivity.start(this, ArrayList(uris), pendingUploadDestChatId)
                pendingUploadDestChatId = 0L
            }
            2002 -> {
                val tree = data?.data ?: return
                try {
                    contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: Exception) {}
                chooseSyncDestination(tree)
            }
        }
    }

    private fun chooseSyncDestination(tree: Uri) {
        val folders = Prefs.folders(this)
        val names = mutableListOf(getString(R.string.saved_messages))
        val ids = mutableListOf(0L)
        for (f in folders) { names.add(f.title); ids.add(f.chatId) }
        val opts = names.mapIndexed { idx, nm ->
            PremiumSheet.OptionItem(
                title = nm,
                subtitle = if (idx == 0) "Telegram Saved Messages" else "Private Cloud Folder",
                icon = if (idx == 0) "☁️" else "📁"
            )
        }
        PremiumSheet.showOptions(
            this,
            getString(R.string.sync_destination),
            "Choose where synced files will be uploaded",
            "🔄",
            opts
        ) { which ->
            SyncFolderSetup.addFolderWithChoice(this, tree, ids[which], names[which])
            if (!Prefs.syncOn(this)) {
                Prefs.setSyncOn(this, true)
                refreshBadge()
            }
        }
    }

    private fun createCloudFolder() {
        PremiumSheet.showInput(
            this,
            getString(R.string.new_cloud_folder),
            "Creates a private Telegram channel folder in your Drive",
            getString(R.string.folder_name_hint),
            "",
            getString(R.string.create)
        ) { name ->
            createChannelFolder(name)
        }
    }

    private fun createChannelFolder(name: String) {
        PremiumToast.make(this, R.string.creating_folder, Toast.LENGTH_SHORT).show()
        Thread {
            val req = TdApi.CreateNewSupergroupChat().apply {
                title = name
                isChannel = true
                description = "TeleCloud folder"
            }
            val chat = Td.cast<TdApi.Chat>(Td.sendSync(req, 30))
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (chat == null) {
                    PremiumToast.make(this, R.string.err_td, Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                Prefs.addFolder(
                    this,
                    Prefs.CloudFolder(chat.id, name, "📁", System.currentTimeMillis(), true)
                )
                PremiumToast.make(this, R.string.folder_created, Toast.LENGTH_LONG).show()
                load(silent = false)
            }
        }.start()
    }

    // ------------------------------------------------------------------
    // Recently Saved Horizontal Carousel Adapter
    // ------------------------------------------------------------------

    private fun buildRecentFilterChips() {
        val row = findViewById<LinearLayout>(R.id.recentFilterRow) ?: return
        row.removeAllViews()
        val dp = resources.displayMetrics.density
        val labels = listOf("All", "📷 Photos", "🎬 Videos", "📄 Docs", "🎵 Audio")
        val dark = !ThemeHelper.isLight(this)
        val activeBg = android.graphics.Color.parseColor("#2A38BDF8")
        val idleBg = if (dark) android.graphics.Color.parseColor("#16FFFFFF") else android.graphics.Color.parseColor("#120F172A")
        val activeTxt = android.graphics.Color.parseColor("#38BDF8")
        val idleTxt = if (dark) android.graphics.Color.parseColor("#CBD5E1") else android.graphics.Color.parseColor("#334155")

        labels.forEachIndexed { idx, label ->
            val selected = recentFilterMode == idx
            val tv = TextView(this).apply {
                text = label
                textSize = 12f
                setTypeface(null, if (selected) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
                setTextColor(if (selected) activeTxt else idleTxt)
                setPadding((14 * dp).toInt(), (7 * dp).toInt(), (14 * dp).toInt(), (7 * dp).toInt())
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = 18 * dp
                    setColor(if (selected) activeBg else idleBg)
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = (8 * dp).toInt() }
                setOnClickListener {
                    if (recentFilterMode != idx) {
                        it.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
                        recentFilterMode = idx
                        buildRecentFilterChips()
                        applyRecentFilter()
                    }
                }
            }
            row.addView(tv)
        }
    }

    private fun applyRecentFilter() {
        recentDisplayed.clear()
        val filtered = when (recentFilterMode) {
            1 -> recentItems.filter { it.isPhoto || it.isImageDocument }
            2 -> recentItems.filter { it.isVideo || it.isVideoDocument }
            3 -> recentItems.filter { it.isDocument && !it.isImageDocument && !it.isVideoDocument }
            4 -> recentItems.filter { it.isAudio }
            else -> recentItems
        }
        recentDisplayed.addAll(filtered)
        recentAdapter.notifyDataSetChanged()
        recentEmptyText.visibility = if (recentDisplayed.isEmpty()) View.VISIBLE else View.GONE
        val totalBytes = recentDisplayed.sumOf { it.sizeBytes() }
        findViewById<TextView>(R.id.recentSummaryTv)?.text = if (recentDisplayed.isEmpty()) {
            "No recent files in this category"
        } else {
            "${recentDisplayed.size} files · ${Media.formatBytes(totalBytes)}"
        }
    }

    inner class RecentAdapter : RecyclerView.Adapter<RecentAdapter.RVH>() {
        inner class RVH(v: View) : RecyclerView.ViewHolder(v) {
            val thumb: ImageView = v.findViewById(R.id.recentThumb)
            val docEmoji: TextView = v.findViewById(R.id.recentDocEmoji)
            val duration: TextView = v.findViewById(R.id.recentDuration)
            val play: View = v.findViewById(R.id.recentPlay)
            val ext: TextView = v.findViewById(R.id.recentExt)
            val name: TextView = v.findViewById(R.id.recentName)
            val meta: TextView = v.findViewById(R.id.recentMeta)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RVH =
            RVH(layoutInflater.inflate(R.layout.item_recent_thumb, parent, false))

        override fun getItemCount() = recentDisplayed.size

        override fun onBindViewHolder(holder: RVH, position: Int) {
            val item = recentDisplayed[position]
            val isVid = item.isVideo || item.isVideoDocument
            holder.play.visibility = if (isVid) View.VISIBLE else View.GONE
            UiPolish.attachSpringPress(holder.itemView, 0.95f)

            val dur = item.durationSec()
            if (isVid && dur > 0) {
                holder.duration.visibility = View.VISIBLE
                holder.duration.text = Media.formatDuration(dur)
            } else {
                holder.duration.visibility = View.GONE
            }

            val extLabel = item.fileExtension().uppercase()
            if ((item.isDocument || item.isAudio) && extLabel.isNotEmpty()) {
                holder.ext.visibility = View.VISIBLE
                holder.ext.text = extLabel
            } else {
                holder.ext.visibility = View.GONE
            }

            holder.name.text = item.fileName().ifBlank { if (isVid) "Video" else "Photo" }
            val szStr = Media.formatBytes(item.sizeBytes())
            val dtStr = Media.formatDate(item.date)
            holder.meta.text = if (szStr.isNotBlank()) "$szStr · $dtStr" else dtStr

            val tf = item.thumbFile()
            val localPath = tf?.let { f ->
                recentThumbPaths[f.id] ?: f.local?.path?.takeIf { f.local.isDownloadingCompleted && !it.isNullOrEmpty() }
            }
            if (!localPath.isNullOrEmpty()) {
                holder.docEmoji.visibility = View.GONE
                holder.thumb.visibility = View.VISIBLE
                Glide.with(this@MainActivity).load(File(localPath)).override(320, 320).centerCrop().into(holder.thumb)
            } else {
                val bmp = Td.minithumbnail(item.miniBytes())
                if (bmp != null) {
                    holder.docEmoji.visibility = View.GONE
                    holder.thumb.visibility = View.VISIBLE
                    holder.thumb.setImageBitmap(bmp)
                } else {
                    holder.thumb.setImageResource(R.color.thumb_placeholder)
                    if (item.isAudio || item.isDocument) {
                        holder.docEmoji.visibility = View.VISIBLE
                        holder.docEmoji.text = when {
                            item.isAudio -> "🎵"
                            extLabel == "PDF" -> "📕"
                            extLabel in setOf("APK", "APKS", "XAPK", "APKM") -> "🤖"
                            item.isArchive -> "📦"
                            else -> "📄"
                        }
                    } else {
                        holder.docEmoji.visibility = View.GONE
                    }
                }
                if (tf != null) {
                    Td.send(TdApi.DownloadFile().apply {
                        fileId = tf.id; priority = 6; offset = 0; limit = 0; synchronous = false
                    }, null)
                }
            }

            holder.itemView.setOnClickListener {
                val ids = recentDisplayed.map { it.messageId }.toLongArray()
                val cids = recentDisplayed.map { if (it.chatId != 0L) it.chatId else savedChatId }.toLongArray()
                val targetCid = if (item.chatId != 0L) item.chatId else savedChatId
                startActivity(Intent(this@MainActivity, ViewerActivity::class.java).apply {
                    putExtra("chatId", targetCid)
                    putExtra("startId", item.messageId)
                    putExtra("ids", ids)
                    putExtra("chatIds", cids)
                })
            }
        }
    }

    // ------------------------------------------------------------------
    // Home Folder Grid/List Adapter
    // ------------------------------------------------------------------

    inner class MenuGridAdapter : RecyclerView.Adapter<MenuGridAdapter.MVH>() {
        inner class MVH(v: View) : RecyclerView.ViewHolder(v) {
            val icon: ImageView = v.findViewById(R.id.tileIconBg)
            val emoji: TextView = v.findViewById(R.id.tileEmoji)
            val title: TextView = v.findViewById(R.id.tileTitle)
            val sub: TextView = v.findViewById(R.id.tileSub)
        }
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            MVH(layoutInflater.inflate(R.layout.item_launcher_icon_tile, parent, false))
        override fun getItemCount() = menuFeatures.size
        override fun onBindViewHolder(h: MVH, position: Int) {
            val item = menuFeatures[position]
            h.icon.setImageDrawable(null)
            h.icon.background = null
            h.icon.backgroundTintList = null
            h.icon.visibility = View.GONE
            h.emoji.visibility = View.VISIBLE
            h.emoji.text = item.emoji
            h.title.text = item.title
            h.sub.visibility = View.GONE
            UiPolish.attachSpringPress(h.itemView, 0.92f)
            h.itemView.setOnClickListener { item.onClick() }
        }
    }

    inner class HomeAdapter(private val dataList: List<Row>) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        private val TYPE_GRID = 1
        private val TYPE_LIST = 2

        inner class CardVH(v: View) : RecyclerView.ViewHolder(v) {
            val icon: ImageView = v.findViewById(R.id.cardIcon)
            val emoji: TextView? = v.findViewById(R.id.cardEmoji)
            val title: TextView = v.findViewById(R.id.cardTitle)
            val count: TextView = v.findViewById(R.id.cardCount)
        }

        override fun getItemViewType(position: Int): Int =
            if (isListMode && dataList === rows) TYPE_LIST else TYPE_GRID

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            return when (viewType) {
                TYPE_LIST -> CardVH(layoutInflater.inflate(R.layout.item_home_list_card, parent, false))
                else -> CardVH(layoutInflater.inflate(R.layout.item_home_grid_card, parent, false))
            }
        }

        override fun getItemCount() = dataList.size

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val iconPad = (4 * resources.displayMetrics.density).toInt()
            when (val r = dataList[position]) {
                is Row.Hero -> {
                    val c = holder as CardVH
                    c.icon.setImageDrawable(null)
                    c.icon.background = null
                    c.icon.backgroundTintList = null
                    c.icon.visibility = View.GONE
                    c.emoji?.visibility = View.VISIBLE
                    c.emoji?.text = "☁️"
                    c.title.text = r.title
                    c.count.text = getString(R.string.items_count, r.count)
                    c.itemView.setOnClickListener { openFolder(r.chatId, r.title, true) }
                    c.itemView.setOnLongClickListener(null)
                }
                is Row.DeviceShortcutRow -> {
                    val c = holder as CardVH
                    c.emoji?.visibility = View.GONE
                    c.icon.visibility = View.VISIBLE
                    c.icon.background = null
                    c.icon.backgroundTintList = null
                    c.icon.setPadding(iconPad, iconPad, iconPad, iconPad)
                    c.icon.imageTintList = ColorStateList.valueOf(Color.parseColor(r.colorHex))
                    c.icon.setImageResource(r.iconRes)
                    c.title.text = r.title
                    c.count.text = r.sub
                    c.itemView.setOnClickListener {
                        startActivity(Intent(this@MainActivity, LocalFilesActivity::class.java).apply {
                            putExtra("startPath", r.path)
                            putExtra("startTitle", r.title)
                        })
                    }
                    c.itemView.setOnLongClickListener(null)
                }
                is Row.LocalStorageRow -> {
                    val c = holder as CardVH
                    c.emoji?.visibility = View.GONE
                    c.icon.visibility = View.VISIBLE
                    c.icon.background = null
                    c.icon.backgroundTintList = null
                    c.icon.setPadding(iconPad, iconPad, iconPad, iconPad)
                    c.icon.imageTintList = ColorStateList.valueOf(ThemeHelper.accentColor(this@MainActivity))
                    c.icon.setImageResource(R.drawable.ic_phone_storage)
                    c.title.text = getString(R.string.local_storage_home)
                    c.count.text = r.freeSummary
                    c.itemView.setOnClickListener {
                        startActivity(Intent(this@MainActivity, LocalFilesActivity::class.java))
                    }
                    c.itemView.setOnLongClickListener(null)
                }
                is Row.FavoritesRow -> {
                    val c = holder as CardVH
                    c.emoji?.visibility = View.GONE
                    c.icon.visibility = View.VISIBLE
                    c.icon.background = null
                    c.icon.backgroundTintList = null
                    c.icon.setPadding(iconPad, iconPad, iconPad, iconPad)
                    c.icon.imageTintList = ColorStateList.valueOf(0xFFF59E0B.toInt())
                    c.icon.setImageResource(R.drawable.ic_star)
                    c.title.text = getString(R.string.cat_favorites)
                    c.count.text = getString(R.string.items_count, r.count)
                    c.itemView.setOnClickListener {
                        startActivity(Intent(this@MainActivity, FolderTabsActivity::class.java).apply {
                            putExtra(FolderTabsActivity.X_CHAT, savedChatId)
                            putExtra(FolderTabsActivity.X_TITLE, getString(R.string.cat_favorites))
                            putExtra("isSaved", true)
                            putExtra(FolderTabsActivity.X_FAV_ONLY, true)
                        })
                    }
                    c.itemView.setOnLongClickListener(null)
                }
                is Row.CategoryRow -> {
                    val c = holder as CardVH
                    c.emoji?.visibility = View.GONE
                    c.icon.visibility = View.VISIBLE
                    c.icon.background = null
                    c.icon.backgroundTintList = null
                    c.icon.setPadding(iconPad, iconPad, iconPad, iconPad)
                    c.icon.imageTintList = ColorStateList.valueOf(
                        ContextCompat.getColor(this@MainActivity, r.cat.color())
                    )
                    c.icon.setImageResource(r.cat.icon())
                    c.title.text = getString(r.cat.title())
                    c.count.text = if (r.cat == Media.Category.ARCHIVE && r.count == 0) {
                        getString(R.string.open)
                    } else {
                        getString(R.string.items_count, r.count)
                    }
                    c.itemView.setOnClickListener { openCategory(r.cat, savedChatId) }
                    c.itemView.setOnLongClickListener(null)
                }
                is Row.FolderRow -> {
                    val c = holder as CardVH
                    val accentColor = try { Color.parseColor(r.f.colorHex) } catch (_: Exception) {
                        ContextCompat.getColor(this@MainActivity, R.color.primary)
                    }
                    val customImg = r.f.customIconPath
                    val avatarPath = folderPhotoPath[r.f.chatId]
                    val hasCustomEmoji = r.f.emoji.isNotBlank() && r.f.emoji != "📁"
                    when {
                        customImg.isNotEmpty() && File(customImg).exists() -> {
                            c.emoji?.visibility = View.GONE
                            c.icon.visibility = View.VISIBLE
                            c.icon.setPadding(0, 0, 0, 0)
                            c.icon.imageTintList = null
                            c.icon.background = null
                            c.icon.backgroundTintList = null
                            Glide.with(this@MainActivity).load(File(customImg)).circleCrop().into(c.icon)
                        }
                        hasCustomEmoji -> {
                            c.icon.setImageDrawable(null)
                            c.icon.background = null
                            c.icon.backgroundTintList = null
                            c.icon.visibility = View.GONE
                            c.emoji?.visibility = View.VISIBLE
                            c.emoji?.text = r.f.emoji
                        }
                        !avatarPath.isNullOrEmpty() && File(avatarPath).exists() -> {
                            c.emoji?.visibility = View.GONE
                            c.icon.visibility = View.VISIBLE
                            c.icon.setPadding(0, 0, 0, 0)
                            c.icon.imageTintList = null
                            c.icon.background = null
                            c.icon.backgroundTintList = null
                            Glide.with(this@MainActivity).load(File(avatarPath)).circleCrop().into(c.icon)
                        }
                        else -> {
                            c.emoji?.visibility = View.GONE
                            c.icon.visibility = View.VISIBLE
                            c.icon.background = null
                            c.icon.backgroundTintList = null
                            c.icon.setPadding(iconPad, iconPad, iconPad, iconPad)
                            c.icon.imageTintList = ColorStateList.valueOf(accentColor)
                            c.icon.setImageResource(R.drawable.ic_folder)
                        }
                    }
                    val locked = Prefs.isFolderLocked(this@MainActivity, r.f.chatId)
                    val prefix = buildString {
                        if (r.f.pinned) append("📌 ")
                        if (locked) append("🔒 ")
                    }
                    c.title.text = "$prefix${r.f.title}"
                    c.count.text = if (locked) getString(R.string.vault_locked_sub) else getString(R.string.items_count, r.count)
                    c.itemView.setOnClickListener {
                        if (Prefs.isFolderLocked(this@MainActivity, r.f.chatId)) {
                            val km = getSystemService(Context.KEYGUARD_SERVICE) as android.app.KeyguardManager
                            @Suppress("DEPRECATION")
                            val authIntent = km.createConfirmDeviceCredentialIntent(
                                r.f.title, getString(R.string.vault_unlock_prompt)
                            )
                            if (authIntent != null) {
                                pendingVaultFolder = r.f
                                vaultUnlockLauncher.launch(authIntent)
                            } else {
                                openFolder(r.f.chatId, r.f.title, false)
                            }
                        } else {
                            openFolder(r.f.chatId, r.f.title, false)
                        }
                    }
                    c.itemView.setOnLongClickListener {
                        showFolderOptions(r.f)
                        true
                    }
                }
            }
        }

        private fun showFolderOptions(f: Prefs.CloudFolder) {
            val isLocked = Prefs.isFolderLocked(this@MainActivity, f.chatId)
            val isOfflinePinned = OfflinePinManager.isPinned(this@MainActivity, f.chatId)
            val opts = mutableListOf(
                PremiumSheet.OptionItem("Customize Folder", "Rename, change icon, photo & accent color", "🎨"),
                PremiumSheet.OptionItem(
                    if (f.pinned) "Unpin Folder" else "Pin to Top",
                    if (f.pinned) "Remove from pinned top" else "Keep this folder first on Home",
                    "📌"
                ),
                PremiumSheet.OptionItem(
                    if (isOfflinePinned) "Offline Pinned (ON)" else "Keep Folder Offline",
                    if (isOfflinePinned) "Cached locally (500 MB cap) • Tap to unpin" else "Cache recent files locally for offline viewing",
                    if (isOfflinePinned) "✅" else "📥"
                ),
                PremiumSheet.OptionItem("Move Up", "Shift folder earlier in grid", "⬆️"),
                PremiumSheet.OptionItem("Move Down", "Shift folder later in grid", "⬇️"),
                PremiumSheet.OptionItem(getString(R.string.upload_to_folder), "Add files directly here", "📤"),
                PremiumSheet.OptionItem("Copy / Move to Google Drive", "Export whole folder & subfolders to Drive", "☁️"),
                PremiumSheet.OptionItem("Pin Shortcut to Home Screen", "1-tap direct shortcut on phone launcher", "📲"),
                PremiumSheet.OptionItem(
                    getString(if (isLocked) R.string.vault_unlock_action else R.string.vault_lock_action),
                    "Protect with device PIN / fingerprint",
                    if (isLocked) "🔓" else "🔒"
                ),
                PremiumSheet.OptionItem(getString(R.string.remove_from_home), "Hide from Home (keeps Telegram chat)", "👁️")
            )
            if (f.isUserCreated) {
                opts.add(PremiumSheet.OptionItem(getString(R.string.leave_and_delete), "Leave & delete Telegram channel", "🗑️", isDanger = true))
            }
            PremiumSheet.showOptions(
                this@MainActivity,
                f.title,
                "Folder actions",
                f.emoji.ifBlank { "📁" },
                opts
            ) { which ->
                when (which) {
                    0 -> customizeCloudFolder(f)
                    1 -> {
                        val nowPinned = Prefs.toggleFolderPin(this@MainActivity, f.chatId)
                        PremiumToast.make(
                            this@MainActivity,
                            if (nowPinned) R.string.folder_pinned_toast else R.string.folder_unpinned_toast,
                            Toast.LENGTH_SHORT
                        ).show()
                        load(silent = true)
                    }
                    2 -> {
                        val nowOffline = OfflinePinManager.togglePin(this@MainActivity, f.chatId)
                        PremiumToast.make(
                            this@MainActivity,
                            if (nowOffline) "Caching ${f.title} for offline access (500 MB cap)" else "Offline pin removed for ${f.title}",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    3 -> if (Prefs.moveFolder(this@MainActivity, f.chatId, -1)) load(silent = true)
                    4 -> if (Prefs.moveFolder(this@MainActivity, f.chatId, 1)) load(silent = true)
                    5 -> pickFiles(f.chatId)
                    6 -> {
                        if (!GoogleDriveClient.isConnected(this@MainActivity)) {
                            GoogleDriveSetupActivity.open(this@MainActivity)
                        } else {
                            PremiumSheet.showOptions(
                                this@MainActivity,
                                "${f.title} → Google Drive",
                                "Preserves subfolders & auto-merges split files",
                                "☁️",
                                listOf(
                                    PremiumSheet.OptionItem("Copy Folder to Google Drive", "Keeps files in Telegram", "📥"),
                                    PremiumSheet.OptionItem("Move Folder to Google Drive", "Deletes from Telegram after upload", "📦", isDanger = true)
                                )
                            ) { mIdx ->
                                GDriveTransferEngine.startTelegramToDrive(
                                    this@MainActivity, f.chatId, f.title,
                                    driveParentId = "root", moveMode = (mIdx == 1)
                                )
                                GoogleDriveActivity.open(this@MainActivity)
                            }
                        }
                    }
                    7 -> FolderShortcutHelper.pinFolderShortcut(this@MainActivity, f)
                    8 -> {
                        val nowLocked = Prefs.toggleFolderLock(this@MainActivity, f.chatId)
                        PremiumToast.make(
                            this@MainActivity,
                            if (nowLocked) R.string.vault_locked_toast else R.string.vault_unlocked_toast,
                            Toast.LENGTH_SHORT
                        ).show()
                        adapter.notifyDataSetChanged()
                    }
                    9 -> {
                        Prefs.removeFolder(this@MainActivity, f.chatId)
                        PremiumToast.make(this@MainActivity, R.string.folder_removed, Toast.LENGTH_SHORT).show()
                        load(silent = true)
                    }
                    10 -> deleteCloudFolder(f)
                }
            }
        }

        private fun renameCloudFolder(f: Prefs.CloudFolder) {
            PremiumSheet.showInput(
                this@MainActivity,
                getString(R.string.rename_folder),
                null,
                getString(R.string.folder_name_hint),
                f.title,
                getString(R.string.save)
            ) { newName ->
                Prefs.renameFolder(this@MainActivity, f.chatId, newName)
                PremiumToast.make(this@MainActivity, R.string.folder_renamed, Toast.LENGTH_SHORT).show()
                load(silent = true)
            }
        }

        private fun deleteCloudFolder(f: Prefs.CloudFolder) {
            PremiumSheet.showConfirm(
                this@MainActivity,
                f.title,
                getString(R.string.delete_folder_q, f.title),
                iconEmoji = "🗑️",
                positiveText = getString(R.string.delete),
                isDanger = true
            ) {
                Thread {
                    Td.send(TdApi.LeaveChat().apply { chatId = f.chatId }, null)
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        Prefs.removeFolder(this@MainActivity, f.chatId)
                        load(silent = true)
                    }
                }.start()
            }
        }
    }

    private fun openFolder(chatId: Long, title: String, isSaved: Boolean) {
        startActivity(Intent(this, FolderTabsActivity::class.java).apply {
            putExtra("chatId", chatId)
            putExtra("title", title)
            putExtra("isSaved", isSaved)
        })
    }

    private fun openCategory(cat: Media.Category, chatId: Long) {
        startActivity(Intent(this, GalleryActivity::class.java).apply {
            putExtra("chatId", chatId)
            putExtra("title", getString(cat.title()))
            putExtra("category", cat.name)
        })
    }

    private fun customizeCloudFolder(f: Prefs.CloudFolder) {
        val d = resources.displayMetrics.density
        val pad = (16 * d).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, (12 * d).toInt(), pad, (6 * d).toInt())
        }

        // 1. Folder Name Input
        val nameInput = EditText(this).apply {
            setText(f.title)
            setSelection(f.title.length)
            hint = getString(R.string.rename_folder)
            setTextColor(Color.WHITE)
            setHintTextColor(0x88FFFFFF.toInt())
            setBackgroundResource(R.drawable.bg_input_premium)
            setPadding((14 * d).toInt(), (10 * d).toInt(), (14 * d).toInt(), (10 * d).toInt())
            isSingleLine = true
        }
        root.addView(nameInput)

        // 2. Icon Presets Grid
        root.addView(TextView(this).apply {
            text = getString(R.string.choose_folder_icon)
            textSize = 12f
            setTextColor(0xAAFFFFFF.toInt())
            setPadding(0, (14 * d).toInt(), 0, (6 * d).toInt())
        })
        var chosenEmoji = f.emoji
        var chosenColor = f.colorHex
        var resetCustomImg = false

        val emojis = listOf("📁", "🎬", "📸", "🎵", "📚", "💼", "🔐", "🎮", "✈️", "❤️", "⭐", "🧾")
        val emojiViews = mutableListOf<TextView>()
        val grid = GridLayout(this).apply { columnCount = 6 }
        for (em in emojis) {
            val tv = TextView(this).apply {
                text = em
                textSize = 20f
                gravity = android.view.Gravity.CENTER
                val sz = (42 * d).toInt()
                layoutParams = GridLayout.LayoutParams().apply {
                    width = sz; height = sz
                    setMargins((3 * d).toInt(), (3 * d).toInt(), (3 * d).toInt(), (3 * d).toInt())
                }
                setBackgroundResource(if (chosenEmoji == em) R.drawable.bg_pill_button_primary else R.drawable.bg_chip)
                setOnClickListener {
                    chosenEmoji = em
                    resetCustomImg = true
                    emojiViews.forEachIndexed { i, v ->
                        v.setBackgroundResource(if (emojis[i] == chosenEmoji) R.drawable.bg_pill_button_primary else R.drawable.bg_chip)
                    }
                }
            }
            emojiViews.add(tv)
            grid.addView(tv)
        }
        root.addView(grid)

        // 3. Accent Color Swatches
        root.addView(TextView(this).apply {
            text = getString(R.string.choose_folder_color)
            textSize = 12f
            setTextColor(0xAAFFFFFF.toInt())
            setPadding(0, (12 * d).toInt(), 0, (6 * d).toInt())
        })
        val colors = listOf("#2AABEE", "#00D4A8", "#8B5CF6", "#F59E0B", "#EC4899", "#FF7043", "#6366F1", "#64748B")
        val colorRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val swatchViews = mutableListOf<View>()
        for (hex in colors) {
            val sw = View(this).apply {
                val sz = (30 * d).toInt()
                layoutParams = LinearLayout.LayoutParams(sz, sz).apply { marginEnd = (8 * d).toInt() }
                setBackgroundResource(R.drawable.bg_cat_icon)
                backgroundTintList = ColorStateList.valueOf(Color.parseColor(hex))
                alpha = if (chosenColor.equals(hex, true)) 1f else 0.45f
                setOnClickListener {
                    chosenColor = hex
                    swatchViews.forEachIndexed { i, v ->
                        v.alpha = if (colors[i].equals(chosenColor, true)) 1f else 0.45f
                    }
                }
            }
            swatchViews.add(sw)
            colorRow.addView(sw)
        }
        root.addView(colorRow)

        val (dlg, body, sheetRoot) = PremiumSheet.create(
            this,
            getString(R.string.customize_folder_action),
            "Personalize name, emoji icon, gallery photo & accent color",
            f.emoji.ifBlank { "🎨" }
        )
        body.addView(root)
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (10 * d).toInt(), 0, 0)
        }
        val photoBtn = TextView(this).apply {
            text = "🖼️ Photo"
            textSize = 13.5f
            setTypeface(null, android.graphics.Typeface.BOLD)
            gravity = android.view.Gravity.CENTER
            setTextColor(0xFFCBD5E1.toInt())
            setBackgroundResource(R.drawable.bg_sheet_row)
            layoutParams = LinearLayout.LayoutParams(0, (46 * d).toInt(), 1f).apply { marginEnd = (8 * d).toInt() }
            setOnClickListener {
                dlg.dismiss()
                pendingIconFolderId = f.chatId
                folderIconPicker.launch("image/*")
            }
        }
        val saveBtn = TextView(this).apply {
            text = getString(R.string.save)
            textSize = 14f
            setTypeface(null, android.graphics.Typeface.BOLD)
            gravity = android.view.Gravity.CENTER
            setTextColor(Color.WHITE)
            setBackgroundResource(R.drawable.bg_pill_button_primary)
            layoutParams = LinearLayout.LayoutParams(0, (46 * d).toInt(), 1.4f)
            setOnClickListener {
                val newTitle = nameInput.text.toString().trim().ifBlank { f.title }
                val newCustomPath = if (resetCustomImg) "" else f.customIconPath
                Prefs.updateFolderStyle(this@MainActivity, f.chatId, newTitle, chosenEmoji, chosenColor, newCustomPath)
                if (f.isUserCreated && newTitle != f.title) {
                    Td.send(TdApi.SetChatTitle(f.chatId, newTitle)) {}
                }
                if (newCustomPath.isNotEmpty() && File(newCustomPath).exists()) {
                    Thread { syncFolderPhotoToTelegram(f.chatId, newCustomPath) }.start()
                } else if (chosenEmoji.isNotBlank()) {
                    Thread {
                        val rendered = renderEmojiIconPng(f.chatId, chosenEmoji, chosenColor)
                        if (rendered != null) syncFolderPhotoToTelegram(f.chatId, rendered.absolutePath)
                    }.start()
                }
                dlg.dismiss()
                PremiumToast.make(this@MainActivity, R.string.folder_updated, Toast.LENGTH_SHORT).show()
                load(silent = true)
            }
        }
        btnRow.addView(photoBtn)
        btnRow.addView(saveBtn)
        sheetRoot.addView(btnRow)
        dlg.show()
    }

    private fun openSmartCleanerSheet() {
        PremiumToast.make(this, "Scanning storage & cache…", Toast.LENGTH_SHORT).show()
        Thread {
            val dlDir = File(
                android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS),
                "TeleCloud"
            )
            val slot = Prefs.activeAccountSlot(this)
            val tdDirName = if (slot == 0) "tdlib" else "tdlib_acc_$slot"
            val tdTemp = File(getDir(tdDirName, MODE_PRIVATE), "files/temp")
            val bySizeAndName = HashMap<String, MutableList<File>>()
            if (dlDir.exists()) {
                dlDir.walkTopDown().maxDepth(3).filter { it.isFile && it.length() > 1024 }.forEach { f ->
                    val key = "${f.length()}_${f.nameWithoutExtension.replace(Regex("\\s*\\(\\d+\\)$"), "")}"
                    bySizeAndName.getOrPut(key) { mutableListOf() }.add(f)
                }
            }
            val dupes = mutableListOf<File>()
            for ((_, group) in bySizeAndName) {
                if (group.size > 1) {
                    group.sortByDescending { it.lastModified() }
                    dupes.addAll(group.drop(1))
                }
            }
            val tempFiles = if (tdTemp.exists()) tdTemp.walkTopDown().filter { it.isFile }.toList() else emptyList()
            val reclaimBytes = dupes.sumOf { it.length() } + tempFiles.sumOf { it.length() }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (dupes.isEmpty() && tempFiles.isEmpty()) {
                    PremiumSheet.showConfirm(this, "Storage is Clean ✨", "No duplicate downloads or temp cache files found.", "🧹", "OK", isDanger = false) {}
                } else {
                    val msg = "Found ${dupes.size} duplicate file(s) and ${tempFiles.size} temp cache file(s).\nReclaimable space: ${Media.formatBytes(reclaimBytes)}"
                    PremiumSheet.showConfirm(this, "Smart Cleaner", msg, "🧹", "Clean ${Media.formatBytes(reclaimBytes)}", isDanger = true) {
                        Thread {
                            dupes.forEach { try { it.delete() } catch (_: Exception) {} }
                            tempFiles.forEach { try { it.delete() } catch (_: Exception) {} }
                            runOnUiThread {
                                if (isFinishing || isDestroyed) return@runOnUiThread
                                PremiumToast.make(this, "Cleaned ${Media.formatBytes(reclaimBytes)}", Toast.LENGTH_SHORT).show()
                                load(silent = true)
                            }
                        }.start()
                    }
                }
            }
        }.start()
    }

    private fun openUploadQueueSheet() {
        val all = UploadQueue.all(this)
        if (all.isEmpty()) {
            PremiumSheet.showConfirm(this, "Upload Queue", "No active, pending, or failed uploads.", "📤", "OK", isDanger = false) {}
            return
        }
        val failed = all.filter { it.state == UploadQueue.STATE_FAILED }
        val active = all.filter { it.state == UploadQueue.STATE_UPLOADING || it.state == UploadQueue.STATE_PENDING }
        val done = all.filter { it.state == UploadQueue.STATE_DONE }
        val opts = mutableListOf<PremiumSheet.OptionItem>()
        if (failed.isNotEmpty()) {
            opts.add(PremiumSheet.OptionItem("Retry ${failed.size} Failed Upload(s)", "Re-queue failed files immediately", "🔄"))
        }
        if (done.isNotEmpty()) {
            opts.add(PremiumSheet.OptionItem("Clear ${done.size} Completed", "Remove finished items from history", "🧹"))
        }
        opts.add(PremiumSheet.OptionItem("Open Upload Screen", "Add more files or ZIP bundles", "➕"))
        val sub = "${active.size} active  •  ${failed.size} failed  •  ${done.size} completed"
        PremiumSheet.showOptions(this, "Upload Queue (${all.size})", sub, "📤", opts) { which ->
            val picked = opts[which].title
            when {
                picked.startsWith("Retry") -> {
                    UploadQueue.retryFailed(this)
                    PremiumToast.make(this, "Retrying ${failed.size} upload(s)…", Toast.LENGTH_SHORT).show()
                }
                picked.startsWith("Clear") -> {
                    UploadQueue.clearDone(this)
                    PremiumToast.make(this, "Cleared completed uploads", Toast.LENGTH_SHORT).show()
                }
                else -> startActivity(Intent(this, UploadActivity::class.java))
            }
        }
    }


    /** Uploads the chosen folder icon image as the real Telegram channel/group profile photo. */
    private fun syncFolderPhotoToTelegram(chatId: Long, imagePath: String) {
        try {
            if (chatId == 0L || !File(imagePath).exists()) return
            val req = TdApi.SetChatPhoto().apply {
                this.chatId = chatId
                this.photo = TdApi.InputChatPhotoStatic().apply {
                    photo = TdApi.InputFileLocal(imagePath)
                }
            }
            Td.sendSync(req, 20)
        } catch (_: Exception) {}
    }

    /** Renders a crisp 512x512 PNG badge from an emoji + accent color so Telegram displays the exact folder icon. */
    private fun renderEmojiIconPng(chatId: Long, emoji: String, colorHex: String): File? {
        return try {
            val size = 512
            val bmp = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bmp)
            val baseColor = try { Color.parseColor(colorHex) } catch (_: Exception) { 0xFF2AABEE.toInt() }
            val bgPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                shader = android.graphics.LinearGradient(
                    0f, 0f, size.toFloat(), size.toFloat(),
                    baseColor, 0xFF0E1724.toInt(),
                    android.graphics.Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), bgPaint)
            val textPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                textSize = 230f
                textAlign = android.graphics.Paint.Align.CENTER
                color = Color.WHITE
            }
            val fm = textPaint.fontMetrics
            val cy = (size / 2f) - (fm.ascent + fm.descent) / 2f
            canvas.drawText(emoji, size / 2f, cy, textPaint)
            val dir = File(filesDir, "folder_icons").apply { mkdirs() }
            val out = File(dir, "tg_emoji_$chatId.png")
            java.io.FileOutputStream(out).use { fos ->
                bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 95, fos)
            }
            bmp.recycle()
            out
        } catch (_: Exception) { null }
    }
}
