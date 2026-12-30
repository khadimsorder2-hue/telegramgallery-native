package com.md.clouddrive

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.location.Geocoder
import android.os.Bundle
import android.os.Environment
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.exifinterface.media.ExifInterface
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import java.io.File
import java.util.Locale

/**
 * Ente-inspired Photo Places Explorer (v35.5):
 * Groups camera photos by EXIF GPS coordinates using native Android Geocoder (no Maps API key required).
 */
class PlacesGalleryActivity : AppCompatActivity() {

    companion object {
        fun open(ctx: Context) {
            ctx.startActivity(Intent(ctx, PlacesGalleryActivity::class.java))
        }
    }

    data class PlaceGroup(val name: String, val paths: List<String>)

    private lateinit var subtitle: TextView
    private lateinit var progress: ProgressBar
    private lateinit var recycler: RecyclerView
    private lateinit var emptyView: TextView
    private val groups = mutableListOf<PlaceGroup>()
    private val adapter = PlaceAdapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        setContentView(R.layout.activity_places_gallery)

        subtitle = findViewById(R.id.pgSubtitle)
        progress = findViewById(R.id.pgProgress)
        recycler = findViewById(R.id.pgRecycler)
        emptyView = findViewById(R.id.pgEmpty)

        findViewById<View>(R.id.pgBackBtn).setOnClickListener { finish() }
        recycler.layoutManager = LinearLayoutManager(this)
        recycler.adapter = adapter
        ThemeHelper.applyActivitySkin(this)
        scanPlacesAsync()
    }

    private fun scanPlacesAsync() {
        Thread {
            val root = Environment.getExternalStorageDirectory()
            val camDirs = listOf(File(root, "DCIM/Camera"), File(root, "DCIM"), File(root, "Pictures"))
            val buckets = LinkedHashMap<String, MutableList<String>>()
            val coordNames = HashMap<String, String>()
            val geocoder = try { Geocoder(this, Locale.getDefault()) } catch (_: Exception) { null }

            var scanned = 0
            for (d in camDirs) {
                val list = d.listFiles()?.filter {
                    it.isFile && it.extension.lowercase() in setOf("jpg", "jpeg", "webp", "heic")
                }?.sortedByDescending { it.lastModified() } ?: continue
                for (f in list) {
                    if (scanned >= 220) break
                    scanned++
                    try {
                        val ll = ExifInterface(f.absolutePath).latLong ?: continue
                        val cellKey = String.format(Locale.US, "%.1f,%.1f", ll[0], ll[1])
                        val placeName = coordNames.getOrPut(cellKey) {
                            resolvePlaceName(geocoder, ll[0], ll[1], cellKey)
                        }
                        buckets.getOrPut(placeName) { mutableListOf() }.add(f.absolutePath)
                    } catch (_: Exception) {}
                }
            }

            val result = buckets.entries
                .map { PlaceGroup(it.key, it.value) }
                .sortedByDescending { it.paths.size }

            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                progress.visibility = View.GONE
                groups.clear(); groups.addAll(result)
                subtitle.text = "${groups.size} location(s) discovered"
                emptyView.visibility = if (groups.isEmpty()) View.VISIBLE else View.GONE
                adapter.notifyDataSetChanged()
            }
        }.start()
    }

    @Suppress("DEPRECATION")
    private fun resolvePlaceName(geocoder: Geocoder?, lat: Double, lon: Double, fallback: String): String {
        if (geocoder == null) return "📍 $fallback"
        return try {
            val addrs = geocoder.getFromLocation(lat, lon, 1)
            val a = addrs?.firstOrNull()
            val parts = listOfNotNull(a?.locality ?: a?.subAdminArea, a?.countryName).distinct()
            if (parts.isNotEmpty()) parts.joinToString(", ") else "📍 $fallback"
        } catch (_: Exception) {
            "📍 $fallback"
        }
    }

    inner class PlaceAdapter : RecyclerView.Adapter<PlaceAdapter.VH>() {
        inner class VH(val row: LinearLayout, val thumb: ImageView, val title: TextView, val sub: TextView) : RecyclerView.ViewHolder(row)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val dp = resources.displayMetrics.density
            val light = ThemeHelper.isLight(this@PlacesGalleryActivity)
            val row = LinearLayout(this@PlacesGalleryActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((8 * dp).toInt(), (10 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt())
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            val thumb = ImageView(this@PlacesGalleryActivity).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                layoutParams = LinearLayout.LayoutParams((58 * dp).toInt(), (58 * dp).toInt()).apply {
                    marginEnd = (12 * dp).toInt()
                }
            }
            val col = LinearLayout(this@PlacesGalleryActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val t = TextView(this@PlacesGalleryActivity).apply {
                textSize = 15f; setTypeface(null, Typeface.BOLD)
                setTextColor(if (light) ThemeHelper.TEXT_PRIMARY_LIGHT else Color.WHITE)
            }
            val s = TextView(this@PlacesGalleryActivity).apply {
                textSize = 12f
                setTextColor(if (light) ThemeHelper.TEXT_SECONDARY_LIGHT else Color.parseColor("#8FA0B5"))
            }
            col.addView(t); col.addView(s)
            row.addView(thumb); row.addView(col)
            return VH(row, thumb, t, s)
        }

        override fun getItemCount(): Int = groups.size

        override fun onBindViewHolder(h: VH, position: Int) {
            val g = groups[position]
            h.title.text = "📍 ${g.name}"
            h.sub.text = "${g.paths.size} photo(s)"
            Glide.with(this@PlacesGalleryActivity).load(File(g.paths.first())).override(180, 180).centerCrop().into(h.thumb)
            UiPolish.attachSpringPress(h.row, 0.97f)
            h.row.setOnClickListener {
                LocalMediaViewerActivity.open(this@PlacesGalleryActivity, g.paths, 0, h.thumb)
            }
        }
    }
}
