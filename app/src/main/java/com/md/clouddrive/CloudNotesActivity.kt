package com.md.clouddrive

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialog
import org.drinkless.tdlib.TdApi
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Nextcloud Nóta-inspired Cloud Notes & Markdown Quick Pad (v35.5):
 * - Borderless note cards with instant local persistence
 * - 1-tap backup directly into Telegram Saved Messages
 */
class CloudNotesActivity : AppCompatActivity() {

    companion object {
        private const val PREF = "telecloud_notes_v355"
        private const val K_NOTES = "notes_json"

        fun open(ctx: Context) {
            ctx.startActivity(Intent(ctx, CloudNotesActivity::class.java))
        }
    }

    data class Note(val id: Long, var title: String, var body: String, var updatedMs: Long)

    private lateinit var subtitle: TextView
    private lateinit var recycler: RecyclerView
    private lateinit var emptyView: TextView
    private val notes = mutableListOf<Note>()
    private val adapter = NoteAdapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        setContentView(R.layout.activity_cloud_notes)

        subtitle = findViewById(R.id.cnSubtitle)
        recycler = findViewById(R.id.cnRecycler)
        emptyView = findViewById(R.id.cnEmpty)

        findViewById<View>(R.id.cnBackBtn).setOnClickListener { finish() }
        findViewById<View>(R.id.cnNewBtn).setOnClickListener { openEditor(null) }

