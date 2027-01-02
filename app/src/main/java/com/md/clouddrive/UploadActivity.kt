package com.md.clouddrive

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.LayoutInflater
import android.view.View
import android.widget.*
import com.bumptech.glide.Glide
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.EncryptionMethod
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat

/**
 * Premium Upload & Sync Dashboard:
 * - Zero-flicker in-place row updates (no removeAllViews jank on progress ticks)
 * - Real-time overall progress bar + per-file progress bars
 * - Live uploaded file count, EMA speed, and ETA
 * - Original Quality (send as document) toggle & optional caption
 * - Pause / Resume / Cancel / Clear Done / Per-file Retry & Remove / Add More Files
 */
class UploadActivity : AppCompatActivity() {

    companion object {
        fun start(context: Context, uris: ArrayList<Uri>, defaultChatId: Long = 0L, defaultCaption: String = "") {
            val i = Intent(context, UploadActivity::class.java).apply {
                putParcelableArrayListExtra("uris", uris)
                putExtra("defaultChatId", defaultChatId)
                if (defaultCaption.isNotBlank()) putExtra("defaultCaption", defaultCaption)
            }
            context.startActivity(i)
        }

        fun openMonitor(context: Context) {
            val i = Intent(context, UploadActivity::class.java).apply {
                putExtra("monitorOnly", true)
            }
            context.startActivity(i)
        }
    }

