package com.md.clouddrive

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat

/**
 * Dedicated premium Auto-Sync manager (moved out of crowded Settings).
 */
class SyncHubActivity : AppCompatActivity() {

    companion object {
        fun open(ctx: android.content.Context) {
            ctx.startActivity(Intent(ctx, SyncHubActivity::class.java))
        }
    }

    private lateinit var folderList: LinearLayout
    private lateinit var emptyTv: TextView
    private lateinit var statusTv: TextView
    private lateinit var masterSw: SwitchCompat

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        setContentView(R.layout.activity_sync_hub)
        window.statusBarColor = Color.parseColor("#070B12")
        window.navigationBarColor = Color.parseColor("#070B12")
        window.decorView.post { UiPolish.polishTree(window.decorView) }

        folderList = findViewById(R.id.syncHubFolderList)
        emptyTv = findViewById(R.id.syncHubEmpty)
        statusTv = findViewById(R.id.syncHubStatus)
        masterSw = findViewById(R.id.syncHubMaster)

        findViewById<ImageButton>(R.id.syncHubBack).setOnClickListener { finish() }

        masterSw.isChecked = Prefs.syncOn(this)
        masterSw.setOnCheckedChangeListener { _, isChecked ->
            Prefs.setSyncOn(this, isChecked)
            if (isChecked) SyncEngine.schedule(this)
            else {
                val wm = androidx.work.WorkManager.getInstance(this)
                wm.cancelUniqueWork(SyncEngine.WORK_TAG)
                wm.cancelUniqueWork(SyncEngine.WORK_TAG_INSTANT)
                PremiumToast.make(this, R.string.sync_stopped, Toast.LENGTH_SHORT).show()
            }
            refreshStatus()
        }

        findViewById<View>(R.id.syncHubNowBtn).setOnClickListener {
            if (SyncEngine.folders(this).isEmpty()) {
                PremiumToast.make(this, R.string.no_sync_folders, Toast.LENGTH_SHORT).show()
            } else {
                SyncEngine.syncNow(this, forceAll = true)
                PremiumToast.make(this, R.string.sync_started, Toast.LENGTH_SHORT).show()
                UploadActivity.openMonitor(this)
            }
        }

        findViewById<View>(R.id.syncHubAddBtn).setOnClickListener {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
            @Suppress("DEPRECATION")
            startActivityForResult(intent, 4001)
        }

        rebuildList()
        refreshStatus()
    }

    override fun onResume() {
        super.onResume()
        rebuildList()
        refreshStatus()
    }

    private fun refreshStatus() {
        val n = SyncEngine.folders(this).size
        val on = Prefs.syncOn(this)
        statusTv.text = when {
            !on -> "Paused · $n folder${if (n == 1) "" else "s"} saved"
            n == 0 -> "On · add a folder to start"
            else -> "On · watching $n folder${if (n == 1) "" else "s"}"
        }
        masterSw.isChecked = on
    }

    private fun rebuildList() {
        folderList.removeAllViews()
        val folders = SyncEngine.folders(this)
        emptyTv.visibility = if (folders.isEmpty()) View.VISIBLE else View.GONE
        if (folders.isEmpty()) return

        val inflater = LayoutInflater.from(this)
        for (f in folders) {
            val v = inflater.inflate(R.layout.item_sync_folder, folderList, false)
            v.findViewById<TextView>(R.id.syncLabel).text = f.label
            val dest = if (f.destChatId == 0L) getString(R.string.saved_messages)
            else Prefs.folders(this).firstOrNull { it.chatId == f.destChatId }?.title ?: "—"
            val destView = v.findViewById<TextView>(R.id.syncDest)
            fun updateDestText(on: Boolean) {
                val state = if (on) getString(R.string.auto_upload_on) else getString(R.string.auto_upload_paused)
                destView.text = "$state  ·  " + getString(R.string.sync_to_fmt, dest, f.lastCount)
                destView.setTextColor(if (on) 0xFF7CC4FA.toInt() else 0xFF94A3B8.toInt())
            }
            updateDestText(f.autoUpload)
            val autoSw = v.findViewById<SwitchCompat>(R.id.syncAutoSwitch)
            autoSw.isChecked = f.autoUpload
            autoSw.setOnCheckedChangeListener { _, isChecked ->
                SyncEngine.setFolderAutoUpload(this, f.treeUri, isChecked)
                updateDestText(isChecked)
                if (isChecked) {
                    Prefs.setSyncOn(this, true)
                    masterSw.isChecked = true
                }
                refreshStatus()
            }
            val typeView = v.findViewById<TextView>(R.id.syncTypeBreakdown)
            val progView = v.findViewById<TextView>(R.id.syncProgressLine)
            val progBar = v.findViewById<ProgressBar>(R.id.syncProgressBar)
            Thread {
                val st = try { SyncEngine.computeFolderStats(this, f) } catch (_: Exception) { null }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (st == null) {
                        typeView.text = "—"
                        progView.text = ""
                        return@runOnUiThread
                    }
                    typeView.text =
                        "📷 ${st.photoCount}  ·  🎬 ${st.videoCount}  ·  📄 ${st.docCount}  ·  🎵 ${st.audioCount}  ·  ${st.totalFiles} files"
                    progView.text = "Synced ${st.syncedFiles} / ${st.totalFiles}  ·  ${st.remainingFiles} left"
                    progBar.progress = st.percent.coerceIn(0, 100)
                }
            }.start()
            v.findViewById<ImageButton>(R.id.syncRemove).setOnClickListener {
                PremiumSheet.showConfirm(
                    this,
                    "Remove sync folder?",
                    f.label,
                    iconEmoji = "🗑️",
                    positiveText = getString(R.string.delete),
                    isDanger = true
                ) {
                    SyncEngine.removeFolder(this, f.treeUri)
                    rebuildList()
                    refreshStatus()
                }
            }
            v.setOnClickListener { /* reserved for detail */ }
            folderList.addView(v)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 4001 && resultCode == RESULT_OK) {
            val tree = data?.data ?: return
            try {
                contentResolver.takePersistableUriPermission(
                    tree,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            } catch (_: Exception) {}
            // Destination picker — same pattern as Settings
            val folders = Prefs.folders(this)
            val names = mutableListOf(getString(R.string.saved_messages))
            val ids = mutableListOf(0L)
            folders.forEach {
                names.add(it.title)
                ids.add(it.chatId)
            }
            PremiumSheet.showOptions(
                this,
                getString(R.string.choose_destination),
                "Where should new files upload?",
                "📁",
                names.map { PremiumSheet.OptionItem(it, null, "📂") }
            ) { which ->
                SyncFolderSetup.addFolderWithChoice(this, tree, ids[which], names[which])
                rebuildList()
                refreshStatus()
            }
        }
    }
}
