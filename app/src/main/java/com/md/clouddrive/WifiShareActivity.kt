package com.md.clouddrive

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Flagship Wi-Fi & Hotspot File Share Activity (v34.1):
 * - 3 Pro Tabs: Send (detailed staged files with thumbnails + preview), Receive (incoming files with thumbnails + preview + 1-tap Cloud), QR & Guide
 * - Live Transfer Telemetry Card (Direction, Filename, Progress, Speed MB/s, ETA)
 * - Auto LAN IP detection + 1-tap Wi-Fi Panel & Hotspot setup + Auto-Start Server
 */
class WifiShareActivity : AppCompatActivity() {

    private lateinit var netStatus: TextView
    private lateinit var statusPill: TextView
    private lateinit var qrImage: ImageView
    private lateinit var urlText: TextView
    private lateinit var pinText: TextView
    private lateinit var toggleBtn: TextView
    private lateinit var copyBtn: TextView
    private lateinit var shareLinkBtn: TextView
    private lateinit var subtitle: TextView

    private lateinit var tabSend: TextView
    private lateinit var tabReceive: TextView
    private lateinit var tabQr: TextView
    private lateinit var sendPanel: View
    private lateinit var receivePanel: View
    private lateinit var qrPanel: View

    private lateinit var radarTitleTv: TextView
    private lateinit var peersContainer: android.widget.LinearLayout
    private lateinit var sharedCountTv: TextView
    private lateinit var clearSendBtn: TextView
    private lateinit var sendRecycler: RecyclerView
    private lateinit var sendEmpty: View

    private lateinit var receivedCountTv: TextView
    private lateinit var recvRecycler: RecyclerView
    private lateinit var recvEmpty: View

    private lateinit var transferCard: View
    private lateinit var transferTitle: TextView
    private lateinit var transferPct: TextView
    private lateinit var transferBar: ProgressBar
    private lateinit var transferSpeed: TextView
    private lateinit var transferEta: TextView

    private var activeTab = 0 // 0=Send, 1=Receive, 2=QR
    private val receivedFiles = mutableListOf<File>()

