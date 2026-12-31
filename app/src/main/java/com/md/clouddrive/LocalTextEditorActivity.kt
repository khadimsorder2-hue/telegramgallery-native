package com.md.clouddrive

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.widget.EditText
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.io.File

/**
 * Built-in Local Text & Code Editor (v30.0):
 * - Monospace editor with live line/character counter
 * - Save directly to device + 1-tap Upload to Cloud with bottom live progress bar
 */
class LocalTextEditorActivity : AppCompatActivity() {

    companion object {
        private const val X_PATH = "path"
        fun open(ctx: Context, filePath: String) {
            ctx.startActivity(Intent(ctx, LocalTextEditorActivity::class.java).apply {
                putExtra(X_PATH, filePath)
            })
        }
    }

    private lateinit var editor: EditText
    private lateinit var statsView: TextView
    private lateinit var uploadBtn: ImageButton
    private lateinit var liveUploadController: LiveUploadBarController
    private var file: File? = null
    private var modified = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        setContentView(R.layout.activity_local_text_editor)
        ThemeHelper.applySystemBars(this)

        val path = intent.getStringExtra(X_PATH) ?: ""
        val f = File(path)
        if (!f.exists() || !f.isFile) {
            PremiumToast.make(this, "File not found", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        file = f

        findViewById<TextView>(R.id.teTitle).text = f.name
        statsView = findViewById(R.id.teStats)
        editor = findViewById(R.id.teEditor)
        uploadBtn = findViewById(R.id.teUploadBtn)

        findViewById<ImageButton>(R.id.teBackBtn).setOnClickListener { finish() }
        findViewById<TextView>(R.id.teSaveBtn).setOnClickListener { saveFile() }

        // Text tools live in the top ⋮ options menu (font size), matching the
        // universal file viewer
        val zoomPrefs = getSharedPreferences("viewer_ui", MODE_PRIVATE)
        editor.textSize = 13.5f * zoomPrefs.getInt("editor_zoom", 100) / 100
        findViewById<ImageButton>(R.id.teOptionsBtn).setOnClickListener { anchor ->
            fun zoom(step: Int) {
                val z = (zoomPrefs.getInt("editor_zoom", 100) + step).coerceIn(70, 200)
                zoomPrefs.edit().putInt("editor_zoom", z).apply()
                editor.textSize = 13.5f * z / 100
            }
            val menu = android.widget.PopupMenu(this, anchor as View)
            menu.menu.add(0, 1, 0, "A+  •  " + getString(R.string.text_larger))
            menu.menu.add(0, 2, 1, "A−  •  " + getString(R.string.text_smaller))
            menu.setOnMenuItemClickListener { mi ->
                when (mi.itemId) {
                    1 -> zoom(10)
                    2 -> zoom(-10)
                }
                true
            }
            menu.show()
        }

        val refreshUploadIcon = {
            val uploaded = LocalUploadTracker.isUploaded(this, f)
            uploadBtn.setImageResource(if (uploaded) R.drawable.ic_cloud_done else R.drawable.ic_cloud_upload)
            uploadBtn.setColorFilter(if (uploaded) Color.parseColor("#22C55E") else Color.parseColor("#2AABEE"))
        }
        refreshUploadIcon()
        uploadBtn.setOnClickListener {
            if (modified) saveFile()
            CloudFolderPicker.show(this, listOf(f)) { _, _ -> refreshUploadIcon() }
        }

        liveUploadController = LiveUploadBarController(this) { refreshUploadIcon() }
        liveUploadController.attach()

        try {
            val text = f.readText(Charsets.UTF_8)
            editor.setText(text)
            updateStats(text)
        } catch (e: Exception) {
            PremiumToast.make(this, "Cannot read file: ${e.message}", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        editor.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                modified = true
                updateStats(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: Editable?) {}
        })
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::liveUploadController.isInitialized) liveUploadController.detach()
    }

    private fun updateStats(text: String) {
        val lines = if (text.isEmpty()) 0 else text.count { it == '\n' } + 1
        val star = if (modified) " • Unsaved" else ""
        statsView.text = "$lines lines • ${text.length} chars$star"
    }

    private fun saveFile() {
        val f = file ?: return
        try {
            f.writeText(editor.text.toString(), Charsets.UTF_8)
            modified = false
            updateStats(editor.text.toString())
            PremiumToast.make(this, "Saved ${f.name}", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            PremiumToast.make(this, "Save failed: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }
}
