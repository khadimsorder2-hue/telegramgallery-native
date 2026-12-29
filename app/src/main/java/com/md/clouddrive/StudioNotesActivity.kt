package com.md.clouddrive

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.drinkless.tdlib.TdApi
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Dedicated Full-Screen Quick Cloud Notes Studio (v32.0):
 * - Create, edit, copy, share, delete local notes
 * - 1-tap sync any note directly to Telegram Saved Messages
 */
class StudioNotesActivity : AppCompatActivity() {

    companion object {
        private const val NOTES_FILE = "studio_cloud_notes_v32.json"

        fun open(ctx: Context) {
            ctx.startActivity(Intent(ctx, StudioNotesActivity::class.java))
        }
    }

    data class NoteItem(
        val id: String,
        var title: String,
        var body: String,
        var updatedAt: Long,
        var syncedToTelegram: Boolean = false
    )

    private lateinit var rootView: View
    private lateinit var toolbar: View
    private lateinit var titleTv: TextView
    private lateinit var subTv: TextView
    private lateinit var actionPrimary: TextView
    private lateinit var recycler: RecyclerView
    private lateinit var emptyView: View
    private lateinit var emptyTitle: TextView
    private lateinit var emptySub: TextView

    private val notes = mutableListOf<NoteItem>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_studio_notes)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT

        rootView = findViewById(R.id.studioRoot)
        toolbar = findViewById(R.id.studioToolbar)
        titleTv = findViewById(R.id.studioTitle)
        subTv = findViewById(R.id.studioSubtitle)
        actionPrimary = findViewById(R.id.studioActionPrimary)
        recycler = findViewById(R.id.studioRecycler)
        emptyView = findViewById(R.id.studioEmpty)
        emptyTitle = findViewById(R.id.studioEmptyTitle)
        emptySub = findViewById(R.id.studioEmptySub)

        ViewCompat.setOnApplyWindowInsetsListener(rootView) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            toolbar.setPadding(dp(6) + bars.left, dp(8) + bars.top, dp(12) + bars.right, dp(8))
            recycler.setPadding(dp(8) + bars.left, dp(6), dp(8) + bars.right, dp(24) + bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(rootView)

        findViewById<View>(R.id.studioBack).setOnClickListener { finish() }
        titleTv.text = "Quick Cloud Notes"
        subTv.text = "Save locally & sync to Telegram Saved Messages"

        actionPrimary.visibility = View.VISIBLE
        actionPrimary.text = "+ New Note"
        actionPrimary.setOnClickListener { openEditor(null) }

        recycler.layoutManager = LinearLayoutManager(this)
        recycler.adapter = NotesAdapter()

        loadNotes()
        refreshUi()
    }

    private fun refreshUi() {
        subTv.text = "${notes.size} note${if (notes.size == 1) "" else "s"} · tap to edit or sync"
        if (notes.isEmpty()) {
            recycler.visibility = View.GONE
            emptyView.visibility = View.VISIBLE
            emptyTitle.text = "No notes yet"
            emptySub.text = "Tap + New Note to write a quick note and back it up to Telegram Saved Messages."
        } else {
            emptyView.visibility = View.GONE
            recycler.visibility = View.VISIBLE
            recycler.adapter?.notifyDataSetChanged()
        }
    }

    private fun openEditor(existing: NoteItem?) {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(6))
        }
        val titleInput = EditText(this).apply {
            hint = "Title (optional)"
            setText(existing?.title ?: "")
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#64748B"))
            isSingleLine = true
        }
        val bodyInput = EditText(this).apply {
            hint = "Write your note…"
            setText(existing?.body ?: "")
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#64748B"))
            minLines = 4
            gravity = Gravity.TOP or Gravity.START
        }
        wrap.addView(titleInput)
        wrap.addView(bodyInput)

        AlertDialog.Builder(this)
            .setTitle(if (existing == null) "New Note" else "Edit Note")
            .setView(wrap)
            .setPositiveButton("Save & Sync ☁️") { _, _ ->
                val b = bodyInput.text.toString().trim()
                if (b.isEmpty()) return@setPositiveButton
                val t = titleInput.text.toString().trim().ifEmpty { b.lines().first().take(36) }
                val note = saveLocalNote(existing, t, b)
                syncToTelegram(note)
            }
            .setNeutralButton("Save Locally") { _, _ ->
                val b = bodyInput.text.toString().trim()
                if (b.isEmpty()) return@setNeutralButton
                val t = titleInput.text.toString().trim().ifEmpty { b.lines().first().take(36) }
                saveLocalNote(existing, t, b)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun saveLocalNote(existing: NoteItem?, title: String, body: String): NoteItem {
        val item = if (existing != null) {
            existing.title = title
            existing.body = body
            existing.updatedAt = System.currentTimeMillis()
            existing
        } else {
            NoteItem("note_${System.currentTimeMillis()}", title, body, System.currentTimeMillis(), false).also {
                notes.add(0, it)
            }
        }
        saveNotes()
        refreshUi()
        return item
    }

    private fun syncToTelegram(note: NoteItem) {
        Thread {
            try {
                val chat = Td.ensureSavedMessagesChat()
                val textPayload = "📝 ${note.title}\n\n${note.body}"
                Td.sendSync(TdApi.SendMessage().apply {
                    chatId = chat
                    inputMessageContent = TdApi.InputMessageText().apply {
                        text = TdApi.FormattedText(textPayload, emptyArray())
                    }
                }, 30)
                note.syncedToTelegram = true
                saveNotes()
                runOnUiThread {
                    UiPolish.hapticConfirm(window.decorView)
                    PremiumToast.make(this, "Synced to Telegram Saved Messages", Toast.LENGTH_SHORT).show()
                    refreshUi()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    PremiumToast.make(this, "Sync failed: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    private fun loadNotes() {
        val f = File(filesDir, NOTES_FILE)
        if (!f.exists()) return
        try {
            val arr = JSONArray(f.readText())
            notes.clear()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                notes.add(
                    NoteItem(
                        id = o.optString("id", "n_$i"),
                        title = o.optString("title", "Note"),
                        body = o.optString("body", ""),
                        updatedAt = o.optLong("ts", System.currentTimeMillis()),
                        syncedToTelegram = o.optBoolean("synced", false)
                    )
                )
            }
        } catch (_: Exception) {}
    }

    private fun saveNotes() {
        try {
            val arr = JSONArray()
            for (n in notes) {
                arr.put(JSONObject().apply {
                    put("id", n.id)
                    put("title", n.title)
                    put("body", n.body)
                    put("ts", n.updatedAt)
                    put("synced", n.syncedToTelegram)
                })
            }
            File(filesDir, NOTES_FILE).writeText(arr.toString())
        } catch (_: Exception) {}
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    inner class NotesAdapter : RecyclerView.Adapter<NotesAdapter.VH>() {
        inner class VH(val root: LinearLayout) : RecyclerView.ViewHolder(root)
        private val fmt = SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault())

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val card = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_surface_card)
                setPadding(dp(14), dp(12), dp(14), dp(12))
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(dp(4), dp(4), dp(4), dp(6)) }
            }
            return VH(card)
        }

        override fun getItemCount() = notes.size

        override fun onBindViewHolder(h: VH, pos: Int) {
            val n = notes[pos]
            h.root.removeAllViews()

            val topRow = LinearLayout(this@StudioNotesActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            topRow.addView(TextView(this@StudioNotesActivity).apply {
                text = n.title
                setTextColor(Color.WHITE)
                textSize = 14.5f
                setTypeface(null, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                maxLines = 1
            })
            topRow.addView(TextView(this@StudioNotesActivity).apply {
                text = if (n.syncedToTelegram) "☁️ Synced" else "Local"
                setTextColor(if (n.syncedToTelegram) Color.parseColor("#22C55E") else Color.parseColor("#94A3B8"))
                textSize = 11f
                setTypeface(null, Typeface.BOLD)
            })
            h.root.addView(topRow)

            h.root.addView(TextView(this@StudioNotesActivity).apply {
                text = n.body
                setTextColor(Color.parseColor("#CBD5E1"))
                textSize = 13f
                maxLines = 3
                setPadding(0, dp(5), 0, dp(8))
            })

            val foot = LinearLayout(this@StudioNotesActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            foot.addView(TextView(this@StudioNotesActivity).apply {
                text = fmt.format(Date(n.updatedAt))
                setTextColor(Color.parseColor("#64748B"))
                textSize = 11f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            fun miniBtn(label: String, colorHex: String, onClick: () -> Unit) {
                foot.addView(TextView(this@StudioNotesActivity).apply {
                    text = label
                    setTextColor(Color.parseColor(colorHex))
                    textSize = 11.5f
                    setTypeface(null, Typeface.BOLD)
                    setPadding(dp(10), dp(4), dp(4), dp(4))
                    setOnClickListener { onClick() }
                })
            }
            miniBtn("Sync ☁️", "#2AABEE") { syncToTelegram(n) }
            miniBtn("Copy", "#FFFFFF") {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText(n.title, n.body))
                PremiumToast.make(this@StudioNotesActivity, "Copied", Toast.LENGTH_SHORT).show()
            }
            miniBtn("Delete", "#EF4444") {
                notes.removeAll { it.id == n.id }
                saveNotes()
                refreshUi()
            }
            h.root.addView(foot)
            h.root.setOnClickListener { openEditor(n) }
        }
    }
}
