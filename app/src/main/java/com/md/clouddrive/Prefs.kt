package com.md.clouddrive

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * Central settings store. Every toggle in Settings lives here.
 */
object Prefs {

    private const val FILE = "telecloud_prefs"

    private fun sp(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    // ---- keys ----
    const val K_THEME = "theme_mode"              // 0 system, 1 light, 2 dark, 3 amoled black
    const val K_THEME_VERSION = "theme_version"
    const val K_GRID = "grid_columns"             // 2..5
    const val K_HOME_LAYOUT = "home_layout"       // 0 grid (3/row), 1 list
    const val K_SYNC_ON = "sync_enabled"          // master toggle
    const val K_SYNC_WIFI_ONLY = "sync_wifi_only"
    const val K_SYNC_CHARGING = "sync_charging"
    const val K_SYNC_INTERVAL = "sync_interval"   // minutes
    const val K_AUTO_UPLOAD = "auto_upload_new"
    const val K_DEL_LOCAL = "delete_after_upload"
    const val K_NOTIF = "notifications"
    const val K_NOTIF_SOUND = "notif_sound"
    const val K_NOTIF_VIBRATE = "notif_vibrate"
    const val K_HQ_THUMB = "hq_thumbs"
    const val K_AUTO_DOWNLOAD = "auto_download"
    const val K_VIDEO_QUALITY = "video_upload_quality"
    const val K_ALBUM_GROUP = "album_group"
    const val K_ANIMATIONS = "animations"
    const val K_BATTERY_SAVER = "battery_saver"
    const val K_LOW_RAM = "low_ram"
    const val K_HAPTICS = "haptics"
    const val K_BUBBLE_DATE = "show_dates"
    const val K_HIDE_VIDEOS = "hide_videos_from_grid"
    const val K_SORT = "sort_order"               // 0 newest, 1 oldest, 2 largest, 3 smallest, 4 name
    const val K_STATS = "show_storage_stats"
    const val K_CONFIRM_DELETE = "confirm_delete"
    const val K_KEEP_SCREEN_ON = "keep_screen_on"
    const val K_UPLOAD_COMPRESS_IMG = "compress_images"
    const val K_UPLOAD_CHUNK_ALBUM = "album_chunk"
    const val K_INCOGNITO = "incognito_screenshots"
    const val K_FINGERPRINT = "app_lock_enabled"
    const val K_DEFAULT_DEST = "default_destination"
    const val K_FOLDERS = "cloud_folders"
    const val K_SYNC_FOLDERS = "sync_folders"
    const val K_FAVORITES = "favorite_items"
    const val K_TOTAL_UP = "stat_uploads_total"
    const val K_TOTAL_BYTES = "stat_uploads_bytes"
    const val K_LAST_SEEN_VERSION = "last_seen_version"
    const val K_CACHE_MAX_MB = "cache_max_mb"
    const val K_CACHE_TTL_DAYS = "cache_ttl_days"

    fun theme(ctx: Context) = sp(ctx).getInt(K_THEME, 2)
    fun setTheme(ctx: Context, mode: Int) = sp(ctx).edit().putInt(K_THEME, mode).putInt(K_THEME_VERSION, themeVersion(ctx) + 1).apply()
    fun themeVersion(ctx: Context): Int = sp(ctx).getInt(K_THEME_VERSION, 0)
    fun bumpThemeVersion(ctx: Context) = sp(ctx).edit().putInt(K_THEME_VERSION, themeVersion(ctx) + 1).apply()
    fun isLightTheme(ctx: Context): Boolean {
        val m = theme(ctx)
        if (m == 1) return true
        if (m == 0) {
            val ui = ctx.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK
            return ui == android.content.res.Configuration.UI_MODE_NIGHT_NO
        }
        return false
    }
    fun grid(ctx: Context) = sp(ctx).getInt(K_GRID, 3).coerceIn(2, 5)
    fun setGrid(ctx: Context, cols: Int) = sp(ctx).edit().putInt(K_GRID, cols.coerceIn(2, 5)).apply()
    fun homeLayout(ctx: Context) = sp(ctx).getInt(K_HOME_LAYOUT, 0)
    fun setHomeLayout(ctx: Context, mode: Int) = sp(ctx).edit().putInt(K_HOME_LAYOUT, mode).apply()
    fun syncOn(ctx: Context) = sp(ctx).getBoolean(K_SYNC_ON, false)
    fun syncWifiOnly(ctx: Context) = sp(ctx).getBoolean(K_SYNC_WIFI_ONLY, true)
    fun syncCharging(ctx: Context) = sp(ctx).getBoolean(K_SYNC_CHARGING, false)
    fun syncInterval(ctx: Context) = sp(ctx).getInt(K_SYNC_INTERVAL, 15)
    fun autoUpload(ctx: Context) = sp(ctx).getBoolean(K_AUTO_UPLOAD, true)
    fun deleteAfterUpload(ctx: Context) = sp(ctx).getBoolean(K_DEL_LOCAL, false)
    fun notif(ctx: Context) = sp(ctx).getBoolean(K_NOTIF, true)
    fun notifSound(ctx: Context) = sp(ctx).getBoolean(K_NOTIF_SOUND, true)
    fun notifVibrate(ctx: Context) = sp(ctx).getBoolean(K_NOTIF_VIBRATE, false)
    fun hqThumbs(ctx: Context) = sp(ctx).getBoolean(K_HQ_THUMB, false)
    fun autoDownload(ctx: Context) = sp(ctx).getBoolean(K_AUTO_DOWNLOAD, true)
    fun videoQuality(ctx: Context) = sp(ctx).getInt(K_VIDEO_QUALITY, 0)
    fun albumGroup(ctx: Context) = sp(ctx).getBoolean(K_ALBUM_GROUP, true)
    fun animations(ctx: Context) = sp(ctx).getBoolean(K_ANIMATIONS, true)
    fun batterySaver(ctx: Context) = sp(ctx).getBoolean(K_BATTERY_SAVER, false)
    fun lowRam(ctx: Context) = sp(ctx).getBoolean(K_LOW_RAM, false)
    fun haptics(ctx: Context) = sp(ctx).getBoolean(K_HAPTICS, true)
    fun showDates(ctx: Context) = sp(ctx).getBoolean(K_BUBBLE_DATE, true)
    fun sortOrder(ctx: Context) = sp(ctx).getInt(K_SORT, 0)
    fun setSortOrder(ctx: Context, order: Int) = sp(ctx).edit().putInt(K_SORT, order).apply()
    fun showStats(ctx: Context) = sp(ctx).getBoolean(K_STATS, true)
    fun confirmDelete(ctx: Context) = sp(ctx).getBoolean(K_CONFIRM_DELETE, true)
    fun keepScreenOn(ctx: Context) = sp(ctx).getBoolean(K_KEEP_SCREEN_ON, false)
    fun compressImages(ctx: Context) = sp(ctx).getBoolean(K_UPLOAD_COMPRESS_IMG, false)
    fun albumChunk(ctx: Context) = sp(ctx).getInt(K_UPLOAD_CHUNK_ALBUM, 10).coerceIn(1, 10)
    fun incognito(ctx: Context) = sp(ctx).getBoolean(K_INCOGNITO, false)
    fun appLock(ctx: Context) = sp(ctx).getBoolean(K_FINGERPRINT, false)
    fun defaultDest(ctx: Context) = sp(ctx).getLong(K_DEFAULT_DEST, 0L)
    fun cacheMaxMb(ctx: Context) = sp(ctx).getInt(K_CACHE_MAX_MB, 0)
    fun setCacheMaxMb(ctx: Context, mb: Int) = sp(ctx).edit().putInt(K_CACHE_MAX_MB, mb).apply()
    fun cacheTtlDays(ctx: Context) = sp(ctx).getInt(K_CACHE_TTL_DAYS, 0)
    fun setCacheTtlDays(ctx: Context, days: Int) = sp(ctx).edit().putInt(K_CACHE_TTL_DAYS, days).apply()
    fun setAutoDownload(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean(K_AUTO_DOWNLOAD, on).apply()
    fun setShowStats(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean(K_STATS, on).apply()
    fun setDeleteAfterUpload(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean(K_DEL_LOCAL, on).apply()

    // ---- Favorites / Starred items ("chatId:messageId") ----
    private fun favKey(chatId: Long, msgId: Long): String = "$chatId:$msgId"

    private fun favSet(ctx: Context): MutableSet<String> =
        HashSet(sp(ctx).getStringSet(K_FAVORITES, emptySet()) ?: emptySet())

    fun isFavorite(ctx: Context, chatId: Long, msgId: Long): Boolean =
        sp(ctx).getStringSet(K_FAVORITES, emptySet())?.contains(favKey(chatId, msgId)) == true

    fun toggleFavorite(ctx: Context, chatId: Long, msgId: Long): Boolean {
        val set = favSet(ctx)
        val key = favKey(chatId, msgId)
        val added = if (set.contains(key)) { set.remove(key); false } else { set.add(key); true }
        sp(ctx).edit().putStringSet(K_FAVORITES, set).apply()
        return added
    }

    fun setFavorite(ctx: Context, chatId: Long, msgId: Long, fav: Boolean) {
        val set = favSet(ctx)
        val key = favKey(chatId, msgId)
        if (fav) set.add(key) else set.remove(key)
        sp(ctx).edit().putStringSet(K_FAVORITES, set).apply()
    }

    fun favoriteCount(ctx: Context): Int =
        sp(ctx).getStringSet(K_FAVORITES, emptySet())?.size ?: 0

    fun favoriteIdsForChat(ctx: Context, chatId: Long): Set<Long> {
        val prefix = "$chatId:"
        val raw = sp(ctx).getStringSet(K_FAVORITES, emptySet()) ?: return emptySet()
        val out = HashSet<Long>()
        for (entry in raw) {
            if (entry.startsWith(prefix)) {
                entry.substring(prefix.length).toLongOrNull()?.let { out.add(it) }
            }
        }
        return out
    }

    fun addUploadStat(ctx: Context, bytes: Long) {
        val s = sp(ctx)
        s.edit()
            .putInt(K_TOTAL_UP, s.getInt(K_TOTAL_UP, 0) + 1)
            .putLong(K_TOTAL_BYTES, s.getLong(K_TOTAL_BYTES, 0) + bytes)
            .apply()
    }

    fun setSyncOn(ctx: Context, on: Boolean) {
        sp(ctx).edit().putBoolean(K_SYNC_ON, on).apply()
    }

    fun totalUploads(ctx: Context) = sp(ctx).getInt(K_TOTAL_UP, 0)
    fun totalBytes(ctx: Context) = sp(ctx).getLong(K_TOTAL_BYTES, 0L)

    // ---- Cloud folders (created private channels OR imported existing channels/groups) ----
    data class CloudFolder(
        val chatId: Long,
        val title: String,
        val emoji: String,
        val createdAt: Long,
        val isUserCreated: Boolean,
        val colorHex: String = "#2AABEE",
        val customIconPath: String = "",
        val pinned: Boolean = false
    )

    /**
     * Cloud folders are stored per Telegram account: the account that created /
     * imported a folder is the only one that sees it after account switching.
     * Slot 0 keeps the legacy key, later slots get suffixed keys.
     */
    private fun foldersKey(ctx: Context): String {
        val slot = activeAccountSlot(ctx)
        return if (slot > 0) "${K_FOLDERS}_slot$slot" else K_FOLDERS
    }

    private fun syncKey(ctx: Context): String {
        val slot = activeAccountSlot(ctx)
        return if (slot > 0) "${K_SYNC_FOLDERS}_slot$slot" else K_SYNC_FOLDERS
    }

    fun folders(ctx: Context): MutableList<CloudFolder> {
        val arr = sp(ctx).getString(foldersKey(ctx), null) ?: return mutableListOf()
        return try {
            val a = JSONArray(arr)
            MutableList(a.length()) { i ->
                val o = a.getJSONObject(i)
                CloudFolder(
                    o.getLong("chatId"), o.getString("title"),
                    o.optString("emoji", ""), o.optLong("createdAt"),
                    o.optBoolean("userCreated", false),
                    o.optString("colorHex", "#2AABEE"),
                    o.optString("customIconPath", ""),
                    o.optBoolean("pinned", false)
                )
            }
        } catch (_: Exception) { mutableListOf() }
    }

    fun saveFolders(ctx: Context, list: List<CloudFolder>) {
        val a = JSONArray()
        for (f in list) {
            val o = JSONObject()
            o.put("chatId", f.chatId); o.put("title", f.title)
            o.put("emoji", f.emoji); o.put("createdAt", f.createdAt)
            o.put("userCreated", f.isUserCreated)
            o.put("colorHex", f.colorHex)
            o.put("customIconPath", f.customIconPath)
            o.put("pinned", f.pinned)
            a.put(o)
        }
        sp(ctx).edit().putString(foldersKey(ctx), a.toString()).apply()
    }

    fun toggleFolderPin(ctx: Context, chatId: Long): Boolean {
        val list = folders(ctx)
        val idx = list.indexOfFirst { it.chatId == chatId }
        if (idx < 0) return false
        val nowPinned = !list[idx].pinned
        list[idx] = list[idx].copy(pinned = nowPinned)
        saveFolders(ctx, list)
        return nowPinned
    }

    fun moveFolder(ctx: Context, chatId: Long, delta: Int): Boolean {
        val list = folders(ctx)
        val idx = list.indexOfFirst { it.chatId == chatId }
        if (idx < 0) return false
        val target = idx + delta
        if (target !in list.indices) return false
        val item = list.removeAt(idx)
        list.add(target, item)
        saveFolders(ctx, list)
        return true
    }

    fun subFolders(ctx: Context, chatId: Long): MutableList<String> {
        val raw = sp(ctx).getString("sub_folders_$chatId", null) ?: return mutableListOf()
        return try {
            val a = JSONArray(raw)
            MutableList(a.length()) { a.getString(it) }
        } catch (_: Exception) { mutableListOf() }
    }

    fun addSubFolder(ctx: Context, chatId: Long, name: String) {
        val clean = name.trim().replace("#", "")
        if (clean.isEmpty()) return
        val list = subFolders(ctx, chatId)
        if (list.none { it.equals(clean, ignoreCase = true) }) {
            list.add(clean)
            val a = JSONArray()
            list.forEach { a.put(it) }
            sp(ctx).edit().putString("sub_folders_$chatId", a.toString()).apply()
        }
    }

    fun removeSubFolder(ctx: Context, chatId: Long, name: String) {
        val list = subFolders(ctx, chatId)
        list.removeAll { it.equals(name, ignoreCase = true) }
        val a = JSONArray()
        list.forEach { a.put(it) }
        sp(ctx).edit().putString("sub_folders_$chatId", a.toString()).apply()
    }

    fun addFolder(ctx: Context, f: CloudFolder) {
        val list = folders(ctx)
        list.removeAll { it.chatId == f.chatId }
        list.add(f)
        saveFolders(ctx, list)
    }

    fun updateFolderStyle(
        ctx: Context,
        chatId: Long,
        newTitle: String? = null,
        emoji: String? = null,
        colorHex: String? = null,
        customIconPath: String? = null
    ) {
        val list = folders(ctx)
        val idx = list.indexOfFirst { it.chatId == chatId }
        if (idx >= 0) {
            val cur = list[idx]
            list[idx] = cur.copy(
                title = newTitle?.trim()?.ifBlank { cur.title } ?: cur.title,
                emoji = emoji ?: cur.emoji,
                colorHex = colorHex ?: cur.colorHex,
                customIconPath = customIconPath ?: cur.customIconPath
            )
            saveFolders(ctx, list)
        }
    }

    fun renameFolder(ctx: Context, chatId: Long, newTitle: String) {
        val clean = newTitle.trim()
        if (clean.isEmpty()) return
        val list = folders(ctx)
        val idx = list.indexOfFirst { it.chatId == chatId }
        if (idx >= 0) {
            list[idx] = list[idx].copy(title = clean)
            saveFolders(ctx, list)
        }
    }

    fun removeFolder(ctx: Context, chatId: Long) {
        val list = folders(ctx)
        val removed = list.firstOrNull { it.chatId == chatId }
        if (removed != null && !removed.isUserCreated) {
            addRecentRemovedChannel(ctx, removed.chatId, removed.title, removed.emoji != "👥")
        }
        list.removeAll { it.chatId == chatId }
        saveFolders(ctx, list)
    }

    private const val K_RECENT_REMOVED = "recent_removed_channels_v372"

    fun addRecentRemovedChannel(ctx: Context, chatId: Long, title: String, isChannel: Boolean) {
        val arr = try { JSONArray(sp(ctx).getString(K_RECENT_REMOVED, "[]")) } catch (_: Exception) { JSONArray() }
        val next = JSONArray()
        next.put(JSONObject().apply {
            put("chatId", chatId)
            put("title", title)
            put("isChannel", isChannel)
            put("removedAt", System.currentTimeMillis())
        })
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optLong("chatId") != chatId && next.length() < 30) next.put(o)
        }
        sp(ctx).edit().putString(K_RECENT_REMOVED, next.toString()).apply()
    }

    fun recentRemovedChannels(ctx: Context): List<Td.JoinedChat> {
        val arr = try { JSONArray(sp(ctx).getString(K_RECENT_REMOVED, "[]")) } catch (_: Exception) { return emptyList() }
        val out = ArrayList<Td.JoinedChat>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val cid = o.optLong("chatId", 0L)
            val title = o.optString("title", "").trim()
            if (cid != 0L && title.isNotEmpty()) {
                out.add(Td.JoinedChat(cid, title, isChannel = o.optBoolean("isChannel", true), isProtected = false))
            }
        }
        return out
    }

    fun clearRecentRemovedChannel(ctx: Context, chatId: Long) {
        val arr = try { JSONArray(sp(ctx).getString(K_RECENT_REMOVED, "[]")) } catch (_: Exception) { return }
        val next = JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optLong("chatId") != chatId) next.put(o)
        }
        sp(ctx).edit().putString(K_RECENT_REMOVED, next.toString()).apply()
    }

    // ---- Sync folder configs (SAF tree uri + destination) ----
    data class SyncFolder(
        val treeUri: String,
        val label: String,
        val destChatId: Long,     // 0 = Saved Messages
        val lastSync: Long,
        val lastCount: Int,
        val autoUpload: Boolean = true,
        val uploadExisting: Boolean = true,
        val subFolder: String = ""
    )

    fun syncFolders(ctx: Context): MutableList<SyncFolder> {
        val arr = sp(ctx).getString(syncKey(ctx), null) ?: return mutableListOf()
        return try {
            val a = JSONArray(arr)
            MutableList(a.length()) { i ->
                val o = a.getJSONObject(i)
                SyncFolder(
                    o.getString("treeUri"), o.optString("label", "Folder"),
                    o.optLong("destChatId", 0L), o.optLong("lastSync", 0L),
                    o.optInt("lastCount", 0), o.optBoolean("autoUpload", true),
                    o.optBoolean("uploadExisting", true),
                    o.optString("subFolder", "")
                )
            }
        } catch (_: Exception) { mutableListOf() }
    }

    fun saveSyncFolders(ctx: Context, list: List<SyncFolder>) {
        val a = JSONArray()
        for (f in list) {
            val o = JSONObject()
            o.put("treeUri", f.treeUri); o.put("label", f.label)
            o.put("destChatId", f.destChatId); o.put("lastSync", f.lastSync)
            o.put("lastCount", f.lastCount); o.put("autoUpload", f.autoUpload)
            o.put("uploadExisting", f.uploadExisting)
            o.put("subFolder", f.subFolder)
            a.put(o)
        }
        sp(ctx).edit().putString(syncKey(ctx), a.toString()).apply()
    }

    // ---- v8.0 Playback Resume (Continue Watching) ----
    private const val K_PLAYBACK_POS = "playback_positions_v8"
    private const val K_BG_AUDIO = "bg_audio_play_v8"
    private const val K_UPLOAD_SIGS = "upload_signatures_v8"

    fun bgAudioPlay(ctx: Context): Boolean = sp(ctx).getBoolean(K_BG_AUDIO, false)
    fun setBgAudioPlay(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean(K_BG_AUDIO, on).apply()

    fun savePlaybackPos(ctx: Context, chatId: Long, msgId: Long, posMs: Long, durMs: Long) {
        if (msgId == 0L || durMs <= 0L) return
        val key = "${chatId}_${msgId}"
        val raw = sp(ctx).getString(K_PLAYBACK_POS, "{}") ?: "{}"
        val obj = try { JSONObject(raw) } catch (_: Exception) { JSONObject() }
        // Auto-clear if watched > 92% or < 3 seconds
        if (posMs < 3_000L || posMs > (durMs * 92L) / 100L) {
            obj.remove(key)
        } else {
            obj.put(key, posMs)
            // Keep bounded to 100 entries
            if (obj.length() > 100) {
                val firstKey = obj.keys().next()
                obj.remove(firstKey)
            }
        }
        sp(ctx).edit().putString(K_PLAYBACK_POS, obj.toString()).apply()
    }

    fun getPlaybackPos(ctx: Context, chatId: Long, msgId: Long): Long {
        if (msgId == 0L) return 0L
        val raw = sp(ctx).getString(K_PLAYBACK_POS, null) ?: return 0L
        return try { JSONObject(raw).optLong("${chatId}_${msgId}", 0L) } catch (_: Exception) { 0L }
    }

    // ---- v21.0 Preserved originals (instant full-quality viewing of uploads) ----
    fun saveOriginalPath(ctx: Context, chatId: Long, messageId: Long, path: String) {
        if (chatId == 0L || messageId <= 0L || path.isBlank()) return
        sp(ctx).edit().putString("origpath_" + chatId + "_" + messageId, path).apply()
    }

    fun originalPath(ctx: Context, chatId: Long, messageId: Long): String? {
        if (chatId == 0L || messageId <= 0L) return null
        return sp(ctx).getString("origpath_" + chatId + "_" + messageId, null)
            ?.takeIf { java.io.File(it).exists() }
    }

    // ---- v8.0 Duplicate Upload Prevention ----
    fun addUploadSignature(ctx: Context, chatId: Long, name: String, size: Long) {
        if (name.isBlank() || size <= 0L) return
        val sig = "${chatId}|${name.lowercase()}|$size"
        val set = sp(ctx).getStringSet(K_UPLOAD_SIGS, null)?.toMutableSet() ?: mutableSetOf()
        set.add(sig)
        if (set.size > 1500) {
            val trimmed = set.toList().takeLast(1200).toSet()
            sp(ctx).edit().putStringSet(K_UPLOAD_SIGS, trimmed).apply()
        } else {
            sp(ctx).edit().putStringSet(K_UPLOAD_SIGS, set).apply()
        }
    }

    fun hasUploadSignature(ctx: Context, chatId: Long, name: String, size: Long): Boolean {
        if (name.isBlank() || size <= 0L) return false
        val sig = "${chatId}|${name.lowercase()}|$size"
        return sp(ctx).getStringSet(K_UPLOAD_SIGS, null)?.contains(sig) == true
    }

    fun hasUploadSignatureAnywhere(ctx: Context, name: String, size: Long): Boolean {
        if (name.isBlank() || size <= 0L) return false
        val suffix = "|${name.lowercase()}|$size"
        val set = sp(ctx).getStringSet(K_UPLOAD_SIGS, null) ?: return false
        return set.any { it.endsWith(suffix) }
    }

    // ---- v9.0 Private Vault Locked Folders & Auto-Play Next & Config Backup/Restore ----
    private const val K_LOCKED_FOLDERS = "locked_folders_v9"
    private const val K_AUTO_PLAY_NEXT = "auto_play_next_v9"

    fun autoPlayNext(ctx: Context): Boolean = sp(ctx).getBoolean(K_AUTO_PLAY_NEXT, true)
    fun setAutoPlayNext(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean(K_AUTO_PLAY_NEXT, on).apply()

    fun lockedFolderIds(ctx: Context): Set<Long> =
        sp(ctx).getStringSet(K_LOCKED_FOLDERS, null)?.mapNotNull { it.toLongOrNull() }?.toSet() ?: emptySet()

    fun isFolderLocked(ctx: Context, chatId: Long): Boolean = lockedFolderIds(ctx).contains(chatId)

    fun toggleFolderLock(ctx: Context, chatId: Long): Boolean {
        val set = sp(ctx).getStringSet(K_LOCKED_FOLDERS, null)?.toMutableSet() ?: mutableSetOf()
        val key = chatId.toString()
        val nowLocked = if (set.contains(key)) { set.remove(key); false } else { set.add(key); true }
        sp(ctx).edit().putStringSet(K_LOCKED_FOLDERS, set).apply()
        return nowLocked
    }

    fun exportConfigJson(ctx: Context): String {
        val root = JSONObject()
        root.put("version", 90)
        root.put("exportedAt", System.currentTimeMillis())
        root.put("folders", sp(ctx).getString(K_FOLDERS, "[]"))
        root.put("favorites", JSONArray((sp(ctx).getStringSet("favorites_v45", null) ?: emptySet()).toList()))
        root.put("lockedFolders", JSONArray((sp(ctx).getStringSet(K_LOCKED_FOLDERS, null) ?: emptySet()).toList()))
        root.put("gridCols", grid(ctx))
        root.put("sortOrder", sortOrder(ctx))
        root.put("homeLayout", homeLayout(ctx))
        root.put("compressImages", compressImages(ctx))
        root.put("autoPlayNext", autoPlayNext(ctx))
        root.put("bgAudioPlay", bgAudioPlay(ctx))
        return root.toString(2)
    }

    fun importConfigJson(ctx: Context, jsonStr: String): Boolean = try {
        val root = JSONObject(jsonStr)
        val ed = sp(ctx).edit()
        root.optString("folders", "").takeIf { it.startsWith("[") }?.let { ed.putString(K_FOLDERS, it) }
        root.optJSONArray("favorites")?.let { arr ->
            val set = mutableSetOf<String>()
            for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotBlank() }?.let { set.add(it) }
            ed.putStringSet("favorites_v45", set)
        }
        root.optJSONArray("lockedFolders")?.let { arr ->
            val set = mutableSetOf<String>()
            for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotBlank() }?.let { set.add(it) }
            ed.putStringSet(K_LOCKED_FOLDERS, set)
        }
        if (root.has("gridCols")) ed.putInt(K_GRID, root.optInt("gridCols", 3))
        if (root.has("sortOrder")) ed.putInt(K_SORT, root.optInt("sortOrder", 0))
        if (root.has("homeLayout")) ed.putInt(K_HOME_LAYOUT, root.optInt("homeLayout", 0))
        if (root.has("compressImages")) ed.putBoolean(K_UPLOAD_COMPRESS_IMG, root.optBoolean("compressImages", false))
        if (root.has("autoPlayNext")) ed.putBoolean(K_AUTO_PLAY_NEXT, root.optBoolean("autoPlayNext", true))
        if (root.has("bgAudioPlay")) ed.putBoolean(K_BG_AUDIO, root.optBoolean("bgAudioPlay", false))
        ed.apply()
        true
    } catch (_: Exception) { false }

    // ---- v11.0 Multi-Account Switcher & Trash Recycle Bin ----
    private const val K_ACTIVE_ACC = "active_account_slot_v11"
    private const val K_ACC_SLOTS = "account_slots_v11"
    private const val K_TRASH_CHAT = "trash_chat_id_v11"

    data class AccountSlot(
        val slotId: Int,
        val displayName: String,
        val phone: String,
        val userId: Long
    )

    fun activeAccountSlot(ctx: Context): Int = sp(ctx).getInt(K_ACTIVE_ACC, 0)
    fun setActiveAccountSlot(ctx: Context, slotId: Int) =
        sp(ctx).edit().putInt(K_ACTIVE_ACC, slotId).apply()

    fun accountSlots(ctx: Context): MutableList<AccountSlot> {
        val raw = sp(ctx).getString(K_ACC_SLOTS, null) ?: return mutableListOf()
        return try {
            val a = JSONArray(raw)
            MutableList(a.length()) { i ->
                val o = a.getJSONObject(i)
                AccountSlot(
                    o.optInt("slotId", 0),
                    o.optString("displayName", "Account"),
                    o.optString("phone", ""),
                    o.optLong("userId", 0L)
                )
            }
        } catch (_: Exception) { mutableListOf() }
    }

    fun upsertAccountSlot(ctx: Context, slot: AccountSlot) {
        val list = accountSlots(ctx)
        list.removeAll { it.slotId == slot.slotId }
        list.add(slot)
        list.sortBy { it.slotId }
        val a = JSONArray()
        for (it in list) {
            a.put(JSONObject().apply {
                put("slotId", it.slotId)
                put("displayName", it.displayName)
                put("phone", it.phone)
                put("userId", it.userId)
            })
        }
        sp(ctx).edit().putString(K_ACC_SLOTS, a.toString()).apply()
    }

    fun nextFreeAccountSlot(ctx: Context): Int {
        val used = accountSlots(ctx).map { it.slotId }.toSet()
        var i = 0
        while (used.contains(i)) i++
        return i
    }

    fun trashChatId(ctx: Context): Long = sp(ctx).getLong(K_TRASH_CHAT, 0L)
    fun setTrashChatId(ctx: Context, chatId: Long) =
        sp(ctx).edit().putLong(K_TRASH_CHAT, chatId).apply()

    /** Last app version the user has seen the "What's New" sheet for. */
    fun lastSeenVersion(ctx: Context): String =
        sp(ctx).getString(K_LAST_SEEN_VERSION, "") ?: ""

    fun setLastSeenVersion(ctx: Context, version: String) =
        sp(ctx).edit().putString(K_LAST_SEEN_VERSION, version).apply()

    fun accentColorHex(ctx: Context): String =
        sp(ctx).getString("accent_color_hex", "#2AABEE") ?: "#2AABEE"

    fun setAccentColorHex(ctx: Context, hex: String) =
        sp(ctx).edit().putString("accent_color_hex", hex).putInt(K_THEME_VERSION, themeVersion(ctx) + 1).apply()

    fun lockTimeoutSec(ctx: Context): Int =
        sp(ctx).getInt("lock_timeout_sec", 300)

    fun setLockTimeoutSec(ctx: Context, sec: Int) =
        sp(ctx).edit().putInt("lock_timeout_sec", sec).apply()
}
