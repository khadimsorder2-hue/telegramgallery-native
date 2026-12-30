package com.md.clouddrive

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.bottomsheet.BottomSheetDialog
import org.json.JSONArray
import org.json.JSONObject

/**
 * Custom Color Tags Manager (v35.3):
 * - Lightweight tag persistence per Cloud file (chatId:messageId)
 * - Preset tags (#Work, #Bills, #Family, #Important, #Study) + custom tags
 * - Searchable from UnifiedSearchActivity
 */
object TagManager {

    private const val PREF = "telecloud_tags_v353"
    private const val K_ITEM_TAGS = "item_tags_json"
    private const val K_CUSTOM_TAGS = "custom_tags_json"
    private const val K_ITEM_META = "item_meta_json"

    data class TagDef(val name: String, val colorHex: String)
    data class TaggedEntry(val chatId: Long, val messageId: Long, val title: String, val tags: List<String>)

    val PRESET_TAGS = listOf(
        TagDef("#Work", "#2AABEE"),
        TagDef("#Bills", "#F59E0B"),
        TagDef("#Family", "#10B981"),
        TagDef("#Important", "#EF4444"),
        TagDef("#Study", "#8B5CF6")
    )

    private fun keyFor(chatId: Long, messageId: Long): String = "$chatId:$messageId"

