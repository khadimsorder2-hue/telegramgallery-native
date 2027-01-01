package com.md.clouddrive

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.view.Gravity
import android.view.ViewGroup
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.io.FileOutputStream

/**
 * Smart On-Device Media & Privacy Hub (v35.7):
 * - Immich-style Smart Free Up Space (backed-up local media cleanup)
 * - Perceptual dHash Visual Burst Duplicate Finder
 * - 1-Tap EXIF Privacy Scrubber (strips GPS & Camera info)
 * - Multi-Photo -> Single PDF Creator
 * - Offline ML Kit Receipt / Screenshot OCR Text Search
 */
class SmartMediaToolsActivity : AppCompatActivity() {

    companion object {
        fun open(ctx: Context) {
            ctx.startActivity(Intent(ctx, SmartMediaToolsActivity::class.java))
        }
    }

    private lateinit var resultContainer: LinearLayout
    private lateinit var statusTv: TextView

    private val pickForPdf = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNullOrEmpty()) return@registerForActivityResult
        statusTv.text = "⏳ Creating multi-page PDF from ${uris.size} photo(s)…"
        Thread {
            val tmpFiles = copyUrisToTemp(uris)
            val pdf = SmartMediaEngine.createPdfFromImages(tmpFiles)
            tmpFiles.forEach { runCatching { it.delete() } }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (pdf != null && pdf.exists()) {
                    statusTv.text = "✅ PDF created: ${pdf.name} (${Media.formatBytes(pdf.length())})"
                    CloudFolderPicker.show(this, listOf(pdf))
                } else {
                    statusTv.text = "❌ Could not create PDF"
                }
            }
        }.start()
    }

    private val pickForExif = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNullOrEmpty()) return@registerForActivityResult
        statusTv.text = "⏳ Scrubbing GPS & camera EXIF from ${uris.size} photo(s)…"
        Thread {
            val tmpFiles = copyUrisToTemp(uris)
            val cleaned = tmpFiles.mapNotNull { SmartMediaEngine.scrubExifCopy(it) }
            tmpFiles.forEach { runCatching { it.delete() } }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                statusTv.text = "✅ Scrubbed ${cleaned.size} photo(s) → Downloads/TeleCloud_Clean/"
                if (cleaned.isNotEmpty()) {
                    PremiumToast.make(this, "Privacy-clean copies saved!", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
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

        // Top Bar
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
            text = "Smart Media & Privacy Tools"
            setTextColor(txtPrimary)
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setPadding((6 * dp).toInt(), 0, 0, 0)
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

        statusTv = TextView(this).apply {
            text = "100% offline on-device intelligence • Zero cloud upload needed"
            setTextColor(Color.parseColor("#00D4A8"))
            textSize = 12.5f
            setPadding(0, 0, 0, (12 * dp).toInt())
        }
        body.addView(statusTv)

        fun addToolTile(emoji: String, title: String, desc: String, onClick: () -> Unit) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundColor(cardBg)
                setPadding((14 * dp).toInt(), (14 * dp).toInt(), (14 * dp).toInt(), (14 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (10 * dp).toInt() }
                setOnClickListener { onClick() }
            }
            row.addView(TextView(this).apply {
                text = emoji; textSize = 26f
                setPadding(0, 0, (12 * dp).toInt(), 0)
            })
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            col.addView(TextView(this).apply {
                text = title; setTextColor(txtPrimary); textSize = 15f; setTypeface(null, Typeface.BOLD)
            })
            col.addView(TextView(this).apply {
                text = desc; setTextColor(txtSec); textSize = 12f
            })
            row.addView(col)
            body.addView(row)
        }

        // 1. Immich-style Smart Free Up Space
        addToolTile("🧹", "Smart Free Up Space", "Safely trash local photos/videos already backed up to Telegram") {
            PremiumSheet.showOptions(
                this, "Smart Free Up Space", "Keeps WhatsApp media safe by default", "🧹",
                listOf(
                    PremiumSheet.OptionItem("Older than 30 days (Recommended)", "Backed up + older than 1 month", "📅"),
                    PremiumSheet.OptionItem("Older than 7 days", "Backed up + older than 1 week", "📆"),
                    PremiumSheet.OptionItem("All backed-up media", "Any age already verified in Telegram", "⚡")
                )
            ) { idx ->
                val days = when (idx) { 0 -> 30; 1 -> 7; else -> 0 }
                statusTv.text = "⏳ Scanning verified Telegram-backed-up local media…"
                Thread {
                    val res = SmartMediaEngine.scanFreeUpSpace(this, olderThanDays = days, keepWhatsApp = true)
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        if (res.candidates.isEmpty()) {
                            statusTv.text = "✅ Nothing to clean — no backed-up files match that cutoff"
                        } else {
                            statusTv.text = "Found ${res.candidates.size} backed-up files (${Media.formatBytes(res.totalBytes)})"
                            PremiumSheet.showConfirm(
                                this,
                                "Free Up ${Media.formatBytes(res.totalBytes)}?",
                                "Moves ${res.candidates.size} already-backed-up file(s) to TeleCloud Local Trash.",
                                "🧹", "Move to Trash", isDanger = true
                            ) {
                                Thread {
                                    var moved = 0
                                    for (f in res.candidates) {
                                        if (LocalTrashManager.moveToTrash(this, f)) moved++
                                    }
                                    runOnUiThread {
                                        statusTv.text = "✅ Freed ${Media.formatBytes(res.totalBytes)} ($moved files moved to Trash)"
                                    }
                                }.start()
                            }
                        }
                    }
                }.start()
            }
        }

        // 2. Perceptual dHash Visual Burst Duplicate Finder
        addToolTile("👯", "Visual Burst Duplicate Finder (dHash)", "Finds near-identical burst shots & resized WhatsApp copies") {
            statusTv.text = "⏳ Computing 64-bit perceptual dHash across your photos…"
            resultContainer.removeAllViews()
            Thread {
                val groups = SmartMediaEngine.findSimilarPhotos(350)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (groups.isEmpty()) {
                        statusTv.text = "✅ No visually similar duplicate photos found"
                    } else {
                        val totalRec = groups.sumOf { it.reclaimableBytes }
                        statusTv.text = "Found ${groups.size} similar photo group(s) • ${Media.formatBytes(totalRec)} reclaimable"
                        for (g in groups.take(25)) {
                            addResultRow(
                                "🖼️ ${g.representative.name} (+${g.duplicates.size} similar)",
                                "Save ${Media.formatBytes(g.reclaimableBytes)} • Tap to trash extras",
                                txtPrimary, txtSec
                            ) {
                                Thread {
                                    g.duplicates.forEach { LocalTrashManager.moveToTrash(this, it) }
                                    runOnUiThread {
                                        PremiumToast.make(this, "Moved ${g.duplicates.size} similar photo(s) to Trash", Toast.LENGTH_SHORT).show()
                                    }
                                }.start()
                            }
                        }
                    }
                }
            }.start()
        }

        // 3. 1-Tap EXIF Privacy Scrubber
        addToolTile("🛡️", "EXIF Privacy Scrubber", "Remove GPS location, camera model & timestamp before sharing") {
            pickForExif.launch(arrayOf("image/*"))
        }

        // 4. Multi-Photo -> Single PDF Creator
        addToolTile("📄", "Photos → Multi-Page PDF", "Combine receipts, notes or ID scans into 1 PDF & upload") {
            pickForPdf.launch(arrayOf("image/*"))
        }

        // 5. Offline ML Kit Receipt/Screenshot OCR Text Search
        addToolTile("🔎", "Offline Screenshot OCR Search", "Search text inside screenshots & receipts (e.g. bKash, Invoice)") {
            PremiumSheet.showInput(
                this, "Offline OCR Photo Search",
                "Uses on-device ML Kit to find text inside your screenshots",
                "e.g. bKash, Transaction, Invoice", "", "Search"
            ) { q ->
                statusTv.text = "⏳ Running offline ML Kit OCR for \"$q\"…"
                resultContainer.removeAllViews()
                Thread {
                    val hits = SmartMediaEngine.searchScreenshotsOcr(this, q)
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        if (hits.isEmpty()) {
                            statusTv.text = "No screenshots matched \"$q\""
                        } else {
                            statusTv.text = "✅ Found ${hits.size} screenshot(s) containing \"$q\""
                            for (h in hits) {
                                addResultRow("📄 ${h.file.name}", "“…${h.snippet}…”", txtPrimary, txtSec) {
                                    CloudFolderPicker.show(this, listOf(h.file))
                                }
                            }
                        }
                    }
                }.start()
            }
        }

        resultContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (8 * dp).toInt(), 0, 0)
        }
        body.addView(resultContainer)

        setContentView(root)
        ThemeHelper.applyActivitySkin(this)
    }

    private fun addResultRow(title: String, sub: String, primary: Int, sec: Int, onClick: () -> Unit) {
        val dp = resources.displayMetrics.density
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((10 * dp).toInt(), (10 * dp).toInt(), (10 * dp).toInt(), (10 * dp).toInt())
            setOnClickListener { onClick() }
        }
        row.addView(TextView(this).apply {
            text = title; setTextColor(primary); textSize = 13.5f; setTypeface(null, Typeface.BOLD)
        })
        row.addView(TextView(this).apply {
            text = sub; setTextColor(sec); textSize = 11.5f; maxLines = 2
        })
        resultContainer.addView(row)
    }

    private fun copyUrisToTemp(uris: List<Uri>): List<File> {
        val dir = File(cacheDir, "smart_tools_tmp").apply { mkdirs() }
        val out = mutableListOf<File>()
        for ((i, u) in uris.withIndex()) {
            try {
                val f = File(dir, "img_${System.currentTimeMillis()}_$i.jpg")
                contentResolver.openInputStream(u)?.use { inp ->
                    FileOutputStream(f).use { inp.copyTo(it) }
                }
                if (f.exists() && f.length() > 0) out.add(f)
            } catch (_: Exception) {}
        }
        return out
    }
}
