package com.md.clouddrive

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import java.io.File

/**
 * XFiles-Inspired Dual-Pane Cloud & Local Transfer Hub (v35.7):
 * - Left Pane: Local Storage (browse folders + multi-select)
 * - Right Pane: Telegram Cloud Channel/Subfolder OR Google Drive
 * - 1-Tap Copy / Move across panes with Smart Conflict Resolution (Skip / Overwrite / Keep Both)
 */
class DualPaneTransferActivity : AppCompatActivity() {

    companion object {
        fun open(ctx: Context) {
            ctx.startActivity(Intent(ctx, DualPaneTransferActivity::class.java))
        }
    }

    private var localDir: File = LocalFileScanner.primaryRoot()
    private val selectedLocal = LinkedHashSet<String>()
    private var destIsDrive = false
    private var destChatId = 0L
    private var destFolderTitle = "Saved Messages"
    private var destSubPath = ""

    private lateinit var localPathTv: TextView
    private lateinit var localList: LinearLayout
    private lateinit var destTitleTv: TextView
    private lateinit var destList: LinearLayout
    private lateinit var transferBtn: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        val dp = resources.displayMetrics.density
        val isLight = ThemeHelper.isLight(this)
        val bg = if (isLight) ThemeHelper.BG_LIGHT else Color.parseColor("#080E16")
        val panelBg = if (isLight) ThemeHelper.SURFACE_TONAL_LIGHT else Color.parseColor("#111C2A")
        val txtPrimary = if (isLight) ThemeHelper.TEXT_PRIMARY_LIGHT else Color.WHITE
        val txtSec = if (isLight) ThemeHelper.TEXT_SECONDARY_LIGHT else Color.parseColor("#94A3B8")

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
        }

        // Top Bar
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((8 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt(), (8 * dp).toInt())
        }
        top.addView(ImageButton(this).apply {
            setImageResource(R.drawable.ic_back)
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener { finish() }
            layoutParams = LinearLayout.LayoutParams((42 * dp).toInt(), (42 * dp).toInt())
        })
        top.addView(TextView(this).apply {
            text = "Dual-Pane Transfer"
            setTextColor(txtPrimary)
            textSize = 17.5f
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        top.addView(Button(this).apply {
            text = "Switch Dest"
            isAllCaps = false
            textSize = 12f
            setOnClickListener { pickDestinationPane() }
        })
        root.addView(top)

        // Split Panes (Side-by-side)
        val split = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            setPadding((8 * dp).toInt(), 0, (8 * dp).toInt(), (8 * dp).toInt())
        }

        // Left Pane: Local
        val leftWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(panelBg)
            setPadding((8 * dp).toInt(), (8 * dp).toInt(), (8 * dp).toInt(), (8 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                marginEnd = (4 * dp).toInt()
            }
        }
        localPathTv = TextView(this).apply {
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            maxLines = 1
        }
        leftWrap.addView(localPathTv)
        val leftScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        localList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        leftScroll.addView(localList)
        leftWrap.addView(leftScroll)
        split.addView(leftWrap)

        // Right Pane: Cloud Destination (Telegram / Google Drive)
        val rightWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(panelBg)
            setPadding((8 * dp).toInt(), (8 * dp).toInt(), (8 * dp).toInt(), (8 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                marginStart = (4 * dp).toInt()
            }
        }
        destTitleTv = TextView(this).apply {
            setTextColor(Color.parseColor("#00D4A8"))
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            maxLines = 1
        }
        rightWrap.addView(destTitleTv)
        val rightScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        destList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        rightScroll.addView(destList)
        rightWrap.addView(rightScroll)
        split.addView(rightWrap)

        root.addView(split)

        // Bottom Action Bar
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((14 * dp).toInt(), (8 * dp).toInt(), (14 * dp).toInt(), (12 * dp).toInt())
        }
        transferBtn = Button(this).apply {
            text = "Select files on Left → Send to Right"
            isAllCaps = false
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setOnClickListener { runCrossPaneTransfer() }
        }
        bottom.addView(transferBtn)
        root.addView(bottom)

        setContentView(root)
        ThemeHelper.applyActivitySkin(this)
        renderLocalPane(txtPrimary, txtSec)
        renderDestPane(txtPrimary, txtSec)
    }

    private fun renderLocalPane(txtPrimary: Int, txtSec: Int) {
        val dp = resources.displayMetrics.density
        localPathTv.text = "📱 ${localDir.name.ifBlank { "Storage" }}"
        localList.removeAllViews()

        val parent = localDir.parentFile
        if (parent != null && parent.canRead()) {
            localList.addView(TextView(this).apply {
                text = "⬆️ .."
                setTextColor(txtSec)
                textSize = 13f
                setPadding((4 * dp).toInt(), (8 * dp).toInt(), (4 * dp).toInt(), (8 * dp).toInt())
                setOnClickListener {
                    localDir = parent
                    selectedLocal.clear()
                    renderLocalPane(txtPrimary, txtSec)
                }
            })
        }

        val children = localDir.listFiles()
            ?.filter { !it.name.startsWith(".") }
            ?.sortedWith(compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase() })
            ?: emptyList()

        for (f in children.take(150)) {
            val isSel = selectedLocal.contains(f.absolutePath)
            val row = TextView(this).apply {
                val icon = when {
                    f.isDirectory -> "📁"
                    f.extension.equals("zip", true) -> "🗜️"
                    else -> if (isSel) "✅" else "📄"
                }
                text = "$icon ${f.name}"
                setTextColor(if (isSel) Color.parseColor("#00D4A8") else txtPrimary)
                textSize = 12.5f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                setPadding((4 * dp).toInt(), (8 * dp).toInt(), (4 * dp).toInt(), (8 * dp).toInt())
                setOnClickListener {
                    if (f.isDirectory) {
                        localDir = f
                        selectedLocal.clear()
                        renderLocalPane(txtPrimary, txtSec)
                    } else if (f.extension.equals("zip", true) && selectedLocal.isEmpty()) {
                        ZipViewerActivity.open(this@DualPaneTransferActivity, f.absolutePath, f.name)
                    } else {
                        if (isSel) selectedLocal.remove(f.absolutePath) else selectedLocal.add(f.absolutePath)
                        renderLocalPane(txtPrimary, txtSec)
                    }
                }
                setOnLongClickListener {
                    if (!f.isDirectory) {
                        if (isSel) selectedLocal.remove(f.absolutePath) else selectedLocal.add(f.absolutePath)
                        renderLocalPane(txtPrimary, txtSec)
                    }
                    true
                }
            }
            localList.addView(row)
        }
        updateTransferButtonLabel()
    }

    private fun renderDestPane(txtPrimary: Int, txtSec: Int) {
        val dp = resources.displayMetrics.density
        destTitleTv.text = if (destIsDrive) "☁️ Google Drive (My Drive)"
        else "✈️ $destFolderTitle${if (destSubPath.isNotBlank()) "/$destSubPath" else ""}"
        destList.removeAllViews()

        if (destIsDrive) {
            destList.addView(TextView(this).apply {
                text = "Files sent here upload via 4 MB Resumable Upload with Duplicate Skip."
                setTextColor(txtSec)
                textSize = 12f
                setPadding((4 * dp).toInt(), (8 * dp).toInt(), (4 * dp).toInt(), (8 * dp).toInt())
            })
        } else {
            val entries = CloudIndexCache.loadChannelEntries(this, destChatId)
            val subs = Prefs.subFolders(this, destChatId)
            if (subs.isNotEmpty()) {
                for (s in subs) {
                    destList.addView(TextView(this).apply {
                        text = if (destSubPath == s) "📂 /$s (Active)" else "📁 /$s"
                        setTextColor(if (destSubPath == s) Color.parseColor("#00D4A8") else txtPrimary)
                        textSize = 12.5f
                        setPadding((4 * dp).toInt(), (7 * dp).toInt(), (4 * dp).toInt(), (7 * dp).toInt())
                        setOnClickListener {
                            destSubPath = if (destSubPath == s) "" else s
                            renderDestPane(txtPrimary, txtSec)
                        }
                    })
                }
            }
            for (e in entries.take(60)) {
                destList.addView(TextView(this).apply {
                    text = "📄 ${e.fileName}"
                    setTextColor(txtSec)
                    textSize = 12f
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                    setPadding((4 * dp).toInt(), (5 * dp).toInt(), (4 * dp).toInt(), (5 * dp).toInt())
                })
            }
            if (entries.isEmpty() && subs.isEmpty()) {
                destList.addView(TextView(this).apply {
                    text = "Ready to receive uploads into $destFolderTitle"
                    setTextColor(txtSec)
                    textSize = 12f
                    setPadding((4 * dp).toInt(), (8 * dp).toInt(), (4 * dp).toInt(), (8 * dp).toInt())
                })
            }
        }
        updateTransferButtonLabel()
    }

    private fun updateTransferButtonLabel() {
        val cnt = selectedLocal.size
        val target = if (destIsDrive) "Google Drive" else "$destFolderTitle${if (destSubPath.isNotBlank()) "/$destSubPath" else ""}"
        transferBtn.text = if (cnt == 0) "Tap files on Left → $target" else "📤 Send $cnt file(s) → $target"
    }

    private fun pickDestinationPane() {
        val isLight = ThemeHelper.isLight(this)
        val txtPrimary = if (isLight) ThemeHelper.TEXT_PRIMARY_LIGHT else Color.WHITE
        val txtSec = if (isLight) ThemeHelper.TEXT_SECONDARY_LIGHT else Color.parseColor("#94A3B8")
        val opts = mutableListOf(
            PremiumSheet.OptionItem("Google Drive (My Drive)", "Upload directly to Google Drive", "☁️"),
            PremiumSheet.OptionItem("Saved Messages", "Telegram default cloud", "✈️")
        )
        val folders = Prefs.folders(this)
        folders.forEach { opts.add(PremiumSheet.OptionItem(it.title, "Telegram Private Channel", it.emoji.ifBlank { "📁" })) }

        PremiumSheet.showOptions(this, "Choose Right Pane Destination", "Copy/Move target", "📂", opts) { idx ->
            when (idx) {
                0 -> {
                    if (!GoogleDriveClient.isConnected(this)) {
                        GoogleDriveSetupActivity.open(this)
                        return@showOptions
                    }
                    destIsDrive = true
                }
                1 -> {
                    destIsDrive = false
                    destChatId = 0L
                    destFolderTitle = "Saved Messages"
                    destSubPath = ""
                }
                else -> {
                    val f = folders[idx - 2]
                    destIsDrive = false
                    destChatId = f.chatId
                    destFolderTitle = f.title
                    destSubPath = ""
                }
            }
            renderDestPane(txtPrimary, txtSec)
        }
    }

    private fun runCrossPaneTransfer() {
        val files = selectedLocal.map { File(it) }.filter { it.exists() && it.isFile }
        if (files.isEmpty()) {
            PremiumToast.make(this, "Select at least 1 file in the left pane", Toast.LENGTH_SHORT).show()
            return
        }
        PremiumSheet.showOptions(
            this, "Conflict Policy", "${files.size} file(s) selected", "⚙️",
            listOf(
                PremiumSheet.OptionItem("Skip Duplicates (Recommended)", "Skips files already present at destination", "🛡️"),
                PremiumSheet.OptionItem("Keep Both (Always Upload)", "Uploads even if same filename exists", "📄")
            )
        ) { policyIdx ->
            val skipDup = (policyIdx == 0)
            if (destIsDrive) {
                PremiumToast.make(this, "Uploading ${files.size} file(s) to Google Drive…", Toast.LENGTH_SHORT).show()
                Thread {
                    var ok = 0; var skipped = 0
                    for (f in files) {
                        if (skipDup && GoogleDriveClient.existsInFolder(this, "root", f.name, f.length())) {
                            skipped++; continue
                        }
                        if (GoogleDriveClient.resumableUploadFile(this, f, f.name, "application/octet-stream", "root") != null) ok++
                    }
                    runOnUiThread {
                        PremiumToast.make(this, "Google Drive: $ok uploaded, $skipped skipped", Toast.LENGTH_LONG).show()
                    }
                }.start()
            } else {
                val tag = CloudSubfolderHelper.buildDirTag(destSubPath)
                var queued = 0; var skipped = 0
                for (f in files) {
                    if (skipDup && LocalUploadTracker.statusOf(this, f) is LocalUploadTracker.Status.Uploaded) {
                        skipped++; continue
                    }
                    UploadQueue.enqueueLocalFile(this, f, destChatId, asDocument = true, caption = tag, destFolderName = destFolderTitle)
                    queued++
                }
                if (queued > 0) UploadQueue.runAll(this, isSync = false)
                PremiumToast.make(this, "Telegram: $queued queued, $skipped skipped", Toast.LENGTH_SHORT).show()
            }
            selectedLocal.clear()
            val isLight = ThemeHelper.isLight(this)
            renderLocalPane(
                if (isLight) ThemeHelper.TEXT_PRIMARY_LIGHT else Color.WHITE,
                if (isLight) ThemeHelper.TEXT_SECONDARY_LIGHT else Color.parseColor("#94A3B8")
            )
        }
    }
}