    fun allTagDefs(ctx: Context): List<TagDef> {
        val out = PRESET_TAGS.toMutableList()
        val sp = ctx.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val raw = sp.getString(K_CUSTOM_TAGS, null) ?: return out
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val n = obj.optString("n").trim()
                val c = obj.optString("c", "#38BDF8")
                if (n.isNotEmpty() && out.none { it.name.equals(n, ignoreCase = true) }) {
                    out.add(TagDef(n, c))
                }
            }
        } catch (_: Exception) {}
        return out
    }

    fun addCustomTag(ctx: Context, rawName: String, colorHex: String = "#38BDF8"): TagDef? {
        val clean = rawName.trim().replace(" ", "_")
        if (clean.isEmpty()) return null
        val formatted = if (clean.startsWith("#")) clean else "#$clean"
        val existing = allTagDefs(ctx).firstOrNull { it.name.equals(formatted, ignoreCase = true) }
        if (existing != null) return existing

        val sp = ctx.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val arr = try { JSONArray(sp.getString(K_CUSTOM_TAGS, "[]")) } catch (_: Exception) { JSONArray() }
        arr.put(JSONObject().put("n", formatted).put("c", colorHex))
        sp.edit().putString(K_CUSTOM_TAGS, arr.toString()).apply()
        return TagDef(formatted, colorHex)
    }

    fun tagsFor(ctx: Context, chatId: Long, messageId: Long): List<String> {
        val sp = ctx.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val raw = sp.getString(K_ITEM_TAGS, null) ?: return emptyList()
        return try {
            val root = JSONObject(raw)
            val arr = root.optJSONArray(keyFor(chatId, messageId)) ?: return emptyList()
            val out = mutableListOf<String>()
            for (i in 0 until arr.length()) {
                val s = arr.optString(i).trim()
                if (s.isNotEmpty()) out.add(s)
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun toggleTag(ctx: Context, chatId: Long, messageId: Long, title: String, tagName: String): Boolean {
        val sp = ctx.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val root = try { JSONObject(sp.getString(K_ITEM_TAGS, "{}")) } catch (_: Exception) { JSONObject() }
        val meta = try { JSONObject(sp.getString(K_ITEM_META, "{}")) } catch (_: Exception) { JSONObject() }
        val k = keyFor(chatId, messageId)
        val current = tagsFor(ctx, chatId, messageId).toMutableList()
        val added: Boolean
        if (current.any { it.equals(tagName, ignoreCase = true) }) {
            current.removeAll { it.equals(tagName, ignoreCase = true) }
            added = false
        } else {
            current.add(tagName)
            added = true
        }
        if (current.isEmpty()) {
            root.remove(k)
            meta.remove(k)
        } else {
            val arr = JSONArray()
            current.forEach { arr.put(it) }
            root.put(k, arr)
            meta.put(k, title.ifBlank { "Cloud File" })
        }
        sp.edit()
            .putString(K_ITEM_TAGS, root.toString())
            .putString(K_ITEM_META, meta.toString())
            .apply()
        return added
    }

    fun searchTagged(ctx: Context, query: String): List<TaggedEntry> {
        val q = query.trim().lowercase()
        val sp = ctx.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val root = try { JSONObject(sp.getString(K_ITEM_TAGS, "{}")) } catch (_: Exception) { return emptyList() }
        val meta = try { JSONObject(sp.getString(K_ITEM_META, "{}")) } catch (_: Exception) { JSONObject() }
        val out = mutableListOf<TaggedEntry>()
        val keys = root.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val parts = k.split(':')
            if (parts.size != 2) continue
            val cid = parts[0].toLongOrNull() ?: continue
            val mid = parts[1].toLongOrNull() ?: continue
            val arr = root.optJSONArray(k) ?: continue
            val tags = mutableListOf<String>()
            for (i in 0 until arr.length()) {
                val s = arr.optString(i).trim()
                if (s.isNotEmpty()) tags.add(s)
            }
            val title = meta.optString(k, "Cloud File")
            if (q.isEmpty() || tags.any { it.lowercase().contains(q) } || title.lowercase().contains(q)) {
                out.add(TaggedEntry(cid, mid, title, tags))
            }
        }
        return out
    }

    fun showTagSheet(activity: Activity, chatId: Long, messageId: Long, title: String) {
        val dp = activity.resources.displayMetrics.density
        val isLight = ThemeHelper.isLight(activity)
        val bg = if (isLight) ThemeHelper.SURFACE_LIGHT else Color.parseColor("#0E1723")
        val primaryTxt = if (isLight) ThemeHelper.TEXT_PRIMARY_LIGHT else Color.WHITE
        val secondaryTxt = if (isLight) ThemeHelper.TEXT_SECONDARY_LIGHT else Color.parseColor("#94A3B8")

        val dialog = BottomSheetDialog(activity, R.style.Theme_TeleCloud_BottomSheet)
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18 * dp).toInt(), (12 * dp).toInt(), (18 * dp).toInt(), (22 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(bg)
                cornerRadii = floatArrayOf(24 * dp, 24 * dp, 24 * dp, 24 * dp, 0f, 0f, 0f, 0f)
            }
        }

        // Handle
        root.addView(View(activity).apply {
            background = GradientDrawable().apply {
                setColor(if (isLight) Color.parseColor("#CBD5E1") else Color.parseColor("#33FFFFFF"))
                cornerRadius = 99f
            }
            layoutParams = LinearLayout.LayoutParams((42 * dp).toInt(), (4 * dp).toInt()).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = (14 * dp).toInt()
            }
        })

        root.addView(TextView(activity).apply {
            text = "🏷️  Color Tags"
            textSize = 17f
            setTypeface(null, Typeface.BOLD)
            setTextColor(primaryTxt)
        })
        root.addView(TextView(activity).apply {
            text = title
            textSize = 12f
            setTextColor(secondaryTxt)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (3 * dp).toInt(); bottomMargin = (14 * dp).toInt() }
        })

        val listBox = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        root.addView(listBox)

        fun renderTags() {
            listBox.removeAllViews()
            val active = tagsFor(activity, chatId, messageId)
            val defs = allTagDefs(activity)
            for (def in defs) {
                val selected = active.any { it.equals(def.name, ignoreCase = true) }
                val tagColor = try { Color.parseColor(def.colorHex) } catch (_: Exception) { 0xFF2AABEE.toInt() }
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding((10 * dp).toInt(), (11 * dp).toInt(), (10 * dp).toInt(), (11 * dp).toInt())
                    background = if (selected) {
                        GradientDrawable().apply {
                            cornerRadius = 14 * dp
                            setColor((tagColor and 0x00FFFFFF) or 0x26000000)
                        }
                    } else null
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = (4 * dp).toInt() }
                    setOnClickListener {
                        val added = toggleTag(activity, chatId, messageId, title, def.name)
                        UiPolish.hapticTick(this)
                        PremiumToast.make(
                            activity,
                            if (added) "Tagged ${def.name}" else "Removed ${def.name}",
                            Toast.LENGTH_SHORT
                        ).show()
                        renderTags()
                    }
                }
                row.addView(View(activity).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(tagColor)
                    }
                    layoutParams = LinearLayout.LayoutParams((12 * dp).toInt(), (12 * dp).toInt()).apply {
                        marginEnd = (12 * dp).toInt()
                    }
                })
                row.addView(TextView(activity).apply {
                    text = def.name
                    textSize = 14.5f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(primaryTxt)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                row.addView(TextView(activity).apply {
                    text = if (selected) "✓ Active" else "Add"
                    textSize = 12f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(if (selected) tagColor else secondaryTxt)
                })
                listBox.addView(row)
            }
        }
        renderTags()

        // Add Custom Tag button
        val addBtn = TextView(activity).apply {
            text = "＋  Create Custom Tag"
            textSize = 13.5f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(ThemeHelper.accentColor(activity))
            setPadding((14 * dp).toInt(), (12 * dp).toInt(), (14 * dp).toInt(), (12 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (8 * dp).toInt() }
            setOnClickListener {
                PremiumSheet.showInput(
                    activity,
                    "New Custom Tag",
                    "Example: #Receipts or #Travel",
                    "#TagName",
                    "#",
                    "Add Tag"
                ) { input ->
                    val palette = listOf("#2AABEE", "#10B981", "#F59E0B", "#EC4899", "#8B5CF6", "#38BDF8")
                    val col = palette[kotlin.math.abs(input.hashCode()) % palette.size]
                    val created = addCustomTag(activity, input, col)
                    if (created != null) {
                        toggleTag(activity, chatId, messageId, title, created.name)
                        renderTags()
                    }
                }
            }
        }
        root.addView(addBtn)

        dialog.setContentView(root)
        dialog.show()
    }
}
