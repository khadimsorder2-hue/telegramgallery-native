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
    const val K_GRID = "grid_columns"             // 2..5
    const val K_SYNC_ON = "sync_enabled"          // master toggle
    const val K_SYNC_WIFI_ONLY = "sync_wifi_only"
    const val K_SYNC_CHARGING = "sync_charging"
    const val K_SYNC_INTERVAL = "sync_interval"   // minutes
    const val K_AUTO_UPLOAD = "auto_upload_new"   // sync newly added files
    const val K_DEL_LOCAL = "delete_after_upload" // free phone space
    const val K_NOTIF = "notifications"
    const val K_NOTIF_SOUND = "notif_sound"
    const val K_NOTIF_VIBRATE = "notif_vibrate"
    const val K_HQ_THUMB = "hq_thumbs"
    const val K_AUTO_DOWNLOAD = "auto_download"   // auto-download viewing files
    const val K_VIDEO_QUALITY = "video_upload_quality" // 0 original, 1 compressed
    const val K_ALBUM_GROUP = "album_group"       // group photos into albums on send
    const val K_ANIMATIONS = "animations"
    const val K_BATTERY_SAVER = "battery_saver"
    const val K_LOW_RAM = "low_ram"               // aggressive memory saving
    const val K_HAPTICS = "haptics"
    const val K_BUBBLE_DATE = "show_dates"
    const val K_HIDE_VIDEOS = "hide_videos_from_grid" // for gallery view
    const val K_SORT = "sort_order"               // 0 newest, 1 oldest
    const val K_STATS = "show_storage_stats"
    const val K_CONFIRM_DELETE = "confirm_delete"
    const val K_KEEP_SCREEN_ON = "keep_screen_on"
    const val K_UPLOAD_COMPRESS_IMG = "compress_images"
    const val K_UPLOAD_CHUNK_ALBUM = "album_chunk"     // photos per album message
    const val K_INCOGNITO = "incognito_screenshots"
    const val K_FINGERPRINT = "app_lock_enabled"
    const val K_DEFAULT_DEST = "default_destination"   // chat id (0 = saved messages)
    const val K_FOLDERS = "cloud_folders"              // JSON array of folder configs
    const val K_SYNC_FOLDERS = "sync_folders"          // JSON array of sync configs
    const val K_TOTAL_UP = "stat_uploads_total"
    const val K_TOTAL_BYTES = "stat_uploads_bytes"

    fun theme(ctx: Context) = sp(ctx).getInt(K_THEME, 0)
    fun setTheme(ctx: Context, mode: Int) { sp(ctx).edit().putInt(K_THEME, mode).apply() }
    fun grid(ctx: Context) = sp(ctx).getInt(K_GRID, 3).coerceIn(2, 5)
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
    fun showStats(ctx: Context) = sp(ctx).getBoolean(K_STATS, true)
    fun confirmDelete(ctx: Context) = sp(ctx).getBoolean(K_CONFIRM_DELETE, true)
    fun keepScreenOn(ctx: Context) = sp(ctx).getBoolean(K_KEEP_SCREEN_ON, false)
    fun compressImages(ctx: Context) = sp(ctx).getBoolean(K_UPLOAD_COMPRESS_IMG, false)
    fun albumChunk(ctx: Context) = sp(ctx).getInt(K_UPLOAD_CHUNK_ALBUM, 10).coerceIn(1, 10)
    fun incognito(ctx: Context) = sp(ctx).getBoolean(K_INCOGNITO, false)
    fun appLock(ctx: Context) = sp(ctx).getBoolean(K_FINGERPRINT, false)
    fun defaultDest(ctx: Context) = sp(ctx).getLong(K_DEFAULT_DEST, 0L)

    // stats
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

    // ---- Cloud folders (private channels created by the app) ----
    data class CloudFolder(
        val chatId: Long,
        val title: String,
        val emoji: String,
        val createdAt: Long,
        val isUserCreated: Boolean
    )

    fun folders(ctx: Context): MutableList<CloudFolder> {
        val arr = sp(ctx).getString(K_FOLDERS, null) ?: return mutableListOf()
        return try {
            val a = JSONArray(arr)
            MutableList(a.length()) { i ->
                val o = a.getJSONObject(i)
                CloudFolder(
                    o.getLong("chatId"), o.getString("title"),
                    o.optString("emoji", "📁"), o.optLong("createdAt"),
                    o.optBoolean("userCreated", false)
                )
            }
        } catch (e: Exception) { mutableListOf() }
    }

    fun saveFolders(ctx: Context, list: List<CloudFolder>) {
        val a = JSONArray()
        for (f in list) {
            val o = JSONObject()
            o.put("chatId", f.chatId); o.put("title", f.title)
            o.put("emoji", f.emoji); o.put("createdAt", f.createdAt)
            o.put("userCreated", f.isUserCreated)
            a.put(o)
        }
        sp(ctx).edit().putString(K_FOLDERS, a.toString()).apply()
    }

    fun addFolder(ctx: Context, f: CloudFolder) {
        val list = folders(ctx)
        list.removeAll { it.chatId == f.chatId }
        list.add(f)
        saveFolders(ctx, list)
    }

    fun removeFolder(ctx: Context, chatId: Long) {
        val list = folders(ctx)
        list.removeAll { it.chatId == chatId }
        saveFolders(ctx, list)
    }

    // ---- Sync folder configs (SAF tree uri + destination) ----
    data class SyncFolder(
        val treeUri: String,
        val label: String,
        val destChatId: Long,     // 0 = Saved Messages
        val lastSync: Long,
        val lastCount: Int
    )

    fun syncFolders(ctx: Context): MutableList<SyncFolder> {
        val arr = sp(ctx).getString(K_SYNC_FOLDERS, null) ?: return mutableListOf()
        return try {
            val a = JSONArray(arr)
            MutableList(a.length()) { i ->
                val o = a.getJSONObject(i)
                SyncFolder(
                    o.getString("treeUri"), o.optString("label", "Folder"),
                    o.optLong("destChatId", 0L), o.optLong("lastSync", 0L),
                    o.optInt("lastCount", 0)
                )
            }
        } catch (e: Exception) { mutableListOf() }
    }

    fun saveSyncFolders(ctx: Context, list: List<SyncFolder>) {
        val a = JSONArray()
        for (f in list) {
            val o = JSONObject()
            o.put("treeUri", f.treeUri); o.put("label", f.label)
            o.put("destChatId", f.destChatId); o.put("lastSync", f.lastSync)
            o.put("lastCount", f.lastCount)
            a.put(o)
        }
        sp(ctx).edit().putString(K_SYNC_FOLDERS, a.toString()).apply()
    }
}
