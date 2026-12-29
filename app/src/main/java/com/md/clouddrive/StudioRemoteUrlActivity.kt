package com.md.clouddrive

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.StatFs
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Dedicated Full-Screen Remote URL → Cloud Downloader & Uploader (v32.1):
 * - Paste direct file URLs (PDF, MP4, ZIP, APK, JPG up to 2 GB) + optional custom filename
 * - Live streaming download progress bar, MB/s speed, downloaded/total MB, and Cancel
 * - Hands directly to CloudFolderPicker -> UploadQueue
 * - Persistent Transfer History with Retry, Copy URL, and Clear Log
 */
class StudioRemoteUrlActivity : AppCompatActivity() {

    companion object {
        private const val MAX_TELEGRAM_BYTES = 1_990_000_000L
        private const val PREF_NAME = "telecloud_remote_url_hist"
        private const val KEY_HIST = "items_json"

        fun open(ctx: Context) {
            ctx.startActivity(Intent(ctx, StudioRemoteUrlActivity::class.java))
        }
    }

    data class HistoryItem(
        val id: Long,
        val url: String,
        val fileName: String,
        val sizeBytes: Long,
        val status: String, // "Uploaded", "Failed", "Cancelled"
        val note: String,
        val timestampMs: Long
    )

    private lateinit var urlInput: EditText
    private lateinit var nameInput: EditText
    private lateinit var fetchBtn: TextView
    private lateinit var progressCard: View
    private lateinit var progressTitle: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var progressMeta: TextView
    private lateinit var cancelBtn: TextView
    private lateinit var historyList: RecyclerView
    private lateinit var emptyText: TextView

