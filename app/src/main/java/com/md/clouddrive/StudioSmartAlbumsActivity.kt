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
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import java.io.File
import java.util.concurrent.Executors

/**
 * Dedicated Full-Screen Smart Albums Studio (v32.0):
 * - Automatically indexes all real device media albums (Camera, Screenshots, WhatsApp, Telegram, Downloads, etc.)
 * - Overview: 2-column visual album grid with real cover thumbnails, exact item counts, and total sizes
 * - Detail View: 3-column full album gallery with swipeable LocalMediaViewerActivity,
 *   multi-select Upload to Cloud, Share, Trash/Delete, and Open in Local File Manager.
 */
class StudioSmartAlbumsActivity : AppCompatActivity() {

    companion object {
        fun open(ctx: Context) {
            ctx.startActivity(Intent(ctx, StudioSmartAlbumsActivity::class.java))
        }
    }

    private val io = Executors.newSingleThreadExecutor()

    private lateinit var rootView: View
    private lateinit var toolbar: View
    private lateinit var titleTv: TextView
    private lateinit var subTv: TextView
    private lateinit var actionPrimary: TextView
    private lateinit var actionSecondary: TextView
    private lateinit var recycler: RecyclerView
    private lateinit var emptyView: View
    private lateinit var emptyTitle: TextView
    private lateinit var emptySub: TextView
    private lateinit var busyView: View
    private lateinit var busyText: TextView
    private lateinit var busyBar: ProgressBar
    private lateinit var bottomDock: LinearLayout

