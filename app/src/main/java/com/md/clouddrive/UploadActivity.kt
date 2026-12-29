package com.md.clouddrive

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

/**
 * Premium upload flow: pick destination (Saved Messages or cloud folder),
 * review the file list with sizes, then upload with a live progress bar.
 */
class UploadActivity : AppCompatActivity() {

    companion object {
        fun start(context: android.content.Context, uris: ArrayList<Uri>) {
            val i = Intent(context, UploadActivity::class.java)
            i.putParcelableArrayListExtra("uris", uris)
            context.startActivity(i)
        }
    }

    private val uris = mutableListOf<Uri>()
    private var destChatId = 0L
    private var uploading = false
    private var doneCount = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_upload)
        window.statusBarColor = android.graphics.Color.TRANSPARENT

        val list = intent?.getParcelableArrayListExtra<Uri>("uris")
        if (list.isNullOrEmpty()) { finish(); return }
        uris.addAll(list)

        findViewById<ImageButton>(R.id.backBtn).setOnClickListener { finish() }

        buildDestinationPicker()
        buildFileList()

        findViewById<Button>(R.id.startBtn).setOnClickListener { startUpload() }
    }

    private fun buildDestinationPicker() {
        val group = findViewById<RadioGroup>(R.id.destGroup)
        val folders = Prefs.folders(this)
        val options = mutableListOf<Pair<Long, String>>()
        options.add(Pair(0L, getString(R.string.saved_messages)))
        for (f in folders) options.add(Pair(f.chatId, f.title))

        var checked = true
        for ((id, title) in options) {
            val rb = RadioButton(this).apply {
                text = title
                tag = id
                isChecked = checked
                setTextColor(ContextCompat.getColor(this@UploadActivity, R.color.appTextPrimary))
                buttonTintList = android.content.res.ColorStateList.valueOf(
                    ContextCompat.getColor(this@UploadActivity, R.color.primary))
                setPadding(0, 14, 0, 14)
                textSize = 15f
            }
            if (checked) destChatId = id
            checked = false
            rb.setOnCheckedChangeListener { _, isChecked2 ->
                if (isChecked2) destChatId = rb.tag as Long
            }
            group.addView(rb)
        }
    }

    private fun buildFileList() {
        val container = findViewById<LinearLayout>(R.id.fileList)
        findViewById<TextView>(R.id.fileListTitle).text =
            getString(R.string.files_selected, uris.size)
        val inflater = LayoutInflater.from(this)
        for (u in uris) {
            val v = inflater.inflate(R.layout.item_upload_file, container, false)
            val nameView = v.findViewById<TextView>(R.id.fileName)
            val sizeView = v.findViewById<TextView>(R.id.fileSize)
            var name = "file"
            var size = 0L
            try {
                contentResolver.query(u, null, null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val n = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                        if (n >= 0) name = c.getString(n) ?: name
                        val s = c.getColumnIndex(android.provider.OpenableColumns.SIZE)
                        if (s >= 0 && !c.isNull(s)) size = c.getLong(s)
                    }
                }
            } catch (_: Exception) {}
            nameView.text = name
            sizeView.text = if (size > 0) Media.formatBytes(size) else ""
            container.addView(v)
        }
    }

    private fun startUpload() {
        if (uploading) return
        uploading = true
        doneCount = 0
        val btn = findViewById<Button>(R.id.startBtn)
        val progressText = findViewById<TextView>(R.id.progressText)
        btn.isEnabled = false
        btn.alpha = 0.6f
        btn.text = getString(R.string.uploading)
        progressText.visibility = View.VISIBLE

        for (u in uris) UploadQueue.enqueue(this, u, destChatId, fromSync = false)

        UploadQueue.runAll(this) { _, _, name ->
            runOnUiThread {
                doneCount++
                progressText.text = getString(R.string.upload_progress, doneCount, uris.size, name)
                // tick the check icon for this name
                val container = findViewById<LinearLayout>(R.id.fileList)
                for (i in 0 until container.childCount) {
                    val row = container.getChildAt(i)
                    val tv = row.findViewById<TextView>(R.id.fileName)
                    if (tv.text.toString() == name) {
                        row.findViewById<ImageView>(R.id.fileStatus)
                            .setColorFilter(ContextCompat.getColor(this@UploadActivity, R.color.accent))
                    }
                }
                if (doneCount >= uris.size) {
                    btn.text = getString(R.string.done_uploading)
                    progressText.text = getString(R.string.all_uploaded)
                    Toast.makeText(this, R.string.all_uploaded, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}
