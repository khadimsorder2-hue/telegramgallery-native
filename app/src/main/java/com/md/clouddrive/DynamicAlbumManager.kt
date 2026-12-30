package com.md.clouddrive

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Aves-inspired Dynamic Smart Albums (v35.4):
 * Saves reusable filter + query (or /regex/) rules as 1-tap Smart Albums.
 */
object DynamicAlbumManager {

    private const val PREF = "telecloud_smart_albums_v354"
    private const val K_ALBUMS = "albums_json"

    data class SmartAlbum(val name: String, val query: String, val filterName: String)

    val DEFAULT_ALBUMS = listOf(
        SmartAlbum("✨ Tagged", "", "TAGS"),
        SmartAlbum("📄 PDFs", "/\\.pdf$/", "DOCS"),
        SmartAlbum("🎬 Videos", "", "VIDEOS")
    )

    fun all(ctx: Context): List<SmartAlbum> {
        val out = DEFAULT_ALBUMS.toMutableList()
        val sp = ctx.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val raw = sp.getString(K_ALBUMS, null) ?: return out
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val n = obj.optString("n").trim()
                val q = obj.optString("q", "")
                val f = obj.optString("f", "ALL")
                if (n.isNotEmpty() && out.none { it.name.equals(n, ignoreCase = true) }) {
                    out.add(SmartAlbum(n, q, f))
                }
            }
        } catch (_: Exception) {}
        return out
    }

    fun save(ctx: Context, name: String, query: String, filterName: String) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        val sp = ctx.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val arr = try { JSONArray(sp.getString(K_ALBUMS, "[]")) } catch (_: Exception) { JSONArray() }
        val next = JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (!o.optString("n").equals(clean, ignoreCase = true)) next.put(o)
        }
        next.put(JSONObject().put("n", clean).put("q", query).put("f", filterName))
        sp.edit().putString(K_ALBUMS, next.toString()).apply()
    }
}
