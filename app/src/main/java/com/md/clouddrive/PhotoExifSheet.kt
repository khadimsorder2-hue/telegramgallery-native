package com.md.clouddrive

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.util.Patterns
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.exifinterface.media.ExifInterface
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Premium Photo EXIF / Metadata & Live OCR Smart Action Sheet (v27.0):
 * - Triggered by swiping UP on any photo in ViewerActivity or tapping EXIF / Scan Text.
 * - Shows Camera Make/Model, Resolution, File Size, Aperture, ISO, Shutter, Focal Length,
 *   Capture Date, and GPS Location with 1-tap Google Maps jump.
 * - Includes Live ML Kit OCR with 1-tap Copy All, Open Link, Call Number, Email, and Telegram AI Translate.
 */
object PhotoExifSheet {

    fun show(activity: Activity, item: Media.Item, localPath: String?) {
        val dialog = BottomSheetDialog(activity)
        val dp = activity.resources.displayMetrics.density
        fun Int.dp() = (this * dp).toInt()

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_bottom_sheet)
            setPadding(18.dp(), 14.dp(), 18.dp(), 24.dp())
        }

        // Handle bar
        root.addView(View(activity).apply {
            layoutParams = LinearLayout.LayoutParams(42.dp(), 4.dp()).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = 14.dp()
            }
            background = GradientDrawable().apply {
                cornerRadius = 4.dp().toFloat()
                setColor(0x44FFFFFF)
            }
        })

        // Header
        val titleRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 12.dp() }
        }
        val titleCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(activity).apply {
            text = "Photo Details & EXIF"
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
        })
        titleCol.addView(TextView(activity).apply {
            text = item.fileName()
            textSize = 12f
            setTextColor(Color.parseColor("#8FA3B5"))
            maxLines = 1
        })
        titleRow.addView(titleCol)

        // Quick Live OCR Button in header
        val ocrBtn = TextView(activity).apply {
            text = "📝 Scan Text"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#00D4A8"))
            setBackgroundResource(R.drawable.bg_pill_button_tonal)
            setPadding(12.dp(), 6.dp(), 12.dp(), 6.dp())
            setOnClickListener {
                dialog.dismiss()
                if (!localPath.isNullOrEmpty() && File(localPath).exists()) {
                    showLiveOcrSheet(activity, localPath)
                } else {
                    PremiumToast.make(activity, "Wait for photo to finish loading first", Toast.LENGTH_SHORT).show()
                }
            }
        }
        UiPolish.attachSpringPress(ocrBtn, 0.95f)
        val vsBtn = TextView(activity).apply {
            text = "🔍 Search"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#38BDF8"))
            setBackgroundResource(R.drawable.bg_pill_button_tonal)
            setPadding(10.dp(), 6.dp(), 10.dp(), 6.dp())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = 6.dp() }
            setOnClickListener {
                dialog.dismiss()
                val fid = item.mainFile()?.id ?: 0
                if (!localPath.isNullOrEmpty() && File(localPath).exists()) {
                    VisualSearchWebActivity.open(activity, localPath, "yandex", item.fileName())
                } else if (fid != 0) {
                    VisualSearchWebActivity.openCloud(activity, item.chatId, item.messageId, fid, localPath, item.fileName(), "yandex")
                } else {
                    PremiumToast.make(activity, "Photo not ready for search yet", Toast.LENGTH_SHORT).show()
                }
            }
        }
        UiPolish.attachSpringPress(vsBtn, 0.95f)
        titleRow.addView(vsBtn)
        titleRow.addView(ocrBtn)
        root.addView(titleRow)

        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val scroll = ScrollView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            addView(content)
        }
        root.addView(scroll)

        fun addInfoRow(icon: String, label: String, value: String) {
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_settings_row)
                setPadding(12.dp(), 10.dp(), 12.dp(), 10.dp())
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = 7.dp() }
            }
            row.addView(TextView(activity).apply {
                text = icon
                textSize = 15f
                layoutParams = LinearLayout.LayoutParams(28.dp(), ViewGroup.LayoutParams.WRAP_CONTENT)
            })
            val col = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            col.addView(TextView(activity).apply {
                text = label
                textSize = 11f
                setTextColor(Color.parseColor("#8B9CB0"))
            })
            col.addView(TextView(activity).apply {
                text = value
                textSize = 13.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)
            })
            row.addView(col)
            content.addView(row)
        }

        // Basic file metadata
        val dateStr = if (item.date > 0) {
            SimpleDateFormat("EEE, dd MMM yyyy • hh:mm a", Locale.getDefault()).format(Date(item.date * 1000L))
        } else "Unknown"
        addInfoRow("📅", "Uploaded / Captured", dateStr)

        val fObj = localPath?.let { File(it) }?.takeIf { it.exists() }
        val fileBytes = fObj?.length() ?: item.sizeBytes()
        val dims = item.dimensions()
        var width = dims?.first ?: 0
        var height = dims?.second ?: 0
        if ((width <= 0 || height <= 0) && fObj != null) {
            try {
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(fObj.absolutePath, opts)
                if (opts.outWidth > 0) width = opts.outWidth
                if (opts.outHeight > 0) height = opts.outHeight
            } catch (_: Exception) {}
        }
        val mp = if (width > 0 && height > 0) String.format(Locale.US, " (%.1f MP)", (width.toLong() * height.toLong()) / 1_000_000.0) else ""
        val dimText = if (width > 0 && height > 0) "${width} × ${height}$mp  •  ${Media.formatBytes(fileBytes)}" else Media.formatBytes(fileBytes)
        addInfoRow("🖼️", "Resolution & Size", dimText)

        // Parse EXIF if local file is available
        var gpsLatLon: DoubleArray? = null
        if (fObj != null) {
            try {
                val exif = ExifInterface(fObj.absolutePath)
                val make = exif.getAttribute(ExifInterface.TAG_MAKE)?.trim()
                val model = exif.getAttribute(ExifInterface.TAG_MODEL)?.trim()
                val camera = listOfNotNull(make, model).distinct().joinToString(" ").trim()
                if (camera.isNotEmpty()) {
                    addInfoRow("📷", "Camera Device", camera)
                }

                val fNum = exif.getAttribute(ExifInterface.TAG_F_NUMBER)?.toDoubleOrNull()?.let { String.format(Locale.US, "f/%.1f", it) }
                @Suppress("DEPRECATION")
                val isoFallback = exif.getAttribute(ExifInterface.TAG_ISO_SPEED_RATINGS)
                val iso = exif.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY) ?: isoFallback
                val isoLabel = iso?.takeIf { it.isNotBlank() }?.let { "ISO $it" }
                val exp = exif.getAttribute(ExifInterface.TAG_EXPOSURE_TIME)?.toDoubleOrNull()?.let { e ->
                    if (e > 0 && e < 1.0) "1/${(1.0 / e).toInt()}s" else String.format(Locale.US, "%.2fs", e)
                }
                val focal = exif.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, -1.0).takeIf { it > 0 }
                    ?.let { String.format(Locale.US, "%.1fmm", it) }
                val optics = listOfNotNull(fNum, exp, focal, isoLabel).joinToString("  •  ")
                if (optics.isNotEmpty()) {
                    addInfoRow("⚙️", "Lens & Exposure", optics)
                }

                val origDate = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
                if (!origDate.isNullOrBlank()) {
                    addInfoRow("🕒", "Original EXIF Time", origDate)
                }

                gpsLatLon = exif.latLong
            } catch (_: Exception) {}
        }

        if (gpsLatLon != null && gpsLatLon.size == 2) {
            val lat = gpsLatLon[0]
            val lon = gpsLatLon[1]
            addInfoRow("📍", "GPS Coordinates", String.format(Locale.US, "%.5f, %.5f", lat, lon))

            val mapBtn = TextView(activity).apply {
                text = "🗺️ Open Location in Google Maps"
                gravity = Gravity.CENTER
                textSize = 13.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)
                setBackgroundResource(R.drawable.bg_pill_button_primary)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 44.dp()
                ).apply { topMargin = 6.dp() }
                setOnClickListener {
                    try {
                        val uri = Uri.parse("geo:$lat,$lon?q=$lat,$lon(${Uri.encode(item.fileName())})")
                        activity.startActivity(Intent(Intent.ACTION_VIEW, uri))
                    } catch (_: Exception) {
                        val web = Uri.parse("https://maps.google.com/?q=$lat,$lon")
                        try { activity.startActivity(Intent(Intent.ACTION_VIEW, web)) } catch (_: Exception) {}
                    }
                }
            }
            UiPolish.attachSpringPress(mapBtn, 0.97f)
            content.addView(mapBtn)
        }

        ThemeHelper.applyLightToDialog(activity, root)
        dialog.setContentView(root)
        dialog.show()
    }

    /**
     * Live On-Device ML Kit OCR Scanner with Smart Action Chips (Copy, Open URL, Call, Email, Translate).
     */
    fun showLiveOcrSheet(activity: Activity, localPath: String) {
        PremiumToast.make(activity, "Scanning text in photo…", Toast.LENGTH_SHORT).show()
        try {
            val image = InputImage.fromFilePath(activity, Uri.fromFile(File(localPath)))
            val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            recognizer.process(image)
                .addOnSuccessListener { visionText ->
                    if (activity.isFinishing || activity.isDestroyed) return@addOnSuccessListener
                    val fullText = visionText.text.trim()
                    if (fullText.isEmpty()) {
                        PremiumToast.make(activity, "No readable text detected in this photo", Toast.LENGTH_SHORT).show()
                        return@addOnSuccessListener
                    }
                    presentOcrResultDialog(activity, fullText)
                }
                .addOnFailureListener {
                    if (activity.isFinishing || activity.isDestroyed) return@addOnFailureListener
                    PremiumToast.make(activity, "Could not scan text from photo", Toast.LENGTH_SHORT).show()
                }
                .addOnCompleteListener {
                    try { recognizer.close() } catch (_: Exception) {}
                }
        } catch (_: Exception) {
            PremiumToast.make(activity, "Unable to read photo for OCR", Toast.LENGTH_SHORT).show()
        }
    }

    private fun presentOcrResultDialog(activity: Activity, extractedText: String) {
        val dialog = BottomSheetDialog(activity)
        val dp = activity.resources.displayMetrics.density
        fun Int.dp() = (this * dp).toInt()

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_bottom_sheet)
            setPadding(18.dp(), 14.dp(), 18.dp(), 22.dp())
        }

        root.addView(View(activity).apply {
            layoutParams = LinearLayout.LayoutParams(42.dp(), 4.dp()).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = 14.dp()
            }
            background = GradientDrawable().apply {
                cornerRadius = 4.dp().toFloat()
                setColor(0x44FFFFFF)
            }
        })

        root.addView(TextView(activity).apply {
            text = "📝 Live Text Detected"
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
        })
        root.addView(TextView(activity).apply {
            text = "Long-press text to select specific words, or tap a smart action below"
            textSize = 12f
            setTextColor(Color.parseColor("#8FA3B5"))
            setPadding(0, 2.dp(), 0, 12.dp())
        })

        // Selectable Text Box
        val textScroll = ScrollView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 190.dp()
            )
            setBackgroundResource(R.drawable.bg_glass_card)
            setPadding(14.dp(), 12.dp(), 14.dp(), 12.dp())
        }
        val textView = TextView(activity).apply {
            text = extractedText
            textSize = 14f
            setTextColor(Color.WHITE)
            setTextIsSelectable(true)
            setLineSpacing(4f, 1.1f)
        }
        textScroll.addView(textView)
        root.addView(textScroll)

        // Smart Detected Chips (URLs, Phones, Emails)
        val smartActions = mutableListOf<Triple<String, String, () -> Unit>>()
        val urlMatcher = Patterns.WEB_URL.matcher(extractedText)
        if (urlMatcher.find()) {
            val rawUrl = urlMatcher.group() ?: ""
            val url = if (rawUrl.startsWith("http://") || rawUrl.startsWith("https://")) rawUrl else "https://$rawUrl"
            smartActions.add(Triple("🌐", "Open Link") {
                try { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (_: Exception) {}
            })
        }
        val emailMatcher = Patterns.EMAIL_ADDRESS.matcher(extractedText)
        if (emailMatcher.find()) {
            val em = emailMatcher.group() ?: ""
            smartActions.add(Triple("✉️", "Email $em") {
                try { activity.startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:$em"))) } catch (_: Exception) {}
            })
        }
        val phoneMatcher = Patterns.PHONE.matcher(extractedText)
        if (phoneMatcher.find()) {
            val ph = phoneMatcher.group()?.trim() ?: ""
            if (ph.count { it.isDigit() } >= 7) {
                smartActions.add(Triple("📞", "Call $ph") {
                    try { activity.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$ph"))) } catch (_: Exception) {}
                })
            }
        }

        if (smartActions.isNotEmpty()) {
            val chipRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, 10.dp(), 0, 4.dp())
            }
            for ((icon, label, action) in smartActions) {
                val chip = TextView(activity).apply {
                    text = "$icon $label"
                    textSize = 12f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(Color.WHITE)
                    setBackgroundResource(R.drawable.bg_chip_active)
                    setPadding(12.dp(), 7.dp(), 12.dp(), 7.dp())
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = 8.dp() }
                    setOnClickListener { action() }
                }
                UiPolish.attachSpringPress(chip, 0.95f)
                chipRow.addView(chip)
            }
            root.addView(HorizontalScrollView(activity).apply {
                isHorizontalScrollBarEnabled = false
                addView(chipRow)
            })
        }

        // Bottom Action Row: Copy All + Share Text
        val btnRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 12.dp() }
        }

        val copyBtn = TextView(activity).apply {
            text = "📋 Copy All"
            gravity = Gravity.CENTER
            textSize = 13.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            setBackgroundResource(R.drawable.bg_pill_button_primary)
            layoutParams = LinearLayout.LayoutParams(0, 44.dp(), 1f).apply { marginEnd = 8.dp() }
            setOnClickListener {
                val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("TeleCloud OCR", extractedText))
                PremiumToast.make(activity, "Copied to clipboard", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
        }
        val shareBtn = TextView(activity).apply {
            text = "📤 Share Text"
            gravity = Gravity.CENTER
            textSize = 13.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#2AABEE"))
            setBackgroundResource(R.drawable.bg_pill_button_tonal)
            layoutParams = LinearLayout.LayoutParams(0, 44.dp(), 1f)
            setOnClickListener {
                val i = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, extractedText)
                }
                activity.startActivity(Intent.createChooser(i, "Share extracted text"))
            }
        }
        UiPolish.attachSpringPress(copyBtn, 0.97f)
        UiPolish.attachSpringPress(shareBtn, 0.97f)
        btnRow.addView(copyBtn)
        btnRow.addView(shareBtn)
        root.addView(btnRow)

        ThemeHelper.applyLightToDialog(activity, root)
        dialog.setContentView(root)
        dialog.show()
    }
}
