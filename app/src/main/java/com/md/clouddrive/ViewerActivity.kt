package com.md.clouddrive

import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.*
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.bumptech.glide.Glide
import com.google.android.material.bottomsheet.BottomSheetDialog
import org.drinkless.tdlib.TdApi
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Premium full-screen viewer: photos (pinch zoom), videos with
 * Fit/Fill scale + full screen + rotation options, audio player card,
 * doc cards and a premium "Open with" sheet for EVERY file type.
 */
class ViewerActivity : AppCompatActivity() {

    private var chatId = 0L
    private var startId = 0L
    private var ids: LongArray = longArrayOf()
    private lateinit var pager: ViewPager2
    private lateinit var adapter: ViewerAdapter
    private val items = mutableListOf<Media.Item>()
    private val fullPaths = ConcurrentHashMap<Long, String>()
    private val downloading = ConcurrentHashMap<Int, Int>() // fileId -> pct
    private val uiHandler = Handler(Looper.getMainLooper())
    private var pageCbRegistered = false

    private var mediaPlayer: MediaPlayer? = null

    // video audio prefs (session)
    private var videoMuted = false
    private var videoSpeed = 1f

    private lateinit var loadingOverlay: View
    private lateinit var loadingPct: TextView
    private lateinit var topBar: View

    // video display preferences (this session)
    private var videoFill = false          // false = Fit, true = Fill
    private var videoModeChosen = false    // user explicitly picked Fit/Fill this session
    private var fullscreen = false         // hides the top bar
    private var rotationPref = 0           // 0 auto, 1 landscape, 2 portrait
    private var openWithPendingFileId = 0  // show open-with when this file lands
    private var openWithPendingName: String? = null

    // live video scale switching (no restart when toggling Fit/Fill)
    private var currentVideoHolder: ViewerAdapter.VH? = null
    private var currentVideo: MediaPlayer? = null
    private var currentVideoW = 0
    private var currentVideoH = 0

