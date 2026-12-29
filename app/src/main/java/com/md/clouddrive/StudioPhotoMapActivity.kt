package com.md.clouddrive

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.location.Geocoder
import android.net.Uri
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
import androidx.exifinterface.media.ExifInterface
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.*

/**
 * Dedicated Full-Screen Photo Places & GPS Map Explorer (v33.0):
 * - Scans local gallery photos' EXIF GPS coordinates privately on-device
 * - Clusters nearby photos (~12 km radius) and reverse-geocodes city/area names via Android Geocoder
 * - Overview: 2-column visual Place cards with cover photo, item count, and coordinates
 * - Detail View: 3-column full gallery + 1-tap Open on Map + multi-select Cloud Upload / Share / Trash
 */
class StudioPhotoMapActivity : AppCompatActivity() {

    companion object {
        fun open(ctx: Context) {
            ctx.startActivity(Intent(ctx, StudioPhotoMapActivity::class.java))
        }
    }

    data class PlaceCluster(
        var name: String,
        val lat: Double,
        val lon: Double,
        val files: MutableList<File>
    )

    private val io = Executors.newSingleThreadExecutor()

    private lateinit var rootView: View
    private lateinit var toolbar: View
    private lateinit var titleTv: TextView
    private lateinit var subTv: TextView
    private lateinit var actionPrimary: TextView
    private lateinit var actionSecondary: TextView
    private lateinit var summaryBar: View
    private lateinit var summaryText: TextView
    private lateinit var openMapBtn: TextView
    private lateinit var recycler: RecyclerView
    private lateinit var emptyView: View
    private lateinit var busyView: View
    private lateinit var busyText: TextView
    private lateinit var busyBar: ProgressBar
    private lateinit var bottomDock: LinearLayout

