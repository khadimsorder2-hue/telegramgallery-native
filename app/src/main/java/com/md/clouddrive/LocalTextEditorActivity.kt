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
        window.statusBarColor = Color.parseColor("#070B12")
        window.navigationBarColor = Color.parseColor("#070B12")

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