    private val fileListener: (TdApi.File) -> Unit = { f -> onFileUpdate(f) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_viewer)
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION)

        chatId = intent.getLongExtra("chatId", 0L)
        startId = intent.getLongExtra("startId", 0L)
        ids = intent.getLongArrayExtra("ids") ?: longArrayOf()
        pager = findViewById(R.id.pager)
        loadingOverlay = findViewById(R.id.viewerLoading)
        loadingPct = findViewById(R.id.loadingPct)
        topBar = findViewById(R.id.topBar)

        adapter = ViewerAdapter()
        pager.adapter = adapter

        findViewById<ImageButton>(R.id.viewerBack).setOnClickListener { finish() }
        findViewById<ImageButton>(R.id.viewerDownload).setOnClickListener { downloadCurrent() }
        findViewById<ImageButton>(R.id.viewerDelete).setOnClickListener { deleteCurrent() }
        findViewById<ImageButton>(R.id.viewerOpenWith).setOnClickListener { openWithCurrent() }
        findViewById<ImageButton>(R.id.viewerOptions).setOnClickListener { showVideoOptions() }
        findViewById<ImageButton>(R.id.viewerInfo).setOnClickListener { showInfoSheet(currentItem()) }
        findViewById<ImageButton>(R.id.viewerPrev).setOnClickListener {
            val p = pager.currentItem
            if (p > 0) pager.setCurrentItem(p - 1, true)
        }
        findViewById<ImageButton>(R.id.viewerNext).setOnClickListener {
            val p = pager.currentItem
            if (p < items.size - 1) pager.setCurrentItem(p + 1, true)
        }

        Td.addFileListener(fileListener)

        Thread { loadItems() }.start()
    }

    private fun onFileUpdate(f: TdApi.File) {
        val pct = if (f.size > 0) (f.local.downloadedSize * 100 / f.size).toInt() else 0
        downloading[f.id] = pct
        uiHandler.post {
            loadingPct.text = getString(R.string.downloading_pct, pct)
            if (f.local.isDownloadingCompleted && openWithPendingFileId == f.id) {
                openWithPendingFileId = 0
                val name = openWithPendingName
                openWithPendingName = null
                showOpenWithSheet(f.local.path, name)
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        Td.removeFileListener(fileListener)
        mediaPlayer?.release()
        mediaPlayer = null
        currentVideo = null
        currentVideoHolder = null
    }

    /** Re-apply the video scale after a device rotation (configChanges keeps playback alive). */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        currentVideoHolder?.let { h ->
            h.videoView.post { applyVideoScale(h, animate = false) }
        }
    }

    /**
     * Fit / Fill scale applied to the video surface.
     * VideoView measures itself aspect-fitted inside its parent, so the
     * correct FILL factor is screen-size / fitted-view-size (uniform).
     */
    private fun applyVideoScale(holder: ViewerAdapter.VH, animate: Boolean = false) {
        holder.videoView.post {
            try {
                val vw = holder.videoView.width.coerceAtLeast(1)   // aspect-fitted view size
                val vh = holder.videoView.height.coerceAtLeast(1)
                val parent = holder.itemView
                val sw = parent.width.coerceAtLeast(1)
                val sh = parent.height.coerceAtLeast(1)
                if (videoFill) {
                    val scale = maxOf(sw.toFloat() / vw, sh.toFloat() / vh)
                    holder.videoView.pivotX = vw / 2f
                    holder.videoView.pivotY = vh / 2f
                    if (animate) {
                        holder.videoView.animate().scaleX(scale).scaleY(scale).setDuration(180).start()
                    } else {
                        holder.videoView.scaleX = scale
                        holder.videoView.scaleY = scale
                    }
                } else {
                    if (animate) {
                        holder.videoView.animate().scaleX(1f).scaleY(1f).setDuration(180).start()
                    } else {
                        holder.videoView.scaleX = 1f
                        holder.videoView.scaleY = 1f
                    }
                }
            } catch (_: Exception) {}
        }
    }

    private fun loadItems() {
        // Re-search the chat to rebuild the list around startId.
        val tab = try {
            Media.Category.valueOf(intent.getStringExtra("tab") ?: "")
        } catch (_: Exception) { null }

        if (ids.isNotEmpty()) {
            // fetch messages by the ids we already know
            val list = mutableListOf<Media.Item>()
            for (mid in ids) {
                val msg = Td.cast<TdApi.Message>(Td.sendSync(TdApi.GetMessage().apply {
                    chatId = this@ViewerActivity.chatId
                    messageId = mid
                }, 20))
                if (msg != null) Media.Item.fromMessage(msg)?.let { list.add(it) }
            }
            uiHandler {
                items.clear()
                items.addAll(list)
                adapter.notifyDataSetChanged()
                val start = items.indexOfFirst { it.messageId == startId }.coerceAtLeast(0)
                pager.setCurrentItem(start, false)
                updateCounter(start)
                registerPageCb()
                downloadFull(items.getOrNull(start))
            }
            return
        }

        // fallback: search around startId
        val req = TdApi.SearchChatMessages()
        req.chatId = chatId
        req.fromMessageId = startId
        req.limit = 40
        req.filter = when (tab) {
            Media.Category.PHOTOS -> TdApi.SearchMessagesFilterPhoto()
            Media.Category.VIDEOS -> TdApi.SearchMessagesFilterVideo()
            Media.Category.AUDIO -> TdApi.SearchMessagesFilterAudio()
            Media.Category.ARCHIVE, Media.Category.DOCS -> TdApi.SearchMessagesFilterDocument()
            else -> TdApi.SearchMessagesFilterPhotoAndVideo()
        }
        val res = Td.cast<TdApi.FoundChatMessages>(Td.sendSync(req, 60))
        uiHandler {
            if (res == null) {
                Toast.makeText(this, R.string.err_td, Toast.LENGTH_SHORT).show()
                finish()
                return@uiHandler
            }
            items.clear()
            for (m in res.messages) Media.Item.fromMessage(m)?.let { items.add(it) }
            adapter.notifyDataSetChanged()
            updateCounter(0)
            registerPageCb()
            downloadFull(items.firstOrNull())
        }
    }

    private fun uiHandler(block: () -> Unit) = runOnUiThread { block() }

    private fun registerPageCb() {
        if (pageCbRegistered) return
        pageCbRegistered = true
        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                updateCounter(position)
                mediaPlayer?.release(); mediaPlayer = null
                downloadFull(items.getOrNull(position))
            }
        })
    }

    private fun updateCounter(pos: Int) {
        findViewById<TextView>(R.id.viewerCounter).text =
            getString(R.string.counter, pos + 1, items.size)
        val it = items.getOrNull(pos)
        findViewById<TextView>(R.id.viewerTitle).text = it?.fileName() ?: ""

        val prev = findViewById<ImageButton>(R.id.viewerPrev)
        val next = findViewById<ImageButton>(R.id.viewerNext)
        prev.isEnabled = pos > 0
        next.isEnabled = pos < items.size - 1
        prev.alpha = if (pos > 0) 1f else 0.3f
        next.alpha = if (pos < items.size - 1) 1f else 0.3f
    }

    /** Download the full-quality file for viewing. */
    private fun downloadFull(item: Media.Item?) {
        item ?: return
        val file = item.mainFile() ?: return
        loadingOverlay.visibility = if (item.isPhoto) View.GONE else View.VISIBLE
        loadingPct.text = ""
        if (file.local.isDownloadingCompleted) {
            fullPaths[item.messageId] = file.local.path
            runOnUiThread { adapter.notifyDataSetChanged() }
            return
        }
        if (file.local.isDownloadingActive) return
        val dl = TdApi.DownloadFile()
        dl.fileId = file.id
        dl.priority = 16
        dl.offset = 0
        dl.limit = 0
        dl.synchronous = false
        Td.send(dl) { }
    }

    // ------------------------------------------------------------------
    // actions
    // ------------------------------------------------------------------

    private fun currentItem(): Media.Item? =
        items.getOrNull(pager.currentItem)

    private fun downloadCurrent() {
        val item = currentItem() ?: return
        val file = item.mainFile() ?: return
        if (!file.local.isDownloadingCompleted) {
            Toast.makeText(this, R.string.wait_download, Toast.LENGTH_SHORT).show()
            return
        }
        // copy into Downloads via MediaStore
        try {
            val src = File(file.local.path)
            val name = item.fileName() ?: "telecloud_file"
            val values = android.content.ContentValues().apply {
                put(android.provider.MediaStore.Downloads.DISPLAY_NAME, name)
                put(android.provider.MediaStore.Downloads.MIME_TYPE,
                    FileTypeIcons.mimeOf(item).takeIf { it != "*/*" } ?: "application/octet-stream")
            }
            val uri = contentResolver.insert(
                android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values
            ) ?: return
            contentResolver.openOutputStream(uri)?.use { out ->
                src.inputStream().use { it.copyTo(out) }
            }
            Toast.makeText(this, R.string.saved_to_downloads, Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, R.string.err_td, Toast.LENGTH_SHORT).show()
        }
    }

    private fun deleteCurrent() {
        val item = currentItem() ?: return
        val confirm = Prefs.confirmDelete(this)
        val doDelete = {
            Td.send(TdApi.DeleteMessages().apply {
                chatId = this@ViewerActivity.chatId
                messageIds = longArrayOf(item.messageId)
                revoke = true
            }) { obj ->
                runOnUiThread {
                    if (obj is TdApi.Error) {
                        Toast.makeText(this, R.string.err_td, Toast.LENGTH_SHORT).show()
                    } else {
                        val pos = items.indexOfFirst { it.messageId == item.messageId }
                        if (pos >= 0) {
                            items.removeAt(pos)
                            ids = ids.filter { it != item.messageId }.toLongArray()
                            rebuildAfterDelete()
                            if (items.isEmpty()) finish()
                            else updateCounter(pager.currentItem.coerceAtMost(items.size - 1))
                        }
                    }
                }
            }
        }
        if (confirm) {
            AlertDialog.Builder(this)
                .setTitle(R.string.delete)
                .setMessage(getString(R.string.delete_file_q, item.fileName() ?: ""))
                .setPositiveButton(R.string.delete) { _, _ -> doDelete() }
                .setNegativeButton(R.string.cancel, null)
                .show()
        } else doDelete()
    }

    private fun rebuildAfterDelete() {
        adapter.notifyDataSetChanged()
    }

    // ------------------------------------------------------------------
    // Open with (premium sheet) — works for EVERY file type, online or local
    // ------------------------------------------------------------------

    private fun openWithCurrent() {
        val item = currentItem() ?: return
        val file = item.mainFile() ?: return
        if (!file.local.isDownloadingCompleted) {
            Toast.makeText(this, R.string.ow_preparing, Toast.LENGTH_SHORT).show()
            openWithPendingFileId = file.id
            openWithPendingName = item.fileName()
            downloadFull(item)
            return
        }
        showOpenWithSheet(file.local.path, item.fileName())
    }

    /** FileProvider URI that also survives TDLib's app_tdlib storage. */
    private fun shareableUri(path: String, displayName: String?): Uri {
        val f = File(path)
        return try {
            FileProvider.getUriForFile(this, "$packageName.fileprovider", f)
        } catch (_: Exception) {
            // fallback: copy into our cache dir (always covered by file_paths)
            val dir = File(cacheDir, "share").apply { mkdirs() }
            val target = File(dir, displayName ?: f.name)
            try {
                if (!target.exists() || target.length() != f.length()) {
                    f.inputStream().use { input -> target.outputStream().use { input.copyTo(it) } }
                }
                FileProvider.getUriForFile(this, "$packageName.fileprovider", target)
            } catch (_: Exception) {
                FileProvider.getUriForFile(this, "$packageName.fileprovider", f)
            }
        }
    }

    /** Share copies older than a day are removed to keep the cache tiny. */
    private fun cleanShareDir() {
        try {
            val dir = File(cacheDir, "share")
            val cutoff = System.currentTimeMillis() - 24L * 60 * 60 * 1000
            dir.listFiles()?.forEach { if (it.lastModified() < cutoff) it.delete() }
        } catch (_: Exception) {}
    }

    private fun showOpenWithSheet(path: String, displayName: String?) {
        val mime = FileTypeIcons.mimeFor(displayName)
        val uri = shareableUri(path, displayName)
        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        val pm = packageManager
        val apps = try {
            pm.queryIntentActivities(viewIntent, 0)
        } catch (_: Exception) { emptyList() }
        val self = packageName
        val matches = apps.filter { it.activityInfo.packageName != self }
            .distinctBy { it.activityInfo.packageName }

        val sheet = BottomSheetDialog(this, R.style.Theme_TeleCloud)
        val v = layoutInflater.inflate(R.layout.sheet_open_with, null as ViewGroup?)
        sheet.setContentView(v)
        sheet.behavior.peekHeight = resources.displayMetrics.heightPixels / 2 + 200
        cleanShareDir()
        sheet.show()

        val icon = v.findViewById<ImageView>(R.id.owFileIcon)
        icon.setImageResource(FileTypeIcons.iconFor(displayName))
        val tint = FileTypeIcons.tintFor(this, displayName)
        icon.setColorFilter(tint)
        icon.background = FileTypeIcons.iconBackground(this, displayName)
        v.findViewById<TextView>(R.id.owFileName).text = displayName ?: "file"

        val grid = v.findViewById<android.widget.GridLayout>(R.id.owGrid)
        val empty = v.findViewById<TextView>(R.id.owEmpty)
        val more = v.findViewById<TextView>(R.id.owMore)
        grid.removeAllViews()

        if (matches.isEmpty()) {
            empty.visibility = View.VISIBLE
        }
        val density = resources.displayMetrics.density
        for (ai in matches.take(11)) {
            val tile = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding((6 * density).toInt(), (10 * density).toInt(), (6 * density).toInt(), (4 * density).toInt())
            }
            val img = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams((48 * density).toInt(), (48 * density).toInt())
                setImageDrawable(ai.loadIcon(pm))
                background = ContextCompat_getAppTile()
                val pad = (10 * density).toInt()
                setPadding(pad, pad, pad, pad)
                clipToOutline = true
            }
            val label = TextView(this).apply {
                text = ai.loadLabel(pm)
                textSize = 10f
                maxLines = 2
                gravity = Gravity.CENTER
                setTextColor(ContextCompat.getColor(this@ViewerActivity, R.color.appTextSecondary))
                setPadding(0, (5 * density).toInt(), 0, 0)
            }
            tile.addView(img)
            tile.addView(label, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
            tile.setOnClickListener {
                sheet.dismiss()
                launchApp(ai, uri, mime)
            }
            val lp = android.widget.GridLayout.LayoutParams()
            lp.width = 0
            lp.columnSpec = android.widget.GridLayout.spec(
                android.widget.GridLayout.UNDEFINED, 1, android.widget.GridLayout.FILL, 1f)
            lp.setMargins(0, 0, 0, 0)
            grid.addView(tile, lp)
        }

        more.setOnClickListener {
            sheet.dismiss()
            try {
                startActivity(Intent.createChooser(viewIntent, displayName ?: getString(R.string.open_with)))
            } catch (_: Exception) {
                Toast.makeText(this, R.string.no_app_open, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun ContextCompat_getAppTile(): android.graphics.drawable.Drawable =
        ContextCompat.getDrawable(this, R.drawable.bg_app_tile)!!

    private fun launchApp(ai: android.content.pm.ResolveInfo, uri: Uri, mime: String) {
        try {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                setPackage(ai.activityInfo.packageName)
            }
            grantUriPermission(ai.activityInfo.packageName, uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(intent)
        } catch (_: Exception) {
            try {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, mime)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }, getString(R.string.open_with)))
            } catch (_: Exception) {
                Toast.makeText(this, R.string.no_app_open, Toast.LENGTH_SHORT).show()
            }
        }
    }

    // ------------------------------------------------------------------
    // video display options (Fit / Fill / Full screen / Rotation)
    // ------------------------------------------------------------------

    private fun showVideoOptions() {
        val sheet = BottomSheetDialog(this, R.style.Theme_TeleCloud)
        val v = layoutInflater.inflate(R.layout.sheet_video_options, null as ViewGroup?)
        sheet.setContentView(v)
        sheet.behavior.peekHeight = resources.displayMetrics.heightPixels / 2 + 200
        sheet.show()

        val optFit = v.findViewById<TextView>(R.id.optFit)
        val optFill = v.findViewById<TextView>(R.id.optFill)
        val optFull = v.findViewById<SwitchCompat>(R.id.optFullscreen)
        val rotAuto = v.findViewById<TextView>(R.id.optRotAuto)
        val rotLand = v.findViewById<TextView>(R.id.optRotLand)
        val rotPort = v.findViewById<TextView>(R.id.optRotPort)

        fun stylePill(tv: TextView, active: Boolean) {
            tv.setBackgroundResource(if (active) R.drawable.bg_pill_option_active else R.drawable.bg_pill_option)
            tv.setTextColor(
                if (active) ContextCompat.getColor(this, R.color.white)
                else ContextCompat.getColor(this, R.color.appTextPrimary)
            )
        }

        fun refresh() {
            stylePill(optFit, !videoFill)
            stylePill(optFill, videoFill)
            optFull.isChecked = fullscreen
            stylePill(rotAuto, rotationPref == 0)
            stylePill(rotLand, rotationPref == 1)
            stylePill(rotPort, rotationPref == 2)
        }
        refresh()

        // Live scale switch: no playback restart, gentle animation.
        optFit.setOnClickListener {
            videoFill = false; videoModeChosen = true; refresh()
            currentVideoHolder?.let { h -> applyVideoScale(h, animate = true) }
        }
        optFill.setOnClickListener {
            videoFill = true; videoModeChosen = true; refresh()
            currentVideoHolder?.let { h -> applyVideoScale(h, animate = true) }
        }
        optFull.setOnCheckedChangeListener { _, isChecked ->
            fullscreen = isChecked
            topBar.visibility = if (fullscreen) View.GONE else View.VISIBLE
        }
        rotAuto.setOnClickListener { rotationPref = 0; refresh(); applyRotation() }
        rotLand.setOnClickListener { rotationPref = 1; refresh(); applyRotation() }
        rotPort.setOnClickListener { rotationPref = 2; refresh(); applyRotation() }
    }

    private fun applyRotation() {
        requestedOrientation = when (rotationPref) {
            1 -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            2 -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            else -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        }
    }

    // ------------------------------------------------------------------
    // file details (premium sheet)
    // ------------------------------------------------------------------

    private fun showInfoSheet(item: Media.Item?) {
        item ?: return
        val sheet = BottomSheetDialog(this, R.style.Theme_TeleCloud)
        val v = layoutInflater.inflate(R.layout.sheet_actions, null as ViewGroup?)
        sheet.setContentView(v)
        sheet.behavior.peekHeight = resources.displayMetrics.heightPixels / 2
        sheet.show()

        val icon = v.findViewById<ImageView>(R.id.actionHeadIcon)
        icon.setImageResource(FileTypeIcons.iconFor(item.fileName()))
        icon.setColorFilter(FileTypeIcons.tintFor(this, item.fileName()))
        icon.background = FileTypeIcons.iconBackground(this, item.fileName())
        v.findViewById<TextView>(R.id.actionHeadTitle).text = item.fileName() ?: "file"
        v.findViewById<TextView>(R.id.actionHeadSub).text = FileTypeIcons.mimeOf(item)

        val labelColor = ContextCompat.getColor(this, R.color.appTextSecondary)
        fun infoRow(title: String, value: String): View {
            val row = layoutInflater.inflate(R.layout.item_action_row, null)
            row.findViewById<ImageView>(R.id.rowIcon).apply {
                setImageResource(R.drawable.ic_info)
                setColorFilter(labelColor)
            }
            row.findViewById<TextView>(R.id.rowTitle).text = title
            row.findViewById<TextView>(R.id.rowValue).text = value
            return row
        }

        val rowsBox = v.findViewById<LinearLayout>(R.id.actionRows)
        rowsBox.addView(infoRow(getString(R.string.info_name), item.fileName() ?: "—"))
        rowsBox.addView(infoRow(getString(R.string.info_type), FileTypeIcons.mimeOf(item)))
        rowsBox.addView(infoRow(getString(R.string.info_size), Media.formatBytes(item.sizeBytes())))
        val res = when {
            item.photo != null -> item.photo.sizes.lastOrNull()?.let { "${it.width}×${it.height}" }
            item.video != null -> "${item.video.width}×${item.video.height}"
            item.animation != null -> "${item.animation.width}×${item.animation.height}"
            else -> null
        }
        if (res != null) rowsBox.addView(infoRow(getString(R.string.info_res), res))
        val dur = when {
            item.video != null -> item.video.duration
            item.animation != null -> item.animation.duration
            item.audio != null -> item.audio.duration
            item.voice != null -> item.voice.duration
            else -> 0
        }
        if (dur > 0) rowsBox.addView(infoRow(getString(R.string.info_dur), Media.formatDuration(dur)))
        rowsBox.addView(infoRow(getString(R.string.info_date), Media.formatDate(item.date)))

        // quick open-with shortcut at the bottom
        val openRow = layoutInflater.inflate(R.layout.item_action_row, null)
        openRow.findViewById<ImageView>(R.id.rowIcon).apply {
            setImageResource(R.drawable.ic_open_with)
            setColorFilter(ContextCompat.getColor(this@ViewerActivity, R.color.primary))
        }
        openRow.findViewById<TextView>(R.id.rowTitle).text = getString(R.string.ctx_open_with)
        openRow.setOnClickListener {
            sheet.dismiss()
            openWithCurrent()
        }
        rowsBox.addView(openRow)
    }

    // ------------------------------------------------------------------
    // adapter
    // ------------------------------------------------------------------

    inner class ViewerAdapter : RecyclerView.Adapter<ViewerAdapter.VH>() {

        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val image: ZoomableImageView = v.findViewById(R.id.fullImage)
            val videoView: VideoView = v.findViewById(R.id.videoView)
            val videoControls: View = v.findViewById(R.id.videoControls)
            val videoSeek: SeekBar = v.findViewById(R.id.videoSeek)
            val btnRewind: ImageButton = v.findViewById(R.id.btnRewind)
            val btnPlayPause: ImageButton = v.findViewById(R.id.btnPlayPause)
            val btnForward: ImageButton = v.findViewById(R.id.btnForward)
            val btnMute: ImageButton = v.findViewById(R.id.btnMute)
            val btnSpeed: TextView = v.findViewById(R.id.btnSpeed)
            val btnVideoOpenWith: ImageButton = v.findViewById(R.id.btnVideoOpenWith)
            val timeText: TextView = v.findViewById(R.id.timeText)
            val audioCard: View = v.findViewById(R.id.audioCard)
            val audioTitle: TextView = v.findViewById(R.id.audioTitle)
            val audioSub: TextView = v.findViewById(R.id.audioSub)
            val audioSeek: SeekBar = v.findViewById(R.id.audioSeek)
            val audioPlayPause: ImageButton = v.findViewById(R.id.audioPlayPause)
            val audioTime: TextView = v.findViewById(R.id.audioTime)
            val docCard: View = v.findViewById(R.id.docCard)
            val docIcon: ImageView = v.findViewById(R.id.docIcon)
            val docTitle: TextView = v.findViewById(R.id.docTitle)
            val docInfo: TextView = v.findViewById(R.id.docInfo)
            val docOpenBtn: Button = v.findViewById(R.id.docOpenBtn)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(layoutInflater.inflate(R.layout.item_viewer, parent, false))

        override fun getItemCount() = items.size

        override fun onViewDetachedFromWindow(holder: VH) {
            super.onViewDetachedFromWindow(holder)
            holder.videoView.stopPlayback()
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            val path = fullPaths[item.messageId]

            holder.videoView.visibility = View.GONE
            holder.videoControls.visibility = View.GONE
            holder.audioCard.visibility = View.GONE
            holder.docCard.visibility = View.GONE
            holder.image.visibility = View.GONE

            // tap the page to toggle chrome (top bar / controls)
            holder.itemView.setOnClickListener { v ->
                if (v.id != R.id.videoView) {
                    topBar.visibility =
                        if (topBar.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                }
            }

            when {
                item.isPhoto -> {
                    holder.image.resetZoom()
                    if (path != null) {
                        holder.image.visibility = View.VISIBLE
                        Glide.with(this@ViewerActivity).load(File(path)).fitCenter()
                            .into(holder.image)
                    } else {
                        holder.image.visibility = View.VISIBLE
                        holder.image.setImageResource(R.color.viewerPlaceholder)
                        downloadFull(item)
                    }
                }
                item.isVideo && path != null -> {
                    holder.videoView.visibility = View.VISIBLE
                    holder.videoControls.visibility = View.VISIBLE
                    currentVideoHolder = holder
                    holder.videoView.setVideoPath(path)
                    holder.videoView.setOnPreparedListener { mp ->
                        mp.isLooping = false
                        mp.setAudioStreamType(AudioManager.STREAM_MUSIC)
                        currentVideo = mp
                        currentVideoW = mp.videoWidth
                        currentVideoH = mp.videoHeight
                        // Smart default: landscape-ratio video plays FILL,
                        // portrait video plays FIT — until the user picks a mode.
                        if (!videoModeChosen) videoFill = mp.videoWidth > mp.videoHeight
                        applyAudioPrefs(mp)
                        holder.videoView.start()
                        applyVideoScale(holder)
                        updateVideoUi(holder, item)
                    }
                    holder.videoView.setOnErrorListener { _, _, _ ->
                        Toast.makeText(this@ViewerActivity, R.string.error_play, Toast.LENGTH_SHORT).show()
                        true
                    }
                    holder.videoView.setOnCompletionListener {
                        holder.btnPlayPause.setImageResource(R.drawable.ic_play)
                    }
                    holder.btnPlayPause.setOnClickListener {
                        if (holder.videoView.isPlaying) {
                            holder.videoView.pause()
                            holder.btnPlayPause.setImageResource(R.drawable.ic_play)
                        } else {
                            holder.videoView.start()
                            holder.btnPlayPause.setImageResource(R.drawable.ic_pause)
                        }
                    }
                    holder.btnVideoOpenWith.setOnClickListener { openWithCurrent() }
                    holder.btnSpeed.text = speedLabel(videoSpeed)
                    holder.btnRewind.setOnClickListener {
                        val v = holder.videoView
                        v.seekTo((v.currentPosition - 10000).coerceAtLeast(0))
                    }
                    holder.btnForward.setOnClickListener {
                        val v = holder.videoView
                        val d = v.duration
                        if (d > 0) v.seekTo((v.currentPosition + 10000).coerceAtMost(d - 100))
                    }
                    holder.btnMute.setOnClickListener {
                        videoMuted = !videoMuted
                        holder.btnMute.setImageResource(
                            if (videoMuted) R.drawable.ic_volume_off else R.drawable.ic_volume)
                        currentVideo?.let { mp ->
                            val vol = if (videoMuted) 0f else 1f
                            mp.setVolume(vol, vol)
                        }
                    }
                    holder.btnSpeed.setOnClickListener {
                        videoSpeed = nextSpeed(videoSpeed)
                        holder.btnSpeed.text = speedLabel(videoSpeed)
                        currentVideo?.let { mp ->
                            try { mp.playbackParams = mp.playbackParams.setSpeed(videoSpeed) } catch (_: Exception) {}
                        }
                    }
                    holder.videoSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                            if (fromUser && holder.videoView.duration > 0) {
                                holder.videoView.seekTo(p * holder.videoView.duration / 100)
                            }
                        }
                        override fun onStartTrackingTouch(sb: SeekBar?) {}
                        override fun onStopTrackingTouch(sb: SeekBar?) {}
                    })
                }
                item.isAudio && path != null -> {
                    holder.audioCard.visibility = View.VISIBLE
                    holder.audioTitle.text = item.audio?.title ?: item.fileName()
                    holder.audioSub.text = Media.formatDuration(
                        item.audio?.duration ?: item.voice?.duration ?: 0
                    ) + " • " + Media.formatBytes(item.sizeBytes())
                    setupAudio(holder, item, path)
                }
                item.isDocument && path != null -> {
                    holder.docCard.visibility = View.VISIBLE
                    holder.docIcon.setImageResource(FileTypeIcons.iconFor(item.fileName()))
                    holder.docIcon.setColorFilter(FileTypeIcons.tintFor(this@ViewerActivity, item.fileName()))
                    holder.docIcon.background = FileTypeIcons.iconBackground(this@ViewerActivity, item.fileName())
                    holder.docTitle.text = item.fileName()
                    holder.docInfo.text = Media.formatBytes(item.sizeBytes())
                    holder.docOpenBtn.setOnClickListener { openWithCurrent() }
                }
                else -> {
                    // still downloading
                    holder.image.visibility = View.VISIBLE
                    holder.image.setImageResource(R.color.viewerPlaceholder)
                    downloadFull(item)
                }
            }
        }

        private fun updateVideoUi(holder: VH, item: Media.Item) {
            uiHandler.postDelayed(object : Runnable {
                override fun run() {
                    if (holder.videoView.visibility != View.VISIBLE) return
                    val dur = holder.videoView.duration
                    val pos = holder.videoView.currentPosition
                    if (dur > 0) holder.videoSeek.progress = pos * 100 / dur
                    holder.timeText.text = Media.formatDuration(pos / 1000) + " / " + Media.formatDuration(dur / 1000)
                    uiHandler.postDelayed(this, 500)
                }
            }, 500)
        }

        private fun speedLabel(s: Float): String = when (s) {
            1.5f -> "1.5x"
            2f -> "2x"
            0.5f -> "0.5x"
            else -> "1x"
        }

        private fun nextSpeed(s: Float): Float = when (s) {
            1f -> 1.5f
            1.5f -> 2f
            2f -> 0.5f
            else -> 1f
        }

        private fun applyAudioPrefs(mp: MediaPlayer) {
            val vol = if (videoMuted) 0f else 1f
            mp.setVolume(vol, vol)
            if (videoSpeed != 1f) {
                try { mp.playbackParams = mp.playbackParams.setSpeed(videoSpeed) } catch (_: Exception) {}
            }
        }

        private fun setupAudio(holder: VH, item: Media.Item, path: String) {
            try {
                mediaPlayer?.release()
                mediaPlayer = MediaPlayer().apply {
                    setDataSource(path)
                    setOnPreparedListener {
                        start()
                        holder.audioPlayPause.setImageResource(R.drawable.ic_pause)
                    }
                    prepareAsync()
                }
                holder.audioPlayPause.setOnClickListener {
                    val mp = mediaPlayer ?: return@setOnClickListener
                    if (mp.isPlaying) {
                        mp.pause(); holder.audioPlayPause.setImageResource(R.drawable.ic_play)
                    } else {
                        mp.start(); holder.audioPlayPause.setImageResource(R.drawable.ic_pause)
                    }
                }
                uiHandler.postDelayed(object : Runnable {
                    override fun run() {
                        val mp = mediaPlayer ?: return
                        if (mp.isPlaying && mp.duration > 0) {
                            holder.audioSeek.progress = mp.currentPosition * 100 / mp.duration
                            holder.audioTime.text = Media.formatDuration(mp.currentPosition / 1000)
                        }
                        uiHandler.postDelayed(this, 500)
                    }
                }, 500)
                holder.audioSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                        if (fromUser) mediaPlayer?.seekTo((mediaPlayer?.duration ?: 0) * p / 100)
                    }
                    override fun onStartTrackingTouch(sb: SeekBar?) {}
                    override fun onStopTrackingTouch(sb: SeekBar?) {}
                })
            } catch (_: Exception) {
                holder.audioSub.text = getString(R.string.err_td)
            }
        }
    }
}
