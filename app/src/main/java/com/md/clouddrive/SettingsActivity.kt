package com.md.clouddrive

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import org.drinkless.tdlib.TdApi

/**
 * Premium settings: sync master toggle + synced folders, appearance,
 * gallery, uploads, data & battery, notifications, storage, account.
 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var sections: LinearLayout
    private var currentTheme = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        window.statusBarColor = android.graphics.Color.TRANSPARENT

        sections = findViewById(R.id.sections)
        findViewById<ImageButton>(R.id.backBtn).setOnClickListener { finish() }

        buildSyncCard()
        buildAppearance()
        buildGallery()
        buildUploads()
        buildDataBattery()
        buildNotifications()
        buildStorage()
        buildAccount()
        buildAbout()
    }

    override fun onResume() {
        super.onResume()
        rebuildSyncFolderList()
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private fun header(text: String) {
        val v = layoutInflater.inflate(R.layout.item_section_header, sections, false)
        v as TextView
        v.text = text
        sections.addView(v)
    }

    private fun row(
        title: String, desc: String?,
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
                sw.setOnCheckedChangeListener { _, _ -> } // set before click wiring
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
        title: String, desc: String?, key: String,
        onChange: ((Boolean) -> Unit)? = null
    ): View {
        val sp = getSharedPreferences("telecloud_prefs", MODE_PRIVATE)
        val v = row(title, desc, checked = sp.getBoolean(key, false))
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
        val sw = findViewById<SwitchCompat>(R.id.swSync)
        sw.isChecked = Prefs.syncOn(this)
        sw.setOnCheckedChangeListener { _, isChecked ->
            Prefs.setSyncOn(this, isChecked)
            if (isChecked) SyncEngine.schedule(this)
            else {
                androidx.work.WorkManager.getInstance(this).cancelUniqueWork(SyncEngine.WORK_TAG)
                Toast.makeText(this, R.string.sync_stopped, Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<Button>(R.id.addSyncFolderBtn).setOnClickListener {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
            @Suppress("DEPRECATION")
            startActivityForResult(intent, 4001)
        }
        rebuildSyncFolderList()
    }

    private fun rebuildSyncFolderList() {
        val list = findViewById<LinearLayout>(R.id.syncFolderList)
        list.removeAllViews()
        val folders = SyncEngine.folders(this)
        if (folders.isEmpty()) {
            val tv = TextView(this)
            tv.text = getString(R.string.no_sync_folders)
            tv.textSize = 12f
            tv.setTextColor(ContextCompat.getColor(this, R.color.appTextFaint))
            list.addView(tv)
            return
        }
        val inflater = LayoutInflater.from(this)
        for (f in folders) {
            val v = inflater.inflate(R.layout.item_sync_folder, list, false)
            v.findViewById<TextView>(R.id.syncLabel).text = f.label
            val dest = if (f.destChatId == 0L) getString(R.string.saved_messages)
            else Prefs.folders(this).firstOrNull { it.chatId == f.destChatId }?.title ?: "—"
            v.findViewById<TextView>(R.id.syncDest).text =
                getString(R.string.sync_to_fmt, dest, f.lastCount)
            v.findViewById<ImageButton>(R.id.syncRemove).setOnClickListener {
                AlertDialog.Builder(this)
                    .setTitle(R.string.remove_sync_folder)
                    .setMessage(f.label)
                    .setPositiveButton(R.string.delete) { _, _ ->
                        SyncEngine.removeFolder(this, f.treeUri)
                        rebuildSyncFolderList()
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
            list.addView(v)
        }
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
        AlertDialog.Builder(this)
            .setTitle(R.string.sync_destination)
            .setItems(names.toTypedArray()) { _, which ->
                SyncEngine.addFolder(this, tree, ids[which])
                if (!Prefs.syncOn(this)) Prefs.setSyncOn(this, true)
                SyncEngine.schedule(this)
                rebuildSyncFolderList()
                Toast.makeText(this, R.string.sync_folder_added, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // ------------------------------------------------------------------
    // sections
    // ------------------------------------------------------------------

    private fun buildAppearance() {
        header(getString(R.string.sec_appearance))
        currentTheme = Prefs.theme(this)

        row(getString(R.string.theme_mode),
            desc = null, value = themeName(currentTheme)) { _, _ ->
            val names = arrayOf(
                getString(R.string.theme_system),
                getString(R.string.theme_light),
                getString(R.string.theme_dark),
                getString(R.string.theme_amoled)
            )
            AlertDialog.Builder(this)
                .setTitle(R.string.theme_mode)
                .setSingleChoiceItems(names, currentTheme) { d, which ->
                    currentTheme = which
                    Prefs.setTheme(this, which)
                    d.dismiss()
                    // applies instantly across the app
                    ThemeKit.apply(this)
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }

        row(getString(R.string.grid_columns),
            null, value = "${Prefs.grid(this)}") { _, _ ->
            val sp = getSharedPreferences("telecloud_prefs", MODE_PRIVATE)
            val next = (sp.getInt(Prefs.K_GRID, 3) % 5) + 1
            val v = sp.getInt(Prefs.K_GRID, 3)
            AlertDialog.Builder(this)
                .setTitle(R.string.grid_columns)
                .setSingleChoiceItems(arrayOf("2", "3", "4", "5"), (v - 2).coerceIn(0, 3)) { d, which ->
                    sp.edit().putInt(Prefs.K_GRID, which + 2).apply()
                    d.dismiss()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }

        toggleRow(getString(R.string.animations),
            getString(R.string.animations_desc), Prefs.K_ANIMATIONS)
        toggleRow(getString(R.string.haptics),
            getString(R.string.haptics_desc), Prefs.K_HAPTICS)
        val lockSp = getSharedPreferences("telecloud_prefs", MODE_PRIVATE)
        val lockRow = row(getString(R.string.app_lock),
            getString(R.string.app_lock_desc),
            checked = lockSp.getBoolean(Prefs.K_FINGERPRINT, false))
        val lockSw = lockRow.findViewById<SwitchCompat>(R.id.rowSwitch)
        lockSw.setOnCheckedChangeListener { _, isChecked ->
            lockSp.edit().putBoolean(Prefs.K_FINGERPRINT, isChecked).apply()
            if (isChecked) {
                if (!AppLock.hardwareAvailable(this)) {
                    lockSp.edit().putBoolean(Prefs.K_FINGERPRINT, false).apply()
                    lockSw.isChecked = false
                    Toast.makeText(this, R.string.app_lock_unavailable, Toast.LENGTH_LONG).show()
                } else {
                    AppLock.reset()
                    Toast.makeText(this, R.string.app_lock_enabled_toast, Toast.LENGTH_LONG).show()
                }
            } else {
                AppLock.reset()
                Toast.makeText(this, R.string.app_lock_off_toast, Toast.LENGTH_SHORT).show()
            }
        }
        toggleRow(getString(R.string.incognito),
            getString(R.string.incognito_desc), Prefs.K_INCOGNITO) { on ->
            if (android.os.Build.VERSION.SDK_INT >= 33 && on) {
                requestPermissions(arrayOf(android.Manifest.permission.USE_FINGERPRINT), 0)
            }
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
        toggleRow(getString(R.string.hq_thumbs),
            getString(R.string.hq_thumbs_desc), Prefs.K_HQ_THUMB)
        toggleRow(getString(R.string.auto_download),
            getString(R.string.auto_download_desc), Prefs.K_AUTO_DOWNLOAD)
        toggleRow(getString(R.string.show_dates),
            getString(R.string.show_dates_desc), Prefs.K_BUBBLE_DATE)
        toggleRow(getString(R.string.confirm_delete),
            getString(R.string.confirm_delete_desc), Prefs.K_CONFIRM_DELETE)
        toggleRow(getString(R.string.keep_screen_on),
            getString(R.string.keep_screen_on_desc), Prefs.K_KEEP_SCREEN_ON)

        row(getString(R.string.sort_order), null,
            value = getString(if (Prefs.sortOrder(this) == 0) R.string.sort_newest else R.string.sort_oldest)) { _, _ ->
            val sp = getSharedPreferences("telecloud_prefs", MODE_PRIVATE)
            val cur = sp.getInt(Prefs.K_SORT, 0)
            sp.edit().putInt(Prefs.K_SORT, if (cur == 0) 1 else 0).apply()
            Toast.makeText(this, R.string.restart_apply, Toast.LENGTH_SHORT).show()
        }
    }

    private fun buildUploads() {
        header(getString(R.string.sec_uploads))
        toggleRow(getString(R.string.album_group),
            getString(R.string.album_group_desc), Prefs.K_ALBUM_GROUP)
        toggleRow(getString(R.string.compress_images),
            getString(R.string.compress_images_desc), Prefs.K_UPLOAD_COMPRESS_IMG)

        row(getString(R.string.video_quality), null,
            value = getString(if (Prefs.videoQuality(this) == 0) R.string.quality_original else R.string.quality_compressed)) { _, _ ->
            val sp = getSharedPreferences("telecloud_prefs", MODE_PRIVATE)
            val cur = sp.getInt(Prefs.K_VIDEO_QUALITY, 0)
            sp.edit().putInt(Prefs.K_VIDEO_QUALITY, if (cur == 0) 1 else 0).apply()
        }
    }

    private fun buildDataBattery() {
        header(getString(R.string.sec_battery))
        toggleRow(getString(R.string.battery_saver),
            getString(R.string.battery_saver_desc), Prefs.K_BATTERY_SAVER)
        toggleRow(getString(R.string.low_ram),
            getString(R.string.low_ram_desc), Prefs.K_LOW_RAM)

        row(getString(R.string.sync_interval), null,
            value = "${Prefs.syncInterval(this)} min") { _, _ ->
            val sp = getSharedPreferences("telecloud_prefs", MODE_PRIVATE)
            val opts = arrayOf("15", "30", "60", "120", "360")
            val cur = sp.getInt(Prefs.K_SYNC_INTERVAL, 15)
            val sel = opts.indexOfFirst { it.toInt() == cur }.let { if (it < 0) 0 else it }
            AlertDialog.Builder(this)
                .setTitle(R.string.sync_interval)
                .setSingleChoiceItems(opts, sel) { d, which ->
                    sp.edit().putInt(Prefs.K_SYNC_INTERVAL, opts[which].toInt()).apply()
                    if (Prefs.syncOn(this)) SyncEngine.schedule(this)
                    d.dismiss()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    private fun buildNotifications() {
        header(getString(R.string.sec_notifications))
        toggleRow(getString(R.string.notif_enabled),
            getString(R.string.notif_enabled_desc), Prefs.K_NOTIF)
        toggleRow(getString(R.string.notif_sound),
            getString(R.string.notif_sound_desc), Prefs.K_NOTIF_SOUND)
        toggleRow(getString(R.string.notif_vibrate),
            getString(R.string.notif_vibrate_desc), Prefs.K_NOTIF_VIBRATE)
    }

    private fun buildStorage() {
        header(getString(R.string.sec_storage))

        toggleRow(getString(R.string.show_stats),
            getString(R.string.show_stats_desc), Prefs.K_STATS)

        row(getString(R.string.cache_stats), null,
            value = getString(R.string.loading)) { _, _ -> }

        // fill cache stats asynchronously
        Thread {
            val stats = Td.cast<TdApi.StorageStatisticsFast>(Td.sendSync(TdApi.GetStorageStatisticsFast(), 15))
            val txt = if (stats != null)
                getString(R.string.cache_files_fmt, Media.formatBytes(stats.filesSize), stats.fileCount)
            else "—"
            runOnUiThread {
                // last inserted "cache stats" row: update its value text
                for (i in 0 until sections.childCount) {
                    val v = sections.getChildAt(i)
                    val t = v.findViewById<TextView>(R.id.rowTitle)
                    if (t != null && t.text == getString(R.string.cache_stats)) {
                        v.findViewById<TextView>(R.id.rowValue).text = txt
                    }
                }
            }
        }.start()

        row(getString(R.string.clear_cache),
            getString(R.string.clear_cache_desc)) { _, _ ->
            AlertDialog.Builder(this)
                .setTitle(R.string.clear_cache)
                .setMessage(R.string.clear_cache_confirm)
                .setPositiveButton(R.string.delete) { _, _ ->
                    Thread {
                        val opt = TdApi.OptimizeStorage()
                        opt.size = Long.MAX_VALUE
                        opt.ttl = 0
                        opt.count = -1
                        opt.immunityDelay = 1
                        opt.fileTypes = arrayOf(
                            TdApi.FileTypePhoto(), TdApi.FileTypeVideo(),
                            TdApi.FileTypeAudio(), TdApi.FileTypeDocument()
                        )
                        opt.chatIds = LongArray(0)
                        opt.excludeChatIds = LongArray(0)
                        opt.returnDeletedFileStatistics = false
                        opt.chatLimit = 100
                        Td.sendSync(opt, 60)
                        runOnUiThread {
                            Toast.makeText(this, R.string.cache_cleared, Toast.LENGTH_SHORT).show()
                        }
                    }.start()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    private fun buildAccount() {
        header(getString(R.string.sec_account))

        row(getString(R.string.upload_stats), null,
            value = getString(R.string.stat_fmt,
                Prefs.totalUploads(this), Media.formatBytes(Prefs.totalBytes(this)))) { _, _ -> }

        row(getString(R.string.logout), getString(R.string.logout_confirm)) { _, _ ->
            AlertDialog.Builder(this)
                .setTitle(R.string.logout)
                .setMessage(R.string.logout_confirm)
                .setPositiveButton(R.string.ok) { _, _ ->
                    Td.send(TdApi.LogOut()) { }
                    // wipe local prefs state (folders config, queue)
                    getSharedPreferences("telecloud_prefs", MODE_PRIVATE).edit().clear().apply()
                    val i = Intent(this, LoginActivity::class.java)
                    i.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                    startActivity(i)
                    finish()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    private fun buildAbout() {
        header(getString(R.string.sec_about))
        row(getString(R.string.version), null, value = "34.6") { _, _ -> }
        row(getString(R.string.about_privacy), null) { _, _ ->
            AlertDialog.Builder(this)
                .setTitle(R.string.about_privacy)
                .setMessage(R.string.about_privacy_text)
                .setPositiveButton(R.string.ok, null)
                .show()
        }
    }
}
