package com.md.clouddrive

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import java.io.File
import java.util.Locale

/**
 * Dedicated Full-Screen Local Recycle Bin (v32.1):
 * - 3-column Glide thumbnail grid of all files in LocalTrashManager (30-day retention)
 * - Size & days-remaining badges on every card
 * - Tap to preview in LocalMediaViewerActivity, multi-select to Restore to original folder or Delete Forever
 * - 1-tap Empty Trash button
 */
class StudioLocalTrashActivity : AppCompatActivity() {

    companion object {
        fun open(ctx: Context) {
            ctx.startActivity(Intent(ctx, StudioLocalTrashActivity::class.java))
        }
    }

    private lateinit var titleTv: TextView
    private lateinit var subtitleTv: TextView
    private lateinit var actionPrimary: TextView
    private lateinit var recycler: RecyclerView
    private lateinit var emptyView: View
    private lateinit var emptyTitle: TextView
    private lateinit var emptySub: TextView
    private lateinit var bottomDock: LinearLayout

    private val items = mutableListOf<LocalTrashManager.TrashItem>()
    private val selectedIds = LinkedHashSet<String>()
    private lateinit var adapter: TrashAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_studio_local_trash)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT

        val root = findViewById<View>(R.id.studioRoot)
        val toolbar = findViewById<View>(R.id.studioToolbar)
        titleTv = findViewById(R.id.studioTitle)
        subtitleTv = findViewById(R.id.studioSubtitle)
        actionPrimary = findViewById(R.id.studioActionPrimary)
        recycler = findViewById(R.id.studioRecycler)
        emptyView = findViewById(R.id.studioEmpty)
        emptyTitle = findViewById(R.id.studioEmptyTitle)
        emptySub = findViewById(R.id.studioEmptySub)
        bottomDock = findViewById(R.id.studioBottomDock)

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            toolbar.setPadding(dp(6) + bars.left, dp(8) + bars.top, dp(12) + bars.right, dp(8))
            bottomDock.setPadding(dp(12) + bars.left, dp(10), dp(12) + bars.right, dp(12) + bars.bottom)
            recycler.setPadding(dp(8) + bars.left, dp(6), dp(8) + bars.right, dp(24) + bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(root)

        findViewById<View>(R.id.studioBack).setOnClickListener { finish() }
        titleTv.text = "Local Trash"

        actionPrimary.visibility = View.VISIBLE
        actionPrimary.text = "Empty All"
        actionPrimary.setOnClickListener { confirmEmptyAll() }

        adapter = TrashAdapter()
        recycler.layoutManager = GridLayoutManager(this, 3)
        recycler.adapter = adapter

        reload()
    }

    private fun reload() {
        items.clear()
        items.addAll(LocalTrashManager.listItems(this))
        selectedIds.retainAll(items.map { it.id }.toSet())

        val totalSz = items.sumOf { it.sizeBytes }
        subtitleTv.text = "${items.size} item(s) · ${formatBytes(totalSz)} · auto-deletes after 30d"
        actionPrimary.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE

        if (items.isEmpty()) {
            emptyView.visibility = View.VISIBLE
            emptyTitle.text = "Local Trash is empty"
            emptySub.text = "Deleted photos and files from Studio tools appear here for 30 days."
        } else {
            emptyView.visibility = View.GONE
        }
        adapter.notifyDataSetChanged()
        updateBottomDock()
    }

    private fun updateBottomDock() {
        val sel = items.filter { it.id in selectedIds }
        if (sel.isEmpty()) {
            bottomDock.visibility = View.GONE
            return
        }
        bottomDock.visibility = View.VISIBLE
        bottomDock.removeAllViews()

        val btnRestore = TextView(this).apply {
            text = "↩ Restore (${sel.size})"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#0B111A"))
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setBackgroundResource(R.drawable.bg_btn_accent)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
            setOnClickListener {
                Thread {
                    var ok = 0
                    for (t in sel) {
                        if (LocalTrashManager.restore(this@StudioLocalTrashActivity, t) != null) ok++
                    }
                    runOnUiThread {
                        selectedIds.clear()
                        PremiumToast.make(this@StudioLocalTrashActivity, "Restored $ok item(s)", Toast.LENGTH_SHORT).show()
                        reload()
                    }
                }.start()
            }
        }

        val btnDelete = TextView(this).apply {
            text = "Delete Forever"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#FCA5A5"))
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setBackgroundResource(R.drawable.bg_pill_chip)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                AlertDialog.Builder(this@StudioLocalTrashActivity)
                    .setTitle("Delete ${sel.size} item(s) permanently?")
                    .setMessage("This cannot be undone.")
                    .setPositiveButton("Delete") { _, _ ->
                        Thread {
                            var ok = 0
                            for (t in sel) {
                                if (LocalTrashManager.deletePermanently(this@StudioLocalTrashActivity, t)) ok++
                            }
                            runOnUiThread {
                                selectedIds.clear()
                                PremiumToast.make(this@StudioLocalTrashActivity, "Deleted $ok item(s)", Toast.LENGTH_SHORT).show()
                                reload()
                            }
                        }.start()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }

        bottomDock.addView(btnRestore)
        bottomDock.addView(btnDelete)
    }

    private fun confirmEmptyAll() {
        if (items.isEmpty()) return
        AlertDialog.Builder(this)
            .setTitle("Empty Local Trash?")
            .setMessage("Permanently delete all ${items.size} item(s) and free ${formatBytes(items.sumOf { it.sizeBytes })}?")
            .setPositiveButton("Empty Trash") { _, _ ->
                Thread {
                    val n = LocalTrashManager.emptyTrash(this)
                    runOnUiThread {
                        selectedIds.clear()
                        PremiumToast.make(this, "Emptied $n item(s)", Toast.LENGTH_SHORT).show()
                        reload()
                    }
                }.start()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun formatBytes(b: Long): String = when {
        b >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f GB", b / (1024.0 * 1024.0 * 1024.0))
        b >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", b / (1024.0 * 1024.0))
        b >= 1024L -> String.format(Locale.US, "%.1f KB", b / 1024.0)
        else -> "$b B"
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    inner class TrashAdapter : RecyclerView.Adapter<TrashAdapter.VH>() {
        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val thumb: ImageView = v.findViewById(R.id.studioThumb)
            val badgeL: TextView = v.findViewById(R.id.studioBadgeLeft)
            val badgeR: TextView = v.findViewById(R.id.studioBadgeRight)
            val check: ImageView = v.findViewById(R.id.studioCheck)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_studio_photo, parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(h: VH, pos: Int) {
            val item = items[pos]
            val f = File(item.trashPath)
            Glide.with(h.thumb).load(f).centerCrop().into(h.thumb)

            h.badgeL.visibility = View.VISIBLE
            h.badgeL.text = "${item.daysRemaining()}d"
            h.badgeR.visibility = View.VISIBLE
            h.badgeR.text = formatBytes(item.sizeBytes)

            val isSel = item.id in selectedIds
            h.check.visibility = if (isSel) View.VISIBLE else View.GONE
            h.thumb.alpha = if (isSel) 0.65f else 1f

            h.itemView.setOnClickListener {
                if (selectedIds.isNotEmpty()) {
                    toggle(item.id, pos)
                } else {
                    LocalMediaViewerActivity.open(this@StudioLocalTrashActivity, items.map { it.trashPath }, pos)
                }
            }
            h.itemView.setOnLongClickListener {
                toggle(item.id, pos)
                true
            }
        }

        private fun toggle(id: String, pos: Int) {
            if (!selectedIds.add(id)) selectedIds.remove(id)
            notifyItemChanged(pos)
            updateBottomDock()
        }
    }
}