    private val places = mutableListOf<PlaceCluster>()
    private var activePlace: PlaceCluster? = null
    private val selected = LinkedHashSet<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_studio_photo_map)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT

        rootView = findViewById(R.id.pmRoot)
        toolbar = findViewById(R.id.pmToolbar)
        titleTv = findViewById(R.id.pmTitle)
        subTv = findViewById(R.id.pmSubtitle)
        actionPrimary = findViewById(R.id.pmActionPrimary)
        actionSecondary = findViewById(R.id.pmActionSecondary)
        summaryBar = findViewById(R.id.pmSummaryBar)
        summaryText = findViewById(R.id.pmSummaryText)
        openMapBtn = findViewById(R.id.pmOpenMapBtn)
        recycler = findViewById(R.id.pmRecycler)
        emptyView = findViewById(R.id.pmEmpty)
        busyView = findViewById(R.id.pmBusy)
        busyText = findViewById(R.id.pmBusyText)
        busyBar = findViewById(R.id.pmBusyBar)
        bottomDock = findViewById(R.id.pmBottomDock)

        ViewCompat.setOnApplyWindowInsetsListener(rootView) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            toolbar.setPadding(dp(6) + bars.left, dp(8) + bars.top, dp(12) + bars.right, dp(8))
            bottomDock.setPadding(dp(12) + bars.left, dp(10), dp(12) + bars.right, dp(12) + bars.bottom)
            recycler.setPadding(dp(8) + bars.left, dp(4), dp(8) + bars.right, dp(24) + bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(rootView)

        findViewById<View>(R.id.pmBack).setOnClickListener { handleBack() }
        scanPlaces()
    }

    private fun handleBack() {
        when {
            selected.isNotEmpty() -> {
                selected.clear()
                activePlace?.let { showPlaceDetail(it) }
            }
            activePlace != null -> {
                activePlace = null
                showPlacesGrid()
            }
            else -> finish()
        }
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() = handleBack()

    private fun scanPlaces() {
        busyView.visibility = View.VISIBLE
        busyBar.isIndeterminate = false
        busyBar.progress = 0
        busyText.text = "Scanning gallery GPS coordinates…"

        io.execute {
            val allPhotos = OnDeviceMediaTools.listGalleryImages(this, 1800)
            val total = allPhotos.size.coerceAtLeast(1)
            val clusters = mutableListOf<PlaceCluster>()

            allPhotos.forEachIndexed { idx, file ->
                if (idx % 25 == 0 || idx == total - 1) {
                    val pct = ((idx + 1) * 100) / total
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            busyBar.progress = pct
                            busyText.text = "Scanning GPS tags (${idx + 1}/$total)…"
                        }
                    }
                }
                val latLon = readGps(file) ?: return@forEachIndexed
                val lat = latLon[0]
                val lon = latLon[1]
                if (abs(lat) < 0.0001 && abs(lon) < 0.0001) return@forEachIndexed

                val match = clusters.firstOrNull { haversineKm(it.lat, it.lon, lat, lon) <= 12.0 }
                if (match != null) {
                    match.files.add(file)
                } else {
                    val coordLabel = String.format(Locale.US, "%.2f°, %.2f°", lat, lon)
                    clusters.add(PlaceCluster(coordLabel, lat, lon, mutableListOf(file)))
                }
            }

            clusters.sortByDescending { it.files.size }

            // Reverse-geocode top 30 clusters gracefully (works offline via coordinate fallback)
            if (Geocoder.isPresent()) {
                val geocoder = Geocoder(this, Locale.getDefault())
                clusters.take(30).forEach { cluster ->
                    try {
                        @Suppress("DEPRECATION")
                        val res = geocoder.getFromLocation(cluster.lat, cluster.lon, 1)
                        val addr = res?.firstOrNull()
                        if (addr != null) {
                            val city = addr.locality ?: addr.subAdminArea ?: addr.adminArea
                            val country = addr.countryName
                            val pretty = listOfNotNull(city, country).distinct().joinToString(", ")
                            if (pretty.isNotBlank()) cluster.name = pretty
                        }
                    } catch (_: Exception) {}
                }
            }

            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                busyView.visibility = View.GONE
                places.clear()
                places.addAll(clusters)
                showPlacesGrid()
            }
        }
    }

    private fun readGps(file: File): DoubleArray? {
        return try {
            val exif = ExifInterface(file.absolutePath)
            exif.latLong
        } catch (_: Exception) {
            null
        }
    }

    private fun haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).pow(2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2)
        return 2 * r * asin(sqrt(a.coerceIn(0.0, 1.0)))
    }

    private fun showPlacesGrid() {
        activePlace = null
        selected.clear()
        bottomDock.visibility = View.GONE

        titleTv.text = "Photo Places"
        val totalTagged = places.sumOf { it.files.size }
        subTv.text = if (places.isEmpty()) "No GPS-tagged photos found" else "${places.size} places · $totalTagged geo-tagged photos"

        actionPrimary.visibility = View.VISIBLE
        actionPrimary.text = "Rescan"
        actionPrimary.setOnClickListener { scanPlaces() }
        actionSecondary.visibility = View.GONE

        if (places.isEmpty()) {
            summaryBar.visibility = View.GONE
            recycler.visibility = View.GONE
            emptyView.visibility = View.VISIBLE
        } else {
            emptyView.visibility = View.GONE
            summaryBar.visibility = View.VISIBLE
            summaryText.text = "📍 ${places.size} locations discovered across $totalTagged photos"
            openMapBtn.visibility = View.GONE
            recycler.visibility = View.VISIBLE
            recycler.layoutManager = GridLayoutManager(this, 2)
            recycler.adapter = PlacesAdapter()
        }
    }

    private fun showPlaceDetail(place: PlaceCluster) {
        activePlace = place
        val existing = place.files.filter { it.exists() }
        titleTv.text = place.name
        subTv.text = if (selected.isNotEmpty()) "${selected.size} selected"
        else "${existing.size} photos · ${String.format(Locale.US, "%.4f, %.4f", place.lat, place.lon)}"

        summaryBar.visibility = View.VISIBLE
        summaryText.text = "📍 ${place.name} (${existing.size} shots)"
        openMapBtn.visibility = View.VISIBLE
        openMapBtn.setOnClickListener {
            try {
                val uri = Uri.parse("geo:${place.lat},${place.lon}?q=${place.lat},${place.lon}(${Uri.encode(place.name)})")
                startActivity(Intent(Intent.ACTION_VIEW, uri))
            } catch (_: Exception) {
                PremiumToast.make(this, "No map app found", Toast.LENGTH_SHORT).show()
            }
        }

        actionPrimary.visibility = View.VISIBLE
        actionPrimary.text = if (selected.size == existing.size && existing.isNotEmpty()) "Clear" else "Select All"
        actionPrimary.setOnClickListener {
            if (selected.size == existing.size) selected.clear()
            else {
                selected.clear()
                existing.forEach { selected.add(it.absolutePath) }
            }
            showPlaceDetail(place)
        }
        actionSecondary.visibility = View.GONE

        recycler.layoutManager = GridLayoutManager(this, 3)
        recycler.adapter = PlacePhotosAdapter(existing)
        renderDock()
    }

    private fun renderDock() {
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
            activePlace?.let { showPlaceDetail(it) }
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        io.shutdownNow()
        super.onDestroy()
    }

    inner class PlacesAdapter : RecyclerView.Adapter<PlacesAdapter.VH>() {
        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val cover: ImageView = v.findViewById(R.id.albumCover)
            val count: TextView = v.findViewById(R.id.albumCountBadge)
            val name: TextView = v.findViewById(R.id.albumName)
            val meta: TextView = v.findViewById(R.id.albumMeta)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_smart_album, parent, false))

        override fun getItemCount() = places.size

        override fun onBindViewHolder(h: VH, pos: Int) {
            val p = places[pos]
            val coverFile = p.files.firstOrNull { it.exists() }
            if (coverFile != null) {
                Glide.with(this@StudioPhotoMapActivity).load(coverFile).centerCrop().into(h.cover)
            }
            h.count.text = "📍 ${p.files.size}"
            h.name.text = p.name
            h.meta.text = String.format(Locale.US, "%.2f°, %.2f° · %s", p.lat, p.lon, Media.formatBytes(p.files.sumOf { it.length() }))
            UiPolish.attachSpringPress(h.itemView, 0.96f)
            h.itemView.setOnClickListener { showPlaceDetail(p) }
        }
    }

    inner class PlacePhotosAdapter(private val files: List<File>) : RecyclerView.Adapter<PlacePhotosAdapter.VH>() {
        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val thumb: ImageView = v.findViewById(R.id.studioThumb)
            val check: ImageView = v.findViewById(R.id.studioCheck)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_studio_photo, parent, false))

        override fun getItemCount() = files.size

        override fun onBindViewHolder(h: VH, pos: Int) {
            val f = files[pos]
            Glide.with(this@StudioPhotoMapActivity).load(f).centerCrop().into(h.thumb)
            val isSel = selected.contains(f.absolutePath)
            h.check.visibility = if (selected.isNotEmpty()) View.VISIBLE else View.GONE
            h.check.alpha = if (isSel) 1f else 0.35f
            h.thumb.alpha = if (isSel) 0.72f else 1f

            h.itemView.setOnClickListener {
                if (selected.isNotEmpty()) {
                    if (isSel) selected.remove(f.absolutePath) else selected.add(f.absolutePath)
                    notifyItemChanged(pos)
                    subTv.text = "${selected.size} selected"
                    renderDock()
                } else {
                    LocalMediaViewerActivity.open(this@StudioPhotoMapActivity, files.map { it.absolutePath }, pos)
                }
            }
            h.itemView.setOnLongClickListener {
                if (isSel) selected.remove(f.absolutePath) else selected.add(f.absolutePath)
                notifyDataSetChanged()
                subTv.text = "${selected.size} selected"
                renderDock()
                true
            }
        }
    }
}
