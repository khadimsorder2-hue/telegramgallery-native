package com.md.clouddrive

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AppCompatActivity

/**
 * Cloud Storage Analytics Breakdown (v35.7):
 * Visualizes indexed Telegram Cloud storage usage by Channel, Nested Subfolder,
 * and Media Type (Videos / Photos / Audio / Archives / Docs) with proportional bars.
 */
class CloudAnalyticsActivity : AppCompatActivity() {

    companion object {
        fun open(ctx: Context) {
            ctx.startActivity(Intent(ctx, CloudAnalyticsActivity::class.java))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        val dp = resources.displayMetrics.density
        val isLight = ThemeHelper.isLight(this)
        val bg = if (isLight) ThemeHelper.BG_LIGHT else Color.parseColor("#080E16")
        val cardBg = if (isLight) ThemeHelper.SURFACE_TONAL_LIGHT else Color.parseColor("#111C2A")
        val txtPrimary = if (isLight) ThemeHelper.TEXT_PRIMARY_LIGHT else Color.WHITE
        val txtSec = if (isLight) ThemeHelper.TEXT_SECONDARY_LIGHT else Color.parseColor("#94A3B8")

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((8 * dp).toInt(), (10 * dp).toInt(), (14 * dp).toInt(), (10 * dp).toInt())
        }
        top.addView(ImageButton(this).apply {
            setImageResource(R.drawable.ic_back)
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener { finish() }
            layoutParams = LinearLayout.LayoutParams((42 * dp).toInt(), (42 * dp).toInt())
        })
        top.addView(TextView(this).apply {
            text = "Cloud Storage Analytics"
            setTextColor(txtPrimary)
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
        })
        root.addView(top)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * dp).toInt(), (6 * dp).toInt(), (16 * dp).toInt(), (28 * dp).toInt())
        }
        scroll.addView(body)
        root.addView(scroll)

        val all = CloudIndexCache.loadAllEntries(this)
        val totalBytes = all.sumOf { it.sizeBytes }.coerceAtLeast(1L)
        val folderNames = HashMap<Long, String>().apply {
            put(0L, "Saved Messages")
            Prefs.folders(this@CloudAnalyticsActivity).forEach { put(it.chatId, it.title) }
        }

        body.addView(TextView(this).apply {
            text = if (all.isEmpty()) "Open your Cloud Folders once to populate instant offline analytics."
            else "☁️ Total Indexed Cloud: ${Media.formatBytes(all.sumOf { it.sizeBytes })} across ${all.size} files"
            setTextColor(Color.parseColor("#00D4A8"))
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setPadding(0, 0, 0, (14 * dp).toInt())
        })

        fun addBarRow(label: String, bytes: Long, count: Int, barColor: String) {
            val pct = ((bytes * 100L) / totalBytes).toInt().coerceIn(2, 100)
            val wrap = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(cardBg)
                setPadding((12 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (8 * dp).toInt() }
            }
            wrap.addView(TextView(this).apply {
                text = "$label  •  ${Media.formatBytes(bytes)} ($count files)"
                setTextColor(txtPrimary)
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
            })
            val barTrack = FrameLayout(this).apply {
                setBackgroundColor(Color.parseColor("#1E293B"))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, (8 * dp).toInt()
                ).apply { topMargin = (6 * dp).toInt() }
            }
            val barFill = View(this).apply {
                setBackgroundColor(Color.parseColor(barColor))
                layoutParams = FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT)
            }
            barTrack.addView(barFill)
            barTrack.post {
                val lp = barFill.layoutParams
                lp.width = (barTrack.width * pct) / 100
                barFill.layoutParams = lp
            }
            wrap.addView(barTrack)
            body.addView(wrap)
        }

        if (all.isNotEmpty()) {
            // Breakdown by File Type
            body.addView(TextView(this).apply {
                text = "By File Type"
                setTextColor(txtSec); textSize = 12.5f; setTypeface(null, Typeface.BOLD)
                setPadding(0, (4 * dp).toInt(), 0, (6 * dp).toInt())
            })
            val byType = all.groupBy { e ->
                when {
                    e.mimeType.startsWith("video/") -> "🎬 Videos"
                    e.mimeType.startsWith("image/") -> "🖼️ Photos"
                    e.mimeType.startsWith("audio/") -> "🎵 Audio"
                    Media.Item.isArchiveName(e.fileName) -> "🗜️ Archives"
                    else -> "📄 Documents & APKs"
                }
            }.entries.sortedByDescending { it.value.sumOf { e -> e.sizeBytes } }
            val colors = listOf("#38BDF8", "#00D4A8", "#F59E0B", "#EC4899", "#8B5CF6")
            byType.forEachIndexed { idx, (k, v) ->
                addBarRow(k, v.sumOf { it.sizeBytes }, v.size, colors[idx % colors.size])
            }

            // Breakdown by Channel
            body.addView(TextView(this).apply {
                text = "By Telegram Channel"
                setTextColor(txtSec); textSize = 12.5f; setTypeface(null, Typeface.BOLD)
                setPadding(0, (12 * dp).toInt(), 0, (6 * dp).toInt())
            })
            val byChat = all.groupBy { it.chatId }.entries.sortedByDescending { it.value.sumOf { e -> e.sizeBytes } }
            for ((cid, list) in byChat) {
                addBarRow("📁 ${folderNames[cid] ?: "Channel $cid"}", list.sumOf { it.sizeBytes }, list.size, "#2AABEE")
            }

            // Breakdown by Nested Subfolder
            val subEntries = all.filter { it.subPath.isNotBlank() }
            if (subEntries.isNotEmpty()) {
                body.addView(TextView(this).apply {
                    text = "By Nested Subfolder"
                    setTextColor(txtSec); textSize = 12.5f; setTypeface(null, Typeface.BOLD)
                    setPadding(0, (12 * dp).toInt(), 0, (6 * dp).toInt())
                })
                val bySub = subEntries.groupBy { it.subPath }.entries.sortedByDescending { it.value.sumOf { e -> e.sizeBytes } }
                for ((sp, list) in bySub.take(15)) {
                    addBarRow("📂 /$sp", list.sumOf { it.sizeBytes }, list.size, "#10B981")
                }
            }
        }

        setContentView(root)
        ThemeHelper.applyActivitySkin(this)
    }
}