    private val uris = mutableListOf<Uri>()
    private var pendingEditIndex = -1
    private val mediaEditLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        val idx = pendingEditIndex
        pendingEditIndex = -1
        val edited = res.data?.getStringExtra("editedPath")
        if (res.resultCode == RESULT_OK && !edited.isNullOrEmpty() && idx in uris.indices) {
            uris[idx] = Uri.fromFile(java.io.File(edited))
            buildPickedFileList()
        }
    }
    private var destChatId = 0L
    private var selectedSubFolder = ""
    private var monitorOnly = false
    private var started = false

    private lateinit var telemetryCard: View
    private lateinit var telStatusTitle: TextView
    private lateinit var telOverallPct: TextView
    private lateinit var telOverallBar: ProgressBar
    private lateinit var telBytesText: TextView
    private lateinit var metricCountVal: TextView
    private lateinit var metricSpeedVal: TextView
    private lateinit var metricEtaVal: TextView
    private lateinit var pauseResumeBtn: Button
    private lateinit var cancelQueueBtn: Button
    private lateinit var retryFailedBtn: TextView
    private lateinit var clearDoneBtn: TextView
    private lateinit var destSection: View
    private lateinit var asDocSwitch: SwitchCompat
    private lateinit var zipBundleSwitch: SwitchCompat
    private lateinit var zipOptionsBox: View
    private lateinit var zipNameInput: EditText
    private lateinit var zipPinInput: EditText
    private lateinit var captionInput: EditText
    private lateinit var bottomActionBar: View
    private lateinit var startBtn: Button
    private lateinit var fileList: LinearLayout
    private lateinit var fileListTitle: TextView
    private lateinit var emptyQueueCard: View
    private lateinit var addMoreBtn: TextView

    private val rowCache = LinkedHashMap<String, View>()

    private val pickMoreLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { picked ->
        if (picked.isNullOrEmpty()) return@registerForActivityResult
        if (!started && !monitorOnly) {
            for (u in picked) {
                if (!uris.contains(u)) uris.add(u)
            }
            buildPickedFileList()
        } else {
            val asDoc = if (::asDocSwitch.isInitialized) asDocSwitch.isChecked else !Prefs.compressImages(this)
            val cap = if (::captionInput.isInitialized) captionInput.text.toString().trim() else ""
            for (u in picked) {
                UploadQueue.enqueue(this, u, destChatId, fromSync = false, asDocument = asDoc, caption = cap)
            }
            monitorOnly = true
            telemetryCard.visibility = View.VISIBLE
            renderQueueEntries()
            UploadQueue.runAll(this, isSync = false)
        }
    }

    private val transferListener: (UploadQueue.TransferStats) -> Unit = { stats ->
        renderStats(stats)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        setContentView(R.layout.activity_upload)
        window.decorView.post { UiPolish.polishTree(window.decorView) }
        window.statusBarColor = Color.parseColor("#080E16")
        window.navigationBarColor = Color.parseColor("#080E16")

        Td.init(applicationContext)
        monitorOnly = intent.getBooleanExtra("monitorOnly", false)
        destChatId = intent.getLongExtra("defaultChatId", 0L)
        @Suppress("DEPRECATION")
        when (intent.action) {
            Intent.ACTION_SEND -> {
                val single = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
                if (single != null) uris.add(single)
                monitorOnly = false
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val multi = intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
                if (!multi.isNullOrEmpty()) uris.addAll(multi)
                monitorOnly = false
            }
            else -> {
                val list = intent.getParcelableArrayListExtra<Uri>("uris")
                if (!list.isNullOrEmpty()) uris.addAll(list)
            }
        }
        if (!monitorOnly && uris.isEmpty()) {
            monitorOnly = true
        }

        telemetryCard = findViewById(R.id.telemetryCard)
        telStatusTitle = findViewById(R.id.telStatusTitle)
        telOverallPct = findViewById(R.id.telOverallPct)
        telOverallBar = findViewById(R.id.telOverallBar)
        telBytesText = findViewById(R.id.telBytesText)
        metricCountVal = findViewById(R.id.metricCountVal)
        metricSpeedVal = findViewById(R.id.metricSpeedVal)
        metricEtaVal = findViewById(R.id.metricEtaVal)
        pauseResumeBtn = findViewById(R.id.pauseResumeBtn)
        cancelQueueBtn = findViewById(R.id.cancelQueueBtn)
        retryFailedBtn = findViewById(R.id.retryFailedBtn)
        clearDoneBtn = findViewById(R.id.clearDoneBtn)
        destSection = findViewById(R.id.destSection)
        asDocSwitch = findViewById(R.id.asDocSwitch)
        zipBundleSwitch = findViewById(R.id.zipBundleSwitch)
        zipOptionsBox = findViewById(R.id.zipOptionsBox)
        zipNameInput = findViewById(R.id.zipNameInput)
        zipPinInput = findViewById(R.id.zipPinInput)
        val defaultZipName = "TeleCloud_" + SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
        zipNameInput.setText(defaultZipName)
        findViewById<View>(R.id.aiAutoTagBtn)?.setOnClickListener {
            val firstImg = uris.firstOrNull { (contentResolver.getType(it) ?: "").startsWith("image/") } ?: uris.firstOrNull()
            if (firstImg == null) return@setOnClickListener
            PremiumToast.make(this, "Generating AI #tags…", Toast.LENGTH_SHORT).show()
            AiGalleryEngine.generateHashtagsForUri(this, firstImg) { tags ->
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (tags.isBlank()) {
                        PremiumToast.make(this, "No visual tags detected (works on photos)", Toast.LENGTH_SHORT).show()
                    } else {
                        val cur = captionInput.text.toString().trim()
                        captionInput.setText(if (cur.isEmpty()) tags else "$cur $tags")
                    }
                }
            }
        }
        zipBundleSwitch.setOnCheckedChangeListener { _, checked ->
            zipOptionsBox.visibility = if (checked) View.VISIBLE else View.GONE
        }
        captionInput = findViewById(R.id.captionInput)
        val initialCaption = intent.getStringExtra("defaultCaption").orEmpty()
        selectedSubFolder = CloudSubfolderHelper.extractSubFolderFromCaption(initialCaption)
        if (initialCaption.isNotBlank()) captionInput.setText(initialCaption)
        bottomActionBar = findViewById(R.id.bottomActionBar)
        startBtn = findViewById(R.id.startBtn)
        fileList = findViewById(R.id.fileList)
        fileListTitle = findViewById(R.id.fileListTitle)
        emptyQueueCard = findViewById(R.id.emptyQueueCard)
        addMoreBtn = findViewById(R.id.addMoreBtn)

        findViewById<ImageButton>(R.id.backBtn).setOnClickListener { finish() }
        addMoreBtn.setOnClickListener { pickMoreLauncher.launch(arrayOf("*/*")) }
        findViewById<Button>(R.id.emptyPickBtn).setOnClickListener { pickMoreLauncher.launch(arrayOf("*/*")) }

        asDocSwitch.isChecked = !Prefs.compressImages(this)

        pauseResumeBtn.setOnClickListener {
            if (UploadQueue.currentStats.isPaused) UploadQueue.resume(this)
            else UploadQueue.pause()
        }
        cancelQueueBtn.setOnClickListener {
            UploadQueue.clearAll(this)
            PremiumToast.make(this, R.string.cancel, Toast.LENGTH_SHORT).show()
            finish()
        }
        retryFailedBtn.setOnClickListener {
            UploadQueue.retryFailed(this)
        }
        clearDoneBtn.setOnClickListener {
            UploadQueue.clearDone(this)
            renderQueueEntries()
        }

        if (monitorOnly) {
            destSection.visibility = View.GONE
            bottomActionBar.visibility = View.GONE
            renderQueueEntries()
        } else {
            buildDestinationPicker()
            buildPickedFileList()
            startBtn.setOnClickListener { startUpload() }
        }

        UploadQueue.addListener(transferListener)
    }

    override fun onDestroy() {
        super.onDestroy()
        UploadQueue.removeListener(transferListener)
    }

    private fun buildDestinationPicker() {
        val group = findViewById<LinearLayout>(R.id.destGroup)
        group.removeAllViews()
        val folders = Prefs.folders(this)
        val options = mutableListOf<Triple<Long, String, String>>()
        options.add(Triple(0L, getString(R.string.saved_messages), "☁️"))
        for (f in folders) options.add(Triple(f.chatId, f.title, "📁"))

        if (options.none { it.first == destChatId }) destChatId = 0L
        val d = resources.displayMetrics.density

        // Declared BEFORE renderCards() so Kotlin lambda captures it cleanly & never vanishes on redraw
        val subRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.bg_tb_pill_idle)
            setPadding((14 * d).toInt(), (10 * d).toInt(), (14 * d).toInt(), (10 * d).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (6 * d).toInt(); bottomMargin = (4 * d).toInt() }
        }
        val subLabel = TextView(this).apply {
            text = if (selectedSubFolder.isBlank()) "📂 Subfolder: / (Root)" else "📂 Subfolder: /$selectedSubFolder"
            textSize = 13f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(getColor(R.color.tb_text_primary))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val subHint = TextView(this).apply {
            text = "Change ▾"
            textSize = 11.5f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(getColor(R.color.primary))
        }
        subRow.addView(subLabel)
        subRow.addView(subHint)
        subRow.setOnClickListener {
            val targetId = destChatId.takeIf { it != 0L } ?: Td.savedChatId()
            val subs = Prefs.subFolders(this, targetId)
            val opts = ArrayList<PremiumSheet.OptionItem>()
            opts.add(PremiumSheet.OptionItem("/ (Root Folder)", "Upload straight to main folder", "📁"))
            opts.add(PremiumSheet.OptionItem("+ New Subfolder", "Create a new subfolder inside", "➕"))
            subs.forEach { s -> opts.add(PremiumSheet.OptionItem("/$s", "Upload into this subfolder", "📂")) }
            PremiumSheet.showOptions(this, "Choose Subfolder", "Works for single & batch uploads", "📂", opts) { idx ->
                when (idx) {
                    0 -> {
                        selectedSubFolder = ""
                        subLabel.text = "📂 Subfolder: / (Root)"
                    }
                    1 -> PremiumSheet.showInput(this, "New Subfolder", "Name your subfolder", "e.g. Photos/2027", "", "Create") { nm ->
                        val clean = CloudSubfolderHelper.normalizePath(nm)
                        if (clean.isNotEmpty()) {
                            Prefs.addSubFolder(this, targetId, clean)
                            selectedSubFolder = clean
                            subLabel.text = "📂 Subfolder: /$clean"
                        }
                    }
                    else -> {
                        val picked = subs[idx - 2]
                        selectedSubFolder = picked
                        subLabel.text = "📂 Subfolder: /$picked"
                    }
                }
            }
        }

        fun renderCards() {
            group.removeAllViews()
            for ((id, title, emoji) in options) {
                val active = id == destChatId
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setBackgroundResource(if (active) R.drawable.bg_pill_button_tonal else R.drawable.bg_surface_card)
                    setPadding((12 * d).toInt(), (10 * d).toInt(), (12 * d).toInt(), (10 * d).toInt())
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = (7 * d).toInt() }
                    setOnClickListener {
                        destChatId = id
                        selectedSubFolder = ""
                        subLabel.text = "📂 Subfolder: / (Root)"
                        renderCards()
                    }
                }
                card.addView(TextView(this).apply {
                    text = emoji
                    textSize = 16f
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = (10 * d).toInt() }
                })
                card.addView(TextView(this).apply {
                    text = title
                    textSize = 14f
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    setTextColor(getColor(R.color.tb_text_primary))
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                })
                card.addView(TextView(this).apply {
                    text = if (active) "✓ Selected" else ""
                    textSize = 11.5f
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    setTextColor(0xFF2AABEE.toInt())
                })
                group.addView(card)
            }
            group.addView(subRow)
        }
        renderCards()
    }

    private fun applyMimeIcon(icon: ImageView, mime: String, name: String) {
        val lower = name.lowercase()
        when {
            mime.startsWith("image/") -> {
                icon.setImageResource(R.drawable.ic_photo)
                icon.backgroundTintList = ColorStateList.valueOf(0xFF2AABEE.toInt())
            }
            mime.startsWith("video/") -> {
                icon.setImageResource(R.drawable.ic_video)
                icon.backgroundTintList = ColorStateList.valueOf(0xFF8B5CF6.toInt())
            }
            mime.startsWith("audio/") -> {
                icon.setImageResource(R.drawable.ic_audio)
                icon.backgroundTintList = ColorStateList.valueOf(0xFF00D4A8.toInt())
            }
            lower.endsWith(".zip") || lower.endsWith(".rar") || lower.endsWith(".7z") -> {
                icon.setImageResource(R.drawable.ic_zip)
                icon.backgroundTintList = ColorStateList.valueOf(0xFFF59E0B.toInt())
            }
            else -> {
                icon.setImageResource(R.drawable.ic_attachment)
                icon.backgroundTintList = ColorStateList.valueOf(0xFF64748B.toInt())
            }
        }
    }

    private fun buildPickedFileList() {
        fileList.removeAllViews()
        rowCache.clear()
        emptyQueueCard.visibility = if (uris.isEmpty()) View.VISIBLE else View.GONE
        fileListTitle.text = getString(R.string.files_selected, uris.size)
        val inflater = LayoutInflater.from(this)
        for (u in uris) {
            val v = inflater.inflate(R.layout.item_upload_file, fileList, false)
            var name = "file"
            var size = 0L
            val mime = contentResolver.getType(u) ?: "*/*"
            try {
                contentResolver.query(u, null, null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val n = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (n >= 0) name = c.getString(n) ?: name
                        val s = c.getColumnIndex(OpenableColumns.SIZE)
                        if (s >= 0 && !c.isNull(s)) size = c.getLong(s)
                    }
                }
            } catch (_: Exception) {}
            val iconView = v.findViewById<ImageView>(R.id.fileIcon)
            val lower = name.lowercase(java.util.Locale.US)
            val isImg = mime.startsWith("image/") || lower.endsWith(".jpg") || lower.endsWith(".jpeg") ||
                lower.endsWith(".png") || lower.endsWith(".webp") || lower.endsWith(".heic")
            val isVid = mime.startsWith("video/") || lower.endsWith(".mp4") || lower.endsWith(".mkv") ||
                lower.endsWith(".mov") || lower.endsWith(".webm")
            if (isImg || isVid) {
                iconView.setPadding(0, 0, 0, 0)
                iconView.imageTintList = null
                Glide.with(this).load(u).centerCrop().into(iconView)
            } else {
                applyMimeIcon(iconView, mime, name)
            }
            v.findViewById<TextView>(R.id.fileName).text = name
            val tagHint = when {
                isImg -> " • Photo (tap to edit)"
                isVid -> " • Video (tap to trim)"
                else -> ""
            }
            v.findViewById<TextView>(R.id.fileSize).text =
                (if (size > 0) Media.formatBytes(size) else "") + tagHint

            val editBtn = v.findViewById<ImageButton>(R.id.fileEditBtn)
            val itemIdx = uris.indexOf(u)
            fun launchEditorForPicked() {
                if (itemIdx !in uris.indices) return
                PremiumToast.make(this, if (isVid) "Opening Video Trimmer…" else "Opening Photo Editor…", Toast.LENGTH_SHORT).show()
                Thread {
                    try {
                        val tmpDir = java.io.File(cacheDir, "upload_edit").apply { mkdirs() }
                        val safeName = name.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { if (isVid) "clip.mp4" else "photo.jpg" }
                        val tmpFile = java.io.File(tmpDir, "${System.currentTimeMillis()}_$safeName")
                        contentResolver.openInputStream(u)?.use { inp ->
                            java.io.FileOutputStream(tmpFile).use { out -> inp.copyTo(out) }
                        }
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            pendingEditIndex = itemIdx
                            val targetCls = if (isVid) VideoTrimmerActivity::class.java else PhotoEditorActivity::class.java
                            mediaEditLauncher.launch(Intent(this, targetCls).apply {
                                putExtra("path", tmpFile.absolutePath)
                                putExtra("name", name)
                                putExtra("chatId", 0L)
                                putExtra("returnResult", true)
                            })
                        }
                    } catch (e: Exception) {
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed) {
                                PremiumToast.make(this, "Cannot open editor: ${e.message}", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }.start()
            }
            if (isImg || isVid) {
                editBtn.visibility = View.VISIBLE
                editBtn.setOnClickListener { launchEditorForPicked() }
                iconView.setOnClickListener { launchEditorForPicked() }
            }

            val actionBtn = v.findViewById<ImageButton>(R.id.fileActionBtn)
            actionBtn.visibility = View.VISIBLE
            actionBtn.setImageResource(R.drawable.ic_close)
            actionBtn.setOnClickListener {
                uris.remove(u)
                buildPickedFileList()
            }
            fileList.addView(v)
        }
    }

    /** Zero-flicker in-place row update: reuses existing row views by (uri|chatId) key. */
    private fun renderQueueEntries() {
        val entries = UploadQueue.all(this)
        fileListTitle.text = getString(R.string.files_selected, entries.size)
        emptyQueueCard.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE

        val hasDone = entries.any { it.state == UploadQueue.STATE_DONE }
        clearDoneBtn.visibility = if (hasDone) View.VISIBLE else View.GONE

        val activeKeys = entries.map { "${it.uri}|${it.chatId}" }.toSet()
        if (rowCache.keys != activeKeys) {
            fileList.removeAllViews()
            val newCache = LinkedHashMap<String, View>()
            val inflater = LayoutInflater.from(this)
            for (e in entries) {
                val key = "${e.uri}|${e.chatId}"
                val v = rowCache[key] ?: inflater.inflate(R.layout.item_upload_file, fileList, false)
                newCache[key] = v
                fileList.addView(v)
            }
            rowCache.clear()
            rowCache.putAll(newCache)
        }

        for (e in entries) {
            val v = rowCache["${e.uri}|${e.chatId}"] ?: continue
            applyMimeIcon(v.findViewById(R.id.fileIcon), e.mime, e.name)
            v.findViewById<TextView>(R.id.fileName).text = e.name

            val sizeText = if (e.size > 0) Media.formatBytes(e.size) else ""
            val statusLabel = when (e.state) {
                UploadQueue.STATE_DONE -> "$sizeText  •  Uploaded"
                UploadQueue.STATE_UPLOADING -> "$sizeText  •  Uploading…"
                UploadQueue.STATE_FAILED -> {
                    val err = e.error.ifBlank { "Failed" }
                    "$sizeText  •  $err"
                }
                else -> "$sizeText  •  Queued"
            }
            val sizeTv = v.findViewById<TextView>(R.id.fileSize)
            sizeTv.text = statusLabel
            sizeTv.setTextColor(
                if (e.state == UploadQueue.STATE_FAILED) 0xFFEF4444.toInt() else 0xFF8A99A8.toInt()
            )

            val pctTv = v.findViewById<TextView>(R.id.filePct)
            val statusIv = v.findViewById<ImageView>(R.id.fileStatus)
            val bar = v.findViewById<ProgressBar>(R.id.fileProgress)
            val actionBtn = v.findViewById<ImageButton>(R.id.fileActionBtn)

            when (e.state) {
                UploadQueue.STATE_DONE -> {
                    pctTv.visibility = View.GONE
                    bar.visibility = View.GONE
                    statusIv.setImageResource(R.drawable.ic_check)
                    statusIv.setColorFilter(0xFF00D4A8.toInt())
                    actionBtn.visibility = View.VISIBLE
                    actionBtn.setImageResource(R.drawable.ic_close)
                    actionBtn.setOnClickListener {
                        UploadQueue.removeEntry(this, e.uri, e.chatId)
                        renderQueueEntries()
                    }
                }
                UploadQueue.STATE_UPLOADING -> {
                    pctTv.visibility = View.VISIBLE
                    pctTv.text = "${e.progress}%"
                    bar.visibility = View.VISIBLE
                    bar.progress = e.progress
                    statusIv.setImageResource(R.drawable.ic_upload)
                    statusIv.setColorFilter(0xFF2AABEE.toInt())
                    actionBtn.visibility = View.GONE
                }
                UploadQueue.STATE_FAILED -> {
                    pctTv.visibility = View.GONE
                    bar.visibility = View.GONE
                    statusIv.setImageResource(R.drawable.ic_close)
                    statusIv.setColorFilter(0xFFEF4444.toInt())
                    actionBtn.visibility = View.VISIBLE
                    actionBtn.setImageResource(R.drawable.ic_upload)
                    actionBtn.setOnClickListener {
                        UploadQueue.retryEntry(this, e.uri, e.chatId)
                        renderQueueEntries()
                    }
                }
                else -> {
                    pctTv.visibility = View.GONE
                    bar.visibility = View.GONE
                    statusIv.setImageResource(R.drawable.ic_check)
                    statusIv.setColorFilter(0x44FFFFFF)
                    actionBtn.visibility = View.VISIBLE
                    actionBtn.setImageResource(R.drawable.ic_close)
                    actionBtn.setOnClickListener {
                        UploadQueue.removeEntry(this, e.uri, e.chatId)
                        renderQueueEntries()
                    }
                }
            }
        }
    }

    private fun queryMeta(u: Uri): Pair<String, Long> {
        var name = ""
        var size = 0L
        try {
            contentResolver.query(u, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val n = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (n >= 0) name = c.getString(n) ?: ""
                    val s = c.getColumnIndex(OpenableColumns.SIZE)
                    if (s >= 0 && !c.isNull(s)) size = c.getLong(s)
                }
            }
        } catch (_: Exception) {}
        return Pair(name, size)
    }

    private fun startUpload() {
        if (started || uris.isEmpty()) return
        // Duplicate Upload Prevention check
        val dupUris = uris.filter { u ->
            val (n, s) = queryMeta(u)
            Prefs.hasUploadSignature(this, destChatId, n, s)
        }
        if (dupUris.isNotEmpty()) {
            PremiumSheet.showOptions(
                this,
                getString(R.string.dup_upload_title),
                getString(R.string.dup_upload_msg, dupUris.size),
                "♻️",
                listOf(
                    PremiumSheet.OptionItem(getString(R.string.dup_skip), "Upload only new files", "✅"),
                    PremiumSheet.OptionItem(getString(R.string.dup_upload_anyway), "Upload all files anyway", "📤")
                )
            ) { which ->
                if (which == 0) {
                    val filtered = uris.filterNot { dupUris.contains(it) }
                    if (filtered.isEmpty()) PremiumToast.make(this, R.string.dup_all_skipped, Toast.LENGTH_SHORT).show()
                    else executeUploadBatch(filtered)
                } else {
                    executeUploadBatch(uris)
                }
            }
            return
        }
        executeUploadBatch(uris.toList())
    }

    private fun executeUploadBatch(targetUris: List<Uri>) {
        if (started || targetUris.isEmpty()) return
        started = true
        destSection.visibility = View.GONE
        telemetryCard.visibility = View.VISIBLE
        startBtn.isEnabled = false
        startBtn.alpha = 0.6f
        startBtn.text = getString(R.string.uploading)

        val asDoc = asDocSwitch.isChecked
        val caption = captionInput.text.toString().trim()
        val doZip = zipBundleSwitch.isChecked

        if (doZip) {
            val rawZipName = zipNameInput.text.toString().trim()
                .ifBlank { "TeleCloud_" + SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date()) }
                .replace(Regex("[^a-zA-Z0-9._\\- ]"), "_")
            val finalZipName = if (rawZipName.lowercase(Locale.US).endsWith(".zip")) rawZipName else "$rawZipName.zip"
            val pin = zipPinInput.text.toString()
            startBtn.text = getString(R.string.zipping_files)
            PremiumToast.make(this, getString(R.string.zipping_files), Toast.LENGTH_SHORT).show()

            Thread {
                val stageDir = File(cacheDir, "tc_zip_stage_${System.currentTimeMillis()}").apply { mkdirs() }
                val zipDir = File(cacheDir, "tc_zips").apply { mkdirs() }
                val outZip = File(zipDir, finalZipName)
                if (outZip.exists()) outZip.delete()
                try {
                    val stagedFiles = mutableListOf<File>()
                    val usedNames = HashSet<String>()
                    for ((idx, u) in targetUris.withIndex()) {
                        var (fname, _) = queryMeta(u)
                        if (fname.isBlank()) fname = "file_${idx + 1}"
                        fname = fname.replace(Regex("[/\\]"), "_")
                        var unique = fname
                        var c = 1
                        while (!usedNames.add(unique.lowercase(Locale.US))) {
                            val base = fname.substringBeforeLast('.')
                            val ext = fname.substringAfterLast('.', "")
                            unique = if (ext.isNotEmpty() && base != fname) "${base}_$c.$ext" else "${fname}_$c"
                            c++
                        }
                        val dst = File(stageDir, unique)
                        contentResolver.openInputStream(u)?.use { inp ->
                            FileOutputStream(dst).use { out -> inp.copyTo(out) }
                        }
                        if (dst.exists()) stagedFiles.add(dst)
                    }
                    if (stagedFiles.isEmpty()) throw IllegalStateException("No readable files to zip")

                    if (pin.isNotEmpty()) {
                        val zf = ZipFile(outZip, pin.toCharArray())
                        val zp = ZipParameters().apply {
                            isEncryptFiles = true
                            encryptionMethod = EncryptionMethod.AES
                            aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256
                        }
                        zf.addFiles(stagedFiles, zp)
                    } else {
                        ZipFile(outZip).addFiles(stagedFiles)
                    }

                    val finalCaption = when {
                        caption.isNotBlank() -> caption
                        pin.isNotEmpty() -> "#ProtectedZIP (${stagedFiles.size} files)"
                        else -> "#TeleCloudZIP (${stagedFiles.size} files)"
                    }
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        UploadQueue.clearDone(this)
                        UploadQueue.enqueue(
                            this, Uri.fromFile(outZip), destChatId,
                            fromSync = false, asDocument = true, caption = finalCaption
                        )
                        rowCache.clear()
                        renderQueueEntries()
                        UploadQueue.runAll(this, isSync = false)
                    }
                } catch (e: Exception) {
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        started = false
                        destSection.visibility = View.VISIBLE
                        startBtn.isEnabled = true
                        startBtn.alpha = 1f
                        startBtn.text = getString(R.string.start_upload)
                        PremiumToast.make(this, "ZIP failed: ${e.message}", Toast.LENGTH_LONG).show()
                    }
                } finally {
                    try { stageDir.deleteRecursively() } catch (_: Exception) {}
                }
            }.start()
            return
        }

        UploadQueue.clearDone(this)
        for (u in targetUris) {
            val cleanSub = CloudSubfolderHelper.normalizePath(selectedSubFolder)
            if (cleanSub.isNotEmpty()) Prefs.addSubFolder(this, destChatId.takeIf { it != 0L } ?: Td.savedChatId(), cleanSub)
            val subTag = CloudSubfolderHelper.buildDirTag(cleanSub)
            val finalCap = if (subTag.isNotEmpty() && !caption.contains("[dir:")) listOf(subTag, caption).filter { it.isNotBlank() }.joinToString("\n") else caption
            UploadQueue.enqueue(this, u, destChatId, fromSync = false, asDocument = asDoc, caption = finalCap)
        }
        rowCache.clear()
        renderQueueEntries()
        UploadQueue.runAll(this, isSync = false)
    }

    private fun renderStats(stats: UploadQueue.TransferStats) {
        if (!started && !monitorOnly && !stats.isRunning) return

        val entries = UploadQueue.all(this)
        telemetryCard.visibility = if (stats.isRunning || entries.isNotEmpty()) View.VISIBLE else View.GONE

        val pct = stats.overallPercent
        telOverallPct.text = "$pct%"
        telOverallBar.progress = pct
        metricCountVal.text = "${stats.completedFiles} / ${stats.totalFiles}"
        metricSpeedVal.text = Media.formatSpeed(stats.speedBytesPerSec)
        metricEtaVal.text = Media.formatEta(stats.etaSeconds)
        telBytesText.text = "${Media.formatBytes(stats.totalBytesDone)} / ${Media.formatBytes(stats.totalBytesAll)}"

        retryFailedBtn.visibility = if (stats.failedFiles > 0 && !stats.isRunning) View.VISIBLE else View.GONE
        pauseResumeBtn.text = getString(if (stats.isPaused) R.string.resume else R.string.pause)

        if (stats.isRunning) {
            telStatusTitle.text = if (stats.isPaused) {
                getString(R.string.upload_paused)
            } else {
                stats.currentFileName.ifBlank { getString(R.string.uploading) }
            }
        } else {
            if (stats.totalFiles > 0 && stats.completedFiles >= stats.totalFiles) {
                telStatusTitle.text = getString(R.string.all_uploaded)
                telOverallPct.text = "100%"
                telOverallBar.progress = 100
                startBtn.text = "${getString(R.string.upload_open_folder)} →"
                startBtn.isEnabled = true
                startBtn.alpha = 1f
                startBtn.setOnClickListener {
                    val destCid = destChatId.takeIf { it != 0L } ?: Td.savedChatId()
                    if (destCid != 0L) {
                        val folderTitle = Prefs.folders(this).firstOrNull { it.chatId == destCid }?.title
                            ?: getString(R.string.saved_messages)
                        startActivity(Intent(this, FolderTabsActivity::class.java).apply {
                            putExtra("chatId", destCid)
                            putExtra("title", folderTitle)
                            putExtra("isSaved", destCid == Td.savedChatId())
                        })
                    }
                    finish()
                }
            } else if (stats.blockedReason != null) {
                telStatusTitle.text = "⏸ ${stats.blockedReason}"
            } else if (stats.lastError != null) {
                telStatusTitle.text = stats.lastError
            }
        }
        renderQueueEntries()
    }
}