    private val history = mutableListOf<HistoryItem>()
    private lateinit var histAdapter: HistoryAdapter
    private var activeCancel: AtomicBoolean? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_studio_remote_url)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT

        val root = findViewById<View>(R.id.remoteRoot)
        val toolbar = findViewById<View>(R.id.remoteToolbar)
        historyList = findViewById(R.id.remoteHistoryList)
        emptyText = findViewById(R.id.remoteEmptyText)
        urlInput = findViewById(R.id.remoteUrlInput)
        nameInput = findViewById(R.id.remoteNameInput)
        fetchBtn = findViewById(R.id.remoteFetchBtn)
        progressCard = findViewById(R.id.remoteProgressCard)
        progressTitle = findViewById(R.id.remoteProgressTitle)
        progressBar = findViewById(R.id.remoteProgressBar)
        progressMeta = findViewById(R.id.remoteProgressMeta)
        cancelBtn = findViewById(R.id.remoteCancelBtn)

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            toolbar.setPadding(dp(6) + bars.left, dp(8) + bars.top, dp(14) + bars.right, dp(8))
            historyList.setPadding(dp(14) + bars.left, 0, dp(14) + bars.right, dp(24) + bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(root)

        findViewById<View>(R.id.remoteBack).setOnClickListener { finish() }

        findViewById<View>(R.id.remotePasteBtn).setOnClickListener {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val clip = cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()?.trim()
            if (!clip.isNullOrBlank()) {
                urlInput.setText(clip)
                urlInput.setSelection(clip.length)
                PremiumToast.make(this, "Pasted URL from clipboard", Toast.LENGTH_SHORT).show()
            } else {
                PremiumToast.make(this, "Clipboard is empty", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<View>(R.id.remoteClearHist).setOnClickListener {
            history.clear()
            saveHistory()
            refreshHistoryUi()
            PremiumToast.make(this, "Transfer history cleared", Toast.LENGTH_SHORT).show()
        }

        cancelBtn.setOnClickListener {
            activeCancel?.set(true)
            progressMeta.text = "Cancelling..."
        }

        fetchBtn.setOnClickListener {
            val urlStr = urlInput.text?.toString()?.trim().orEmpty()
            val customName = nameInput.text?.toString()?.trim().orEmpty()
            startFetch(urlStr, customName)
        }

        histAdapter = HistoryAdapter()
        historyList.layoutManager = LinearLayoutManager(this)
        historyList.adapter = histAdapter

        loadHistory()
        refreshHistoryUi()
    }

    override fun onDestroy() {
        activeCancel?.set(true)
        super.onDestroy()
    }

    private fun startFetch(urlStr: String, customName: String) {
        if (!urlStr.startsWith("http://", ignoreCase = true) && !urlStr.startsWith("https://", ignoreCase = true)) {
            PremiumToast.make(this, "Enter a valid http:// or https:// URL", Toast.LENGTH_SHORT).show()
            return
        }
        if (activeCancel != null) {
            PremiumToast.make(this, "A download is already in progress", Toast.LENGTH_SHORT).show()
            return
        }

        val cancelled = AtomicBoolean(false)
        activeCancel = cancelled
        progressCard.visibility = View.VISIBLE
        progressTitle.text = "Connecting..."
        progressBar.isIndeterminate = true
        progressMeta.text = urlStr
        fetchBtn.isEnabled = false
        fetchBtn.alpha = 0.55f

        Thread {
            var conn: HttpURLConnection? = null
            var outFile: File? = null
            var resolvedName = customName.ifBlank { "remote_file" }
            var totalDownloaded = 0L
            try {
                var currentUrl = urlStr
                var hops = 0
                while (hops < 6) {
                    if (cancelled.get()) break
                    val c = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                        instanceFollowRedirects = false
                        connectTimeout = 15_000
                        readTimeout = 30_000
                        setRequestProperty("User-Agent", "Mozilla/5.0 (Android; TeleCloud/32.1)")
                        connect()
                    }
                    val code = c.responseCode
                    if (code in 300..399) {
                        val loc = c.getHeaderField("Location")
                        c.disconnect()
                        if (loc.isNullOrBlank()) throw IllegalStateException("Redirect missing Location")
                        currentUrl = URL(URL(currentUrl), loc).toString()
                        hops++
                    } else {
                        conn = c
                        break
                    }
                }
                val activeConn = conn ?: throw IllegalStateException("Too many redirects")
                val code = activeConn.responseCode
                if (code !in 200..299) throw IllegalStateException("HTTP $code ${activeConn.responseMessage ?: ""}")

                val totalLen = activeConn.contentLengthLong
                if (totalLen > MAX_TELEGRAM_BYTES) {
                    throw IllegalStateException("File exceeds Telegram 2 GB limit (${formatBytes(totalLen)})")
                }

                val stageDir = File(cacheDir, "url_staging").apply { mkdirs() }
                val freeBytes = try { StatFs(stageDir.absolutePath).availableBytes } catch (_: Exception) { Long.MAX_VALUE }
                if (totalLen > 0 && totalLen + 64L * 1024L * 1024L > freeBytes) {
                    throw IllegalStateException("Not enough free cache space (${formatBytes(freeBytes)} free)")
                }

                resolvedName = sanitizeName(
                    customName.ifBlank { extractFileName(currentUrl, activeConn.getHeaderField("Content-Disposition"), activeConn.contentType) }
                )
                outFile = File(stageDir, "${System.currentTimeMillis()}_$resolvedName")

                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    progressTitle.text = resolvedName
                    progressBar.isIndeterminate = totalLen <= 0L
                    if (totalLen > 0L) progressBar.progress = 0
                }

                val startNs = System.nanoTime()
                var lastUiMs = 0L
                val buf = ByteArray(64 * 1024)
                activeConn.inputStream.use { inp ->
                    FileOutputStream(outFile).use { fos ->
                        while (!cancelled.get()) {
                            val n = inp.read(buf)
                            if (n <= 0) break
                            fos.write(buf, 0, n)
                            totalDownloaded += n
                            if (totalDownloaded > MAX_TELEGRAM_BYTES) {
                                throw IllegalStateException("Stream exceeded 2 GB Telegram limit")
                            }
                            val now = System.currentTimeMillis()
                            if (now - lastUiMs >= 160L) {
                                lastUiMs = now
                                val elapsedSec = ((System.nanoTime() - startNs) / 1_000_000_000.0).coerceAtLeast(0.1)
                                val bps = totalDownloaded / elapsedSec
                                val pct = if (totalLen > 0L) ((totalDownloaded * 100L) / totalLen).toInt().coerceIn(0, 100) else -1
                                runOnUiThread {
                                    if (isFinishing || isDestroyed) return@runOnUiThread
                                    if (pct >= 0) {
                                        progressBar.isIndeterminate = false
                                        progressBar.progress = pct
                                        progressMeta.text = "$pct% · ${formatBytes(totalDownloaded)} / ${formatBytes(totalLen)} · ${formatBytes(bps.toLong())}/s"
                                    } else {
                                        progressMeta.text = "${formatBytes(totalDownloaded)} downloaded · ${formatBytes(bps.toLong())}/s"
                                    }
                                }
                            }
                        }
                    }
                }

                if (cancelled.get()) {
                    try { outFile.delete() } catch (_: Exception) {}
                    addHistory(HistoryItem(System.currentTimeMillis(), urlStr, resolvedName, totalDownloaded, "Cancelled", "Stopped by user", System.currentTimeMillis()))
                    runOnUiThread { finishTransferUi("Download cancelled") }
                } else {
                    val readyFile = outFile
                    addHistory(HistoryItem(System.currentTimeMillis(), urlStr, resolvedName, readyFile.length(), "Ready", "Downloaded · choose Cloud folder", System.currentTimeMillis()))
                    runOnUiThread {
                        finishTransferUi(null)
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        urlInput.setText("")
                        nameInput.setText("")
                        CloudFolderPicker.show(this, listOf(readyFile)) { folderName, _ ->
                            updateLastHistoryStatus(urlStr, "Uploaded", "Queued to $folderName")
                            PremiumToast.make(this, "Queued $resolvedName → $folderName", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            } catch (e: Exception) {
                try { outFile?.delete() } catch (_: Exception) {}
                val errMsg = e.message ?: "Download failed"
                addHistory(HistoryItem(System.currentTimeMillis(), urlStr, resolvedName, totalDownloaded, "Failed", errMsg, System.currentTimeMillis()))
                runOnUiThread { finishTransferUi("Failed: $errMsg") }
            } finally {
                try { conn?.disconnect() } catch (_: Exception) {}
            }
        }.start()
    }

    private fun finishTransferUi(toastMsg: String?) {
        activeCancel = null
        if (isFinishing || isDestroyed) return
        progressCard.visibility = View.GONE
        fetchBtn.isEnabled = true
        fetchBtn.alpha = 1f
        refreshHistoryUi()
        if (!toastMsg.isNullOrBlank()) {
            PremiumToast.make(this, toastMsg, Toast.LENGTH_LONG).show()
        }
    }

    private fun extractFileName(urlStr: String, cd: String?, contentType: String?): String {
        if (!cd.isNullOrBlank()) {
            val mUtf = Regex("filename\\*=UTF-8''([^;\\s]+)", RegexOption.IGNORE_CASE).find(cd)
            if (mUtf != null) {
                try { return URLDecoder.decode(mUtf.groupValues[1], "UTF-8") } catch (_: Exception) {}
            }
            val mPlain = Regex("filename=\"?([^\";\\r\\n]+)\"?", RegexOption.IGNORE_CASE).find(cd)
            if (mPlain != null) return mPlain.groupValues[1].trim()
        }
        val path = try { URL(urlStr).path } catch (_: Exception) { "" }
        val seg = path.substringAfterLast('/').trim()
        if (seg.isNotBlank() && seg.contains('.')) {
            return try { URLDecoder.decode(seg, "UTF-8") } catch (_: Exception) { seg }
        }
        val ext = when {
            contentType?.contains("pdf", true) == true -> "pdf"
            contentType?.contains("mp4", true) == true -> "mp4"
            contentType?.contains("jpeg", true) == true || contentType?.contains("jpg", true) == true -> "jpg"
            contentType?.contains("png", true) == true -> "png"
            contentType?.contains("zip", true) == true -> "zip"
            else -> "bin"
        }
        return "remote_${System.currentTimeMillis() / 1000}.$ext"
    }

    private fun sanitizeName(raw: String): String =
        raw.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifBlank { "remote_file.bin" }.take(120)

    private fun addHistory(item: HistoryItem) {
        synchronized(history) {
            history.add(0, item)
            while (history.size > 40) history.removeAt(history.lastIndex)
            saveHistory()
        }
    }

    private fun updateLastHistoryStatus(url: String, status: String, note: String) {
        synchronized(history) {
            val idx = history.indexOfFirst { it.url == url }
            if (idx >= 0) {
                history[idx] = history[idx].copy(status = status, note = note)
                saveHistory()
            }
        }
        refreshHistoryUi()
    }

    private fun loadHistory() {
        history.clear()
        val raw = getSharedPreferences(PREF_NAME, MODE_PRIVATE).getString(KEY_HIST, null) ?: return
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                history.add(
                    HistoryItem(
                        id = o.optLong("id", i.toLong()),
                        url = o.optString("url", ""),
                        fileName = o.optString("name", "file"),
                        sizeBytes = o.optLong("size", 0L),
                        status = o.optString("status", "Ready"),
                        note = o.optString("note", ""),
                        timestampMs = o.optLong("ts", 0L)
                    )
                )
            }
        } catch (_: Exception) {}
    }

    private fun saveHistory() {
        val arr = JSONArray()
        for (it in history) {
            arr.put(JSONObject().apply {
                put("id", it.id)
                put("url", it.url)
                put("name", it.fileName)
                put("size", it.sizeBytes)
                put("status", it.status)
                put("note", it.note)
                put("ts", it.timestampMs)
            })
        }
        getSharedPreferences(PREF_NAME, MODE_PRIVATE).edit().putString(KEY_HIST, arr.toString()).apply()
    }

    private fun refreshHistoryUi() {
        if (history.isEmpty()) {
            historyList.visibility = View.GONE
            emptyText.visibility = View.VISIBLE
        } else {
            historyList.visibility = View.VISIBLE
            emptyText.visibility = View.GONE
            histAdapter.notifyDataSetChanged()
        }
    }

    private fun formatBytes(b: Long): String = when {
        b >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f GB", b / (1024.0 * 1024.0 * 1024.0))
        b >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", b / (1024.0 * 1024.0))
        b >= 1024L -> String.format(Locale.US, "%.1f KB", b / 1024.0)
        else -> "$b B"
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    inner class HistoryAdapter : RecyclerView.Adapter<HistoryAdapter.VH>() {
        private val fmt = SimpleDateFormat("MMM d, HH:mm", Locale.getDefault())

        inner class VH(val card: LinearLayout, val title: TextView, val badge: TextView, val meta: TextView, val btnRetry: TextView, val btnCopy: TextView) : RecyclerView.ViewHolder(card)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val card = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
                setBackgroundResource(R.drawable.bg_surface_card)
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(8)
                }
            }
            val top = LinearLayout(parent.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val title = TextView(parent.context).apply {
                setTextColor(Color.parseColor("#F8FAFC"))
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                maxLines = 1
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val badge = TextView(parent.context).apply {
                textSize = 11f
                setTypeface(null, Typeface.BOLD)
                setPadding(dp(8), dp(3), dp(8), dp(3))
                setBackgroundResource(R.drawable.bg_pill_chip)
            }
            top.addView(title)
            top.addView(badge)

            val meta = TextView(parent.context).apply {
                setTextColor(Color.parseColor("#8FA0B8"))
                textSize = 12f
                maxLines = 2
                setPadding(0, dp(4), 0, dp(8))
            }

            val row = LinearLayout(parent.context).apply { orientation = LinearLayout.HORIZONTAL }
            val btnRetry = TextView(parent.context).apply {
                text = "↻ Fetch Again"
                setTextColor(Color.parseColor("#38BDF8"))
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setPadding(dp(10), dp(6), dp(10), dp(6))
                setBackgroundResource(R.drawable.bg_pill_chip)
            }
            val btnCopy = TextView(parent.context).apply {
                text = "Copy URL"
                setTextColor(Color.parseColor("#CBD5E1"))
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setPadding(dp(10), dp(6), dp(10), dp(6))
                setBackgroundResource(R.drawable.bg_pill_chip)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginStart = dp(8)
                }
            }
            row.addView(btnRetry)
            row.addView(btnCopy)

            card.addView(top)
            card.addView(meta)
            card.addView(row)
            return VH(card, title, badge, meta, btnRetry, btnCopy)
        }

        override fun getItemCount() = history.size

        override fun onBindViewHolder(h: VH, pos: Int) {
            val it = history[pos]
            h.title.text = it.fileName
            h.badge.text = it.status
            h.badge.setTextColor(
                when (it.status) {
                    "Uploaded", "Ready" -> Color.parseColor("#34D399")
                    "Failed" -> Color.parseColor("#FCA5A5")
                    else -> Color.parseColor("#FBBF24")
                }
            )
            val dateStr = if (it.timestampMs > 0) fmt.format(Date(it.timestampMs)) else ""
            val sz = if (it.sizeBytes > 0) formatBytes(it.sizeBytes) + " · " else ""
            h.meta.text = "$sz$dateStr · ${it.note}\n${it.url}"

            h.btnRetry.setOnClickListener { _ ->
                urlInput.setText(it.url)
                nameInput.setText(it.fileName)
                startFetch(it.url, it.fileName)
            }
            h.btnCopy.setOnClickListener { _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("url", it.url))
                PremiumToast.make(this@StudioRemoteUrlActivity, "URL copied", Toast.LENGTH_SHORT).show()
            }
        }
    }
}
