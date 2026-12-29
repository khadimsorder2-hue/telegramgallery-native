package com.md.clouddrive

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.OpenableColumns
import android.text.InputType
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

/**
 * Dedicated Full-Screen Private PIN Vault (v32.0):
 * - PIN-gated app-private folder inside internal storage (invisible to normal gallery apps)
 * - Clean PIN setup & unlock screen + Change PIN option
 * - Full 3-column media & file grid with Glide thumbnails
 * - Full controls: + Import files/photos, Tap to view, Multi-select Export back to Downloads/TeleCloud,
 *   Share, Upload to Cloud, Delete, and Lock Now.
 */
class StudioVaultActivity : AppCompatActivity() {

    companion object {
        fun open(ctx: Context) {
            ctx.startActivity(Intent(ctx, StudioVaultActivity::class.java))
        }
    }

    private lateinit var rootView: View
    private lateinit var toolbar: View
    private lateinit var titleTv: TextView
    private lateinit var subTv: TextView
    private lateinit var actionPrimary: TextView
    private lateinit var actionSecondary: TextView
    private lateinit var recycler: RecyclerView
    private lateinit var customSlot: FrameLayout
    private lateinit var emptyView: View
    private lateinit var emptyTitle: TextView
    private lateinit var emptySub: TextView
    private lateinit var bottomDock: LinearLayout

    private lateinit var vaultDir: File
    private lateinit var pinFile: File
    private var unlocked = false
    private val vaultFiles = mutableListOf<File>()
    private val selected = LinkedHashSet<String>()