    private val albums = mutableListOf<OnDeviceMediaTools.SmartAlbum>()
    private var activeAlbum: OnDeviceMediaTools.SmartAlbum? = null
    private val selected = LinkedHashSet<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_studio_screen)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT

        rootView = findViewById(R.id.studioRoot)
        toolbar = findViewById(R.id.studioToolbar)
        titleTv = findViewById(R.id.studioTitle)
        subTv = findViewById(R.id.studioSubtitle)
        actionPrimary = findViewById(R.id.studioActionPrimary)
        actionSecondary = findViewById(R.id.studioActionSecondary)
        recycler = findViewById(R.id.studioRecycler)
        emptyView = findViewById(R.id.studioEmpty)
        emptyTitle = findViewById(R.id.studioEmptyTitle)
        emptySub = findViewById(R.id.studioEmptySub)
        busyView = findViewById(R.id.studioBusy)
        busyText = findViewById(R.id.studioBusyText)
        busyBar = findViewById(R.id.studioBusyBar)
        bottomDock = findViewById(R.id.studioBottomDock)

        ViewCompat.setOnApplyWindowInsetsListener(rootView) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            toolbar.setPadding(dp(6) + bars.left, dp(8) + bars.top, dp(12) + bars.right, dp(8))
            bottomDock.setPadding(dp(12) + bars.left, dp(10), dp(12) + bars.right, dp(12) + bars.bottom)
            recycler.setPadding(dp(8) + bars.left, dp(6), dp(8) + bars.right, dp(24) + bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(rootView)

        findViewById<View>(R.id.studioBack).setOnClickListener { handleBack() }
        loadAlbums()
    }

    private fun handleBack() {
        when {
            selected.isNotEmpty() -> {
                selected.clear()
                activeAlbum?.let { showAlbumDetail(it) }
            }
            activeAlbum != null -> {
                activeAlbum = null
                showAlbumsGrid()
            }
            else -> finish()
        }
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() = handleBack()

    private fun loadAlbums() {
        busyView.visibility = View.VISIBLE
        busyBar.isIndeterminate = true
        busyText.text = "Loading device albums…"
        io.execute {
            val found = OnDeviceMediaTools.discoverSmartAlbums(this)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                busyView.visibility = View.GONE
                albums.clear()
                albums.addAll(found)
                showAlbumsGrid()
            }
        }
    }

    private fun showAlbumsGrid() {
        activeAlbum = null
        selected.clear()
        bottomDock.visibility = View.GONE

        titleTv.text = "Smart Albums"
        val totalItems = albums.sumOf { it.itemCount }
        subTv.text = "${albums.size} albums · $totalItems photos on device"

        actionPrimary.visibility = View.VISIBLE
        actionPrimary.text = "Refresh"
        actionPrimary.setOnClickListener { loadAlbums() }
        actionSecondary.visibility = View.GONE

        if (albums.isEmpty()) {
            recycler.visibility = View.GONE
            emptyView.visibility = View.VISIBLE
            emptyTitle.text = "No albums found"
            emptySub.text = "Grant storage permission to view your device albums."
        } else {
            emptyView.visibility = View.GONE
            recycler.visibility = View.VISIBLE
            recycler.layoutManager = GridLayoutManager(this, 2)
            recycler.adapter = AlbumsAdapter()
        }
    }

    private fun showAlbumDetail(album: OnDeviceMediaTools.SmartAlbum) {
        activeAlbum = album
        val existing = album.files.filter { it.exists() }
        titleTv.text = album.name
        subTv.text = if (selected.isNotEmpty()) "${selected.size} selected"
        else "${existing.size} photos · ${Media.formatBytes(existing.sumOf { it.length() })}"

        actionPrimary.visibility = View.VISIBLE
        actionPrimary.text = "Files"
        actionPrimary.setOnClickListener {
            startActivity(Intent(this, LocalFilesActivity::class.java).apply {
                putExtra("startPath", album.path)
            })
        }

        actionSecondary.visibility = View.VISIBLE
        actionSecondary.text = if (selected.size == existing.size && existing.isNotEmpty()) "Clear" else "Select All"
        actionSecondary.setOnClickListener {
            if (selected.size == existing.size) selected.clear()
            else {
                selected.clear()
                existing.forEach { selected.add(it.absolutePath) }
            }
            showAlbumDetail(album)
        }

        recycler.layoutManager = GridLayoutManager(this, 3)
        recycler.adapter = AlbumPhotosAdapter(existing)
        renderDock(existing)
    }

    private fun renderDock(existing: List<File>) {
        if (selected.isEmpty()) {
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

        dockBtn("☁️ Cloud (${chosen.size})", "#2AABEE") { CloudFolderPicker.show(this, chosen) { _, _ -> } }
        dockBtn("📤 Share", "#FFFFFF") {
            try {
                val uris = ArrayList(chosen.map { FileProvider.getUriForFile(this, "$packageName.fileprovider", it) })
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                    type = "image/*"
                    putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }, "Share"))
            } catch (_: Exception) {}
        }
        dockBtn("♻️ Trash", "#EF4444") {
            var count = 0
            for (f in chosen) {
                if (LocalTrashManager.moveToTrash(this, f)) count++
            }
            selected.clear()
            PremiumToast.make(this, "Moved $count photo(s) to Local Trash", Toast.LENGTH_SHORT).show()
            activeAlbum?.let { showAlbumDetail(it) }
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        io.shutdownNow()
        super.onDestroy()
    }

    inner class AlbumsAdapter : RecyclerView.Adapter<AlbumsAdapter.VH>() {
        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val cover: ImageView = v.findViewById(R.id.albumCover)
            val count: TextView = v.findViewById(R.id.albumCountBadge)
            val name: TextView = v.findViewById(R.id.albumName)
            val meta: TextView = v.findViewById(R.id.albumMeta)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_smart_album, parent, false))

        override fun getItemCount() = albums.size

        override fun onBindViewHolder(h: VH, pos: Int) {
            val a = albums[pos]
            Glide.with(this@StudioSmartAlbumsActivity).load(File(a.coverPath)).centerCrop().into(h.cover)
            h.count.text = "${a.itemCount}"
            h.name.text = a.name
            h.meta.text = Media.formatBytes(a.totalBytes)
            UiPolish.attachSpringPress(h.itemView, 0.96f)
            h.itemView.setOnClickListener { showAlbumDetail(a) }
        }
    }

    inner class AlbumPhotosAdapter(private val files: List<File>) : RecyclerView.Adapter<AlbumPhotosAdapter.VH>() {
        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val thumb: ImageView = v.findViewById(R.id.studioThumb)
            val check: ImageView = v.findViewById(R.id.studioCheck)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_studio_photo, parent, false))

        override fun getItemCount() = files.size

        override fun onBindViewHolder(h: VH, pos: Int) {
            val f = files[pos]
            Glide.with(this@StudioSmartAlbumsActivity).load(f).centerCrop().into(h.thumb)
            val isSel = selected.contains(f.absolutePath)
            h.check.visibility = if (selected.isNotEmpty()) View.VISIBLE else View.GONE
            h.check.alpha = if (isSel) 1f else 0.35f
            h.thumb.alpha = if (isSel) 0.72f else 1f

            h.itemView.setOnClickListener {
                if (selected.isNotEmpty()) {
                    if (isSel) selected.remove(f.absolutePath) else selected.add(f.absolutePath)
                    notifyItemChanged(pos)
                    subTv.text = "${selected.size} selected"
                    renderDock(files)
                } else {
                    LocalMediaViewerActivity.open(this@StudioSmartAlbumsActivity, files.map { it.absolutePath }, pos)
                }
            }
            h.itemView.setOnLongClickListener {
                if (isSel) selected.remove(f.absolutePath) else selected.add(f.absolutePath)
                notifyDataSetChanged()
                subTv.text = "${selected.size} selected"
                renderDock(files)
                true
            }
        }
    }
}
