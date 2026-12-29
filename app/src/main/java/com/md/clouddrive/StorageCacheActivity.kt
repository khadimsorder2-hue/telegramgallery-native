package com.md.clouddrive

import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Environment
import android.os.StatFs
import android.view.Gravity
import android.view.View
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.AppCompatButton
import androidx.appcompat.widget.SwitchCompat
import com.bumptech.glide.Glide
import org.drinkless.tdlib.TdApi
import java.io.File

/**
 * Dedicated Storage & Cache Control Center (v26.2):
 * Contains strictly Storage & Cache options — live TDLib/temp/offline breakdown,
 * selective category cache cleaner, cache size & TTL limits, storage toggles,
 * offline downloads manager, and Recycle Bin.
 */
class StorageCacheActivity : AppCompatActivity() {

    private data class CacheCategory(
        val id: String,
        val title: String,
        val color: Int,
        var bytes: Long = 0L,
        var count: Int = 0,
        var selected: Boolean = true
    )

    private lateinit var totalSizeTv: TextView
    private lateinit var statusPillTv: TextView
    private lateinit var tdCacheSizeTv: TextView
    private lateinit var tdCacheSubTv: TextView
    private lateinit var tempCacheSizeTv: TextView
    private lateinit var offlineSizeTv: TextView
    private lateinit var offlineSubTv: TextView
    private lateinit var deviceFreeTv: TextView
    private lateinit var deviceBar: StorageBreakdownBar
    private lateinit var breakdownBar: StorageBreakdownBar
    private lateinit var categoryList: LinearLayout
    private lateinit var selectAllToggle: TextView
    private lateinit var clearSelectedBtn: AppCompatButton
    private lateinit var maxCacheValueTv: TextView
    private lateinit var maxCacheChips: LinearLayout
    private lateinit var ttlValueTv: TextView
    private lateinit var ttlChips: LinearLayout
    private lateinit var quickTempSubTv: TextView
    private lateinit var offlineActionSubTv: TextView

    private val categories = listOf(
        CacheCategory("photo", "Photos Cache", 0xFF38BDF8.toInt()),
        CacheCategory("video", "Videos Cache", 0xFFA855F7.toInt()),
        CacheCategory("audio", "Audio & Voice Cache", 0xFFF59E0B.toInt()),
        CacheCategory("doc", "Documents & Files Cache", 0xFF22C55E.toInt()),
        CacheCategory("temp", "Temp, Uploads & Thumbnails", 0xFFEC4899.toInt())
    )

    private val maxCacheOptions = listOf(
        512 to "512 MB",
        1024 to "1 GB",
        2048 to "2 GB",
        5120 to "5 GB",
        0 to "Unlimited"
    )

    private val ttlOptions = listOf(
        3 to "3 Days",
        7 to "1 Week",
        30 to "1 Month",
        0 to "Forever"
    )

    @Volatile private var isScanning = false
    private val otherTdFileTypes = java.util.concurrent.CopyOnWriteArrayList<TdApi.FileType>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        setContentView(R.layout.activity_storage_cache)
        window.statusBarColor = Color.parseColor("#070B12")
        window.navigationBarColor = Color.parseColor("#070B12")

        bindViews()
        setupControls()
        renderCategoryRows()

