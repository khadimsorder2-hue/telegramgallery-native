package com.md.clouddrive

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Environment
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import java.io.File

/**
 * Nextcloud Blik-inspired Smart Screenshot Organizer & SHA-256 Duplicate Cleaner (v35.5).
 */
class ScreenshotManagerActivity : AppCompatActivity() {

    companion object {
        fun open(ctx: Context) {
            ctx.startActivity(Intent(ctx, ScreenshotManagerActivity::class.java))
        }
    }

    private lateinit var subtitle: TextView
    private lateinit var recycler: RecyclerView
    private val shots = mutableListOf<File>()
    private val duplicates = mutableListOf<File>()
    private val adapter = ShotAdapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        setContentView(R.layout.activity_screenshot_manager)

        subtitle = findViewById(R.id.smSubtitle)
        recycler = findViewById(R.id.smRecycler)
        findViewById<View>(R.id.smBackBtn).setOnClickListener { finish() }

        findViewById<View>(R.id.smBackupAllBtn).setOnClickListener {
            if (shots.isEmpty()) {
                PremiumToast.make(this, "No screenshots found", Toast.LENGTH_SHORT).show()
            } else {
                CloudFolderPicker.show(this, shots.toList())
            }
        }
        findViewById<View>(R.id.smCleanDupBtn).setOnClickListener {
            if (duplicates.isEmpty()) {
                PremiumToast.make(this, "No exact duplicate screenshots found ✨", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val mb = Media.formatBytes(duplicates.sumOf { it.length() })
            PremiumSheet.showConfirm(
                this,
                "Delete ${duplicates.size} Duplicate(s)?",
                "Exact SHA-256 matches will be removed, freeing $mb.",
                "🧹",
                "Clean Now",
                isDanger = true
            ) {
                var removed = 0
                for (f in duplicates) {
                    if (try { f.delete() } catch (_: Exception) { false }) removed++
                }
                PremiumToast.make(this, "Cleaned $removed duplicate screenshot(s)", Toast.LENGTH_SHORT).show()
                scanScreenshots()
            }
        }

        recycler.layoutManager = GridLayoutManager(this, 3)
        recycler.adapter = adapter
        ThemeHelper.applyActivitySkin(this)
        scanScreenshots()
    }

    private fun scanScreenshots() {
        Thread {
            val root = Environment.getExternalStorageDirectory()
            val dirs = listOf(File(root, "Pictures/Screenshots"), File(root, "DCIM/Screenshots"))
            val found = mutableListOf<File>()
            for (d in dirs) {
                if (d.exists() && d.isDirectory) {
                    d.listFiles()?.filter { it.isFile && !it.name.startsWith(".") }?.let { found.addAll(it) }
                }
            }
            found.sortByDescending { it.lastModified() }

            // Exact SHA-256 duplicate detection
            val seenHashes = HashSet<String>()
            val dups = mutableListOf<File>()
            for (f in found) {
                val h = try { ChecksumHelper.digestFile(f, "SHA-256") } catch (_: Exception) { continue }
                if (!seenHashes.add(h)) dups.add(f)
            }

            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                shots.clear(); shots.addAll(found)
                duplicates.clear(); duplicates.addAll(dups)
                val totalSz = Media.formatBytes(shots.sumOf { it.length() })
                subtitle.text = "${shots.size} screenshots ($totalSz)  •  ${duplicates.size} exact duplicate(s)"
                adapter.notifyDataSetChanged()
            }
        }.start()
    }

    inner class ShotAdapter : RecyclerView.Adapter<ShotAdapter.VH>() {
        inner class VH(val iv: ImageView) : RecyclerView.ViewHolder(iv)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val dp = resources.displayMetrics.density
            val iv = ImageView(this@ScreenshotManagerActivity).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                layoutParams = ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (145 * dp).toInt()).apply {
                    setMargins((3 * dp).toInt(), (3 * dp).toInt(), (3 * dp).toInt(), (3 * dp).toInt())
                }
            }
            return VH(iv)
        }

        override fun getItemCount(): Int = shots.size

        override fun onBindViewHolder(h: VH, position: Int) {
            val f = shots[position]
            Glide.with(this@ScreenshotManagerActivity).load(f).override(280, 280).centerCrop().into(h.iv)
            h.iv.setOnClickListener {
                LocalMediaViewerActivity.open(this@ScreenshotManagerActivity, shots.map { it.absolutePath }, position, h.iv)
            }
        }
    }
}