        recycler.layoutManager = LinearLayoutManager(this)
        recycler.adapter = adapter
        ThemeHelper.applyActivitySkin(this)
        loadNotes()
    }

    private fun loadNotes() {
        notes.clear()
        val sp = getSharedPreferences(PREF, MODE_PRIVATE)
        val raw = sp.getString(K_NOTES, "[]") ?: "[]"
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                notes.add(Note(o.optLong("id"), o.optString("t"), o.optString("b"), o.optLong("u")))
            }
        } catch (_: Exception) {}
        notes.sortByDescending { it.updatedMs }
        subtitle.text = "${notes.size} note(s) • Local + Telegram Cloud Sync"
        emptyView.visibility = if (notes.isEmpty()) View.VISIBLE else View.GONE
        adapter.notifyDataSetChanged()
    }

    private fun persistNotes() {
        val arr = JSONArray()
        for (n in notes) {
            arr.put(JSONObject().put("id", n.id).put("t", n.title).put("b", n.body).put("u", n.updatedMs))
        }
        getSharedPreferences(PREF, MODE_PRIVATE).edit().putString(K_NOTES, arr.toString()).apply()
        subtitle.text = "${notes.size} note(s) • Local + Telegram Cloud Sync"
        emptyView.visibility = if (notes.isEmpty()) View.VISIBLE else View.GONE
        adapter.notifyDataSetChanged()
    }

    private fun syncNoteToTelegram(note: Note) {
        Thread {
            try {
                if (!Td.ensureReady(8)) return@Thread
                val savedId = Td.ensureSavedMessagesChat()
                if (savedId == 0L) return@Thread
                val text = "📝 ${note.title}\n\n${note.body}"
                val content = TdApi.InputMessageText().apply {
                    this.text = TdApi.FormattedText(text, null)
                }
                val req = TdApi.SendMessage().apply {
                    this.chatId = savedId
                    this.inputMessageContent = content
                }
                Td.send(req)
                runOnUiThread {
                    PremiumToast.make(this, "Synced \"${note.title}\" to Saved Messages ☁️", Toast.LENGTH_SHORT).show()
                }
            } catch (_: Exception) {
                runOnUiThread {
                    PremiumToast.make(this, "Could not sync to Telegram", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    private fun openEditor(existing: Note?) {
        val dp = resources.displayMetrics.density
        val light = ThemeHelper.isLight(this)
        val bg = if (light) ThemeHelper.SURFACE_LIGHT else Color.parseColor("#0E1723")
        val primary = if (light) ThemeHelper.TEXT_PRIMARY_LIGHT else Color.WHITE
        val secondary = if (light) ThemeHelper.TEXT_SECONDARY_LIGHT else Color.parseColor("#94A3B8")
        val accent = ThemeHelper.accentColor(this)

        val dlg = BottomSheetDialog(this, R.style.Theme_TeleCloud_BottomSheet)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18 * dp).toInt(), (14 * dp).toInt(), (18 * dp).toInt(), (20 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(bg)
                cornerRadii = floatArrayOf(24 * dp, 24 * dp, 24 * dp, 24 * dp, 0f, 0f, 0f, 0f)
            }
        }
        val titleEt = EditText(this).apply {
            hint = "Note title"
            setText(existing?.title ?: "")
            setTextColor(primary)
            setHintTextColor(secondary)
            textSize = 17f
            setTypeface(null, Typeface.BOLD)
            background = null
        }
        val bodyEt = EditText(this).apply {
            hint = "Write Markdown, checklist (- [ ] task), or quick notes…"
            setText(existing?.body ?: "")
            setTextColor(primary)
            setHintTextColor(secondary)
            textSize = 14f
            minLines = 6
            gravity = Gravity.TOP or Gravity.START
            background = null
        }
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, (10 * dp).toInt(), 0, 0)
        }
        if (existing != null) {
            btnRow.addView(TextView(this).apply {
                text = "🗑️ Delete"
                setTextColor(0xFFEF4444.toInt())
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                setPadding((10 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt(), (8 * dp).toInt())
                setOnClickListener {
                    notes.removeAll { it.id == existing.id }
                    persistNotes()
                    dlg.dismiss()
                }
            })
        }
        btnRow.addView(TextView(this).apply {
            text = "☁️ Save & Sync"
            setTextColor(accent)
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setPadding((12 * dp).toInt(), (8 * dp).toInt(), (12 * dp).toInt(), (8 * dp).toInt())
            setOnClickListener {
                val t = titleEt.text.toString().trim().ifBlank { "Untitled Note" }
                val b = bodyEt.text.toString().trim()
                val n = if (existing != null) {
                    existing.title = t; existing.body = b; existing.updatedMs = System.currentTimeMillis(); existing
                } else {
                    Note(System.currentTimeMillis(), t, b, System.currentTimeMillis()).also { notes.add(0, it) }
                }
                persistNotes()
                syncNoteToTelegram(n)
                dlg.dismiss()
            }
        })
        btnRow.addView(TextView(this).apply {
            text = "Save"
            setTextColor(primary)
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setPadding((12 * dp).toInt(), (8 * dp).toInt(), (12 * dp).toInt(), (8 * dp).toInt())
            setOnClickListener {
                val t = titleEt.text.toString().trim().ifBlank { "Untitled Note" }
                val b = bodyEt.text.toString().trim()
                if (existing != null) {
                    existing.title = t; existing.body = b; existing.updatedMs = System.currentTimeMillis()
                } else {
                    notes.add(0, Note(System.currentTimeMillis(), t, b, System.currentTimeMillis()))
                }
                persistNotes()
                dlg.dismiss()
            }
        })
        root.addView(titleEt); root.addView(bodyEt); root.addView(btnRow)
        dlg.setContentView(root)
        dlg.show()
    }

    inner class NoteAdapter : RecyclerView.Adapter<NoteAdapter.VH>() {
        inner class VH(val box: LinearLayout, val title: TextView, val body: TextView, val date: TextView) : RecyclerView.ViewHolder(box)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val dp = resources.displayMetrics.density
            val light = ThemeHelper.isLight(this@CloudNotesActivity)
            val box = LinearLayout(this@CloudNotesActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((14 * dp).toInt(), (12 * dp).toInt(), (14 * dp).toInt(), (12 * dp).toInt())
                background = ThemeHelper.roundedRect(
                    if (light) ThemeHelper.SURFACE_TONAL_LIGHT else Color.parseColor("#131D2B"),
                    18f * dp
                )
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (10 * dp).toInt() }
            }
            val t = TextView(this@CloudNotesActivity).apply {
                textSize = 15f; setTypeface(null, Typeface.BOLD)
                setTextColor(if (light) ThemeHelper.TEXT_PRIMARY_LIGHT else Color.WHITE)
            }
            val b = TextView(this@CloudNotesActivity).apply {
                textSize = 13f; maxLines = 3
                setTextColor(if (light) ThemeHelper.TEXT_SECONDARY_LIGHT else Color.parseColor("#CBD5E1"))
                setPadding(0, (4 * dp).toInt(), 0, (6 * dp).toInt())
            }
            val d = TextView(this@CloudNotesActivity).apply {
                textSize = 11f
                setTextColor(if (light) ThemeHelper.TEXT_SECONDARY_LIGHT else Color.parseColor("#7A8CA3"))
            }
            box.addView(t); box.addView(b); box.addView(d)
            return VH(box, t, b, d)
        }

        override fun getItemCount(): Int = notes.size

        override fun onBindViewHolder(h: VH, position: Int) {
            val n = notes[position]
            h.title.text = n.title
            h.body.text = n.body.ifBlank { "(Empty note)" }
            h.date.text = SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault()).format(Date(n.updatedMs))
            UiPolish.attachSpringPress(h.box, 0.97f)
            h.box.setOnClickListener { openEditor(n) }
        }
    }
}
