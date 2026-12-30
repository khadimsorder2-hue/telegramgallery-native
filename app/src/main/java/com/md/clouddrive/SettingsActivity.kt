package com.md.clouddrive

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.widget.*
import android.content.ContentValues
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import org.drinkless.tdlib.TdApi

/**
 * Flagship Material 3 Settings (v6.0):
 * - Live Telegram Account Profile Header card
 * - Real-time Settings Search bar
 * - Sync master card + folder manager
 * - Live value updates on Appearance, Gallery, Uploads, Data & Battery, Notifications, Storage, Account & About
 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var sections: LinearLayout
    private lateinit var searchInput: EditText
    private var currentTheme = 0

    private val restoreConfigPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        Thread {
            try {
                val json = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: ""
                val ok = Prefs.importConfigJson(this, json)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (ok) {
                        PremiumToast.make(this, R.string.config_restored, Toast.LENGTH_LONG).show()
                        recreate()
                    } else {
                        PremiumToast.make(this, "Invalid backup JSON file", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    PremiumToast.make(this, "Restore failed: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        setContentView(R.layout.activity_settings)
        window.decorView.post { UiPolish.polishTree(window.decorView) }
        window.statusBarColor = Color.parseColor("#0B111A")
        window.navigationBarColor = Color.parseColor("#0B111A")

        sections = findViewById(R.id.sections)
        searchInput = findViewById(R.id.settingsSearchInput)
        findViewById<ImageButton>(R.id.backBtn).setOnClickListener { finish() }

        loadProfileHeader()
        buildSyncCard()
        buildAppearance()
        buildGallery()
        buildUploads()
        buildDataBattery()
        buildNotifications()
        buildStorage()
        buildAccount()
        buildAbout()

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                filterSettings(s?.toString()?.trim()?.lowercase() ?: "")
            }
        })

        // Premium tactile polish on every row / chip / button after hierarchy is built
        window.decorView.post {
            UiPolish.polishTree(window.decorView)
            findViewById<View>(R.id.profileCard)?.let { UiPolish.attachSpringPress(it, 0.985f) }
            findViewById<View>(R.id.syncMasterCard)?.let { UiPolish.attachSpringPress(it, 0.99f) }
        }
    }

    override fun onResume() {
        super.onResume()
        SecurityHelper.applyScreenSecurity(this)
        rebuildSyncFolderList()
    }

    private fun loadProfileHeader() {
        val avatar = findViewById<TextView>(R.id.profileAvatar)
        val nameTv = findViewById<TextView>(R.id.profileName)
        val subTv = findViewById<TextView>(R.id.profileSub)
        Thread {
            val me = Td.cast<TdApi.User>(Td.sendSync(TdApi.GetMe(), 15)) ?: return@Thread
            val fullName = listOf(me.firstName, me.lastName).filter { !it.isNullOrBlank() }.joinToString(" ").ifBlank { "Telegram User" }
            val initials = listOfNotNull(me.firstName?.firstOrNull(), me.lastName?.firstOrNull())
                .joinToString("").uppercase().ifEmpty { "TC" }
            val username = me.usernames?.activeUsernames?.firstOrNull()?.let { "@$it" }
            val phone = me.phoneNumber?.takeIf { it.isNotBlank() }?.let { "+$it" }
            val sub = listOfNotNull(username, phone).joinToString("  •  ").ifEmpty { getString(R.string.account_connected) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                avatar.text = initials
                nameTv.text = fullName
                subTv.text = sub
            }
        }.start()
    }

    private fun filterSettings(query: String) {
        var currentHeader: View? = null
        var headerHasVisibleRow = false
        for (i in 0 until sections.childCount) {
            val child = sections.getChildAt(i)
            val isHeader = child.tag == "HEADER"
            if (isHeader) {
                if (currentHeader != null) {
                    currentHeader.visibility = if (query.isEmpty() || headerHasVisibleRow) View.VISIBLE else View.GONE
                }
                currentHeader = child
                headerHasVisibleRow = false
            } else {
                val title = child.findViewById<TextView>(R.id.rowTitle)?.text?.toString()?.lowercase() ?: ""
                val desc = child.findViewById<TextView>(R.id.rowDesc)?.text?.toString()?.lowercase() ?: ""
                val matches = query.isEmpty() || title.contains(query) || desc.contains(query)
                child.visibility = if (matches) View.VISIBLE else View.GONE
                if (matches) headerHasVisibleRow = true
            }
        }
        if (currentHeader != null) {
            currentHeader.visibility = if (query.isEmpty() || headerHasVisibleRow) View.VISIBLE else View.GONE
        }
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private fun header(text: String) {
        val v = layoutInflater.inflate(R.layout.item_section_header, sections, false) as TextView
        v.text = text
        v.tag = "HEADER"
        sections.addView(v)
    }

    private fun row(
        icon: Int, title: String, desc: String?,
        checked: Boolean? = null,
        value: String? = null,
        onClick: ((row: View, sw: SwitchCompat?) -> Unit)? = null
    ): View {
        val v = layoutInflater.inflate(R.layout.item_setting_row, sections, false)
        v.findViewById<TextView>(R.id.rowTitle).text = title
        val descV = v.findViewById<TextView>(R.id.rowDesc)
        if (desc != null) { descV.text = desc; descV.visibility = View.VISIBLE }
        val sw = v.findViewById<SwitchCompat>(R.id.rowSwitch)
        val valueV = v.findViewById<TextView>(R.id.rowValue)
        when {
            checked != null -> {
                sw.visibility = View.VISIBLE
                sw.isChecked = checked
                sw.setOnCheckedChangeListener { _, _ -> }
            }
            value != null -> {
                valueV.visibility = View.VISIBLE
                valueV.text = value
            }
        }
        if (onClick != null) {
            v.setOnClickListener {
                performHaptic()
                onClick(v, sw)
            }
        } else if (checked != null) {
            v.setOnClickListener {
                performHaptic()
                sw.isChecked = !sw.isChecked
            }
        }
        sections.addView(v)
        return v
    }

    private fun toggleRow(
        icon: Int, title: String, desc: String?, key: String,
        onChange: ((Boolean) -> Unit)? = null
    ): View {
        val sp = getSharedPreferences("telecloud_prefs", MODE_PRIVATE)
        val v = row(icon, title, desc, checked = sp.getBoolean(key, false))
        val sw = v.findViewById<SwitchCompat>(R.id.rowSwitch)
        sw.setOnCheckedChangeListener { _, isChecked ->
            sp.edit().putBoolean(key, isChecked).apply()
            onChange?.invoke(isChecked)
        }
        return v
    }

    private fun performHaptic() {
        if (Prefs.haptics(this)) {
            try { window.decorView.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY) } catch (_: Exception) {}
        }
    }

    // ------------------------------------------------------------------
    // sync card
    // ------------------------------------------------------------------

    private fun buildSyncCard() {
        // Folder list moved to SyncHubActivity — keep a compact master card only
        val sw = findViewById<SwitchCompat>(R.id.swSync)
        sw.isChecked = Prefs.syncOn(this)
        sw.setOnCheckedChangeListener { _, isChecked ->
            Prefs.setSyncOn(this, isChecked)
            if (isChecked) SyncEngine.schedule(this)
            else {
                val wm = androidx.work.WorkManager.getInstance(this)
                wm.cancelUniqueWork(SyncEngine.WORK_TAG)
                wm.cancelUniqueWork(SyncEngine.WORK_TAG_INSTANT)
                PremiumToast.make(this, R.string.sync_stopped, Toast.LENGTH_SHORT).show()
            }
        }
        findViewById<View>(R.id.syncFolderList)?.visibility = View.GONE
        findViewById<Button>(R.id.syncNowBtn)?.apply {
            text = "Manage"
            setOnClickListener { SyncHubActivity.open(this@SettingsActivity) }
        }
        findViewById<Button>(R.id.addSyncFolderBtn)?.apply {
            text = "Open Sync"
            setOnClickListener { SyncHubActivity.open(this@SettingsActivity) }
        }
        // Optional: tapping the whole card opens hub
        findViewById<View>(R.id.syncMasterCard)?.setOnClickListener {
            SyncHubActivity.open(this@SettingsActivity)
        }
    }

    private fun rebuildSyncFolderList() {
        // Sync folder list UI moved to SyncHubActivity for a clean Settings screen.
        findViewById<View>(R.id.syncFolderList)?.visibility = View.GONE
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 4001 && resultCode == RESULT_OK) {
            val tree = data?.data ?: return
            contentResolver.takePersistableUriPermission(
                tree, Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
            chooseDestAndAdd(tree)
        }
    }

    private fun chooseDestAndAdd(tree: android.net.Uri) {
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
            "Choose where new files from this folder will be uploaded",
            "📂",
            opts
        ) { which ->
            SyncFolderSetup.addFolderWithChoice(this, tree, ids[which], names[which])
        }
    }

    /** Premium detail sheet for one sync folder: destination, live counts, quick actions. */
    private fun showSyncFolderDetail(f: Prefs.SyncFolder) {
        val dest = if (f.destChatId == 0L) getString(R.string.saved_messages)
        else Prefs.folders(this).firstOrNull { it.chatId == f.destChatId }?.title ?: "—"
        val mode = if (f.uploadExisting) "All files (existing + new)" else "Only new files"
        Thread {
            val st = try { SyncEngine.computeFolderStats(this, f) } catch (_: Exception) { null }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                val remaining = st?.remainingFiles ?: 0
                val synced = st?.syncedFiles ?: 0
                val sub = "Uploads to: $dest\nMode: $mode\n✅ Synced: $synced  •  ⏳ Remaining: $remaining (${Media.formatBytes(st?.remainingBytes ?: 0L)})"
                val opts = mutableListOf(
                    PremiumSheet.OptionItem(
                        if (f.autoUpload) "Auto-Upload: ON" else "Auto-Upload: PAUSED",
                        if (f.autoUpload) "Tap to pause auto-upload for this folder" else "Tap to resume auto-upload",
                        if (f.autoUpload) "⏸️" else "▶️"
                    ),
                    PremiumSheet.OptionItem(
                        "Upload remaining now ($remaining)",
                        "Re-scan and upload every file not yet in Telegram",
                        "⬆️"
                    )
                )
                PremiumSheet.showOptions(this, f.label, sub, "📂", opts) { which ->
                    when (which) {
                        0 -> {
                            SyncEngine.setFolderAutoUpload(this, f.treeUri, !f.autoUpload)
                            rebuildSyncFolderList()
                        }
                        1 -> {
                            SyncEngine.syncNow(this, forceAll = true)
                            PremiumToast.make(this, R.string.sync_started, Toast.LENGTH_SHORT).show()
                            UploadActivity.openMonitor(this)
                        }
                    }
                }
            }
        }.start()
    }

    // ------------------------------------------------------------------
    // sections
    // ------------------------------------------------------------------

    private fun buildAppearance() {
        header(getString(R.string.sec_appearance))
        currentTheme = Prefs.theme(this)

        row(R.drawable.ic_view, getString(R.string.theme_mode),
            desc = null, value = themeName(currentTheme)) { rowView, _ ->
            val names = arrayOf(
                getString(R.string.theme_system),
                getString(R.string.theme_light),
                getString(R.string.theme_dark),
                getString(R.string.theme_amoled)
            )
            PremiumSheet.showSingleChoice(
                this,
                getString(R.string.theme_mode),
                "Pick your preferred appearance",
                names.toList(),
                currentTheme
            ) { which ->
                currentTheme = which
                Prefs.setTheme(this, which)
                ThemeHelper.applyNightMode(this)
                rowView.findViewById<TextView>(R.id.rowValue).text = themeName(which)
                recreate()
            }
        }

        row(R.drawable.ic_columns, getString(R.string.grid_columns),
            null, value = "${Prefs.grid(this)} cols") { rowView, _ ->
            val sp = getSharedPreferences("telecloud_prefs", MODE_PRIVATE)
            val v = sp.getInt(Prefs.K_GRID, 3)
            PremiumSheet.showSingleChoice(
                this,
                getString(R.string.grid_columns),
                "Number of columns inside media galleries",
                listOf("2 columns (Large)", "3 columns (Balanced)", "4 columns (Compact)", "5 columns (Dense)"),
                (v - 2).coerceIn(0, 3)
            ) { which ->
                val chosen = which + 2
                sp.edit().putInt(Prefs.K_GRID, chosen).apply()
                rowView.findViewById<TextView>(R.id.rowValue).text = "$chosen cols"
            }
        }

        toggleRow(R.drawable.ic_play, getString(R.string.animations),
            getString(R.string.animations_desc), Prefs.K_ANIMATIONS)
        toggleRow(R.drawable.ic_view, getString(R.string.haptics),
            getString(R.string.haptics_desc), Prefs.K_HAPTICS)
        val accentList = listOf(
            "Material You (Wallpaper)" to "dynamic",
            "Telegram Blue" to "#2AABEE",
            "Emerald Mint" to "#00D4A8",
            "Royal Violet" to "#7C4DFF",
            "Sunset Amber" to "#F59E0B",
            "Rose Pink" to "#EC4899"
        )
        val curAccentHex = Prefs.accentColorHex(this)
        val curAccentName = accentList.firstOrNull { it.second.equals(curAccentHex, true) }?.first ?: "Telegram Blue"
        row(R.drawable.ic_star, "Accent Color", "Personalize highlight & glow color", value = curAccentName) { rowView, _ ->
            val opts = accentList.map { (name, hex) ->
                val sel = hex.equals(Prefs.accentColorHex(this), true)
                val sub = if (hex == "dynamic") "Follows Android 12+ wallpaper palette" else hex
                PremiumSheet.OptionItem(name, sub, "🎨", badge = if (sel) "Active" else null)
            }
            PremiumSheet.showOptions(this, "Accent Color", "Choose your preferred highlight color", "🎨", opts) { idx ->
                val (name, hex) = accentList[idx]
                Prefs.setAccentColorHex(this, hex)
                rowView.findViewById<TextView>(R.id.rowValue).text = name
                PremiumToast.make(this, "Accent set to $name", Toast.LENGTH_SHORT).show()
                recreate()
            }
        }

        val startTabs = listOf("Home" to 0, "Recent" to 1, "Gallery" to 2, "Storage" to 3, "Menu" to 4)
        val curStart = getSharedPreferences("telecloud_prefs_v355", MODE_PRIVATE).getInt("default_start_tab", 0)
        val curStartLabel = startTabs.firstOrNull { it.second == curStart }?.first ?: "Home"
        row(R.drawable.ic_folder, "Default Start Tab", "Choose which tab opens when launching TeleCloud", value = curStartLabel) { rowView, _ ->
            val opts = startTabs.map { (lbl, idx) ->
                PremiumSheet.OptionItem(lbl, "Open $lbl on launch", "🏠", badge = if (idx == curStart) "Active" else null)
            }
            PremiumSheet.showOptions(this, "Default Start Tab", "Select launch screen", "🏠", opts) { idx ->
                val (lbl, tabId) = startTabs[idx]
                getSharedPreferences("telecloud_prefs_v355", MODE_PRIVATE).edit().putInt("default_start_tab", tabId).apply()
                rowView.findViewById<TextView>(R.id.rowValue).text = lbl
                PremiumToast.make(this, "Default start tab: $lbl", Toast.LENGTH_SHORT).show()
            }
        }

        toggleRow(R.drawable.ic_lock, getString(R.string.app_lock),
            getString(R.string.app_lock_desc), Prefs.K_FINGERPRINT)

        val timeouts = listOf("Immediate" to 0, "1 min" to 60, "5 min" to 300, "15 min" to 900)
        val curTo = Prefs.lockTimeoutSec(this)
        val curToLabel = timeouts.firstOrNull { it.second == curTo }?.first ?: "5 min"
        row(R.drawable.ic_lock, "Auto-Lock Timeout", "Re-lock after leaving TeleCloud", value = curToLabel) { rowView, _ ->
            val opts = timeouts.map { (lbl, sec) ->
                PremiumSheet.OptionItem(lbl, if (sec == 0) "Lock immediately on exit" else "Keep unlocked for $lbl", "⏱️", badge = if (sec == Prefs.lockTimeoutSec(this)) "Active" else null)
            }
            PremiumSheet.showOptions(this, "Auto-Lock Timeout", "Choose session grace window", "⏱️", opts) { idx ->
                val (lbl, sec) = timeouts[idx]
                Prefs.setLockTimeoutSec(this, sec)
                rowView.findViewById<TextView>(R.id.rowValue).text = lbl
            }
        }
        toggleRow(R.drawable.ic_eye, getString(R.string.incognito),
            getString(R.string.incognito_desc), Prefs.K_INCOGNITO) { _ ->
            SecurityHelper.applyScreenSecurity(this)
        }
    }

    private fun themeName(t: Int): String = when (t) {
        1 -> getString(R.string.theme_light)
        2 -> getString(R.string.theme_dark)
        3 -> getString(R.string.theme_amoled)
        else -> getString(R.string.theme_system)
    }

    private fun buildGallery() {
        header(getString(R.string.sec_gallery))
        toggleRow(R.drawable.ic_photo, getString(R.string.hq_thumbs),
            getString(R.string.hq_thumbs_desc), Prefs.K_HQ_THUMB)
        toggleRow(R.drawable.ic_download, getString(R.string.auto_download),
            getString(R.string.auto_download_desc), Prefs.K_AUTO_DOWNLOAD)
        toggleRow(R.drawable.ic_calendar, getString(R.string.show_dates),
            getString(R.string.show_dates_desc), Prefs.K_BUBBLE_DATE)
        toggleRow(R.drawable.ic_delete, getString(R.string.confirm_delete),
            getString(R.string.confirm_delete_desc), Prefs.K_CONFIRM_DELETE)
        toggleRow(R.drawable.ic_view, getString(R.string.keep_screen_on),
            getString(R.string.keep_screen_on_desc), Prefs.K_KEEP_SCREEN_ON)

        row(R.drawable.ic_sort, getString(R.string.sort_order), null,
            value = getString(if (Prefs.sortOrder(this) == 0) R.string.sort_newest else R.string.sort_oldest)) { rowView, _ ->
            val sp = getSharedPreferences("telecloud_prefs", MODE_PRIVATE)
            val next = if (sp.getInt(Prefs.K_SORT, 0) == 0) 1 else 0
            sp.edit().putInt(Prefs.K_SORT, next).apply()
            rowView.findViewById<TextView>(R.id.rowValue).text =
                getString(if (next == 0) R.string.sort_newest else R.string.sort_oldest)
        }
    }

    private fun buildUploads() {
        header(getString(R.string.sec_uploads))
        toggleRow(R.drawable.ic_folder, getString(R.string.album_group),
            getString(R.string.album_group_desc), Prefs.K_ALBUM_GROUP)
        toggleRow(R.drawable.ic_photo, getString(R.string.compress_images),
            getString(R.string.compress_images_desc), Prefs.K_UPLOAD_COMPRESS_IMG)

        row(R.drawable.ic_video, getString(R.string.video_quality), null,
            value = getString(if (Prefs.videoQuality(this) == 0) R.string.quality_original else R.string.quality_compressed)) { rowView, _ ->
            val sp = getSharedPreferences("telecloud_prefs", MODE_PRIVATE)
            val next = if (sp.getInt(Prefs.K_VIDEO_QUALITY, 0) == 0) 1 else 0
            sp.edit().putInt(Prefs.K_VIDEO_QUALITY, next).apply()
            rowView.findViewById<TextView>(R.id.rowValue).text =
                getString(if (next == 0) R.string.quality_original else R.string.quality_compressed)
        }
    }

    private fun buildDataBattery() {
        header(getString(R.string.sec_battery))
        toggleRow(R.drawable.ic_sync, getString(R.string.battery_saver),
            getString(R.string.battery_saver_desc), Prefs.K_BATTERY_SAVER)
        toggleRow(R.drawable.ic_folder, getString(R.string.low_ram),
            getString(R.string.low_ram_desc), Prefs.K_LOW_RAM)

        row(R.drawable.ic_sync, getString(R.string.sync_interval), null,
            value = "${Prefs.syncInterval(this)} min") { rowView, _ ->
            val sp = getSharedPreferences("telecloud_prefs", MODE_PRIVATE)
            val opts = arrayOf("15", "30", "60", "120", "360")
            val cur = sp.getInt(Prefs.K_SYNC_INTERVAL, 15)
            val sel = opts.indexOfFirst { it.toInt() == cur }.let { if (it < 0) 0 else it }
            PremiumSheet.showSingleChoice(
                this,
                getString(R.string.sync_interval),
                "Background check frequency for synced folders",
                opts.map { "$it minutes" },
                sel
            ) { which ->
                val chosen = opts[which].toInt()
                sp.edit().putInt(Prefs.K_SYNC_INTERVAL, chosen).apply()
                rowView.findViewById<TextView>(R.id.rowValue).text = "$chosen min"
                if (Prefs.syncOn(this)) SyncEngine.schedule(this)
            }
        }
    }

    private fun buildNotifications() {
        header(getString(R.string.sec_notifications))
        toggleRow(R.drawable.ic_info, getString(R.string.notif_enabled),
            getString(R.string.notif_enabled_desc), Prefs.K_NOTIF)
        toggleRow(R.drawable.ic_audio, getString(R.string.notif_sound),
            getString(R.string.notif_sound_desc), Prefs.K_NOTIF_SOUND)
        toggleRow(R.drawable.ic_view, getString(R.string.notif_vibrate),
            getString(R.string.notif_vibrate_desc), Prefs.K_NOTIF_VIBRATE)
    }

    private fun buildStorage() {
        header(getString(R.string.sec_storage))

        row(R.drawable.ic_storage, "Storage & Cache Manager",
            "Live breakdown, cache limits & selective cleanup") { _, _ ->
            startActivity(Intent(this, StorageCacheActivity::class.java))
        }

        toggleRow(R.drawable.ic_sync, getString(R.string.show_stats),
            getString(R.string.show_stats_desc), Prefs.K_STATS)

        row(R.drawable.ic_info, getString(R.string.cache_stats), null,
            value = getString(R.string.loading)) { _, _ -> }

        Thread {
            val stats = Td.cast<TdApi.StorageStatisticsFast>(Td.sendSync(TdApi.GetStorageStatisticsFast(), 15))
            val txt = if (stats != null)
                getString(R.string.cache_files_fmt, Media.formatBytes(stats.filesSize), stats.fileCount)
            else "—"
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                for (i in 0 until sections.childCount) {
                    val v = sections.getChildAt(i)
                    val t = v.findViewById<TextView>(R.id.rowTitle)
                    if (t != null && t.text == getString(R.string.cache_stats)) {
                        v.findViewById<TextView>(R.id.rowValue).text = txt
                    }
                }
            }
        }.start()

        row(R.drawable.ic_delete, getString(R.string.smart_cache_manager),
            getString(R.string.clear_cache_desc)) { _, _ ->
            val labels = arrayOf(
                "Photos cache", "Videos cache", "Audio cache", "Documents cache", "Upload & ZIP temp files"
            )
            val checked = booleanArrayOf(true, true, true, true, true)
            PremiumSheet.showMultiChoice(
                this,
                getString(R.string.smart_cache_manager),
                "Select local cache categories to free up phone storage",
                labels.toList(),
                checked,
                getString(R.string.clear_selected)
            ) { resultChecked ->
                val checked = resultChecked
                    Thread {
                        val types = mutableListOf<TdApi.FileType>()
                        if (checked[0]) types.add(TdApi.FileTypePhoto())
                        if (checked[1]) types.add(TdApi.FileTypeVideo())
                        if (checked[2]) types.add(TdApi.FileTypeAudio())
                        if (checked[3]) types.add(TdApi.FileTypeDocument())
                        if (types.isNotEmpty()) {
                            val opt = TdApi.OptimizeStorage().apply {
                                size = Long.MAX_VALUE
                                ttl = 0
                                count = -1
                                immunityDelay = 1
                                fileTypes = types.toTypedArray()
                                chatIds = LongArray(0)
                                excludeChatIds = LongArray(0)
                                returnDeletedFileStatistics = false
                                chatLimit = 100
                            }
                            Td.sendSync(opt, 60)
                        }
                        if (checked[4]) {
                            try { java.io.File(cacheDir, "tc_uploads").deleteRecursively() } catch (_: Exception) {}
                            try { java.io.File(cacheDir, "zip_preview").deleteRecursively() } catch (_: Exception) {}
                        }
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            PremiumToast.make(this, R.string.cache_cleared, Toast.LENGTH_SHORT).show()
                        }
                    }.start()
            }
        }

        row(R.drawable.ic_delete, getString(R.string.recycle_bin_title),
            getString(R.string.recycle_bin_desc)) { _, _ -> openRecycleBin() }

        row(R.drawable.ic_sync, getString(R.string.backup_restore_config),
            getString(R.string.backup_restore_desc)) { _, _ ->
            val opts = arrayOf(
                getString(R.string.backup_to_saved),
                getString(R.string.backup_to_downloads),
                getString(R.string.restore_from_json)
            )
            PremiumSheet.showOptions(
                this,
                getString(R.string.backup_restore_config),
                "Save or restore folders, icons, favorites & sync rules",
                "💾",
                listOf(
                    PremiumSheet.OptionItem(opts[0], "Upload encrypted config JSON to Saved Messages", "☁️"),
                    PremiumSheet.OptionItem(opts[1], "Save telecloud_backup.json to Downloads/TeleCloud", "📥"),
                    PremiumSheet.OptionItem(opts[2], "Import a previously saved JSON backup", "♻️")
                )
            ) { which ->
                when (which) {
                    0 -> backupConfigToSavedMessages()
                    1 -> exportConfigToDownloads()
                    2 -> restoreConfigPicker.launch(arrayOf("application/json", "text/plain", "*/*"))
                }
            }
        }
    }

    private fun backupConfigToSavedMessages() {
        Thread {
            try {
                val cid = Td.ensureSavedMessagesChat()
                if (cid == 0L) {
                    runOnUiThread { PremiumToast.make(this, R.string.err_td, Toast.LENGTH_SHORT).show() }
                    return@Thread
                }
                val f = java.io.File(cacheDir, "telecloud_backup.json")
                f.writeText(Prefs.exportConfigJson(this))
                val inputDoc = TdApi.InputDocument()
                inputDoc.document = TdApi.InputFileLocal(f.absolutePath)
                val doc = TdApi.InputMessageDocument().apply {
                    document = inputDoc
                    caption = TdApi.FormattedText("#TeleCloudBackup", emptyArray())
                }
                val req = TdApi.SendMessage().apply {
                    chatId = cid
                    inputMessageContent = doc
                }
                val res = Td.sendSync(req, 30)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (res is TdApi.Message) {
                        PremiumToast.make(this, R.string.backup_saved_ok, Toast.LENGTH_LONG).show()
                    } else {
                        PremiumToast.make(this, "Backup failed", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                runOnUiThread { PremiumToast.make(this, "Backup error: ${e.message}", Toast.LENGTH_SHORT).show() }
            }
        }.start()
    }

    private fun exportConfigToDownloads() {
        Thread {
            try {
                val json = Prefs.exportConfigJson(this)
                if (Build.VERSION.SDK_INT >= 29) {
                    val cv = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, "telecloud_backup.json")
                        put(MediaStore.Downloads.MIME_TYPE, "application/json")
                        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/TeleCloud")
                    }
                    val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
                        ?: throw IllegalStateException("MediaStore insert failed")
                    contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                } else {
                    val dir = java.io.File(
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                        "TeleCloud"
                    )
                    dir.mkdirs()
                    java.io.File(dir, "telecloud_backup.json").writeText(json)
                }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    PremiumToast.make(this, "Exported to Downloads/TeleCloud/telecloud_backup.json", Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                runOnUiThread { PremiumToast.make(this, "Export failed: ${e.message}", Toast.LENGTH_SHORT).show() }
            }
        }.start()
    }

    private fun buildAccount() {
        header(getString(R.string.sec_account))

        row(R.drawable.ic_upload, getString(R.string.upload_stats), null,
            value = getString(R.string.stat_fmt,
                Prefs.totalUploads(this), Media.formatBytes(Prefs.totalBytes(this)))) { _, _ -> }

        row(R.drawable.ic_lock, getString(R.string.safety_shield_title),
            TelegramSafetyGuard.statusSummary(this)) { _, _ -> showSafetyShieldDialog() }

        row(R.drawable.ic_view, getString(R.string.switch_account_title),
            getString(R.string.switch_account_desc)) { _, _ -> showAccountSwitcher() }

        row(R.drawable.ic_delete, getString(R.string.logout), getString(R.string.logout_confirm)) { _, _ ->
            PremiumSheet.showConfirm(
                this,
                getString(R.string.logout),
                getString(R.string.logout_confirm),
                iconEmoji = "🚪",
                positiveText = getString(R.string.logout),
                isDanger = true
            ) {
                Td.send(TdApi.LogOut()) { }
                getSharedPreferences("telecloud_prefs", MODE_PRIVATE).edit().clear().apply()
                val i = Intent(this, LoginActivity::class.java)
                i.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                startActivity(i)
                finish()
            }
        }
    }


    private fun appVersionName(): String {
        return try {
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                packageManager.getPackageInfo(
                    packageName,
                    android.content.pm.PackageManager.PackageInfoFlags.of(0)
                ).versionName ?: "28.1"
            } else {
                @Suppress("DEPRECATION")
                packageManager.getPackageInfo(packageName, 0).versionName ?: "28.1"
            }
        } catch (_: Exception) {
            "28.1"
        }
    }

    private fun buildAbout() {
        header(getString(R.string.sec_about))
        row(R.drawable.ic_info, getString(R.string.version), null, value = appVersionName()) { _, _ -> }
        row(R.drawable.ic_info, getString(R.string.about_privacy), null) { _, _ ->
            PremiumSheet.showConfirm(
                this,
                getString(R.string.about_privacy),
                getString(R.string.about_privacy_text),
                iconEmoji = "🔒",
                positiveText = getString(R.string.ok),
                isDanger = false
            ) {}
        }
    }

    private fun openRecycleBin() {
        PremiumToast.make(this, R.string.loading, Toast.LENGTH_SHORT).show()
        Thread {
            val tid = TrashHelper.ensureTrashChat(this)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (tid == 0L) {
                    PremiumToast.make(this, R.string.err_td, Toast.LENGTH_SHORT).show()
                } else {
                    startActivity(Intent(this, FolderTabsActivity::class.java).apply {
                        putExtra(FolderTabsActivity.X_CHAT, tid)
                        putExtra(FolderTabsActivity.X_TITLE, getString(R.string.recycle_bin_title))
                        putExtra(FolderTabsActivity.X_TRASH_MODE, true)
                    })
                }
            }
        }.start()
    }

    private fun showAccountSwitcher() {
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
                val (dlg, body, root) = PremiumSheet.create(
                    this,
                    getString(R.string.switch_account_title),
                    "Instant multi-account Telegram Drive switching",
                    "👤"
                )
                for (sl in slots) {
                    val isActive = sl.slotId == curSlot
                    val ph = if (sl.phone.isNotBlank()) "+${sl.phone}" else "Telegram Account"
                    val initial = sl.displayName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "T"
                    PremiumSheet.addOptionCard(
                        this,
                        body,
                        PremiumSheet.OptionItem(
                            title = sl.displayName,
                            subtitle = ph,
                            icon = initial,
                            badge = if (isActive) "Active" else "Switch"
                        ),
                        selected = isActive
                    ) {
                        if (!isActive) {
                            dlg.dismiss()
                            Td.switchAccount(this, sl.slotId)
                            val i = Intent(this, LoginActivity::class.java)
                            i.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                            startActivity(i)
                            finish()
                        }
                    }
                }
                root.addView(PremiumSheet.primaryButton(this, "+ " + getString(R.string.add_telegram_account)) {
                    dlg.dismiss()
                    val targetSlot = Prefs.nextFreeAccountSlot(this)
                    Td.switchAccount(this, targetSlot)
                    val i = Intent(this, LoginActivity::class.java)
                    i.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                    startActivity(i)
                    finish()
                })
                dlg.show()
            }
        }.start()
    }

    private fun showSafetyShieldDialog() {
        val enabled = TelegramSafetyGuard.isEnabled(this)
        val turbo = TelegramSafetyGuard.isTurboSpeed(this)
        val cap = TelegramSafetyGuard.dailyCap(this)
        val capText = if (cap == 0) "Unlimited" else "$cap / day"
        val status = TelegramSafetyGuard.statusSummary(this)
        PremiumSheet.showOptions(
            this,
            getString(R.string.safety_shield_title),
            "$status • Custom cap & Max Speed Boost",
            "🛡️",
            listOf(
                PremiumSheet.OptionItem(
                    if (turbo) "Max Speed Boost: ON" else "Max Speed Boost: OFF",
                    if (turbo) "Maximum upload, download & stream throughput" else "Conservative slow pacing (1.5–3.2s delay)",
                    "🚀",
                    badge = if (turbo) "MAX" else "SAFE"
                ),
                PremiumSheet.OptionItem(
                    "Daily Upload Limit",
                    "Current limit: $capText (tap to customize)",
                    "📊",
                    badge = if (cap == 0) "∞" else "$cap/d"
                ),
                PremiumSheet.OptionItem(
                    if (enabled) "Flood-Wait Shield: ON" else "Flood-Wait Shield: OFF",
                    if (enabled) "Auto-pauses only on real Telegram FLOOD_WAIT" else "Tap to re-enable safety guard",
                    "🛡️",
                    badge = if (enabled) "ON" else "OFF"
                ),
                PremiumSheet.OptionItem(
                    "Reset Cooldown / Safety Halt",
                    "Clear any active FLOOD_WAIT or PEER_FLOOD pause",
                    "🔄"
                )
            )
        ) { which ->
            when (which) {
                0 -> {
                    TelegramSafetyGuard.setTurboSpeed(this, !turbo)
                    PremiumToast.make(this, if (!turbo) "Max Speed Boost enabled" else "Conservative pacing enabled", Toast.LENGTH_SHORT).show()
                    recreate()
                }
                1 -> {
                    val caps = listOf(
                        "250 / day (Default)",
                        "500 / day",
                        "1,000 / day",
                        "2,500 / day",
                        "5,000 / day",
                        "Unlimited (No Daily Limit)",
                        "Custom Limit…"
                    )
                    val vals = intArrayOf(250, 500, 1000, 2500, 5000, 0, -1)
                    val curIdx = vals.indexOf(cap).let { if (it < 0) 6 else it }
                    PremiumSheet.showSingleChoice(
                        this,
                        "Daily Upload Limit",
                        "Choose a preset or enter any custom number",
                        caps,
                        curIdx
                    ) { w ->
                        if (vals[w] == -1) {
                            PremiumSheet.showInput(
                                this,
                                "Custom Daily Limit",
                                "Enter max files per day (0 = Unlimited)",
                                "e.g. 2000",
                                if (cap > 0) cap.toString() else "1000",
                                getString(R.string.save)
                            ) { txt ->
                                val parsed = txt.trim().toIntOrNull()
                                if (parsed != null && parsed >= 0) {
                                    TelegramSafetyGuard.setDailyCap(this, parsed)
                                    PremiumToast.make(this, if (parsed == 0) "Daily limit set to Unlimited" else "Daily limit set to $parsed/day", Toast.LENGTH_SHORT).show()
                                    recreate()
                                } else {
                                    PremiumToast.make(this, "Enter a valid number", Toast.LENGTH_SHORT).show()
                                }
                            }
                        } else {
                            TelegramSafetyGuard.setDailyCap(this, vals[w])
                            recreate()
                        }
                    }
                }
                2 -> {
                    TelegramSafetyGuard.setEnabled(this, !enabled)
                    recreate()
                }
                3 -> {
                    TelegramSafetyGuard.clearHardStop(this)
                    PremiumToast.make(this, "Safety cooldown cleared", Toast.LENGTH_SHORT).show()
                    recreate()
                }
            }
        }
    }
}