        window.decorView.post { UiPolish.polishTree(window.decorView) }
    }

    override fun onResume() {
        super.onResume()
        SecurityHelper.applyScreenSecurity(this)
        refreshAllStats()
    }

    private fun bindViews() {
        findViewById<ImageButton>(R.id.scBackBtn).setOnClickListener { finish() }
        findViewById<View>(R.id.scRefreshBtn).setOnClickListener {
            refreshAllStats(showToast = true)
        }

        totalSizeTv = findViewById(R.id.scTotalSize)
        statusPillTv = findViewById(R.id.scStatusPill)
        tdCacheSizeTv = findViewById(R.id.scTdCacheSize)
        tdCacheSubTv = findViewById(R.id.scTdCacheSub)
        tempCacheSizeTv = findViewById(R.id.scTempCacheSize)
        offlineSizeTv = findViewById(R.id.scOfflineSize)
        offlineSubTv = findViewById(R.id.scOfflineSub)
        deviceFreeTv = findViewById(R.id.scDeviceFreeText)
        deviceBar = findViewById(R.id.scDeviceBar)
        breakdownBar = findViewById(R.id.scBreakdownBar)
        categoryList = findViewById(R.id.scCategoryList)
        selectAllToggle = findViewById(R.id.scSelectAllToggle)
        clearSelectedBtn = findViewById(R.id.scClearSelectedBtn)
        maxCacheValueTv = findViewById(R.id.scMaxCacheValue)
        maxCacheChips = findViewById(R.id.scMaxCacheChips)
        ttlValueTv = findViewById(R.id.scTtlValue)
        ttlChips = findViewById(R.id.scTtlChips)
        quickTempSubTv = findViewById(R.id.scActQuickTempSub)
        offlineActionSubTv = findViewById(R.id.scActOfflineSub)
    }

    private fun setupControls() {
        selectAllToggle.setOnClickListener {
            val allSelected = categories.all { it.selected }
            categories.forEach { it.selected = !allSelected }
            renderCategoryRows()
        }

        clearSelectedBtn.setOnClickListener {
            val chosen = categories.filter { it.selected }
            if (chosen.isEmpty()) {
                PremiumToast.make(this, "Select at least one cache category", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val totalSelectedBytes = chosen.sumOf { it.bytes }
            val msg = if (totalSelectedBytes > 0L) {
                "Clear ${Media.formatBytes(totalSelectedBytes)} across ${chosen.size} cache categories? Your files in Telegram Cloud remain 100% safe."
            } else {
                "Clear ${chosen.size} selected cache categories? Your files in Telegram Cloud remain 100% safe."
            }
            PremiumSheet.showConfirm(
                this,
                "Clear Selected Cache",
                msg,
                "🧹",
                "Clear Now",
                isDanger = false
            ) {
                clearCategories(chosen.map { it.id }.toSet())
            }
        }

        // Max Cache Size Chips
        buildMaxCacheChips()

        // Keep Cached Media TTL Chips
        buildTtlChips()

        // Storage-only toggles
        val swAutoDl = findViewById<SwitchCompat>(R.id.scSwitchAutoDownload)
        swAutoDl.isChecked = Prefs.autoDownload(this)
        swAutoDl.setOnCheckedChangeListener { _, checked ->
            Prefs.setAutoDownload(this, checked)
        }
        findViewById<View>(R.id.scRowAutoDownload).setOnClickListener {
            swAutoDl.isChecked = !swAutoDl.isChecked
        }

        val swStats = findViewById<SwitchCompat>(R.id.scSwitchShowStats)
        swStats.isChecked = Prefs.showStats(this)
        swStats.setOnCheckedChangeListener { _, checked ->
            Prefs.setShowStats(this, checked)
        }
        findViewById<View>(R.id.scRowShowStats).setOnClickListener {
            swStats.isChecked = !swStats.isChecked
        }

        val swDelUpload = findViewById<SwitchCompat>(R.id.scSwitchDeleteAfterUpload)
        swDelUpload.isChecked = Prefs.deleteAfterUpload(this)
        swDelUpload.setOnCheckedChangeListener { _, checked ->
            Prefs.setDeleteAfterUpload(this, checked)
        }
        findViewById<View>(R.id.scRowDeleteAfterUpload).setOnClickListener {
            swDelUpload.isChecked = !swDelUpload.isChecked
        }

        // Quick Clean Temp
        findViewById<View>(R.id.scActQuickTemp).setOnClickListener {
            clearCategories(setOf("temp"))
        }

        // Manage Offline Downloads
        findViewById<View>(R.id.scActOffline).setOnClickListener {
            startActivity(Intent(this, OfflineHubActivity::class.java))
        }

        // Recycle Bin
        findViewById<View>(R.id.scActRecycleBin).setOnClickListener {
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
                    } else {
                        PremiumToast.make(this, R.string.err_td, Toast.LENGTH_SHORT).show()
                    }
                }
            }.start()
        }

        // Clear All Local Cache
        findViewById<View>(R.id.scActClearAll).setOnClickListener {
            PremiumSheet.showConfirm(
                this,
                "Clear All Local Cache?",
                "Deletes all cached photos, videos, audio, documents, and temporary files from this phone. Offline downloads and Telegram Cloud files are never deleted.",
                "🧹",
                "Clear All Cache",
                isDanger = true
            ) {
                clearCategories(setOf("photo", "video", "audio", "doc", "temp"))
            }
        }
    }

    private fun buildMaxCacheChips() {
        maxCacheChips.removeAllViews()
        val current = Prefs.cacheMaxMb(this)
        maxCacheValueTv.text = maxCacheOptions.firstOrNull { it.first == current }?.second ?: "Unlimited"
        val dp = resources.displayMetrics.density
        for ((mb, label) in maxCacheOptions) {
            val active = mb == current
            val chip = TextView(this).apply {
                text = label
                textSize = 12f
                setTextColor(if (active) Color.WHITE else Color.parseColor("#B3FFFFFF"))
                setTypeface(typeface, if (active) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
                setBackgroundResource(if (active) R.drawable.bg_chip_active else R.drawable.bg_chip)
                setPadding((14 * dp).toInt(), (7 * dp).toInt(), (14 * dp).toInt(), (7 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = (8 * dp).toInt() }
                setOnClickListener {
                    Prefs.setCacheMaxMb(this@StorageCacheActivity, mb)
                    buildMaxCacheChips()
                    applyCacheLimitsToTdLib()
                }
            }
            UiPolish.attachSpringPress(chip, 0.95f)
            maxCacheChips.addView(chip)
        }
    }

    private fun buildTtlChips() {
        ttlChips.removeAllViews()
        val current = Prefs.cacheTtlDays(this)
        ttlValueTv.text = ttlOptions.firstOrNull { it.first == current }?.second ?: "Forever"
        val dp = resources.displayMetrics.density
        for ((days, label) in ttlOptions) {
            val active = days == current
            val chip = TextView(this).apply {
                text = label
                textSize = 12f
                setTextColor(if (active) Color.WHITE else Color.parseColor("#B3FFFFFF"))
                setTypeface(typeface, if (active) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
                setBackgroundResource(if (active) R.drawable.bg_chip_active else R.drawable.bg_chip)
                setPadding((14 * dp).toInt(), (7 * dp).toInt(), (14 * dp).toInt(), (7 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = (8 * dp).toInt() }
                setOnClickListener {
                    Prefs.setCacheTtlDays(this@StorageCacheActivity, days)
                    buildTtlChips()
                    applyCacheLimitsToTdLib()
                }
            }
            UiPolish.attachSpringPress(chip, 0.95f)
            ttlChips.addView(chip)
        }
    }

    private fun applyCacheLimitsToTdLib() {
        val maxMb = Prefs.cacheMaxMb(this)
        val ttlDays = Prefs.cacheTtlDays(this)
        if (maxMb <= 0 && ttlDays <= 0) {
            PremiumToast.make(this, "Cache limit set to Unlimited", Toast.LENGTH_SHORT).show()
            return
        }
        Thread {
            try {
                val opt = TdApi.OptimizeStorage().apply {
                    size = if (maxMb > 0) maxMb * 1024L * 1024L else -1L
                    ttl = if (ttlDays > 0) ttlDays * 86400 else -1
                    count = -1
                    immunityDelay = 60
                    fileTypes = emptyArray()
                    chatIds = LongArray(0)
                    excludeChatIds = LongArray(0)
                    returnDeletedFileStatistics = false
                    chatLimit = 100
                }
                Td.sendSync(opt, 45)
            } catch (_: Exception) {}
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                PremiumToast.make(this, "Storage limit applied", Toast.LENGTH_SHORT).show()
                refreshAllStats()
            }
        }.start()
    }

    private fun renderCategoryRows() {
        categoryList.removeAllViews()
        val dp = resources.displayMetrics.density

        for (cat in categories) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(if (cat.selected) R.drawable.bg_sheet_row_selected else R.drawable.bg_settings_row)
                setPadding((12 * dp).toInt(), (11 * dp).toInt(), (12 * dp).toInt(), (11 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (7 * dp).toInt() }
            }

            val dot = View(this).apply {
                layoutParams = LinearLayout.LayoutParams((11 * dp).toInt(), (11 * dp).toInt()).apply {
                    marginEnd = (10 * dp).toInt()
                }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(cat.color)
                }
            }

            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val titleTv = TextView(this).apply {
                text = cat.title
                textSize = 13.5f
                setTextColor(Color.WHITE)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            }

            val subTv = TextView(this).apply {
                text = if (cat.count > 0) "${cat.count} files cached" else "No cached files"
                textSize = 11.5f
                setTextColor(Color.parseColor("#8B9CB0"))
            }
            textCol.addView(titleTv)
            textCol.addView(subTv)

            val sizeTv = TextView(this).apply {
                text = Media.formatBytes(cat.bytes)
                textSize = 13f
                setTextColor(if (cat.bytes > 0L) Color.WHITE else Color.parseColor("#66FFFFFF"))
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setPadding(0, 0, (10 * dp).toInt(), 0)
            }

            val checkBadge = TextView(this).apply {
                text = if (cat.selected) "✓" else ""
                textSize = 12f
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams((22 * dp).toInt(), (22 * dp).toInt())
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    if (cat.selected) {
                        setColor(cat.color)
                    } else {
                        setColor(0x14FFFFFF)
                        setStroke((1.5f * dp).toInt(), 0x44FFFFFF)
                    }
                }
            }

            row.addView(dot)
            row.addView(textCol)
            row.addView(sizeTv)
            row.addView(checkBadge)

            row.setOnClickListener {
                cat.selected = !cat.selected
                renderCategoryRows()
            }
            UiPolish.attachSpringPress(row, 0.985f)
            categoryList.addView(row)
        }

        val selectedCats = categories.filter { it.selected }
        val selectedBytes = selectedCats.sumOf { it.bytes }
        selectAllToggle.text = if (selectedCats.size == categories.size) "Deselect All" else "Select All"
        clearSelectedBtn.text = if (selectedCats.isEmpty()) {
            "Select Categories to Clear"
        } else if (selectedBytes > 0L) {
            "Clear Selected Cache (${Media.formatBytes(selectedBytes)})"
        } else {
            "Clear Selected Cache"
        }
        clearSelectedBtn.alpha = if (selectedCats.isEmpty()) 0.55f else 1f
    }

    private fun refreshAllStats(showToast: Boolean = false) {
        if (isScanning) return
        isScanning = true
        statusPillTv.text = "Scanning…"

        Thread {
            var photoBytes = 0L; var photoCount = 0
            var videoBytes = 0L; var videoCount = 0
            var audioBytes = 0L; var audioCount = 0
            var docBytes = 0L; var docCount = 0
            var otherTdBytes = 0L; var otherTdCount = 0
            val foundOtherTypes = mutableListOf<TdApi.FileType>()
            var tdTotalBytes = 0L; var tdTotalFiles = 0

            try {
                val fast = Td.cast<TdApi.StorageStatisticsFast>(
                    Td.sendSync(TdApi.GetStorageStatisticsFast(), 15)
                )
                if (fast != null) {
                    tdTotalBytes = fast.filesSize
                    tdTotalFiles = fast.fileCount
                }

                val detailed = Td.cast<TdApi.StorageStatistics>(
                    Td.sendSync(TdApi.GetStorageStatistics(100), 20)
                )
                if (detailed != null) {
                    if (tdTotalBytes <= 0L) tdTotalBytes = detailed.size
                    if (tdTotalFiles <= 0) tdTotalFiles = detailed.count
                    for (chatStat in detailed.byChat ?: emptyArray()) {
                        for (ft in chatStat.byFileType ?: emptyArray()) {
                            when (ft.fileType) {
                                is TdApi.FileTypePhoto -> { photoBytes += ft.size; photoCount += ft.count }
                                is TdApi.FileTypeVideo -> { videoBytes += ft.size; videoCount += ft.count }
                                is TdApi.FileTypeAudio -> { audioBytes += ft.size; audioCount += ft.count }
                                is TdApi.FileTypeDocument -> { docBytes += ft.size; docCount += ft.count }
                                else -> {
                                    otherTdBytes += ft.size; otherTdCount += ft.count
                                    ft.fileType?.let { t ->
                                        if (foundOtherTypes.none { it.constructor == t.constructor }) foundOtherTypes.add(t)
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (_: Exception) {}

            // Scan local app cacheDir (uploads staging, zip previews, Glide thumbs)
            var tempBytes = 0L
            var tempCount = 0
            try {
                cacheDir?.walkTopDown()?.filter { it.isFile }?.forEach {
                    tempBytes += it.length()
                    tempCount++
                }
            } catch (_: Exception) {}

            // Scan Offline Downloads folder
            var offlineBytes = 0L
            var offlineCount = 0
            try {
                val dlDir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    "TeleCloud"
                )
                if (dlDir.exists()) {
                    dlDir.walkTopDown().filter { it.isFile }.forEach {
                        offlineBytes += it.length()
                        offlineCount++
                    }
                }
            } catch (_: Exception) {}

            // Device free/total space
            var devTotal = 0L
            var devFree = 0L
            try {
                val stat = StatFs(filesDir.absolutePath)
                devTotal = stat.totalBytes
                devFree = stat.availableBytes
            } catch (_: Exception) {}

            otherTdFileTypes.clear()
            otherTdFileTypes.addAll(foundOtherTypes)
            val combinedTempBytes = tempBytes + otherTdBytes
            val combinedTempCount = tempCount + otherTdCount
            val grandTotal = tdTotalBytes + tempBytes + offlineBytes

            runOnUiThread {
                isScanning = false
                if (isFinishing || isDestroyed) return@runOnUiThread

                totalSizeTv.text = Media.formatBytes(grandTotal)
                tdCacheSizeTv.text = Media.formatBytes(tdTotalBytes)
                tdCacheSubTv.text = "Media ($tdTotalFiles)"
                tempCacheSizeTv.text = Media.formatBytes(tempBytes)
                offlineSizeTv.text = Media.formatBytes(offlineBytes)
                offlineSubTv.text = "Offline ($offlineCount)"

                val cacheFootprint = tdTotalBytes + tempBytes
                statusPillTv.text = when {
                    cacheFootprint > 500L * 1024L * 1024L -> "Cleanup Suggested"
                    cacheFootprint > 50L * 1024L * 1024L -> "Active Cache"
                    else -> "Optimized ✨"
                }

                if (devTotal > 0L) {
                    val used = (devTotal - devFree).coerceAtLeast(0L)
                    deviceFreeTv.text = "${Media.formatBytes(devFree)} free of ${Media.formatBytes(devTotal)}"
                    deviceBar.setSegments(
                        listOf(
                            StorageBreakdownBar.Segment(grandTotal.toFloat(), 0xFF2AABEE.toInt()),
                            StorageBreakdownBar.Segment((used - grandTotal).coerceAtLeast(0L).toFloat(), 0xFF475569.toInt()),
                            StorageBreakdownBar.Segment(devFree.toFloat(), 0x22FFFFFF)
                        )
                    )
                }

                categories[0].apply { bytes = photoBytes; count = photoCount }
                categories[1].apply { bytes = videoBytes; count = videoCount }
                categories[2].apply { bytes = audioBytes; count = audioCount }
                categories[3].apply { bytes = docBytes; count = docCount }
                categories[4].apply { bytes = combinedTempBytes; count = combinedTempCount }

                breakdownBar.setSegments(
                    categories.map { StorageBreakdownBar.Segment(it.bytes.toFloat(), it.color) }
                )

                quickTempSubTv.text = if (tempBytes > 0L) {
                    "${Media.formatBytes(tempBytes)} in upload staging, ZIP previews & thumbnails"
                } else {
                    "Temp & thumbnail cache is clean"
                }
                offlineActionSubTv.text = if (offlineCount > 0) {
                    "$offlineCount files • ${Media.formatBytes(offlineBytes)} saved on device"
                } else {
                    "No offline downloaded files yet"
                }

                renderCategoryRows()
                if (showToast) {
                    PremiumToast.make(this, "Storage stats refreshed", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    private fun clearCategories(selectedIds: Set<String>) {
        statusPillTv.text = "Cleaning…"
        clearSelectedBtn.isEnabled = false
        Thread {
            try {
                val tdTypes = mutableListOf<TdApi.FileType>()
                if ("photo" in selectedIds) tdTypes.add(TdApi.FileTypePhoto())
                if ("video" in selectedIds) tdTypes.add(TdApi.FileTypeVideo())
                if ("audio" in selectedIds) tdTypes.add(TdApi.FileTypeAudio())
                if ("doc" in selectedIds) tdTypes.add(TdApi.FileTypeDocument())
                if ("temp" in selectedIds) {
                    for (ot in otherTdFileTypes) {
                        if (tdTypes.none { it.constructor == ot.constructor }) tdTypes.add(ot)
                    }
                }

                if (tdTypes.isNotEmpty()) {
                    val opt = TdApi.OptimizeStorage().apply {
                        size = 0L
                        ttl = 0
                        count = 0
                        immunityDelay = 0
                        fileTypes = tdTypes.toTypedArray()
                        chatIds = LongArray(0)
                        excludeChatIds = LongArray(0)
                        returnDeletedFileStatistics = false
                        chatLimit = 100
                    }
                    Td.sendSync(opt, 60)
                }

                var keptActiveUploads = false
                if ("temp" in selectedIds) {
                    val uploadsActive = UploadQueue.currentStats.isRunning || UploadQueue.pending(this).isNotEmpty()
                    if (!uploadsActive) {
                        try { File(cacheDir, "tc_uploads").deleteRecursively() } catch (_: Exception) {}
                    } else {
                        keptActiveUploads = true
                    }
                    try { File(cacheDir, "zip_preview").deleteRecursively() } catch (_: Exception) {}
                    try { File(cacheDir, "tc_previews").deleteRecursively() } catch (_: Exception) {}
                    try { Glide.get(applicationContext).clearDiskCache() } catch (_: Exception) {}
                }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    clearSelectedBtn.isEnabled = true
                    if ("temp" in selectedIds) {
                        try { Glide.get(applicationContext).clearMemory() } catch (_: Exception) {}
                    }
                    if (keptActiveUploads) {
                        PremiumToast.make(this, "Cache cleared (active uploads kept safe)", Toast.LENGTH_SHORT).show()
                    } else {
                        PremiumToast.make(this, R.string.cache_cleared, Toast.LENGTH_SHORT).show()
                    }
                    refreshAllStats()
                }
            } catch (_: Exception) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    clearSelectedBtn.isEnabled = true
                    refreshAllStats()
                }
            }
        }.start()
    }
}