    private val pickShareFiles = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNullOrEmpty()) return@registerForActivityResult
        Thread {
            val dir = File(cacheDir, "wifi_share_out").apply { mkdirs() }
            var added = 0
            for (u in uris) {
                try {
                    var name = "file_${System.currentTimeMillis()}"
                    contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                        if (c.moveToFirst()) name = c.getString(0) ?: name
                    }
                    val safe = name.replace(Regex("[/\\\\:*?\"<>|]"), "_")
                    val dst = File(dir, safe)
                    contentResolver.openInputStream(u)?.use { inp ->
                        dst.outputStream().use { out -> inp.copyTo(out) }
                    }
                    if (dst.exists() && dst.length() > 0L) {
                        WifiShareServer.addSharedFile(dst)
                        added++
                    }
                } catch (_: Exception) {}
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                refreshSendList()
                if (added > 0) {
                    PremiumToast.make(this, "Added $added file(s) to Wi-Fi Share", Toast.LENGTH_SHORT).show()
                    if (!WifiShareServer.isRunning() && WifiShareServer.hasLanConnection()) {
                        WifiShareServer.start(LocalFileScanner.primaryRoot())
                        renderState()
                    }
                }
            }
        }.start()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        setContentView(R.layout.activity_wifi_share)
        window.statusBarColor = Color.parseColor("#0B111A")
        window.navigationBarColor = Color.parseColor("#0B111A")

        netStatus = findViewById(R.id.wsNetStatus)
        statusPill = findViewById(R.id.wsStatusPill)
        qrImage = findViewById(R.id.wsQrImage)
        urlText = findViewById(R.id.wsUrlText)
        pinText = findViewById(R.id.wsPinText)
        toggleBtn = findViewById(R.id.wsToggleBtn)
        copyBtn = findViewById(R.id.wsCopyBtn)
        shareLinkBtn = findViewById(R.id.wsShareLinkBtn)
        subtitle = findViewById(R.id.wsSubtitle)

        tabSend = findViewById(R.id.wsTabSend)
        tabReceive = findViewById(R.id.wsTabReceive)
        tabQr = findViewById(R.id.wsTabQr)
        sendPanel = findViewById(R.id.wsSendPanel)
        receivePanel = findViewById(R.id.wsReceivePanel)
        qrPanel = findViewById(R.id.wsQrPanel)

        radarTitleTv = findViewById(R.id.wsRadarTitle)
        peersContainer = findViewById(R.id.wsPeersContainer)
        sharedCountTv = findViewById(R.id.wsSharedCount)
        findViewById<View>(R.id.wsManualSendBtn)?.setOnClickListener { promptManualPeerSend() }
        findViewById<View>(R.id.wsScanLanBtn)?.setOnClickListener {
            PremiumToast.make(this, "Scanning local Wi-Fi network…", Toast.LENGTH_SHORT).show()
            LocalSendDiscovery.scanSubnetHttp { found ->
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        renderPeers(LocalSendDiscovery.currentPeers())
                        PremiumToast.make(this, if (found > 0) "Found $found device(s)!" else "Scan finished", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        val quickSaveBtn = findViewById<TextView>(R.id.wsQuickSaveBtn)
        fun updateQuickSaveUi() {
            quickSaveBtn?.text = if (WifiShareServer.quickSaveEnabled) "⚡ Quick Save: ON" else "🛡️ Ask Before Save"
        }
        updateQuickSaveUi()
        quickSaveBtn?.setOnClickListener {
            WifiShareServer.quickSaveEnabled = !WifiShareServer.quickSaveEnabled
            updateQuickSaveUi()
        }
        findViewById<View>(R.id.wsPullSenderBtn)?.setOnClickListener { promptPullFromSender() }
        WifiShareServer.onIncomingOffer = { sender, fileName, count, sz, decide ->
            runOnUiThread {
                if (isFinishing || isDestroyed) {
                    decide(false)
                } else {
                    val decided = java.util.concurrent.atomic.AtomicBoolean(false)
                    fun reply(ok: Boolean) {
                        if (decided.compareAndSet(false, true)) decide(ok)
                    }
                    androidx.appcompat.app.AlertDialog.Builder(this)
                        .setTitle("📥 Incoming from $sender")
                        .setMessage("Receive $count file(s): $fileName (${Media.formatBytes(sz)})?")
                        .setPositiveButton("Accept") { _, _ -> reply(true) }
                        .setNegativeButton("Decline") { _, _ -> reply(false) }
                        .setOnCancelListener { reply(false) }
                        .show()
                }
            }
        }
        clearSendBtn = findViewById(R.id.wsClearSendBtn)
        sendRecycler = findViewById(R.id.wsSendRecycler)
        sendEmpty = findViewById(R.id.wsSendEmpty)

        receivedCountTv = findViewById(R.id.wsReceivedCount)
        recvRecycler = findViewById(R.id.wsRecvRecycler)
        recvEmpty = findViewById(R.id.wsRecvEmpty)

        transferCard = findViewById(R.id.wsTransferCard)
        transferTitle = findViewById(R.id.wsTransferTitle)
        transferPct = findViewById(R.id.wsTransferPct)
        transferBar = findViewById(R.id.wsTransferBar)
        transferSpeed = findViewById(R.id.wsTransferSpeed)
        transferEta = findViewById(R.id.wsTransferEta)

        sendRecycler.layoutManager = LinearLayoutManager(this)
        recvRecycler.layoutManager = LinearLayoutManager(this)

        findViewById<ImageButton>(R.id.wsBackBtn).setOnClickListener { finish() }

        findViewById<View>(R.id.wsWifiBtn).setOnClickListener {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startActivity(Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY))
                } else {
                    startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
                }
            } catch (_: Exception) {
                try { startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) } catch (_: Exception) {}
            }
        }

        findViewById<View>(R.id.wsHotspotBtn).setOnClickListener {
            try {
                startActivity(Intent(Intent.ACTION_MAIN, null).apply {
                    addCategory(Intent.CATEGORY_LAUNCHER)
                    component = ComponentName("com.android.settings", "com.android.settings.TetherSettings")
                })
            } catch (_: Exception) {
                try {
                    startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS))
                } catch (_: Exception) {
                    PremiumToast.make(this, "Open Settings → Hotspot & Tethering", Toast.LENGTH_SHORT).show()
                }
            }
        }

        tabSend.setOnClickListener { activeTab = 0; renderTabs() }
        tabReceive.setOnClickListener { activeTab = 1; refreshReceivedList(); renderTabs() }
        tabQr.setOnClickListener { activeTab = 2; renderTabs() }

        WifiShareServer.appContext = applicationContext
        WifiShareServer.onTextReceived = { text ->
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("TeleCloud Wi-Fi Text", text))
                    PremiumToast.make(this, "📋 Copied text from browser to clipboard!", Toast.LENGTH_SHORT).show()
                }
            }
        }
        findViewById<View>(R.id.wsPickFilesBtn).setOnClickListener {
            pickShareFiles.launch(arrayOf("*/*"))
        }
        findViewById<View>(R.id.wsPickAppsBtn)?.setOnClickListener {
            AppManagerActivity.open(this, wifiPickMode = true)
        }
        findViewById<View>(R.id.wsSendClipBtn)?.setOnClickListener {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
            PremiumSheet.showInput(
                this,
                "Send Text / Clipboard to Browser",
                "Appears instantly on the Wi-Fi Share web page",
                "Paste text or link…",
                clip,
                "Send"
            ) { txt ->
                WifiShareServer.pushClipboardText(txt)
                PremiumToast.make(this, "Text sent to Wi-Fi portal 📋", Toast.LENGTH_SHORT).show()
            }
        }
        clearSendBtn.setOnClickListener {
            WifiShareServer.clearSharedFiles()
            refreshSendList()
        }
        findViewById<View>(R.id.wsRefreshRecvBtn).setOnClickListener {
            refreshReceivedList()
        }

        toggleBtn.apply {
            UiPolish.attachSpringPress(this, 0.96f)
            setOnClickListener {
                if (WifiShareServer.isRunning()) {
                    WifiShareServer.stop()
                    renderState()
                } else {
                    if (!WifiShareServer.hasLanConnection()) {
                        PremiumToast.make(this@WifiShareActivity, "Turn on Wi-Fi or Hotspot first", Toast.LENGTH_SHORT).show()
                    }
                    val ok = WifiShareServer.start(LocalFileScanner.primaryRoot())
                    if (!ok) {
                        PremiumToast.make(this@WifiShareActivity, "Could not start Wi-Fi server", Toast.LENGTH_SHORT).show()
                    }
                    renderState()
                }
            }
        }

        copyBtn.setOnClickListener {
            if (!WifiShareServer.isRunning()) {
                PremiumToast.make(this, "Start server first", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("TeleCloud Wi-Fi URL", WifiShareServer.currentUrl()))
            PremiumToast.make(this, "Portal link copied!", Toast.LENGTH_SHORT).show()
        }

        shareLinkBtn.setOnClickListener {
            if (!WifiShareServer.isRunning()) {
                PremiumToast.make(this, "Start server first", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val url = WifiShareServer.currentUrl()
            try {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, "Open in browser on same Wi-Fi/Hotspot (no app needed): $url")
                }, "Share Wi-Fi Portal Link"))
            } catch (_: Exception) {}
        }

        WifiShareServer.onRequestServed = { count ->
            runOnUiThread {
                if (!isFinishing && !isDestroyed && WifiShareServer.isRunning()) {
                    subtitle.text = "Active · $count request${if (count == 1) "" else "s"} served"
                }
            }
        }

        WifiShareServer.onFileReceived = { file ->
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    PremiumToast.make(this, "Received ${file.name} via Wi-Fi", Toast.LENGTH_SHORT).show()
                }
            }
        }
        WifiShareServer.onTransferUpdate = { st ->
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    renderTransfer(st)
                    if (!st.active) refreshReceivedList()
                }
            }
        }

        if (!WifiShareServer.isRunning() && WifiShareServer.hasLanConnection()) {
            WifiShareServer.start(LocalFileScanner.primaryRoot())
        }

        LocalSendDiscovery.onPeersUpdated = { list ->
            runOnUiThread {
                if (!isFinishing && !isDestroyed) renderPeers(list)
            }
        }
        LocalSendDiscovery.start(applicationContext)
        renderPeers(LocalSendDiscovery.currentPeers())

        renderTabs()
        refreshSendList()
        refreshReceivedList()
        renderState()
        renderTransfer(WifiShareServer.currentTransfer)
    }

    override fun onResume() {
        super.onResume()
        if (!WifiShareServer.isRunning() && WifiShareServer.hasLanConnection()) {
            WifiShareServer.start(LocalFileScanner.primaryRoot())
        }
        LocalSendDiscovery.start(applicationContext)
        renderState()
        refreshSendList()
        refreshReceivedList()
    }

    override fun onDestroy() {
        super.onDestroy()
        LocalSendDiscovery.onPeersUpdated = null
        WifiShareServer.onIncomingOffer = null
        LocalSendDiscovery.stop()
        WifiShareServer.onRequestServed = null
        WifiShareServer.onTransferUpdate = null
    }

    private fun renderPeers(peers: List<LocalSendDiscovery.Peer>) {
        val dp = resources.displayMetrics.density
        peersContainer.removeAllViews()
        if (peers.isEmpty()) {
            radarTitleTv.text = "📡 Nearby Devices (Open Wi-Fi Share on other phone)"
            peersContainer.addView(TextView(this).apply {
                text = "Searching Wi-Fi / Hotspot… or tap ➕ Send to IP to paste link"
                setTextColor(Color.parseColor("#94A3B8"))
                textSize = 11.5f
            })
            return
        }
        radarTitleTv.text = "📡 ${peers.size} Nearby Device(s) Found — Tap to Send!"
        for (p in peers) {
            val row = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding((10 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt(), (8 * dp).toInt())
                setBackgroundResource(R.drawable.bg_pill_dark)
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (6 * dp).toInt() }
                setOnClickListener { sendStagedFilesToPeer(p) }
            }
            val col = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                layoutParams = android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            col.addView(TextView(this).apply {
                text = "📱 ${p.name}"
                setTextColor(Color.WHITE)
                textSize = 13.5f
                setTypeface(null, android.graphics.Typeface.BOLD)
            })
            col.addView(TextView(this).apply {
                text = "${p.ip}:${p.port}"
                setTextColor(Color.parseColor("#94A3B8"))
                textSize = 11f
            })
            row.addView(col)
            row.addView(TextView(this).apply {
                text = "📤 Send"
                setTextColor(Color.parseColor("#00D4A8"))
                textSize = 12.5f
                setTypeface(null, android.graphics.Typeface.BOLD)
            })
            peersContainer.addView(row)
        }
    }

    private fun promptPullFromSender() {
        PremiumSheet.showInput(
            this,
            "Pull Files from Sender Phone",
            "Paste the Sender phone's Wi-Fi Share URL to download all staged files directly",
            "http://192.168.x.x:8888/?pin=....",
            "",
            "Receive Now"
        ) { raw ->
            val peer = LocalSendDiscovery.parseManualPeer(raw)
            if (peer == null) {
                PremiumToast.make(this, "Invalid Sender URL", Toast.LENGTH_SHORT).show()
            } else {
                PremiumToast.make(this, "Pulling files from ${peer.ip}…", Toast.LENGTH_SHORT).show()
                LocalSendDiscovery.pullStagedFilesFromSender(
                    peer,
                    WifiShareServer.resolveReceiveDir(),
                    onProgress = { st -> runOnUiThread { if (!isFinishing && !isDestroyed) renderTransfer(st) } },
                    onComplete = { cnt, err ->
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            refreshReceivedList()
                            val msg = if (cnt > 0) "✅ Received $cnt file(s)!" else (err ?: "Nothing received")
                            PremiumToast.make(this, msg, Toast.LENGTH_LONG).show()
                        }
                    }
                )
            }
        }
    }

    private fun promptManualPeerSend() {
        val staged = WifiShareServer.sharedFiles.filter { it.exists() }
        if (staged.isEmpty()) {
            PremiumToast.make(this, "Add files or apps first using + Files or 📱 Apps", Toast.LENGTH_SHORT).show()
            return
        }
        PremiumSheet.showInput(
            this,
            "Send Directly to Device",
            "Paste the other phone's Wi-Fi Share URL (e.g. http://192.168.1.5:8888/?pin=1234)",
            "http://192.168.x.x:8888/?pin=....",
            "",
            "Send Now"
        ) { raw ->
            val peer = LocalSendDiscovery.parseManualPeer(raw)
            if (peer == null) {
                PremiumToast.make(this, "Invalid IP or Portal URL", Toast.LENGTH_SHORT).show()
            } else {
                sendStagedFilesToPeer(peer)
            }
        }
    }

    private fun sendStagedFilesToPeer(peer: LocalSendDiscovery.Peer) {
        val staged = WifiShareServer.sharedFiles.filter { it.exists() }
        if (staged.isEmpty()) {
            PremiumToast.make(this, "Select files or apps first (+ Files / 📱 Apps)", Toast.LENGTH_SHORT).show()
            return
        }
        PremiumToast.make(this, "Sending ${staged.size} item(s) to ${peer.name}…", Toast.LENGTH_SHORT).show()
        LocalSendDiscovery.sendFilesToPeer(
            peer,
            staged,
            onProgress = { st ->
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) renderTransfer(st)
                }
            },
            onComplete = { sent, failed, err ->
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    val msg = if (failed == 0) "✅ Sent $sent item(s) to ${peer.name}!"
                    else "Sent $sent, failed $failed${if (!err.isNullOrBlank()) " ($err)" else ""}"
                    PremiumToast.make(this, msg, Toast.LENGTH_LONG).show()
                }
            }
        )
    }

    private fun renderTabs() {
        fun style(tv: TextView, active: Boolean) {
            tv.setBackgroundResource(if (active) R.drawable.bg_pill_button_tonal else R.drawable.bg_pill_dark)
            tv.setTextColor(if (active) getColor(R.color.primary) else getColor(R.color.text_secondary_dark))
        }
        style(tabSend, activeTab == 0)
        style(tabReceive, activeTab == 1)
        style(tabQr, activeTab == 2)
        sendPanel.visibility = if (activeTab == 0) View.VISIBLE else View.GONE
        receivePanel.visibility = if (activeTab == 1) View.VISIBLE else View.GONE
        qrPanel.visibility = if (activeTab == 2) View.VISIBLE else View.GONE
    }

    private fun refreshSendList() {
        val list = WifiShareServer.sharedFiles.filter { it.exists() }
        sharedCountTv.text = "${list.size} file${if (list.size == 1) "" else "s"} ready to send"
        clearSendBtn.visibility = if (list.isNotEmpty()) View.VISIBLE else View.GONE
        sendEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        sendRecycler.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
        sendRecycler.adapter = WifiFileAdapter(list, isReceiveMode = false)
    }

    private fun refreshReceivedList() {
        val ip = WifiShareServer.localIpAddress()
        findViewById<TextView>(R.id.wsRecvIdentityTv)?.text =
            "📡 ${LocalSendDiscovery.deviceDisplayName()} · $ip · PIN ${WifiShareServer.sessionPin}"
        val dir = WifiShareServer.resolveReceiveDir()
        val list = (dir.listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() } ?: emptyList())
        receivedFiles.clear()
        receivedFiles.addAll(list)
        receivedCountTv.text = "Received (${list.size}) · Download/TeleCloud_WiFi"
        recvEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        recvRecycler.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
        recvRecycler.adapter = WifiFileAdapter(list, isReceiveMode = true)
    }

    private fun previewLocalFile(file: File, siblings: List<File>) {
        if (SplitApkInstaller.isInstallableBundle(file.name)) {
            SplitApkInstaller.showInstallSheet(this, file)
            return
        }
        val ext = file.extension.lowercase(Locale.US)
        val cat = LocalFileScanner.classifyExt(ext)
        if (cat == "image" || cat == "video" || cat == "audio") {
            val mediaSiblings = siblings.filter {
                val c = LocalFileScanner.classifyExt(it.extension.lowercase(Locale.US))
                c == "image" || c == "video" || c == "audio"
            }
            val idx = mediaSiblings.indexOfFirst { it.absolutePath == file.absolutePath }.coerceAtLeast(0)
            LocalMediaViewerActivity.open(this, mediaSiblings.map { it.absolutePath }, idx)
        } else if (ext == "pdf") {
            startActivity(Intent(this, PdfViewerActivity::class.java).apply {
                putExtra("path", file.absolutePath)
                putExtra("name", file.name)
            })
        } else {
            startActivity(Intent(this, UniversalFileViewerActivity::class.java).apply {
                putExtra("path", file.absolutePath)
                putExtra("name", file.name)
            })
        }
    }

    private fun renderTransfer(st: WifiShareServer.TransferState) {
        if (!st.active) {
            transferCard.visibility = View.GONE
            return
        }
        transferCard.visibility = View.VISIBLE
        val icon = if (st.direction == "RECEIVING") "📥 Receiving" else "📤 Sending"
        transferTitle.text = "$icon: ${st.fileName}"
        val pct = if (st.totalBytes > 0L) ((st.transferredBytes * 100L) / st.totalBytes).toInt().coerceIn(0, 100) else 0
        transferPct.text = "$pct%"
        transferBar.progress = pct
        transferSpeed.text = "${Media.formatSpeed(st.bytesPerSec.toDouble())} · ${Media.formatBytes(st.transferredBytes)} / ${Media.formatBytes(st.totalBytes)}"
        transferEta.text = Media.formatEta(st.etaSeconds)
    }

    private fun renderState() {
        val ip = WifiShareServer.localIpAddress()
        val hasLan = ip != "127.0.0.1"
        netStatus.text = if (hasLan) "📶 LAN Ready · $ip" else "⚠️ Turn on Wi-Fi or Hotspot"
        netStatus.setTextColor(if (hasLan) Color.parseColor("#22C55E") else Color.parseColor("#F59E0B"))

        if (WifiShareServer.isRunning()) {
            val url = WifiShareServer.currentUrl()
            statusPill.text = "● LIVE"
            statusPill.setTextColor(Color.parseColor("#22C55E"))
            urlText.text = url
            pinText.visibility = View.VISIBLE
            pinText.text = "Session PIN: ${WifiShareServer.sessionPin}"
            toggleBtn.text = "Stop"
            toggleBtn.setBackgroundResource(R.drawable.bg_danger_btn)
            subtitle.text = "Port ${WifiShareServer.port} · ${WifiShareServer.servedCount()} served · Zero-App Portal"

            val qr = makeQrBitmap(url, 480)
            if (qr != null) {
                qrImage.setImageBitmap(qr)
                qrImage.visibility = View.VISIBLE
            }
        } else {
            statusPill.text = "STOPPED"
            statusPill.setTextColor(ContextCompat.getColor(this, R.color.text_secondary_dark))
            urlText.text = "Tap Start to generate Wi-Fi link"
            pinText.visibility = View.GONE
            qrImage.visibility = View.GONE
            toggleBtn.text = "Start"
            toggleBtn.setBackgroundResource(R.drawable.bg_pill_button_primary)
            subtitle.text = "Send, Receive & Preview · Zero-App Browser Portal"
        }
    }

    private fun makeQrBitmap(text: String, size: Int): Bitmap? {
        return try {
            val matrix = MultiFormatWriter().encode(text, BarcodeFormat.QR_CODE, size, size)
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.RGB_565)
            for (x in 0 until size) {
                for (y in 0 until size) {
                    bmp.setPixel(x, y, if (matrix.get(x, y)) Color.BLACK else Color.WHITE)
                }
            }
            bmp
        } catch (_: Exception) {
            null
        }
    }

    inner class WifiFileAdapter(
        private val items: List<File>,
        private val isReceiveMode: Boolean
    ) : RecyclerView.Adapter<WifiFileAdapter.VH>() {

        private val dateFmt = SimpleDateFormat("MMM d, HH:mm", Locale.getDefault())

        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val thumb: ImageView = v.findViewById(R.id.wfThumb)
            val emoji: TextView = v.findViewById(R.id.wfEmoji)
            val name: TextView = v.findViewById(R.id.wfName)
            val meta: TextView = v.findViewById(R.id.wfMeta)
            val previewBtn: TextView = v.findViewById(R.id.wfPreviewBtn)
            val actionBtn: TextView = v.findViewById(R.id.wfActionBtn)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_wifi_file_row, parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(h: VH, pos: Int) {
            val f = items[pos]
            val ext = f.extension.lowercase(Locale.US)
            val cat = LocalFileScanner.classifyExt(ext)
            h.name.text = f.name
            h.meta.text = "${Media.formatBytes(f.length())} · ${ext.uppercase(Locale.US).ifBlank { "FILE" }} · ${dateFmt.format(Date(f.lastModified()))}"

            if (cat == "image" || cat == "video") {
                h.thumb.visibility = View.VISIBLE
                h.emoji.visibility = View.GONE
                Glide.with(this@WifiShareActivity).load(f).centerCrop().into(h.thumb)
            } else {
                h.thumb.visibility = View.GONE
                h.emoji.visibility = View.VISIBLE
                h.emoji.text = when (cat) {
                    "audio" -> "🎵"
                    "pdf" -> "📕"
                    "archive" -> "📦"
                    "apk" -> "🤖"
                    "doc" -> "📄"
                    else -> "📎"
                }
            }

            h.itemView.setOnClickListener { previewLocalFile(f, items) }
            h.previewBtn.setOnClickListener { previewLocalFile(f, items) }

            if (isReceiveMode) {
                h.actionBtn.text = "☁️"
                h.actionBtn.setTextColor(Color.parseColor("#38BDF8"))
                h.actionBtn.setOnClickListener {
                    CloudFolderPicker.show(this@WifiShareActivity, listOf(f)) { _, _ -> }
                }
            } else {
                h.actionBtn.text = "✕"
                h.actionBtn.setTextColor(Color.parseColor("#F87171"))
                h.actionBtn.setOnClickListener {
                    WifiShareServer.sharedFiles.remove(f)
                    refreshSendList()
                }
            }
        }
    }
}
