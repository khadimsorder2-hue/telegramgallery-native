package com.md.clouddrive

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * On-Device Studio Hub (v32.0):
 * - Clean 3-column borderless launcher-style icon grid
 * - Every tool opens its own dedicated full-screen Activity with complete interactive controls
 */
class OnDeviceStudioActivity : AppCompatActivity() {

    companion object {
        fun open(ctx: Context) {
            ctx.startActivity(Intent(ctx, OnDeviceStudioActivity::class.java))
        }
    }

    data class StudioTile(
        val emoji: String,
        val title: String,
        val colorHex: String,
        val onClick: () -> Unit
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_studio_hub)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT

        val root = findViewById<View>(R.id.hubRoot)
        val toolbar = findViewById<View>(R.id.hubToolbar)
        val grid = findViewById<RecyclerView>(R.id.hubGrid)

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            toolbar.setPadding(dp(6) + bars.left, dp(8) + bars.top, dp(14) + bars.right, dp(8))
            grid.setPadding(dp(10) + bars.left, dp(12), dp(10) + bars.right, dp(28) + bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(root)

        findViewById<View>(R.id.hubBack).setOnClickListener { finish() }
        findViewById<TextView>(R.id.hubTitle).text = "On-Device Studio"
        findViewById<TextView>(R.id.hubSubtitle).text = "100% private local tools · full dedicated views"

        val tiles = listOf(
            StudioTile("👤", "Faces & People", "#4A2545") { StudioFacesActivity.open(this) },
            StudioTile("🧬", "Duplicates", "#0E4F5C") { StudioDuplicatesActivity.open(this) },
            StudioTile("💧", "Blurry Cleaner", "#1E3A5F") { StudioBlurryActivity.open(this) },
            StudioTile("🔍", "OCR Text Search", "#31245C") { StudioOcrActivity.open(this) },
            StudioTile("🗂️", "Smart Albums", "#0F4C45") { StudioSmartAlbumsActivity.open(this) },
            StudioTile("🔐", "Private Vault", "#3B2854") { StudioVaultActivity.open(this) },
            StudioTile("📷", "QR & Barcodes", "#1E4620") { StudioQrScannerActivity.open(this) },
            StudioTile("📝", "Cloud Notes", "#4A3519") { StudioNotesActivity.open(this) },
            StudioTile("🧹", "Smart Cleaner", "#5C2D16") { StudioSmartCleanerActivity.open(this) },
            StudioTile("🗑️", "Local Trash", "#5C1E26") { StudioLocalTrashActivity.open(this) },
            StudioTile("🔒", "App Lock", "#1E3A5F") { StudioAppLockActivity.open(this) },
            StudioTile("📄", "Scan to PDF", "#134E4A") { startActivity(Intent(this, DocScannerActivity::class.java)) },
            StudioTile("📊", "Storage Analyzer", "#1B3B5F") { startActivity(Intent(this, LocalStorageAnalyzerActivity::class.java)) },
            StudioTile("📱", "Local Storage", "#0F3D4C") { startActivity(Intent(this, LocalFilesActivity::class.java)) },
            StudioTile("🛡️", "Anti-Ban Shield", "#14532D") { StudioSafetyShieldActivity.open(this) },
            StudioTile("📍", "Photo Places", "#0F4C5C") { StudioPhotoMapActivity.open(this) },
            StudioTile("🕰️", "Memories", "#4C1D4F") { StudioMemoriesActivity.open(this) },
            StudioTile("🗜️", "Photo Optimizer", "#1E4620") { StudioImageToolsActivity.open(this) }
        )

        grid.layoutManager = GridLayoutManager(this, 3)
        grid.adapter = TileAdapter(tiles)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    inner class TileAdapter(private val items: List<StudioTile>) : RecyclerView.Adapter<TileAdapter.VH>() {
        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val iconBg: ImageView = v.findViewById(R.id.tileIconBg)
            val emoji: TextView = v.findViewById(R.id.tileEmoji)
            val title: TextView = v.findViewById(R.id.tileTitle)
            val sub: TextView = v.findViewById(R.id.tileSub)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_launcher_icon_tile, parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(h: VH, pos: Int) {
            val it = items[pos]
            h.iconBg.setImageDrawable(null)
            h.iconBg.backgroundTintList = ColorStateList.valueOf(Color.parseColor(it.colorHex))
            h.emoji.visibility = View.VISIBLE
            h.emoji.text = it.emoji
            h.title.text = it.title
            h.sub.visibility = View.GONE
            UiPolish.attachSpringPress(h.itemView, 0.92f)
            h.itemView.setOnClickListener { _ -> it.onClick() }
        }
    }
}