    private val importPicker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNullOrEmpty()) return@registerForActivityResult
        importUris(uris)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_studio_vault)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT

        vaultDir = File(filesDir, "tc_vault").apply { mkdirs() }
        pinFile = File(vaultDir, ".pin")

        rootView = findViewById(R.id.studioRoot)
        toolbar = findViewById(R.id.studioToolbar)
        titleTv = findViewById(R.id.studioTitle)
        subTv = findViewById(R.id.studioSubtitle)
        actionPrimary = findViewById(R.id.studioActionPrimary)
        actionSecondary = findViewById(R.id.studioActionSecondary)
        recycler = findViewById(R.id.studioRecycler)
        customSlot = findViewById(R.id.studioCustomSlot)
        emptyView = findViewById(R.id.studioEmpty)
        emptyTitle = findViewById(R.id.studioEmptyTitle)
        emptySub = findViewById(R.id.studioEmptySub)
        bottomDock = findViewById(R.id.studioBottomDock)

        ViewCompat.setOnApplyWindowInsetsListener(rootView) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            toolbar.setPadding(dp(6) + bars.left, dp(8) + bars.top, dp(12) + bars.right, dp(8))
            bottomDock.setPadding(dp(12) + bars.left, dp(10), dp(12) + bars.right, dp(12) + bars.bottom)
            recycler.setPadding(dp(8) + bars.left, dp(6), dp(8) + bars.right, dp(24) + bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(rootView)

        findViewById<View>(R.id.studioBack).setOnClickListener { finish() }
        titleTv.text = "Private Vault"
        subTv.text = "PIN-protected private storage"

        showLockScreen()
    }

    private fun showLockScreen() {
        unlocked = false
        selected.clear()
        bottomDock.visibility = View.GONE
        recycler.visibility = View.GONE
        emptyView.visibility = View.GONE
        actionPrimary.visibility = View.GONE
        actionSecondary.visibility = View.GONE

        customSlot.visibility = View.VISIBLE
        customSlot.removeAllViews()

        val isSetup = !pinFile.exists()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(28), dp(48), dp(28), dp(28))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        }
        box.addView(TextView(this).apply {
            text = "🔐"
            textSize = 44f
            gravity = Gravity.CENTER
        })
        box.addView(TextView(this).apply {
            text = if (isSetup) "Create Vault PIN" else "Unlock Private Vault"
            setTextColor(Color.WHITE)
            textSize = 19f
            setTypeface(null, Typeface.BOLD)
            setPadding(0, dp(14), 0, dp(6))
        })
        box.addView(TextView(this).apply {
            text = if (isSetup) "Set a 4+ digit PIN to protect private photos & files inside app storage."
            else "Enter your PIN to access private files."
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(20))
        })

        val pinInput = EditText(this).apply {
            hint = "Enter 4+ digit PIN"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#64748B"))
            gravity = Gravity.CENTER
            textSize = 18f
            setBackgroundResource(R.drawable.bg_search_pill)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        box.addView(pinInput)

        val btn = TextView(this).apply {
            text = if (isSetup) "Create & Open Vault" else "Unlock Vault"
            setTextColor(Color.WHITE)
            textSize = 14.5f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.bg_pill_button_primary)
            setPadding(dp(16), dp(13), dp(16), dp(13))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(14)
            }
            setOnClickListener {
                val p = pinInput.text.toString().trim()
                if (p.length < 4) {
                    PremiumToast.make(this@StudioVaultActivity, "PIN must be at least 4 digits", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val h = sha256(p)
                if (isSetup) {
                    pinFile.writeText(h)
                    UiPolish.hapticConfirm(window.decorView)
                    PremiumToast.make(this@StudioVaultActivity, "Vault PIN created", Toast.LENGTH_SHORT).show()
                    openUnlockedVault()
                } else if (pinFile.readText() == h) {
                    UiPolish.hapticConfirm(window.decorView)
                    openUnlockedVault()
                } else {
                    UiPolish.hapticReject(window.decorView)
                    PremiumToast.make(this@StudioVaultActivity, "Wrong PIN", Toast.LENGTH_SHORT).show()
                    pinInput.setText("")
                }
            }
        }
        box.addView(btn)
        customSlot.addView(box)
    }

    private fun openUnlockedVault() {
        unlocked = true
        customSlot.visibility = View.GONE
        customSlot.removeAllViews()

        actionPrimary.visibility = View.VISIBLE
        actionPrimary.text = "+ Import"
        actionPrimary.setOnClickListener {
            importPicker.launch(arrayOf("*/*"))
        }

        actionSecondary.visibility = View.VISIBLE
        actionSecondary.text = "Lock"
        actionSecondary.setOnClickListener { showLockScreen() }
        actionSecondary.setOnLongClickListener {
            promptChangePin()
            true
        }

        reloadVaultFiles()
    }

    private fun reloadVaultFiles() {
        vaultFiles.clear()
        val list = vaultDir.listFiles()
            ?.filter { it.isFile && it.name != ".pin" }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()
        vaultFiles.addAll(list)
        val totalBytes = vaultFiles.sumOf { it.length() }
        subTv.text = "${vaultFiles.size} private file${if (vaultFiles.size == 1) "" else "s"} · ${Media.formatBytes(totalBytes)}"

        if (vaultFiles.isEmpty()) {
            recycler.visibility = View.GONE
            emptyView.visibility = View.VISIBLE
            emptyTitle.text = "Vault is empty"
            emptySub.text = "Tap + Import above to add private photos, videos, or documents."
        } else {
            emptyView.visibility = View.GONE
            recycler.visibility = View.VISIBLE
            recycler.layoutManager = GridLayoutManager(this, 3)
            recycler.adapter = VaultAdapter()
        }
        renderDock()
    }

    private fun importUris(uris: List<Uri>) {
        var added = 0
        for (uri in uris) {
            try {
                val name = resolveFileName(uri) ?: "vault_${System.currentTimeMillis()}_${added}"
                val dst = uniqueFile(vaultDir, name)
                contentResolver.openInputStream(uri)?.use { ins ->
                    FileOutputStream(dst).use { out -> ins.copyTo(out) }
                }
                added++
            } catch (_: Exception) {}
        }
        UiPolish.hapticConfirm(window.decorView)
        PremiumToast.make(this, "Imported $added file(s) into Private Vault", Toast.LENGTH_SHORT).show()
        reloadVaultFiles()
    }

    private fun resolveFileName(uri: Uri): String? {
        return try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (_: Exception) { null }
    }

    private fun uniqueFile(dir: File, name: String): File {
        var f = File(dir, name)
        if (!f.exists()) return f
        val base = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "")
        var i = 1
        while (f.exists()) {
            f = File(dir, if (ext.isNotEmpty()) "${base}_$i.$ext" else "${base}_$i")
            i++
        }
        return f
    }

    private fun renderDock() {
        if (!unlocked || selected.isEmpty()) {
            bottomDock.visibility = View.GONE
            return
        }
        bottomDock.visibility = View.VISIBLE
        bottomDock.removeAllViews()
        val chosen = selected.map { File(it) }.filter { it.exists() }

        fun dockBtn(label: String, colorHex: String, onClick: () -> Unit) {
            bottomDock.addView(TextView(this).apply {
                text = label
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor(colorHex))
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.bg_pill_dark)
                setPadding(dp(10), dp(10), dp(10), dp(10))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(4)
                    marginEnd = dp(4)
                }
                setOnClickListener { onClick() }
            })
        }

        dockBtn("📥 Export", "#00D4A8") { exportSelected(chosen) }
        dockBtn("☁️ Cloud", "#2AABEE") { CloudFolderPicker.show(this, chosen) { _, _ -> } }
        dockBtn("📤 Share", "#FFFFFF") { shareSelected(chosen) }
        dockBtn("🗑️ Delete", "#EF4444") {
            var removed = 0
            for (f in chosen) {
                if (try { f.delete() } catch (_: Exception) { false }) removed++
            }
            selected.clear()
            PremiumToast.make(this, "Deleted $removed file(s) from Vault", Toast.LENGTH_SHORT).show()
            reloadVaultFiles()
        }
    }

    private fun exportSelected(files: List<File>) {
        @Suppress("DEPRECATION")
        val outDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "TeleCloud_VaultExport").apply { mkdirs() }
        var exported = 0
        for (f in files) {
            try {
                f.copyTo(uniqueFile(outDir, f.name), overwrite = true)
                exported++
            } catch (_: Exception) {}
        }
        selected.clear()
        UiPolish.hapticConfirm(window.decorView)
        PremiumToast.make(this, "Exported $exported file(s) to Downloads/TeleCloud_VaultExport", Toast.LENGTH_SHORT).show()
        reloadVaultFiles()
    }

    private fun shareSelected(files: List<File>) {
        try {
            val uris = ArrayList(files.map { FileProvider.getUriForFile(this, "$packageName.fileprovider", it) })
            startActivity(Intent.createChooser(Intent(if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).apply {
                type = "*/*"
                if (uris.size == 1) putExtra(Intent.EXTRA_STREAM, uris.first())
                else putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }, "Share"))
        } catch (_: Exception) {}
    }

    private fun promptChangePin() {
        val box = EditText(this).apply {
            hint = "New 4+ digit PIN"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            setTextColor(Color.WHITE)
        }
        AlertDialog.Builder(this)
            .setTitle("Change Vault PIN")
            .setView(box)
            .setPositiveButton("Update") { _, _ ->
                val p = box.text.toString().trim()
                if (p.length >= 4) {
                    pinFile.writeText(sha256(p))
                    PremiumToast.make(this, "Vault PIN updated", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun sha256(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    inner class VaultAdapter : RecyclerView.Adapter<VaultAdapter.VH>() {
        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val thumb: ImageView = v.findViewById(R.id.studioThumb)
            val badgeLeft: TextView = v.findViewById(R.id.studioBadgeLeft)
            val check: ImageView = v.findViewById(R.id.studioCheck)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_studio_photo, parent, false))

        override fun getItemCount() = vaultFiles.size

        override fun onBindViewHolder(h: VH, pos: Int) {
            val f = vaultFiles[pos]
            val ext = f.extension.lowercase()
            val isMedia = ext in setOf("jpg", "jpeg", "png", "webp", "gif", "mp4", "mkv", "mov")
            if (isMedia) {
                Glide.with(this@StudioVaultActivity).load(f).centerCrop().into(h.thumb)
            } else {
                h.thumb.setImageResource(R.drawable.ic_attachment)
                h.thumb.scaleType = ImageView.ScaleType.CENTER_INSIDE
            }
            h.badgeLeft.visibility = View.VISIBLE
            h.badgeLeft.text = if (ext.isNotEmpty()) ext.uppercase() else "FILE"

            val isSel = selected.contains(f.absolutePath)
            h.check.visibility = if (selected.isNotEmpty()) View.VISIBLE else View.GONE
            h.check.alpha = if (isSel) 1f else 0.35f
            h.thumb.alpha = if (isSel) 0.72f else 1f

            h.itemView.setOnClickListener {
                if (selected.isNotEmpty()) {
                    if (isSel) selected.remove(f.absolutePath) else selected.add(f.absolutePath)
                    notifyItemChanged(pos)
                    renderDock()
                } else if (isMedia) {
                    val mediaList = vaultFiles.filter {
                        it.extension.lowercase() in setOf("jpg", "jpeg", "png", "webp", "gif", "mp4", "mkv", "mov")
                    }
                    val idx = mediaList.indexOfFirst { it.absolutePath == f.absolutePath }.coerceAtLeast(0)
                    LocalMediaViewerActivity.open(this@StudioVaultActivity, mediaList.map { it.absolutePath }, idx)
                } else {
                    UniversalFileViewerActivity.open(this@StudioVaultActivity, f.absolutePath, f.name)
                }
            }
            h.itemView.setOnLongClickListener {
                if (isSel) selected.remove(f.absolutePath) else selected.add(f.absolutePath)
                notifyDataSetChanged()
                renderDock()
                true
            }
        }
    }
}
