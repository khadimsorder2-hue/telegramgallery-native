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
 * Premium Labs Hub (v32.0):
 * - Clean 3-column borderless launcher-style icon grid
 * - Every feature launches its own complete, dedicated full-screen Activity
 */
class PremiumLabsActivity : AppCompatActivity() {

    companion object {
        fun open(ctx: Context) {
            ctx.startActivity(Intent(ctx, PremiumLabsActivity::class.java))
        }
    }

    data class LabTile(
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
        findViewById<TextView>(R.id.hubTitle).text = "Premium Labs"
        findViewById<TextView>(R.id.hubSubtitle).text = "Full-screen smart tools · private & offline"

        val tiles = listOf(
            LabTile("👤", "Face Groups", "#4A2545") { StudioFacesActivity.open(this) },
            LabTile("🗂️", "Smart Albums", "#0F4C45") { StudioSmartAlbumsActivity.open(this) },
            LabTile("🧬", "Duplicate Finder", "#0E4F5C") { StudioDuplicatesActivity.open(this) },
            LabTile("💧", "Blurry Shots", "#1E3A5F") { StudioBlurryActivity.open(this) },
            LabTile("🔍", "OCR Search", "#31245C") { StudioOcrActivity.open(this) },
            LabTile("🔐", "Private Vault", "#3B2854") { StudioVaultActivity.open(this) },
            LabTile("📝", "Cloud Notes", "#4A3519") { StudioNotesActivity.open(this) },
            LabTile("📷", "QR Scanner", "#1E4620") { StudioQrScannerActivity.open(this) },
            LabTile("🌐", "URL → Cloud", "#1D4ED8") { StudioRemoteUrlActivity.open(this) },
            LabTile("🧹", "Smart Cleaner", "#5C2D16") { StudioSmartCleanerActivity.open(this) },
            LabTile("📤", "Upload Queue", "#0369A1") { StudioUploadQueueActivity.open(this) },
            LabTile("🛡️", "Anti-Ban Shield", "#14532D") { StudioSafetyShieldActivity.open(this) },
            LabTile("🔒", "App Lock", "#1E3A5F") { StudioAppLockActivity.open(this) },
            LabTile("🗑️", "Local Trash", "#5C1E26") { StudioLocalTrashActivity.open(this) },
            LabTile("✨", "AI Gallery", "#3D2B6B") { startActivity(Intent(this, AiGalleryActivity::class.java)) },
            LabTile("📍", "Photo Places", "#0F4C5C") { StudioPhotoMapActivity.open(this) },
            LabTile("🕰️", "Memories", "#4C1D4F") { StudioMemoriesActivity.open(this) },
            LabTile("🗜️", "Photo Optimizer", "#1E4620") { StudioImageToolsActivity.open(this) }
        )

        grid.layoutManager = GridLayoutManager(this, 3)
        grid.adapter = LabTileAdapter(tiles)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    inner class LabTileAdapter(private val items: List<LabTile>) : RecyclerView.Adapter<LabTileAdapter.VH>() {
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
