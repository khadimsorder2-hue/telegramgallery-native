package com.md.clouddrive

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.drinkless.tdlib.TdApi
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Ad-Free TeraBox Web API Client & Telegram Transfer Engine (v36.3).
 *
 * - Uses Real Android Chrome User-Agent (zero `; wv)` WebView token) so Sign in with Google works natively.
 * - Supports Drive browsing (`/api/list`), Quota (`/api/quota`), Direct Downloads (`/api/filemetas` + `dlink`),
 *   Move deletion (`/api/filemanager?opera=delete`), and Ad-Free Share Link resolution (`/share/list`).
 * - Transfers single files, folders, Whole Drive, or Share Links directly into Telegram channels / Saved Messages
 *   with nested `[dir:/...]` subfolders, automatic >1.95 GB `.tcpartNNN` splitting, and FLOOD_WAIT auto-resume.
 */
object TeraBoxClient {

    const val REAL_ANDROID_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8 Pro) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.6478.134 Mobile Safari/537.36"

    private const val PREF_NAME = "telecloud_terabox_v1"
    private const val CP_PREF = "telecloud_tb_checkpoint_v1"
    private const val CP_TTL_MS = 7L * 24L * 60L * 60L * 1000L

    @Volatile
    var lastListError: String = ""
        private set
    private const val DEFAULT_HOST = "https://www.1024terabox.com"
    private const val SPLIT_CHUNK_BYTES = 1950L * 1024L * 1024L

    val SUPPORTED_SHARE_HOSTS = listOf(
        "terabox.com", "1024terabox.com", "teraboxapp.com", "1024tera.com",
        "terasharelink.com", "terasharefile.com", "terafileshare.com", "teraboxshare.com",
        "mirrobox.com", "nephobox.com", "freeterabox.com",
        "4funbox.com", "momerybox.com", "teraboxlink.com"
    )

    data class TbQuota(
        val usedBytes: Long,
        val totalBytes: Long,
        val displayName: String
    )

    data class TbItem(
        val fsId: Long,
        val path: String,
        val name: String,
        val size: Long,
        val isDir: Boolean,
        val modifiedSec: Long,
        val dlink: String = "",
        val relativeSubPath: String = "",
        val thumbUrl: String = ""
    )

    data class ShareResult(
        val ok: Boolean,
        val error: String = "",
        val title: String = "TeraBox_Share",
        val items: List<TbItem> = emptyList()
    )

    private fun sp(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun isConnected(ctx: Context): Boolean = !savedNdus(ctx).isBlank()

    fun savedNdus(ctx: Context): String = sp(ctx).getString("ndus", "").orEmpty()

    fun savedCookieHeader(ctx: Context): String {
        val full = sp(ctx).getString("cookie_header", "").orEmpty()
        val base = when {
            full.contains("ndus=") -> full
            savedNdus(ctx).isNotBlank() -> "ndus=${savedNdus(ctx)}"
            else -> ""
        }
        return if (base.isNotBlank() && !base.contains("PANWEB=")) "$base; PANWEB=1" else base
    }

    /** Auto-extracts `jsToken` from TeraBox page HTML when not yet cached. */
    fun ensureJsToken(ctx: Context, pageUrl: String? = null): String {
        val cached = savedJsToken(ctx)
        if (cached.length >= 16) return cached
        val cookie = savedCookieHeader(ctx)
        val host = activeHost(ctx)
        val target = pageUrl?.takeIf { it.startsWith("http") } ?: "$host/main"
        val (code, html) = httpGet(target, cookie, host)
        if (code != 200 || html.isBlank()) return ""
        val patterns = listOf(
            Regex("""fn%28%22([A-F0-9]{20,})%22%29""", RegexOption.IGNORE_CASE),
            Regex("""window\.jsToken\s*=\s*["']([^"']{16,})["']"""),
            Regex("""jsToken["']?\s*[:=]\s*["']([A-F0-9]{20,})["']""", RegexOption.IGNORE_CASE)
        )
        for (p in patterns) {
            val found = p.find(html)?.groupValues?.get(1)?.trim().orEmpty()
            if (found.length >= 16) {
                sp(ctx).edit().putString("js_token", found).apply()
                return found
            }
        }
        return ""
    }

    fun buildHlsStreamUrl(ctx: Context, item: TbItem, quality: String = "M3U8_AUTO_720"): String {
        val host = activeHost(ctx)
        val encPath = URLEncoder.encode(item.path, "UTF-8")
        return "$host/api/streaming?app_id=250528&web=1&channel=dubox&clienttype=0&type=$quality&path=$encPath"
    }

    fun savedJsToken(ctx: Context): String = sp(ctx).getString("js_token", "").orEmpty()

    fun activeHost(ctx: Context): String =
        sp(ctx).getString("active_host", DEFAULT_HOST).orEmpty().ifBlank { DEFAULT_HOST }

    fun savedUserName(ctx: Context): String =
        sp(ctx).getString("user_name", "TeraBox User").orEmpty().ifBlank { "TeraBox User" }

    fun savedUsedBytes(ctx: Context): Long = sp(ctx).getLong("used_bytes", 0L)
    fun savedTotalBytes(ctx: Context): Long = sp(ctx).getLong("total_bytes", 0L)
    fun isQuotaStale(ctx: Context, maxAgeMs: Long = 5L * 60L * 1000L): Boolean =
        (System.currentTimeMillis() - sp(ctx).getLong("quota_updated_at", 0L)) > maxAgeMs

    fun savedQuotaSummary(ctx: Context): String {
        val used = savedUsedBytes(ctx)
        val total = savedTotalBytes(ctx)
        return if (total > 0L) "${Media.formatBytes(used)} / ${Media.formatBytes(total)}" else "Connected"
    }

    fun saveSession(
        ctx: Context,
        host: String,
        ndus: String,
        fullCookie: String = "",
        jsToken: String = ""
    ) {
        val cleanHost = if (host.startsWith("http")) host.trimEnd('/') else DEFAULT_HOST
        val cleanNdus = ndus.trim().removePrefix("ndus=").substringBefore(';').trim()
        val cookie = if (fullCookie.contains("ndus=")) fullCookie else "ndus=$cleanNdus"
        sp(ctx).edit()
            .putString("active_host", cleanHost)
            .putString("ndus", cleanNdus)
            .putString("cookie_header", cookie)
            .apply { if (jsToken.isNotBlank()) putString("js_token", jsToken.trim()) }
            .apply()
    }

    fun disconnect(ctx: Context) {
        sp(ctx).edit().clear().apply()
    }

    fun extractTeraBoxUrl(text: String?): String? {
        if (text.isNullOrBlank()) return null
        val m = Regex("https?://[^\\s\"'<>]+", RegexOption.IGNORE_CASE).findAll(text)
        for (match in m) {
            val u = match.value.trimEnd('.', ',', ')', ']')
            val lower = u.lowercase(Locale.US)
            if (SUPPORTED_SHARE_HOSTS.any { lower.contains(it) }) return u
        }
        return null
    }

    fun extractShortUrlCode(url: String): String? {
        val trimmed = url.trim()
        Regex("[?&]surl=([A-Za-z0-9_-]+)", RegexOption.IGNORE_CASE).find(trimmed)?.let {
            return it.groupValues[1]
        }
        Regex("/s/1?([A-Za-z0-9_-]+)", RegexOption.IGNORE_CASE).find(trimmed)?.let {
            return it.groupValues[1]
        }
        return null
    }

    fun fetchQuotaAndUser(ctx: Context): TbQuota? {
        val cookie = savedCookieHeader(ctx)
        if (cookie.isBlank()) return null
        val host = activeHost(ctx)
        val (code, body) = httpGet("$host/api/quota?checkfree=1&checkexpire=1", cookie, host)
        if (code != 200) return null
        return try {
            val j = JSONObject(body)
            if (j.optInt("errno", -1) != 0) return null
            val used = j.optLong("used", 0L)
            val total = j.optLong("total", 0L)
            var uname = savedUserName(ctx)
            val (_, uBody) = httpGet("$host/api/check/login", cookie, host)
            try {
                val uj = JSONObject(uBody)
                val n = uj.optString("uname").ifBlank { uj.optJSONObject("data")?.optString("uname").orEmpty() }
                if (n.isNotBlank()) uname = n
            } catch (_: Exception) {}
            sp(ctx).edit()
                .putLong("used_bytes", used)
                .putLong("total_bytes", total)
                .putString("user_name", uname)
                .putLong("quota_updated_at", System.currentTimeMillis())
                .apply()
            TbQuota(used, total, uname)
        } catch (_: Exception) {
            null
        }
    }

    fun listDir(ctx: Context, dir: String = "/"): List<TbItem> {
        lastListError = ""
        val cookie = savedCookieHeader(ctx)
        if (cookie.isBlank()) {
            lastListError = "Not connected — tap 📦 TeraBox to Sign in with Google"
            return emptyList()
        }
        val host = activeHost(ctx)
        val normDir = if (dir.isBlank()) "/" else if (dir.startsWith("/")) dir else "/$dir"
        val encDir = URLEncoder.encode(normDir, "UTF-8")
        val jsTok = ensureJsToken(ctx).let { if (it.isNotBlank()) "&jsToken=${URLEncoder.encode(it, "UTF-8")}" else "" }
        val pageSize = 500
        val out = ArrayList<TbItem>()
        var page = 1
        while (page <= 20) {
            val url = "$host/api/list?app_id=250528&web=1&channel=dubox&clienttype=0&order=time&desc=1&num=$pageSize&page=$page&dir=$encDir$jsTok"
            val (code, body) = httpGet(url, cookie, host)
            if (code != 200) {
                if (page == 1) lastListError = "Network error (HTTP $code) from TeraBox"
                break
            }
            val parsedOk = try {
                val j = JSONObject(body)
                val errno = j.optInt("errno", -1)
                if (errno != 0) {
                    if (page == 1) {
                        lastListError = when (errno) {
                            -6 -> "Session expired — tap 📦 TeraBox to Re-Sign in with Google"
                            2, 400141 -> "Verification / captcha required — open TeraBox login to verify"
                            else -> j.optString("errmsg").ifBlank { "TeraBox error $errno" }
                        }
                    }
                    false
                } else {
                    val arr = j.optJSONArray("list")
                    if (arr == null || arr.length() == 0) {
                        false
                    } else {
                        for (i in 0 until arr.length()) {
                            val o = arr.getJSONObject(i)
                            val isDir = o.optInt("isdir", 0) == 1
                            out.add(
                                TbItem(
                                    fsId = o.optLong("fs_id", 0L),
                                    path = o.optString("path", normDir),
                                    name = o.optString("server_filename", "file"),
                                    size = o.optLong("size", 0L),
                                    isDir = isDir,
                                    modifiedSec = o.optLong("server_mtime", 0L),
                                    dlink = o.optString("dlink", ""),
                                    thumbUrl = o.optJSONObject("thumbs")?.let { t ->
                                        t.optString("url3").ifBlank { t.optString("url2") }.ifBlank { t.optString("url1") }.ifBlank { t.optString("icon") }
                                    }.orEmpty()
                                )
                            )
                        }
                        arr.length() >= pageSize
                    }
                }
            } catch (_: Exception) {
                if (page == 1) lastListError = "Failed to parse TeraBox response"
                false
            }
            if (!parsedOk) break
            page++
        }
        return out.sortedWith(compareByDescending<TbItem> { it.isDir }.thenByDescending { it.modifiedSec })
    }

    fun fetchDownloadLink(ctx: Context, fsId: Long): String? {
        val cookie = savedCookieHeader(ctx)
        if (cookie.isBlank() || fsId == 0L) return null
        val host = activeHost(ctx)
        val target = URLEncoder.encode("[$fsId]", "UTF-8")
        val url = "$host/api/filemetas?app_id=250528&web=1&dlink=1&target=$target"
        val (code, body) = httpGet(url, cookie, host)
        if (code != 200) return null
        return try {
            val j = JSONObject(body)
            val arr = j.optJSONArray("info") ?: return null
            if (arr.length() == 0) return null
            arr.getJSONObject(0).optString("dlink").takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    fun createRemoteFolder(ctx: Context, parentDir: String, folderName: String): Boolean {
        val cookie = savedCookieHeader(ctx)
        val clean = folderName.trim().replace(Regex("[\\\\/:*?\"<>|]"), "_")
        if (cookie.isBlank() || clean.isEmpty()) return false
        val host = activeHost(ctx)
        val fullPath = if (parentDir == "/" || parentDir.isBlank()) "/$clean" else "${parentDir.trimEnd('/')}/$clean"
        val jsTok = ensureJsToken(ctx).let { if (it.isNotBlank()) "&jsToken=${URLEncoder.encode(it, "UTF-8")}" else "" }
        val form = "path=${URLEncoder.encode(fullPath, "UTF-8")}&isdir=1&block_list=%5B%5D"
        val url = "$host/api/create?a=commit&app_id=250528&web=1$jsTok"
        val (code, body) = httpPostForm(url, form, cookie, host)
        if (code != 200) return false
        return try { JSONObject(body).optInt("errno", -1) == 0 } catch (_: Exception) { false }
    }

    fun renameRemotePath(ctx: Context, fullPath: String, newName: String): Boolean {
        val cookie = savedCookieHeader(ctx)
        val clean = newName.trim().replace(Regex("[\\\\/:*?\"<>|]"), "_")
        if (cookie.isBlank() || fullPath.isBlank() || clean.isEmpty()) return false
        val host = activeHost(ctx)
        val jsTok = ensureJsToken(ctx).let { if (it.isNotBlank()) "&jsToken=${URLEncoder.encode(it, "UTF-8")}" else "" }
        val entry = JSONObject().apply {
            put("path", fullPath)
            put("newname", clean)
        }
        val arr = JSONArray().apply { put(entry) }
        val form = "filelist=${URLEncoder.encode(arr.toString(), "UTF-8")}"
        val url = "$host/api/filemanager?opera=rename&async=0&onnest=fail&app_id=250528&web=1$jsTok"
        val (code, body) = httpPostForm(url, form, cookie, host)
        if (code != 200) return false
        return try { JSONObject(body).optInt("errno", -1) == 0 } catch (_: Exception) { false }
    }

    fun deleteRemotePaths(ctx: Context, paths: List<String>): Boolean {
        val cookie = savedCookieHeader(ctx)
        if (cookie.isBlank() || paths.isEmpty()) return false
        val host = activeHost(ctx)
        val jsTok = savedJsToken(ctx).let { if (it.isNotBlank()) "&jsToken=${URLEncoder.encode(it, "UTF-8")}" else "" }
        val arr = JSONArray()
        paths.forEach { arr.put(it) }
        val form = "filelist=${URLEncoder.encode(arr.toString(), "UTF-8")}"
        val url = "$host/api/filemanager?opera=delete&async=0&onnest=fail&app_id=250528&web=1$jsTok"
        val (code, body) = httpPostForm(url, form, cookie, host)
        if (code != 200) return false
        return try {
            JSONObject(body).optInt("errno", -1) == 0
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Ad-Free TeraBox Share Link Resolver:
     * Fetches file list (and recursively walks shared subfolders) from any TeraBox share link.
     */
    fun resolveShareLink(ctx: Context, shareUrl: String, pwd: String = ""): ShareResult {
        val shortUrl = extractShortUrlCode(shareUrl)
            ?: return ShareResult(false, "Invalid TeraBox share link")
        val host = activeHost(ctx)
        val cookie = savedCookieHeader(ctx)
        val allFiles = ArrayList<TbItem>()
        var rootTitle = "TeraBox_$shortUrl"

        fun walkShare(dir: String?, relSub: String, isRoot: Boolean, depth: Int): String? {
            if (depth > 5) return null
            val q = StringBuilder("$host/share/list?app_id=250528&web=1&channel=dubox&clienttype=0")
            q.append("&shorturl=").append(URLEncoder.encode(shortUrl, "UTF-8"))
            if (isRoot) q.append("&root=1") else q.append("&root=0&dir=").append(URLEncoder.encode(dir ?: "/", "UTF-8"))
            if (pwd.isNotBlank()) q.append("&pwd=").append(URLEncoder.encode(pwd.trim(), "UTF-8"))
            val (code, body) = httpGet(q.toString(), cookie, host)
            if (code != 200) return "HTTP $code from TeraBox"
            val j = try { JSONObject(body) } catch (_: Exception) { return "Unexpected response from TeraBox" }
            val errno = j.optInt("errno", -1)
            if (errno != 0) {
                val msg = j.optString("errmsg").ifBlank { "TeraBox error $errno (try connecting your TeraBox account first)" }
                return msg
            }
            val arr = j.optJSONArray("list") ?: return null
            if (isRoot && arr.length() == 1) {
                val first = arr.getJSONObject(0)
                val fn = first.optString("server_filename").trim()
                if (fn.isNotBlank()) rootTitle = fn.substringBeforeLast('.')
            } else if (isRoot) {
                val t = j.optString("title").trim()
                if (t.isNotBlank()) rootTitle = t
            }
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val isDir = o.optInt("isdir", 0) == 1
                val name = o.optString("server_filename", "file")
                val path = o.optString("path", "/$name")
                if (isDir) {
                    val childRel = if (relSub.isEmpty()) name else "$relSub/$name"
                    walkShare(path, childRel, isRoot = false, depth = depth + 1)
                } else {
                    allFiles.add(
                        TbItem(
                            fsId = o.optLong("fs_id", 0L),
                            path = path,
                            name = name,
                            size = o.optLong("size", 0L),
                            isDir = false,
                            modifiedSec = o.optLong("server_mtime", 0L),
                            dlink = o.optString("dlink", ""),
                            relativeSubPath = relSub,
                            thumbUrl = o.optJSONObject("thumbs")?.let { t ->
                                t.optString("url3").ifBlank { t.optString("url2") }.ifBlank { t.optString("url1") }.ifBlank { t.optString("icon") }
                            }.orEmpty()
                        )
                    )
                }
            }
            return null
        }

        val err = walkShare(null, "", isRoot = true, depth = 0)
        if (err != null && allFiles.isEmpty()) {
            return ShareResult(false, err)
        }
        val cleanTitle = rootTitle.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifBlank { "TeraBox_Share" }
        return ShareResult(true, "", cleanTitle, allFiles)
    }

    fun resolveSavedMessagesChatId(): Long {
        val me = Td.cast<TdApi.User>(Td.sendSync(TdApi.GetMe(), 15) ?: return 0L) ?: return 0L
        val chat = Td.cast<TdApi.Chat>(
            Td.sendSync(TdApi.CreatePrivateChat().apply {
                this.userId = me.id
                this.force = false
            }, 15) ?: return 0L
        )
        return chat?.id ?: 0L
    }

    fun downloadToFile(
        ctx: Context,
        dlink: String,
        outFile: File,
        cancelled: AtomicBoolean,
        onProgress: (Long, Long, Long) -> Unit
    ): Boolean {
        val cookie = savedCookieHeader(ctx)
        val host = activeHost(ctx)
        var currentUrl = dlink
        var redirects = 0
        var conn: HttpURLConnection? = null
        try {
            while (redirects < 6) {
                val c = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    instanceFollowRedirects = false
                    connectTimeout = 25000
                    readTimeout = 45000
                    setRequestProperty("User-Agent", REAL_ANDROID_UA)
                    setRequestProperty("Referer", "$host/")
                    setRequestProperty("Accept", "*/*")
                    if (cookie.isNotBlank()) setRequestProperty("Cookie", cookie)
                }
                val code = c.responseCode
                if (code in 300..399) {
                    val loc = c.getHeaderField("Location")
                    c.disconnect()
                    if (loc.isNullOrBlank()) return false
                    currentUrl = loc
                    redirects++
                } else {
                    conn = c
                    break
                }
            }
            val finalConn = conn ?: return false
            if (finalConn.responseCode !in 200..299) {
                finalConn.disconnect()
                return false
            }
            val total = finalConn.contentLengthLong.coerceAtLeast(0L)
            var downloaded = 0L
            val startMs = System.currentTimeMillis()
            val buf = ByteArray(64 * 1024)
            BufferedInputStream(finalConn.inputStream).use { inp ->
                BufferedOutputStream(FileOutputStream(outFile)).use { out ->
                    var lastEmit = 0L
                    while (!cancelled.get()) {
                        val r = inp.read(buf)
                        if (r <= 0) break
                        out.write(buf, 0, r)
                        downloaded += r
                        val now = System.currentTimeMillis()
                        if (now - lastEmit >= 350L) {
                            lastEmit = now
                            val elapsed = ((now - startMs) / 1000.0).coerceAtLeast(0.2)
                            val bps = (downloaded / elapsed).toLong()
                            onProgress(downloaded, total, bps)
                        }
                    }
                }
            }
            finalConn.disconnect()
            return !cancelled.get() && outFile.exists() && outFile.length() > 0L
        } catch (_: Exception) {
            try { conn?.disconnect() } catch (_: Exception) {}
            return false
        }
    }

    /**
     * 2-Way TeraBox Upload (3-step protocol):
     * 1) Compute 4 MB chunk MD5 `block_list`
     * 2) POST `/api/precreate` (returns `return_type == 2` for instant rapid-upload skip!)
     * 3) Multipart POST `/rest/2.0/pcs/superfile2` for each 4 MB chunk
     * 4) POST `/api/create` to commit file
     */
    fun uploadLocalFile(
        ctx: Context,
        localFile: File,
        remoteDir: String,
        remoteFileName: String,
        cancelled: AtomicBoolean,
        onProgress: (Int, String) -> Unit
    ): Boolean {
        val cookie = savedCookieHeader(ctx)
        if (cookie.isBlank() || !localFile.exists() || !localFile.isFile) return false
        val host = activeHost(ctx)
        val uploadHost = if (host.contains("1024terabox")) "https://c-jp.1024terabox.com" else "https://c-jp.terabox.com"
        val cleanName = remoteFileName.trim().replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { localFile.name }
        val normDir = if (remoteDir.isBlank() || remoteDir == "/") "" else "/${remoteDir.trim('/')}"
        val remotePath = "$normDir/$cleanName"
        val totalLen = localFile.length()
        val chunkSize = 4 * 1024 * 1024 // 4 MB standard TeraBox shard
        val jsTok = ensureJsToken(ctx).let { if (it.isNotBlank()) "&jsToken=${URLEncoder.encode(it, "UTF-8")}" else "" }

        // Step 1: Compute chunk MD5 block_list
        onProgress(2, "Hashing ${localFile.name}…")
        val md5List = ArrayList<String>()
        val buf = ByteArray(64 * 1024)
        FileInputStream(localFile).use { fis ->
            var remainingInChunk = chunkSize
            var md = java.security.MessageDigest.getInstance("MD5")
            var hasData = false
            while (!cancelled.get()) {
                val toRead = minOf(buf.size, remainingInChunk)
                val r = fis.read(buf, 0, toRead)
                if (r <= 0) {
                    if (hasData) md5List.add(md.digest().joinToString("") { "%02x".format(it) })
                    break
                }
                md.update(buf, 0, r)
                hasData = true
                remainingInChunk -= r
                if (remainingInChunk == 0) {
                    md5List.add(md.digest().joinToString("") { "%02x".format(it) })
                    md = java.security.MessageDigest.getInstance("MD5")
                    remainingInChunk = chunkSize
                    hasData = false
                }
            }
        }
        if (cancelled.get() || md5List.isEmpty()) return false
        val blockJson = JSONArray(md5List).toString()

        // Step 2: /api/precreate
        val preForm = "path=${URLEncoder.encode(remotePath, "UTF-8")}&size=$totalLen&isdir=0&autoinit=1&block_list=${URLEncoder.encode(blockJson, "UTF-8")}"
        val (preCode, preBody) = httpPostForm("$host/api/precreate?app_id=250528&web=1$jsTok", preForm, cookie, host)
        if (preCode != 200) return false
        val preJson = try { JSONObject(preBody) } catch (_: Exception) { return false }
        if (preJson.optInt("errno", -1) != 0) return false
        if (preJson.optInt("return_type", 0) == 2) {
            onProgress(100, "Instant rapid-upload complete")
            return true
        }
        val uploadId = preJson.optString("uploadid")
        if (uploadId.isBlank()) return false

        // Step 3: Upload 4 MB shards via multipart POST
        val boundary = "----TeleCloudTb${System.currentTimeMillis()}"
        var uploadedBytes = 0L
        FileInputStream(localFile).use { fis ->
            for (partIdx in md5List.indices) {
                if (cancelled.get()) return false
                val chunkBuf = ByteArray(minOf(chunkSize.toLong(), (totalLen - uploadedBytes).coerceAtLeast(1L)).toInt())
                var got = 0
                while (got < chunkBuf.size) {
                    val r = fis.read(chunkBuf, got, chunkBuf.size - got)
                    if (r <= 0) break
                    got += r
                }
                val partUrl = "$uploadHost/rest/2.0/pcs/superfile2?method=upload&app_id=250528&type=tmpfile" +
                    "&path=${URLEncoder.encode(remotePath, "UTF-8")}&uploadid=${URLEncoder.encode(uploadId, "UTF-8")}&partseq=$partIdx"
                var conn: HttpURLConnection? = null
                val ok = try {
                    conn = (URL(partUrl).openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        doOutput = true
                        connectTimeout = 25000
                        readTimeout = 60000
                        setRequestProperty("User-Agent", REAL_ANDROID_UA)
                        setRequestProperty("Referer", "$host/")
                        setRequestProperty("Cookie", cookie)
                        setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
                    }
                    conn.outputStream.use { os ->
                        val head = "--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"blob\"\r\nContent-Type: application/octet-stream\r\n\r\n"
                        os.write(head.toByteArray(Charsets.UTF_8))
                        os.write(chunkBuf, 0, got)
                        os.write("\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8))
                    }
                    conn.responseCode in 200..299
                } catch (_: Exception) {
                    false
                } finally {
                    try { conn?.disconnect() } catch (_: Exception) {}
                }
                if (!ok) return false
                uploadedBytes += got
                val pct = ((uploadedBytes * 95L) / totalLen.coerceAtLeast(1L)).toInt().coerceIn(5, 95)
                onProgress(pct, "Uploading part ${partIdx + 1}/${md5List.size} ($pct%)…")
            }
        }

        // Step 4: /api/create
        val createForm = "path=${URLEncoder.encode(remotePath, "UTF-8")}&size=$totalLen&isdir=0&rtype=1" +
            "&uploadid=${URLEncoder.encode(uploadId, "UTF-8")}&block_list=${URLEncoder.encode(blockJson, "UTF-8")}"
        val (crCode, crBody) = httpPostForm("$host/api/create?a=commit&app_id=250528&web=1$jsTok", createForm, cookie, host)
        if (crCode != 200) return false
        return try {
            val ok = JSONObject(crBody).optInt("errno", -1) == 0
            if (ok) onProgress(100, "Uploaded to TeraBox")
            ok
        } catch (_: Exception) {
            false
        }
    }

    private fun httpGet(url: String, cookie: String, refererHost: String): Pair<Int, String> {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 20000
                readTimeout = 25000
                setRequestProperty("User-Agent", REAL_ANDROID_UA)
                setRequestProperty("Referer", "$refererHost/")
                setRequestProperty("Accept", "application/json, text/plain, */*")
                if (cookie.isNotBlank()) setRequestProperty("Cookie", cookie)
            }
            val code = conn.responseCode
            val s = if (code in 200..299) conn.inputStream else conn.errorStream
            code to readText(s)
        } catch (e: Exception) {
            -1 to (e.message ?: "Network error")
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }

    private fun httpPostForm(url: String, formBody: String, cookie: String, refererHost: String): Pair<Int, String> {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 20000
                readTimeout = 25000
                setRequestProperty("User-Agent", REAL_ANDROID_UA)
                setRequestProperty("Referer", "$refererHost/")
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                if (cookie.isNotBlank()) setRequestProperty("Cookie", cookie)
            }
            conn.outputStream.use { it.write(formBody.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val s = if (code in 200..299) conn.inputStream else conn.errorStream
            code to readText(s)
        } catch (e: Exception) {
            -1 to (e.message ?: "Network error")
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }

    private fun readText(s: InputStream?): String =
        if (s == null) "" else s.bufferedReader(Charsets.UTF_8).use { it.readText() }

    // =========================================================================
    // TeraBox -> Telegram Transfer Engine (Copy / Move / Whole Drive / Share Link)
    // =========================================================================
    data class TransferState(
        val active: Boolean = false,
        val title: String = "",
        val currentFile: String = "",
        val detail: String = "",
        val doneFiles: Int = 0,
        val totalFiles: Int = 0,
        val filePct: Int = 0,
        val bytesPerSec: Long = 0L,
        val error: String? = null
    )

    object TransferEngine {
        private val worker = Executors.newSingleThreadExecutor()
        private val main = Handler(Looper.getMainLooper())
        private val listeners = CopyOnWriteArrayList<(TransferState) -> Unit>()
        private val cancelled = AtomicBoolean(false)

        @Volatile
        var state: TransferState = TransferState()
            private set

        fun addListener(l: (TransferState) -> Unit) {
            listeners.add(l)
            main.post { l(state) }
        }

        fun removeListener(l: (TransferState) -> Unit) {
            listeners.remove(l)
        }

        fun cancel() {
            cancelled.set(true)
            emit(state.copy(detail = "Cancelling…"))
        }

        private fun emit(next: TransferState) {
            state = next
            main.post { listeners.forEach { it(next) } }
        }

        fun startTeraBoxItemsToTelegram(
            ctx: Context,
            selectedItems: List<TbItem>,
            targetChatId: Long,
            baseSubfolder: String,
            moveMode: Boolean
        ) {
            if (state.active) return
            val appCtx = ctx.applicationContext
            cancelled.set(false)
            worker.execute {
                val chatId = if (targetChatId != 0L) targetChatId else resolveSavedMessagesChatId()
                if (chatId == 0L) {
                    emit(TransferState(active = false, error = "Telegram not connected"))
                    return@execute
                }
                emit(TransferState(active = true, title = if (moveMode) "Moving TeraBox → Telegram" else "Copying TeraBox → Telegram", detail = "Scanning folders…"))

                val flatFiles = ArrayList<TbItem>()
                fun walk(list: List<TbItem>, rel: String, depth: Int) {
                    if (depth > 8 || cancelled.get()) return
                    for (it in list) {
                        if (it.isDir) {
                            val nextRel = if (rel.isEmpty()) it.name else "$rel/${it.name}"
                            val kids = listDir(appCtx, it.path)
                            walk(kids, nextRel, depth + 1)
                        } else {
                            flatFiles.add(it.copy(relativeSubPath = if (it.relativeSubPath.isNotBlank()) it.relativeSubPath else rel))
                        }
                    }
                }
                walk(selectedItems, "", 0)

                if (flatFiles.isEmpty()) {
                    emit(TransferState(active = false, error = "No files found to transfer"))
                    return@execute
                }

                runTransferQueue(appCtx, flatFiles, chatId, baseSubfolder, moveMode, isShareLink = false)
            }
        }

        fun startShareItemsToTelegram(
            ctx: Context,
            items: List<TbItem>,
            targetChatId: Long,
            baseSubfolder: String
        ) {
            if (state.active) return
            val appCtx = ctx.applicationContext
            cancelled.set(false)
            worker.execute {
                val chatId = if (targetChatId != 0L) targetChatId else resolveSavedMessagesChatId()
                if (chatId == 0L) {
                    emit(TransferState(active = false, error = "Telegram not connected"))
                    return@execute
                }
                runTransferQueue(appCtx, items, chatId, baseSubfolder, moveMode = false, isShareLink = true)
            }
        }

        private fun runTransferQueue(
            ctx: Context,
            files: List<TbItem>,
            chatId: Long,
            baseSubfolder: String,
            moveMode: Boolean,
            isShareLink: Boolean
        ) {
            val total = files.size
            var done = 0
            val tmpDir = File(ctx.cacheDir, "terabox_bridge_tmp").apply { mkdirs() }
            val title = when {
                isShareLink -> "TeraBox Link → Telegram"
                moveMode -> "Moving TeraBox → Telegram"
                else -> "Copying TeraBox → Telegram"
            }

            val cp = ctx.getSharedPreferences(CP_PREF, Context.MODE_PRIVATE)
            val nowMs = System.currentTimeMillis()
            val lastTs = cp.getLong("cp_ts", 0L)
            if (lastTs > 0L && nowMs - lastTs > CP_TTL_MS) {
                cp.edit().clear().apply()
            }
            val cpKey = "done_${chatId}_${baseSubfolder}"
            val doneIds = cp.getStringSet(cpKey, emptySet())?.toMutableSet() ?: LinkedHashSet()

            CloudSyncForegroundService.start(ctx, title, "0/$total files")
            for (item in files) {
                if (cancelled.get()) break
                if (item.fsId != 0L && doneIds.contains(item.fsId.toString())) {
                    done++
                    continue
                }
                emit(
                    TransferState(
                        active = true,
                        title = title,
                        currentFile = item.name,
                        detail = "Resolving direct link…",
                        doneFiles = done,
                        totalFiles = total,
                        filePct = 0
                    )
                )
                TransferNotificationHelper.showBridgeProgress(
                    ctx,
                    "$title (${done + 1}/$total)",
                    item.name,
                    ((done * 100) / total.coerceAtLeast(1))
                )
                val dlink = item.dlink.ifBlank { fetchDownloadLink(ctx, item.fsId).orEmpty() }
                if (dlink.isBlank()) {
                    done++
                    continue
                }
                val safeName = item.name.replace(Regex("[\\\\/:*?\"<>|]"), "_")
                val localFile = File(tmpDir, "${System.currentTimeMillis()}_$safeName")
                val dlOk = downloadToFile(ctx, dlink, localFile, cancelled) { got, tot, bps ->
                    val pct = if (tot > 0L) ((got * 50L) / tot).toInt().coerceIn(0, 50) else 25
                    emit(
                        state.copy(
                            detail = "Downloading ${Media.formatBytes(got)} / ${Media.formatBytes(if (tot > 0) tot else item.size)}",
                            filePct = pct,
                            bytesPerSec = bps
                        )
                    )
                }
                if (!dlOk || cancelled.get()) {
                    try { localFile.delete() } catch (_: Exception) {}
                    continue
                }

                // Target subfolder `[dir:/base/rel]`
                val targetSub = CloudSubfolderHelper.normalizePath(
                    listOf(baseSubfolder, item.relativeSubPath).filter { it.isNotBlank() }.joinToString("/")
                )
                if (targetSub.isNotBlank()) {
                    Prefs.addSubFolder(ctx, chatId, targetSub)
                }
                val dirTag = CloudSubfolderHelper.buildDirTag(targetSub)

                val uploadedOk = uploadLocalFileWithAutoSplit(ctx, chatId, localFile, item.name, dirTag) { pct, msg ->
                    emit(state.copy(detail = msg, filePct = 50 + (pct / 2).coerceIn(0, 50)))
                }
                try { localFile.delete() } catch (_: Exception) {}

                if (uploadedOk) {
                    if (item.fsId != 0L) {
                        doneIds.add(item.fsId.toString())
                        cp.edit().putStringSet(cpKey, HashSet(doneIds)).putLong("cp_ts", System.currentTimeMillis()).apply()
                    }
                    if (moveMode && !isShareLink && item.path.isNotBlank()) {
                        deleteRemotePaths(ctx, listOf(item.path))
                    }
                    done++
                }
            }

            CloudSyncForegroundService.stop(ctx)
            if (cancelled.get()) {
                emit(TransferState(active = false, doneFiles = done, totalFiles = total, error = "Cancelled ($done/$total done)"))
                TransferNotificationHelper.showBridgeDone(ctx, title, "Cancelled ($done/$total files)")
            } else {
                emit(TransferState(active = false, doneFiles = done, totalFiles = total, detail = "✅ Completed $done / $total files"))
                TransferNotificationHelper.showBridgeDone(ctx, title, "Completed $done/$total files")
            }
        }

        private fun uploadLocalFileWithAutoSplit(
            ctx: Context,
            chatId: Long,
            file: File,
            displayName: String,
            dirTag: String,
            onProgress: (Int, String) -> Unit
        ): Boolean {
            if (file.length() <= SPLIT_CHUNK_BYTES) {
                val cap = if (dirTag.isNotBlank()) "$dirTag\n$displayName" else displayName
                return sendDocSync(chatId, file, cap) { p -> onProgress(p, "Uploading to Telegram ($p%)…") }
            }
            // > 1.95 GB -> Auto-split into .tcpartNNN
            val totalParts = ((file.length() + SPLIT_CHUNK_BYTES - 1L) / SPLIT_CHUNK_BYTES).toInt()
            val partDir = File(ctx.cacheDir, "tb_split_parts").apply { mkdirs() }
            val buf = ByteArray(1024 * 1024)
            FileInputStream(file).use { fis ->
                for (partIdx in 1..totalParts) {
                    if (cancelled.get()) return false
                    val partName = "${displayName}.tcpart${String.format(Locale.US, "%03d", partIdx)}"
                    val partFile = File(partDir, partName)
                    var written = 0L
                    FileOutputStream(partFile).use { fos ->
                        while (written < SPLIT_CHUNK_BYTES && !cancelled.get()) {
                            val toRead = minOf(buf.size.toLong(), SPLIT_CHUNK_BYTES - written).toInt()
                            val r = fis.read(buf, 0, toRead)
                            if (r <= 0) break
                            fos.write(buf, 0, r)
                            written += r
                        }
                    }
                    val cap = buildString {
                        if (dirTag.isNotBlank()) append(dirTag).append('\n')
                        append("[split:$partIdx/$totalParts] $partName")
                    }
                    val ok = sendDocSync(chatId, partFile, cap) { p ->
                        val overall = (((partIdx - 1) * 100 + p) / totalParts).coerceIn(0, 100)
                        onProgress(overall, "Uploading part $partIdx/$totalParts ($p%)…")
                    }
                    try { partFile.delete() } catch (_: Exception) {}
                    if (!ok) return false
                }
            }
            return true
        }

        private fun sendDocSync(chatId: Long, file: File, caption: String, onPct: (Int) -> Unit): Boolean {
            var rawResp: TdApi.Object? = null
            var attempts = 0
            while (attempts < 3 && !cancelled.get()) {
                attempts++
                rawResp = Td.sendSync(TdApi.SendMessage().apply {
                    this.chatId = chatId
                    this.inputMessageContent = TdApi.InputMessageDocument().apply {
                        this.document = TdApi.InputDocument().apply {
                            document = TdApi.InputFileLocal(file.absolutePath)
                        }
                        this.caption = if (caption.isNotBlank()) TdApi.FormattedText(caption, emptyArray()) else null
                    }
                }, 30)
                if (rawResp is TdApi.Error && (rawResp.code == 429 || rawResp.message.orEmpty().contains("FLOOD_WAIT", true))) {
                    val waitSec = Regex("(\\d+)").find(rawResp.message.orEmpty())?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(3, 120) ?: 10
                    for (rem in waitSec downTo 1) {
                        if (cancelled.get()) return false
                        emit(state.copy(detail = "⏳ Telegram rate limit: resuming in ${rem}s…"))
                        try { Thread.sleep(1000L) } catch (_: InterruptedException) { return false }
                    }
                } else break
            }
            val sentMsg = Td.cast<TdApi.Message>(rawResp ?: return false) ?: return false
            val docFile = (sentMsg.content as? TdApi.MessageDocument)?.document?.document
            if (docFile?.remote?.isUploadingCompleted == true) {
                onPct(100)
                return true
            }
            val targetFileId = docFile?.id ?: 0
            val latch = CountDownLatch(1)
            val ok = AtomicBoolean(false)
            val fl: (TdApi.File) -> Unit = { f ->
                if (f.id == targetFileId) {
                    val tot = f.size.coerceAtLeast(f.expectedSize).coerceAtLeast(1L)
                    onPct(((f.remote.uploadedSize * 100L) / tot).toInt().coerceIn(0, 99))
                    if (f.remote.isUploadingCompleted) {
                        ok.set(true)
                        latch.countDown()
                    }
                }
            }
            val ml: (TdApi.Object) -> Unit = { obj ->
                if (obj is TdApi.UpdateMessageSendSucceeded && obj.oldMessageId == sentMsg.id) {
                    ok.set(true); latch.countDown()
                } else if (obj is TdApi.UpdateMessageSendFailed && obj.oldMessageId == sentMsg.id) {
                    ok.set(false); latch.countDown()
                }
            }
            Td.addFileListener(fl)
            Td.addRawUpdateHandler(ml)
            try {
                var waited = 0
                while (waited < 2700 && !cancelled.get()) {
                    if (latch.await(1, TimeUnit.SECONDS)) break
                    waited++
                }
            } finally {
                Td.removeFileListener(fl)
                Td.removeRawUpdateHandler(ml)
            }
            return ok.get() && !cancelled.get()
        }

        /** 2-Way Upload: Telegram Channel / Saved Messages -> TeraBox folder. */
        fun startTelegramToTeraBox(
            ctx: Context,
            chatId: Long,
            remoteFolder: String
        ) {
            if (state.active) return
            val appCtx = ctx.applicationContext
            cancelled.set(false)
            worker.execute {
                val targetChat = if (chatId != 0L) chatId else resolveSavedMessagesChatId()
                if (targetChat == 0L) {
                    emit(TransferState(active = false, error = "Telegram not connected"))
                    return@execute
                }
                val title = "Telegram → TeraBox"
                CloudSyncForegroundService.start(appCtx, title, "Scanning Telegram folder…")
                emit(TransferState(active = true, title = title, detail = "Scanning Telegram messages…"))
                val msgs = ArrayList<TdApi.Message>()
                var fromId = 0L
                var pages = 0
                while (pages < 10 && !cancelled.get()) {
                    pages++
                    val h = Td.cast<TdApi.Messages>(
                        Td.sendSync(TdApi.GetChatHistory().apply {
                            this.chatId = targetChat
                            this.fromMessageId = fromId
                            this.offset = 0
                            this.limit = 100
                            this.onlyLocal = false
                        }, 20) ?: break
                    ) ?: break
                    val batch = h.messages ?: break
                    if (batch.isEmpty()) break
                    msgs.addAll(batch)
                    fromId = batch.last().id
                }
                val mediaItems = msgs.mapNotNull { Media.Item.fromMessage(it) }
                if (mediaItems.isEmpty()) {
                    CloudSyncForegroundService.stop(appCtx)
                    emit(TransferState(active = false, error = "No files found in Telegram folder"))
                    return@execute
                }
                var done = 0
                val total = mediaItems.size
                for (m in mediaItems) {
                    if (cancelled.get()) break
                    val fname = m.fileName().ifBlank { "tg_${m.messageId}" }
                    emit(TransferState(active = true, title = title, currentFile = fname, detail = "Downloading from Telegram…", doneFiles = done, totalFiles = total, filePct = 5))
                    TransferNotificationHelper.showBridgeProgress(appCtx, "$title (${done + 1}/$total)", fname, (done * 100) / total)
                    val tf = m.mainFile() ?: continue
                    val localPath = downloadTdFileSync(tf.id) ?: continue
                    val localFile = File(localPath)
                    val sub = CloudSubfolderHelper.extractPath(m.caption).orEmpty()
                    val destDir = listOf(remoteFolder.trim('/'), sub).filter { it.isNotBlank() }.joinToString("/")
                    val ok = uploadLocalFile(appCtx, localFile, "/$destDir", fname, cancelled) { p, msg ->
                        emit(state.copy(detail = msg, filePct = p))
                    }
                    if (ok) done++
                }
                CloudSyncForegroundService.stop(appCtx)
                TransferNotificationHelper.showBridgeDone(appCtx, title, "Uploaded $done/$total files")
                emit(TransferState(active = false, doneFiles = done, totalFiles = total, detail = "✅ Uploaded $done / $total files to TeraBox"))
            }
        }

        private fun downloadTdFileSync(fileId: Int): String? {
            val res = Td.cast<TdApi.File>(
                Td.sendSync(TdApi.DownloadFile().apply {
                    this.fileId = fileId
                    this.priority = 32
                    this.offset = 0
                    this.limit = 0
                    this.synchronous = true
                }, 600) ?: return null
            )
            return res?.local?.path?.takeIf { res.local.isDownloadingCompleted && it.isNotBlank() }
        }

        /** Direct Cross-Cloud Transfer: Google Drive (root) -> TeraBox. */
        fun startDriveToTeraBox(
            ctx: Context,
            tbDestFolder: String,
            moveMode: Boolean
        ) {
            if (state.active) return
            val appCtx = ctx.applicationContext
            cancelled.set(false)
            worker.execute {
                val title = if (moveMode) "Moving Drive → TeraBox" else "Copying Drive → TeraBox"
                CloudSyncForegroundService.start(appCtx, title, "Listing Google Drive…")
                emit(TransferState(active = true, title = title, detail = "Scanning Google Drive…"))
                val files = ArrayList<Pair<GoogleDriveClient.DriveItem, String>>()
                fun walk(folderId: String, rel: String, depth: Int) {
                    if (depth > 6 || cancelled.get()) return
                    for (it in GoogleDriveClient.listAllInFolder(appCtx, folderId)) {
                        if (it.isFolder) walk(it.id, if (rel.isEmpty()) it.name else "$rel/${it.name}", depth + 1)
                        else files.add(it to rel)
                    }
                }
                walk("root", "", 0)
                if (files.isEmpty()) {
                    CloudSyncForegroundService.stop(appCtx)
                    emit(TransferState(active = false, error = "Google Drive is empty"))
                    return@execute
                }
                val tmpDir = File(appCtx.cacheDir, "cross_cloud_tmp").apply { mkdirs() }
                var done = 0
                val total = files.size
                for ((item, rel) in files) {
                    if (cancelled.get()) break
                    emit(TransferState(active = true, title = title, currentFile = item.name, detail = "Downloading from Drive…", doneFiles = done, totalFiles = total, filePct = 5))
                    TransferNotificationHelper.showBridgeProgress(appCtx, "$title (${done + 1}/$total)", item.name, (done * 100) / total)
                    val pair = GoogleDriveClient.openDownloadStream(appCtx, item) ?: continue
                    val safe = item.name.replace(Regex("[\\\\/:*?\"<>|]"), "_")
                    val localFile = File(tmpDir, "${System.currentTimeMillis()}_$safe")
                    val dlOk = try {
                        pair.second.use { inp -> FileOutputStream(localFile).use { out -> inp.copyTo(out) } }
                        true
                    } catch (_: Exception) { false } finally { try { pair.first.disconnect() } catch (_: Exception) {} }
                    if (!dlOk || !localFile.exists()) { try { localFile.delete() } catch (_: Exception) {}; continue }
                    val destDir = listOf(tbDestFolder.trim('/'), rel).filter { it.isNotBlank() }.joinToString("/")
                    val upOk = uploadLocalFile(appCtx, localFile, "/$destDir", item.name, cancelled) { p, msg ->
                        emit(state.copy(detail = msg, filePct = p))
                    }
                    try { localFile.delete() } catch (_: Exception) {}
                    if (upOk) {
                        if (moveMode) GoogleDriveClient.trashFile(appCtx, item.id)
                        done++
                    }
                }
                CloudSyncForegroundService.stop(appCtx)
                TransferNotificationHelper.showBridgeDone(appCtx, title, "Completed $done/$total files")
                emit(TransferState(active = false, doneFiles = done, totalFiles = total, detail = "✅ Completed $done / $total files"))
            }
        }

        /** Direct Cross-Cloud Transfer: TeraBox (root) -> Google Drive. */
        fun startTeraBoxToDrive(
            ctx: Context,
            driveFolderName: String,
            moveMode: Boolean
        ) {
            if (state.active) return
            val appCtx = ctx.applicationContext
            cancelled.set(false)
            worker.execute {
                val title = if (moveMode) "Moving TeraBox → Drive" else "Copying TeraBox → Drive"
                CloudSyncForegroundService.start(appCtx, title, "Listing TeraBox…")
                emit(TransferState(active = true, title = title, detail = "Scanning TeraBox…"))
                val files = ArrayList<TbItem>()
                fun walk(dir: String, rel: String, depth: Int) {
                    if (depth > 6 || cancelled.get()) return
                    for (it in listDir(appCtx, dir)) {
                        if (it.isDir) walk(it.path, if (rel.isEmpty()) it.name else "$rel/${it.name}", depth + 1)
                        else files.add(it.copy(relativeSubPath = rel))
                    }
                }
                walk("/", "", 0)
                if (files.isEmpty()) {
                    CloudSyncForegroundService.stop(appCtx)
                    emit(TransferState(active = false, error = lastListError.ifBlank { "TeraBox is empty" }))
                    return@execute
                }
                val baseDriveId = GoogleDriveClient.findOrCreateFolder(appCtx, driveFolderName, "root") ?: "root"
                val tmpDir = File(appCtx.cacheDir, "cross_cloud_tmp").apply { mkdirs() }
                var done = 0
                val total = files.size
                for (item in files) {
                    if (cancelled.get()) break
                    emit(TransferState(active = true, title = title, currentFile = item.name, detail = "Downloading from TeraBox…", doneFiles = done, totalFiles = total, filePct = 5))
                    TransferNotificationHelper.showBridgeProgress(appCtx, "$title (${done + 1}/$total)", item.name, (done * 100) / total)
                    val dlink = item.dlink.ifBlank { fetchDownloadLink(appCtx, item.fsId).orEmpty() }
                    if (dlink.isBlank()) continue
                    val safe = item.name.replace(Regex("[\\\\/:*?\"<>|]"), "_")
                    val localFile = File(tmpDir, "${System.currentTimeMillis()}_$safe")
                    val dlOk = downloadToFile(appCtx, dlink, localFile, cancelled) { got, tot, bps ->
                        val pct = if (tot > 0L) ((got * 50L) / tot).toInt().coerceIn(0, 50) else 25
                        emit(state.copy(detail = "Downloading ${Media.formatBytes(got)}", filePct = pct, bytesPerSec = bps))
                    }
                    if (!dlOk) { try { localFile.delete() } catch (_: Exception) {}; continue }
                    val targetFolderId = GoogleDriveClient.ensureNestedFolderPath(appCtx, baseDriveId, item.relativeSubPath)
                    val upRes = GoogleDriveClient.resumableUploadFile(
                        appCtx,
                        localFile,
                        item.name,
                        "application/octet-stream",
                        targetFolderId,
                        cancelled
                    ) { upBytes, totBytes ->
                        val pct = 50 + if (totBytes > 0L) ((upBytes * 50L) / totBytes).toInt().coerceIn(0, 50) else 25
                        emit(state.copy(detail = "Uploading to Drive…", filePct = pct))
                    }
                    try { localFile.delete() } catch (_: Exception) {}
                    if (upRes != null) {
                        if (moveMode && item.path.isNotBlank()) deleteRemotePaths(appCtx, listOf(item.path))
                        done++
                    }
                }
                CloudSyncForegroundService.stop(appCtx)
                TransferNotificationHelper.showBridgeDone(appCtx, title, "Completed $done/$total files")
                emit(TransferState(active = false, doneFiles = done, totalFiles = total, detail = "✅ Completed $done / $total files"))
            }
        }

    }
}
