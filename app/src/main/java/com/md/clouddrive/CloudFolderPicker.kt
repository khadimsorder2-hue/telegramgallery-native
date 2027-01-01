package com.md.clouddrive

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.core.content.ContextCompat
import com.google.android.material.bottomsheet.BottomSheetDialog
import org.drinkless.tdlib.TdApi
import java.io.File

/**
 * Reusable Cloud Folder Picker Bottom Sheet + Bottom Live Upload Progress Bar Controller (v29.0).
 * - Lets user pick any Telegram Cloud Folder (Saved Messages, custom folders, or create new)
 * - Optional "Original Quality (Document)" switch
 * - Enqueues local file(s) directly into UploadQueue & updates the bottom live progress bar
 */
object CloudFolderPicker {

    fun show(
        activity: Activity,
        files: List<File>,
        onEnqueued: ((folderName: String, chatId: Long) -> Unit)? = null
    ) {
        val validFiles = files.filter { it.exists() && it.isFile }
        if (validFiles.isEmpty()) {
            PremiumToast.make(activity, "No readable files selected", Toast.LENGTH_SHORT).show()
            return
        }

        val dp = activity.resources.displayMetrics.density
        val isLight = ThemeHelper.isLight(activity)
        val sheetBgColor = if (isLight) ThemeHelper.SURFACE_LIGHT else Color.parseColor("#0E1723")
        val tonalBgColor = if (isLight) ThemeHelper.SURFACE_TONAL_LIGHT else Color.parseColor("#141F2E")
        val handleColor = if (isLight) Color.parseColor("#CBD5E1") else Color.parseColor("#33FFFFFF")
        val primaryTxtColor = if (isLight) ThemeHelper.TEXT_PRIMARY_LIGHT else Color.WHITE
        val secondaryTxtColor = if (isLight) ThemeHelper.TEXT_SECONDARY_LIGHT else Color.parseColor("#8B9CB0")

        val dialog = BottomSheetDialog(activity, R.style.Theme_TeleCloud_BottomSheet)
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18 * dp).toInt(), (12 * dp).toInt(), (18 * dp).toInt(), (22 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(sheetBgColor)
                cornerRadii = floatArrayOf(24 * dp, 24 * dp, 24 * dp, 24 * dp, 0f, 0f, 0f, 0f)
            }
        }

        // Drag Handle
        root.addView(View(activity).apply {
            background = GradientDrawable().apply {
                setColor(handleColor)
                cornerRadius = 99f
            }
            layoutParams = LinearLayout.LayoutParams((42 * dp).toInt(), (4 * dp).toInt()).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = (14 * dp).toInt()
            }
        })

        // Title & File Summary
        val totalBytes = validFiles.sumOf { it.length() }
        val summaryText = if (validFiles.size == 1) {
            "${validFiles[0].name} • ${Media.formatBytes(totalBytes)}"
        } else {
            "${validFiles.size} files selected • ${Media.formatBytes(totalBytes)}"
        }

        root.addView(TextView(activity).apply {
            text = activity.getString(R.string.local_pick_cloud_folder_title)
            setTextColor(primaryTxtColor)
            textSize = 17f
            setTypeface(null, Typeface.BOLD)
        })
        root.addView(TextView(activity).apply {
            text = summaryText
            setTextColor(secondaryTxtColor)
            textSize = 12.5f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (3 * dp).toInt(); bottomMargin = (12 * dp).toInt() }
        })

        // Original Quality (As Document) toggle row
        var asDocument = false
        val docRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((14 * dp).toInt(), (10 * dp).toInt(), (14 * dp).toInt(), (10 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(tonalBgColor)
                cornerRadius = 16 * dp
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (12 * dp).toInt() }
        }
        val docTextWrap = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        docTextWrap.addView(TextView(activity).apply {
            text = activity.getString(R.string.local_upload_original_quality)
            setTextColor(primaryTxtColor)
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
        })
        docTextWrap.addView(TextView(activity).apply {
            text = activity.getString(R.string.local_upload_original_sub)
            setTextColor(secondaryTxtColor)
            textSize = 11f
        })
        val docSwitch = Switch(activity).apply {
            isChecked = false
            setOnCheckedChangeListener { _, checked -> asDocument = checked }
        }
        docRow.addView(docTextWrap)
        docRow.addView(docSwitch)
        docRow.setOnClickListener { docSwitch.toggle() }
        root.addView(docRow)

        // Smart Duplicate Upload Guard toggle (ON by default)
        var skipDuplicates = true
        val dupRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((14 * dp).toInt(), (10 * dp).toInt(), (14 * dp).toInt(), (10 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(tonalBgColor)
                cornerRadius = 16 * dp
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (12 * dp).toInt() }
        }
        val dupTextWrap = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        dupTextWrap.addView(TextView(activity).apply {
            text = "Skip already-uploaded duplicates"
            setTextColor(primaryTxtColor)
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
        })
        dupTextWrap.addView(TextView(activity).apply {
            text = "Prevents duplicate cloud backups automatically"
            setTextColor(secondaryTxtColor)
            textSize = 11f
        })
        val dupSwitch = Switch(activity).apply {
            isChecked = true
            setOnCheckedChangeListener { _, checked -> skipDuplicates = checked }
        }
        dupRow.addView(dupTextWrap)
        dupRow.addView(dupSwitch)
        dupRow.setOnClickListener { dupSwitch.toggle() }
        root.addView(dupRow)

        // Optional Nested Subfolder input inside chosen Telegram channel (v35.6)
        var targetSubfolderPath = ""
        val subInput = EditText(activity).apply {
            hint = "Subfolder (optional, e.g. Trips/2027)"
            setTextColor(primaryTxtColor)
            setHintTextColor(secondaryTxtColor)
            textSize = 13f
            isSingleLine = true
            setPadding((14 * dp).toInt(), (10 * dp).toInt(), (14 * dp).toInt(), (10 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(tonalBgColor)
                cornerRadius = 14 * dp
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (12 * dp).toInt() }
        }
        root.addView(subInput)

        // Scrollable Folder List
        val scroll = ScrollView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                // Cap height nicely on small screens
            }
            isVerticalScrollBarEnabled = false
        }
        val listWrap = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(listWrap)

        fun startUploadTo(chatId: Long, folderTitle: String) {
            dialog.dismiss()
            val toUpload = mutableListOf<File>()
            var skipped = 0
            for (f in validFiles) {
                if (skipDuplicates && LocalUploadTracker.statusOf(activity, f) is LocalUploadTracker.Status.Uploaded) {
                    skipped++
                } else {
                    toUpload.add(f)
                }
            }
            if (toUpload.isEmpty()) {
                PremiumToast.make(
                    activity,
                    "All ${validFiles.size} file(s) already backed up — skipped duplicates",
                    Toast.LENGTH_SHORT
                ).show()
                return
            }
            targetSubfolderPath = CloudSubfolderHelper.normalizePath(subInput.text.toString())
            val dirTag = CloudSubfolderHelper.buildDirTag(targetSubfolderPath)
            if (targetSubfolderPath.isNotEmpty()) {
                Prefs.addSubFolder(activity, chatId, targetSubfolderPath)
            }
            for (f in toUpload) {
                UploadQueue.enqueueLocalFile(
                    ctx = activity,
                    file = f,
                    chatId = chatId,
                    asDocument = asDocument,
                    caption = dirTag,
                    destFolderName = if (targetSubfolderPath.isNotEmpty()) "$folderTitle/$targetSubfolderPath" else folderTitle
                )
            }
            UploadQueue.runAll(activity, isSync = false)
            val msg = when {
                skipped > 0 -> "Uploading ${toUpload.size} new • Skipped $skipped duplicate(s)"
                toUpload.size == 1 -> activity.getString(R.string.local_upload_started_one, folderTitle)
                else -> activity.getString(R.string.local_upload_started_many, toUpload.size, folderTitle)
            }
            PremiumToast.make(activity, msg, Toast.LENGTH_SHORT).show()
            onEnqueued?.invoke(folderTitle, chatId)
        }

        fun addFolderRow(emoji: String, title: String, subtitle: String, colorHex: String, onClick: () -> Unit) {
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((8 * dp).toInt(), (10 * dp).toInt(), (10 * dp).toInt(), (10 * dp).toInt())
                background = null
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (4 * dp).toInt() }
                setOnClickListener { onClick() }
            }
            UiPolish.attachSpringPress(row, 0.97f)

            val accent = try { Color.parseColor(colorHex) } catch (_: Exception) {
                ThemeHelper.accentColor(activity)
            }
            val iconCircle = TextView(activity).apply {
                text = emoji
                textSize = 28f
                gravity = Gravity.CENTER
                background = null
                layoutParams = LinearLayout.LayoutParams((46 * dp).toInt(), (46 * dp).toInt()).apply {
                    marginEnd = (12 * dp).toInt()
                }
            }
            val textCol = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            textCol.addView(TextView(activity).apply {
                text = title
                setTextColor(primaryTxtColor)
                textSize = 14.5f
                setTypeface(null, Typeface.BOLD)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            textCol.addView(TextView(activity).apply {
                text = subtitle
                setTextColor(secondaryTxtColor)
                textSize = 11.5f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            val arrow = ImageView(activity).apply {
                setImageResource(R.drawable.ic_cloud_upload)
                imageTintList = ColorStateList.valueOf(accent)
                layoutParams = LinearLayout.LayoutParams((20 * dp).toInt(), (20 * dp).toInt())
            }
            row.addView(iconCircle)
            row.addView(textCol)
            row.addView(arrow)
            listWrap.addView(row)
        }

        // 1. Saved Messages (default vault)
        val savedName = activity.getString(R.string.saved_messages)
        addFolderRow("☁️", savedName, "Telegram default cloud vault", "#2AABEE") {
            startUploadTo(0L, savedName)
        }

        // 2. User's Cloud Folders (pinned first)
        val folders = Prefs.folders(activity).sortedByDescending { it.pinned }
        for (f in folders) {
            val em = f.emoji.ifBlank { "📁" }
            val prefix = if (f.pinned) "📌 " else ""
            val sub = if (f.isUserCreated) "Private Cloud Folder" else "Imported Cloud Channel"
            addFolderRow(em, "$prefix${f.title}", sub, f.colorHex) {
                startUploadTo(f.chatId, f.title)
            }
        }

        // 3. Create New Cloud Folder inline
        addFolderRow(
            "➕",
            activity.getString(R.string.local_create_and_upload),
            "Create a new Telegram folder & upload there",
            "#00D4A8"
        ) {
            dialog.dismiss()
            PremiumSheet.showInput(
                activity,
                activity.getString(R.string.new_cloud_folder),
                "Create a new private Telegram folder and upload right away",
                activity.getString(R.string.folder_name_hint),
                "",
                activity.getString(R.string.create)
            ) { newName ->
                val clean = newName.trim()
                if (clean.isEmpty()) return@showInput
                PremiumToast.make(activity, R.string.creating_folder, Toast.LENGTH_SHORT).show()
                Thread {
                    val req = TdApi.CreateNewSupergroupChat().apply {
                        title = clean
                        isChannel = true
                        description = "TeleCloud folder"
                    }
                    val chat = Td.cast<TdApi.Chat>(Td.sendSync(req, 30))
                    activity.runOnUiThread {
                        if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                        if (chat == null) {
                            PremiumToast.make(activity, R.string.err_td, Toast.LENGTH_LONG).show()
                            return@runOnUiThread
                        }
                        Prefs.addFolder(
                            activity,
                            Prefs.CloudFolder(chat.id, clean, "📁", System.currentTimeMillis(), true)
                        )
                        for (f in validFiles) {
                            UploadQueue.enqueueLocalFile(
                                ctx = activity,
                                file = f,
                                chatId = chat.id,
                                asDocument = asDocument,
                                destFolderName = clean
                            )
                        }
                        UploadQueue.runAll(activity, isSync = false)
                        PremiumToast.make(
                            activity,
                            activity.getString(R.string.local_upload_started_many, validFiles.size, clean),
                            Toast.LENGTH_SHORT
                        ).show()
                        onEnqueued?.invoke(clean, chat.id)
                    }
                }.start()
            }
        }

        root.addView(scroll)
        dialog.setContentView(root)
        dialog.show()
    }
}

/**
 * Reusable controller that binds `layout_live_upload_bar.xml` to UploadQueue live telemetry.
 * Displays live percentage, speed, ETA, destination folder, and pause/resume at the bottom of any screen.
 */
class LiveUploadBarController(
    private val activity: Activity,
    private val onUploadCompleted: (() -> Unit)? = null
) {
    private val dock: View? = activity.findViewById(R.id.liveUploadDock)
    private val icon: ImageView? = activity.findViewById(R.id.liveUpIcon)
    private val title: TextView? = activity.findViewById(R.id.liveUpTitle)
    private val meta: TextView? = activity.findViewById(R.id.liveUpMeta)
    private val pct: TextView? = activity.findViewById(R.id.liveUpPct)
    private val bar: ProgressBar? = activity.findViewById(R.id.liveUpBar)
    private val pauseBtn: ImageButton? = activity.findViewById(R.id.liveUpPauseBtn)

    private val handler = Handler(Looper.getMainLooper())
    private var hideRunnable: Runnable? = null
    private var wasRunning = false
    private var attached = false

    private val listener: (UploadQueue.TransferStats) -> Unit = { stats ->
        render(stats)
    }

    fun attach() {
        if (attached || dock == null) return
        attached = true
        dock.setOnClickListener { UploadActivity.openMonitor(activity) }
        pauseBtn?.setOnClickListener {
            if (UploadQueue.currentStats.isPaused) UploadQueue.resume(activity)
            else UploadQueue.pause()
        }
        UploadQueue.addListener(listener)
    }

    fun detach() {
        if (!attached) return
        attached = false
        hideRunnable?.let { handler.removeCallbacks(it) }
        UploadQueue.removeListener(listener)
    }

    private fun render(stats: UploadQueue.TransferStats) {
        val d = dock ?: return
        if (activity.isFinishing || activity.isDestroyed) return

        val hasPending = UploadQueue.pending(activity).isNotEmpty()
        if (stats.isRunning || hasPending) {
            hideRunnable?.let { handler.removeCallbacks(it) }
            wasRunning = true
            d.visibility = View.VISIBLE

            val dest = stats.destFolderName.ifBlank { activity.getString(R.string.saved_messages) }
            val countStr = if (stats.totalFiles > 1) "${stats.completedFiles + 1}/${stats.totalFiles} • " else ""
            val name = stats.currentFileName.ifBlank { activity.getString(R.string.uploading) }
            title?.text = "${countStr}$name"

            val percent = stats.overallPercent
            pct?.text = "$percent%"
            pct?.setTextColor(ContextCompat.getColor(activity, R.color.accent))
            bar?.progress = percent

            icon?.setImageResource(R.drawable.ic_cloud_upload)
            icon?.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(activity, R.color.primary))

            pauseBtn?.visibility = View.VISIBLE
            pauseBtn?.setImageResource(if (stats.isPaused) R.drawable.ic_play else R.drawable.ic_pause)

            meta?.text = when {
                stats.isPaused -> "Paused • Target: $dest"
                stats.speedBytesPerSec > 100 ->
                    "To $dest • ${Media.formatSpeed(stats.speedBytesPerSec)} • ETA ${Media.formatEta(stats.etaSeconds)}"
                else ->
                    "Uploading to $dest • ${Media.formatBytes(stats.totalBytesDone)} / ${Media.formatBytes(stats.totalBytesAll)}"
            }
        } else if (wasRunning) {
            wasRunning = false
            onUploadCompleted?.invoke()
            if (stats.completedFiles > 0) {
                d.visibility = View.VISIBLE
                icon?.setImageResource(R.drawable.ic_cloud_done)
                icon?.imageTintList = ColorStateList.valueOf(Color.parseColor("#22C55E"))
                title?.text = activity.getString(R.string.all_uploaded)
                meta?.text = "${stats.completedFiles} file${if (stats.completedFiles == 1) "" else "s"} backed up to cloud"
                pct?.text = "100%"
                pct?.setTextColor(Color.parseColor("#22C55E"))
                bar?.progress = 100
                pauseBtn?.visibility = View.GONE

                hideRunnable?.let { handler.removeCallbacks(it) }
                val r = Runnable {
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        d.visibility = View.GONE
                    }
                }
                hideRunnable = r
                handler.postDelayed(r, 2400L)
            } else {
                d.visibility = View.GONE
            }
        } else {
            d.visibility = View.GONE
        }
    }
}
