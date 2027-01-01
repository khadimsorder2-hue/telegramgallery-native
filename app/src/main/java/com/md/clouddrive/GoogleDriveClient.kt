package com.md.clouddrive

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import android.util.Log
import org.drinkless.tdlib.TdApi
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Zero-Dependency Google Drive REST API v3 Client + OAuth 2.0 PKCE Loopback +
 * Full Telegram <-> Google Drive Bridge Engine with >1.95 GB Auto-Split & Auto-Rejoin (v35.6).
 *
 * Uses 100% built-in Android/JDK APIs (HttpURLConnection, ServerSocket, org.json).
 */
object GoogleDriveClient {

    private const val TAG = "TeleCloudGDrive"
    private const val PREF_NAME = "telecloud_gdrive_v1"
    private const val SCOPE_DRIVE = "https://www.googleapis.com/auth/drive"
    private const val AUTH_URL = "https://accounts.google.com/o/oauth2/v2/auth"
    private const val TOKEN_URL = "https://oauth2.googleapis.com/token"
    private const val DRIVE_API = "https://www.googleapis.com/drive/v3"
    private const val UPLOAD_API = "https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable"
    private const val CHUNK_UPLOAD_SIZE = 4 * 1024 * 1024 // 4 MB (exact multiple of 256 KB)

    // Verified Google Cloud Console Deep-Link URLs for the Bangla Setup Wizard
    const val CONSOLE_CREATE_PROJECT = "https://console.cloud.google.com/projectcreate"
    const val CONSOLE_ENABLE_DRIVE_API = "https://console.cloud.google.com/apis/library/drive.googleapis.com"
    const val CONSOLE_AUTH_OVERVIEW = "https://console.cloud.google.com/auth/overview"
    const val CONSOLE_AUTH_AUDIENCE = "https://console.cloud.google.com/auth/audience"
    const val CONSOLE_CREATE_CLIENT = "https://console.cloud.google.com/auth/clients/create"

    const val MIME_FOLDER = "application/vnd.google-apps.folder"
    private const val MIME_GDOC = "application/vnd.google-apps.document"
    private const val MIME_GSHEET = "application/vnd.google-apps.spreadsheet"
    private const val MIME_GSLIDES = "application/vnd.google-apps.presentation"

    data class DriveAbout(
        val email: String,
        val displayName: String,
        val usageBytes: Long,
        val limitBytes: Long
    )

    data class DriveItem(
        val id: String,
        val name: String,
        val mimeType: String,
        val size: Long,
        val modifiedTime: String,
        val parentId: String = "root"
    ) {
        val isFolder: Boolean get() = mimeType == MIME_FOLDER
        val isGoogleWorkspaceDoc: Boolean get() = mimeType.startsWith("application/vnd.google-apps.") && !isFolder
        fun exportMimeAndExt(): Pair<String, String> = when (mimeType) {
            MIME_GDOC -> "application/pdf" to ".pdf"
            MIME_GSHEET -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" to ".xlsx"
            MIME_GSLIDES -> "application/vnd.openxmlformats-officedocument.presentationml.presentation" to ".pptx"
            else -> "application/pdf" to ".pdf"
        }
    }

    data class DriveListResult(
        val items: List<DriveItem>,
        val nextPageToken: String? = null,
        val error: String? = null
    )

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun isConnected(ctx: Context): Boolean = !sp(ctx).getString("refresh_token", null).isNullOrBlank()

    fun savedClientId(ctx: Context): String = sp(ctx).getString("client_id", "").orEmpty()
    fun savedClientSecret(ctx: Context): String = sp(ctx).getString("client_secret", "").orEmpty()
    fun savedEmail(ctx: Context): String = sp(ctx).getString("user_email", "").orEmpty()
    fun savedDisplayName(ctx: Context): String = sp(ctx).getString("user_name", "").orEmpty()
    fun savedUsageBytes(ctx: Context): Long = sp(ctx).getLong("quota_usage", 0L)
    fun savedLimitBytes(ctx: Context): Long = sp(ctx).getLong("quota_limit", 0L)
    fun isQuotaStale(ctx: Context, maxAgeMs: Long = 5L * 60L * 1000L): Boolean =
        (System.currentTimeMillis() - sp(ctx).getLong("quota_updated_at", 0L)) > maxAgeMs

    fun saveClientCredentials(ctx: Context, clientId: String, clientSecret: String) {
        sp(ctx).edit()
            .putString("client_id", clientId.trim())
            .putString("client_secret", clientSecret.trim())
            .apply()
    }

    fun disconnect(ctx: Context) {
        sp(ctx).edit()
            .remove("access_token")
            .remove("refresh_token")
            .remove("expires_at")
            .remove("user_email")
            .remove("user_name")
            .apply()
    }

    @Volatile private var activeAuthServer: ServerSocket? = null

    fun cancelPendingAuth() {
        try { activeAuthServer?.close() } catch (_: Exception) {}
        activeAuthServer = null
    }

    /**
     * Starts an in-app OAuth 2.0 PKCE loopback server on 127.0.0.1, opens the browser for Google sign-in,
     * captures the auth code automatically, and saves access + refresh tokens.
     */
    fun startLoopbackAuth(
        activity: Activity,
        clientId: String,
        clientSecret: String,
        onStatus: (String) -> Unit,
        onResult: (success: Boolean, message: String) -> Unit
    ) {
        val cleanId = clientId.trim()
        val cleanSecret = clientSecret.trim()
        if (cleanId.isEmpty()) {
            onResult(false, "Client ID খালি রাখা যাবে না")
            return
        }
        saveClientCredentials(activity, cleanId, cleanSecret)
        cancelPendingAuth()

        Thread {
            var server: ServerSocket? = null
            try {
                val srv = try {
                    ServerSocket(42813, 1, InetAddress.getByName("127.0.0.1"))
                } catch (_: Exception) {
                    ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
                }
                server = srv
                srv.soTimeout = 180_000 // 3 minutes timeout
                activeAuthServer = srv
                val port = srv.localPort
                val redirectUri = "http://127.0.0.1:$port/callback"

                // Generate PKCE verifier & S256 challenge
                val verifierBytes = ByteArray(32)
                SecureRandom().nextBytes(verifierBytes)
                val codeVerifier = Base64.encodeToString(
                    verifierBytes,
                    Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
                )
                val digest = MessageDigest.getInstance("SHA-256").digest(codeVerifier.toByteArray(Charsets.US_ASCII))
                val codeChallenge = Base64.encodeToString(
                    digest,
                    Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
                )

                val authUri = "$AUTH_URL?" +
                    "client_id=${enc(cleanId)}" +
                    "&redirect_uri=${enc(redirectUri)}" +
                    "&response_type=code" +
                    "&scope=${enc(SCOPE_DRIVE)}" +
                    "&access_type=offline" +
                    "&prompt=consent" +
                    "&code_challenge=${enc(codeChallenge)}" +
                    "&code_challenge_method=S256"

                Td.mainHandler.post {
                    onStatus("ব্রাউজারে Google অ্যাকাউন্ট সিলেক্ট করে Allow দিন…")
                    try {
                        activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(authUri)))
                    } catch (e: Exception) {
                        onResult(false, "ব্রাউজার ওপেন করা যায়নি: ${e.message}")
                    }
                }

                // Wait for Google redirect to 127.0.0.1:<port>/callback?code=...
                val sock = srv.accept()
                var authCode: String? = null
                var oauthError: String? = null
                sock.use { s ->
                    val reader = BufferedReader(InputStreamReader(s.getInputStream()))
                    val reqLine = reader.readLine().orEmpty()
                    // Example: GET /callback?code=4/0A...&scope=... HTTP/1.1
                    val pathPart = reqLine.split(' ').getOrNull(1).orEmpty()
                    val parsed = Uri.parse("http://127.0.0.1$pathPart")
                    authCode = parsed.getQueryParameter("code")
                    oauthError = parsed.getQueryParameter("error")

                    val html = if (!authCode.isNullOrBlank()) {
                        "<html><head><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'>" +
                            "<style>body{font-family:sans-serif;background:#080E16;color:#fff;text-align:center;padding:48px 20px;}" +
                            ".card{max-width:420px;margin:auto;background:#121D2B;padding:28px;border-radius:20px;}" +
                            "h2{color:#00D4A8;margin-top:0;}</style></head><body><div class='card'>" +
                            "<h2>✅ TeleCloud কানেক্ট হয়েছে!</h2>" +
                            "<p>এখন এই ব্রাউজার ট্যাব বন্ধ করে TeleCloud অ্যাপে ফিরে যান।</p></div></body></html>"
                    } else {
                        "<html><head><meta charset='utf-8'><style>body{font-family:sans-serif;background:#080E16;color:#fff;text-align:center;padding:48px;}</style></head>" +
                            "<body><h2>❌ কানেক্ট বাতিল হয়েছে</h2><p>${oauthError ?: "Unknown error"}</p></body></html>"
                    }
                    val bodyBytes = html.toByteArray(Charsets.UTF_8)
                    val resp = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n" +
                        "Content-Length: ${bodyBytes.size}\r\nConnection: close\r\n\r\n"
                    s.getOutputStream().write(resp.toByteArray(Charsets.US_ASCII))
                    s.getOutputStream().write(bodyBytes)
                    s.getOutputStream().flush()
                }

                if (authCode.isNullOrBlank()) {
                    Td.mainHandler.post {
                        onResult(false, "Google লগইন সম্পন্ন হয়নি (${oauthError ?: "cancelled"})")
                    }
                    return@Thread
                }

                Td.mainHandler.post { onStatus("টোকেন ভেরিফাই করা হচ্ছে…") }
                val form = StringBuilder()
                    .append("code=").append(enc(authCode!!))
                    .append("&client_id=").append(enc(cleanId))
                    .append("&redirect_uri=").append(enc(redirectUri))
                    .append("&grant_type=authorization_code")
                    .append("&code_verifier=").append(enc(codeVerifier))
                if (cleanSecret.isNotEmpty()) {
                    form.append("&client_secret=").append(enc(cleanSecret))
                }
                val (code, respBody) = postForm(TOKEN_URL, form.toString())
                if (code !in 200..299) {
                    Td.mainHandler.post {
                        onResult(false, "Token error ($code): ${extractJsonErr(respBody)}")
                    }
                    return@Thread
                }
                val json = JSONObject(respBody)
                val accessToken = json.optString("access_token")
                val refreshToken = json.optString("refresh_token")
                val expiresIn = json.optLong("expires_in", 3600L)
                if (accessToken.isBlank()) {
                    Td.mainHandler.post { onResult(false, "Access token পাওয়া যায়নি") }
                    return@Thread
                }
                val edit = sp(activity).edit()
                    .putString("access_token", accessToken)
                    .putLong("expires_at", System.currentTimeMillis() + (expiresIn - 120L) * 1000L)
                if (refreshToken.isNotBlank()) {
                    edit.putString("refresh_token", refreshToken)
                }
                edit.apply()

                val about = fetchAbout(activity)
                Td.mainHandler.post {
                    val who = about?.email?.ifBlank { about.displayName } ?: "Google Drive"
                    onResult(true, "✅ কানেক্ট সফল: $who")
                }
            } catch (_: SocketTimeoutException) {
                Td.mainHandler.post { onResult(false, "সময় শেষ হয়ে গেছে — আবার চেষ্টা করুন") }
            } catch (e: Exception) {
                Td.mainHandler.post { onResult(false, "কানেক্ট ব্যর্থ: ${e.message}") }
            } finally {
                try { server?.close() } catch (_: Exception) {}
                if (activeAuthServer == server) activeAuthServer = null
            }
        }.start()
    }

    /** Returns a valid Bearer access token, automatically refreshing via refresh_token if expired. */
    @Synchronized
    fun ensureValidAccessToken(ctx: Context): String? {
        val prefs = sp(ctx)
        val cached = prefs.getString("access_token", null)
        val expiresAt = prefs.getLong("expires_at", 0L)
        if (!cached.isNullOrBlank() && System.currentTimeMillis() < expiresAt) {
            return cached
        }
        val refresh = prefs.getString("refresh_token", null) ?: return null
        val clientId = prefs.getString("client_id", "").orEmpty()
        val clientSecret = prefs.getString("client_secret", "").orEmpty()
        if (clientId.isBlank()) return null

        val form = StringBuilder()
            .append("client_id=").append(enc(clientId))
            .append("&refresh_token=").append(enc(refresh))
            .append("&grant_type=refresh_token")
        if (clientSecret.isNotBlank()) {
            form.append("&client_secret=").append(enc(clientSecret))
        }
        val (code, body) = postForm(TOKEN_URL, form.toString())
        if (code !in 200..299) {
            Log.e(TAG, "Token refresh failed ($code): $body")
            return null
        }
        return try {
            val j = JSONObject(body)
            val newTok = j.optString("access_token")
            val exp = j.optLong("expires_in", 3600L)
            if (newTok.isNotBlank()) {
                prefs.edit()
                    .putString("access_token", newTok)
                    .putLong("expires_at", System.currentTimeMillis() + (exp - 120L) * 1000L)
                    .apply()
                newTok
            } else null
        } catch (_: Exception) { null }
    }

    fun fetchAbout(ctx: Context): DriveAbout? {
        val tok = ensureValidAccessToken(ctx) ?: return null
        val url = "$DRIVE_API/about?fields=user(emailAddress,displayName),storageQuota(limit,usage)"
        val (code, body) = httpGet(url, tok)
        if (code !in 200..299) return null
        return try {
            val j = JSONObject(body)
            val u = j.optJSONObject("user")
            val q = j.optJSONObject("storageQuota")
            val email = u?.optString("emailAddress").orEmpty()
            val name = u?.optString("displayName").orEmpty()
            val usage = q?.optString("usage")?.toLongOrNull() ?: 0L
            val limit = q?.optString("limit")?.toLongOrNull() ?: 0L
            sp(ctx).edit()
                .putString("user_email", email)
                .putString("user_name", name)
                .putLong("quota_usage", usage)
                .putLong("quota_limit", limit)
                .putLong("quota_updated_at", System.currentTimeMillis())
                .apply()
            DriveAbout(email, name, usage, limit)
        } catch (_: Exception) { null }
    }

    /** Checks whether a file with the exact name (and optional matching size) already exists in a Drive folder. */
    fun existsInFolder(ctx: Context, folderId: String, fileName: String, expectedSize: Long = -1L): Boolean {
        val tok = ensureValidAccessToken(ctx) ?: return false
        val safeName = fileName.replace("'", "\\'")
        val q = "name = '$safeName' and '$folderId' in parents and trashed = false"
        val (code, body) = httpGet("$DRIVE_API/files?q=${enc(q)}&fields=files(id,size)", tok)
        if (code !in 200..299) return false
        return try {
            val arr = JSONObject(body).optJSONArray("files") ?: return false
            for (i in 0 until arr.length()) {
                val sz = arr.getJSONObject(i).optString("size", "-1").toLongOrNull() ?: -1L
                if (expectedSize < 0L || sz == expectedSize) return true
            }
            false
        } catch (_: Exception) { false }
    }

    fun listFiles(
        ctx: Context,
        folderId: String = "root",
        searchQuery: String = "",
        pageToken: String? = null,
        specialFilter: String = ""
    ): DriveListResult {
        val tok = ensureValidAccessToken(ctx) ?: return DriveListResult(emptyList(), error = "Not connected")
        val qParts = mutableListOf("trashed = false")
        when {
            searchQuery.isNotBlank() -> {
                val safeQ = searchQuery.replace("'", "\\'")
                qParts.add("name contains '$safeQ'")
            }
            specialFilter == "shared" -> qParts.add("sharedWithMe = true")
            specialFilter == "starred" -> qParts.add("starred = true")
            specialFilter == "recent" -> qParts.add("mimeType != '$MIME_FOLDER'")
            else -> qParts.add("'$folderId' in parents")
        }
        val qStr = qParts.joinToString(" and ")
        val sb = StringBuilder("$DRIVE_API/files?")
            .append("q=").append(enc(qStr))
            .append("&pageSize=100")
            .append("&orderBy=").append(enc("folder,name"))
            .append("&fields=").append(enc("nextPageToken,files(id,name,mimeType,size,modifiedTime,parents)"))
        if (!pageToken.isNullOrBlank()) {
            sb.append("&pageToken=").append(enc(pageToken))
        }
        val (code, body) = httpGet(sb.toString(), tok)
        if (code !in 200..299) {
            return DriveListResult(emptyList(), error = "Drive API $code: ${extractJsonErr(body)}")
        }
        return try {
            val j = JSONObject(body)
            val arr = j.optJSONArray("files") ?: JSONArray()
            val out = ArrayList<DriveItem>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val parents = o.optJSONArray("parents")
                val pId = if (parents != null && parents.length() > 0) parents.optString(0, folderId) else folderId
                out.add(
                    DriveItem(
                        id = o.optString("id"),
                        name = o.optString("name", "Untitled"),
                        mimeType = o.optString("mimeType", "application/octet-stream"),
                        size = o.optString("size", "0").toLongOrNull() ?: 0L,
                        modifiedTime = o.optString("modifiedTime", ""),
                        parentId = pId
                    )
                )
            }
            DriveListResult(out, j.optString("nextPageToken").ifBlank { null })
        } catch (e: Exception) {
            DriveListResult(emptyList(), error = e.message)
        }
    }

    fun listAllInFolder(ctx: Context, folderId: String): List<DriveItem> {
        val all = mutableListOf<DriveItem>()
        var token: String? = null
        var guard = 0
        do {
            val res = listFiles(ctx, folderId = folderId, pageToken = token)
            all.addAll(res.items)
            token = res.nextPageToken
            guard++
        } while (!token.isNullOrBlank() && guard < 100)
        return all
    }

    fun findOrCreateFolder(ctx: Context, name: String, parentId: String = "root"): String? {
        val tok = ensureValidAccessToken(ctx) ?: return null
        val safeName = name.trim().replace("'", "\\'")
        if (safeName.isEmpty()) return parentId
        // Check if already exists
        val q = "name = '$safeName' and mimeType = '$MIME_FOLDER' and '$parentId' in parents and trashed = false"
        val (gCode, gBody) = httpGet("$DRIVE_API/files?q=${enc(q)}&fields=files(id)", tok)
        if (gCode in 200..299) {
            val arr = try { JSONObject(gBody).optJSONArray("files") } catch (_: Exception) { null }
            if (arr != null && arr.length() > 0) {
                return arr.getJSONObject(0).optString("id").ifBlank { null }
            }
        }
        // Create folder
        val meta = JSONObject().apply {
            put("name", name.trim())
            put("mimeType", MIME_FOLDER)
            put("parents", JSONArray().put(parentId))
        }
        val (pCode, pBody) = postJson("$DRIVE_API/files?fields=id", tok, meta.toString())
        if (pCode in 200..299) {
            return try { JSONObject(pBody).optString("id").ifBlank { null } } catch (_: Exception) { null }
        }
        return null
    }

    /** Ensures nested path like "Trips/2027" exists under baseParentId and returns leaf folderId. */
    fun ensureNestedFolderPath(ctx: Context, baseParentId: String, nestedPath: String?): String {
        val norm = CloudSubfolderHelper.normalizePath(nestedPath)
        if (norm.isEmpty()) return baseParentId
        var cur = baseParentId
        for (seg in norm.split('/')) {
            val next = findOrCreateFolder(ctx, seg, cur) ?: break
            cur = next
        }
        return cur
    }

    fun trashFile(ctx: Context, fileId: String): Boolean {
        val tok = ensureValidAccessToken(ctx) ?: return false
        return try {
            val conn = (URL("$DRIVE_API/files/$fileId").openConnection() as HttpURLConnection).apply {
                requestMethod = "PATCH"
                connectTimeout = 20_000
                readTimeout = 20_000
                doOutput = true
                setRequestProperty("Authorization", "Bearer $tok")
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }
            conn.outputStream.use { it.write("""{"trashed":true}""".toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            conn.disconnect()
            code in 200..299
        } catch (_: Exception) { false }
    }

    /**
     * Official Google Drive v3 Resumable Upload using 4 MB chunks (exact multiple of 256 KB).
     * Works reliably for both small files and multi-GB files on mobile networks.
     */
    fun resumableUploadFile(
        ctx: Context,
        localFile: File,
        fileName: String,
        mimeType: String,
        parentFolderId: String = "root",
        cancelled: AtomicBoolean = AtomicBoolean(false),
        onProgress: ((uploadedBytes: Long, totalBytes: Long) -> Unit)? = null
    ): String? {
        if (!localFile.exists() || !localFile.isFile) return null
        val tok = ensureValidAccessToken(ctx) ?: return null
        val total = localFile.length()
        val safeMime = mimeType.ifBlank { "application/octet-stream" }

        // Step 1: Check 7-day saved Resumable Upload Checkpoint first, or initiate new session
        val ckKey = "resumable_${parentFolderId}_${fileName}_${total}"
        var sessionUri = sp(ctx).getString(ckKey, null)
        var startOffset = 0L
        if (!sessionUri.isNullOrBlank() && total > 0L) {
            try {
                val probe = (URL(sessionUri).openConnection() as HttpURLConnection).apply {
                    requestMethod = "PUT"
                    connectTimeout = 15_000
                    readTimeout = 15_000
                    setRequestProperty("Content-Length", "0")
                    setRequestProperty("Content-Range", "bytes */$total")
                }
                val pCode = probe.responseCode
                val rangeHdr = probe.getHeaderField("Range") // e.g. bytes=0-4194303
                probe.disconnect()
                if (pCode == 308 && !rangeHdr.isNullOrBlank() && rangeHdr.contains('-')) {
                    val lastConfirmed = rangeHdr.substringAfter('-').toLongOrNull() ?: -1L
                    if (lastConfirmed >= 0L) startOffset = lastConfirmed + 1L
                } else if (pCode !in listOf(308, 200, 201)) {
                    sessionUri = null
                    sp(ctx).edit().remove(ckKey).apply()
                }
            } catch (_: Exception) {
                sessionUri = null
            }
        }
        if (sessionUri.isNullOrBlank()) {
            val meta = JSONObject().apply {
                put("name", fileName)
                put("parents", JSONArray().put(parentFolderId))
            }
            val initConn = (URL(UPLOAD_API).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 25_000
                readTimeout = 30_000
                doOutput = true
                setRequestProperty("Authorization", "Bearer $tok")
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("X-Upload-Content-Type", safeMime)
                setRequestProperty("X-Upload-Content-Length", total.toString())
            }
            initConn.outputStream.use { it.write(meta.toString().toByteArray(Charsets.UTF_8)) }
            val initCode = initConn.responseCode
            sessionUri = initConn.getHeaderField("Location")
            initConn.disconnect()
            if (initCode !in 200..299 || sessionUri.isNullOrBlank()) {
                Log.e(TAG, "Resumable init failed: $initCode")
                return null
            }
            sp(ctx).edit().putString(ckKey, sessionUri).apply()
        }

        // Empty 0-byte file edge case
        if (total == 0L) {
            val c = (URL(sessionUri).openConnection() as HttpURLConnection).apply {
                requestMethod = "PUT"
                doOutput = true
                setRequestProperty("Content-Length", "0")
                setRequestProperty("Content-Type", safeMime)
            }
            val code = c.responseCode
            val body = readStream(if (code in 200..299) c.inputStream else c.errorStream)
            c.disconnect()
            return if (code in 200..299) try { JSONObject(body).optString("id") } catch (_: Exception) { "ok" } else null
        }

        // Step 2: Upload in 4 MB chunks (resuming cleanly from startOffset if checkpoint matched)
        val buf = ByteArray(CHUNK_UPLOAD_SIZE)
        var offset = startOffset
        BufferedInputStream(FileInputStream(localFile), 256 * 1024).use { bis ->
            if (startOffset > 0L) {
                var toSkip = startOffset
                while (toSkip > 0L) {
                    val skipped = bis.skip(toSkip)
                    if (skipped <= 0L) break
                    toSkip -= skipped
                }
                onProgress?.invoke(offset, total)
            }
            while (offset < total) {
                if (cancelled.get()) return null
                val toRead = minOf(buf.size.toLong(), total - offset).toInt()
                var filled = 0
                while (filled < toRead) {
                    val n = bis.read(buf, filled, toRead - filled)
                    if (n <= 0) break
                    filled += n
                }
                if (filled <= 0) break
                val endByte = offset + filled - 1L
                var attempt = 0
                var chunkDone = false
                var uploadedId: String? = null
                while (attempt < 3 && !chunkDone && !cancelled.get()) {
                    attempt++
                    val conn = (URL(sessionUri).openConnection() as HttpURLConnection).apply {
                        requestMethod = "PUT"
                        connectTimeout = 30_000
                        readTimeout = 90_000
                        doOutput = true
                        setFixedLengthStreamingMode(filled)
                        setRequestProperty("Content-Type", safeMime)
                        setRequestProperty("Content-Range", "bytes $offset-$endByte/$total")
                    }
                    try {
                        conn.outputStream.use { it.write(buf, 0, filled) }
                        val code = conn.responseCode
                        if (code == 308) {
                            chunkDone = true
                        } else if (code in 200..299) {
                            val body = readStream(conn.inputStream)
                            uploadedId = try { JSONObject(body).optString("id").ifBlank { "ok" } } catch (_: Exception) { "ok" }
                            chunkDone = true
                        } else {
                            Thread.sleep(1000L * attempt)
                        }
                    } catch (_: Exception) {
                        Thread.sleep(1200L * attempt)
                    } finally {
                        conn.disconnect()
                    }
                }
                if (!chunkDone) return null
                offset += filled
                onProgress?.invoke(offset, total)
                if (uploadedId != null) {
                    sp(ctx).edit().remove(ckKey).apply()
                    return uploadedId
                }
            }
        }
        return "ok"
    }

    /** Opens an InputStream for downloading a Drive file (or exporting a Google Doc/Sheet/Slide). */
    fun openDownloadStream(ctx: Context, item: DriveItem): Pair<HttpURLConnection, InputStream>? {
        val tok = ensureValidAccessToken(ctx) ?: return null
        val url = if (item.isGoogleWorkspaceDoc) {
            val (expMime, _) = item.exportMimeAndExt()
            "$DRIVE_API/files/${item.id}/export?mimeType=${enc(expMime)}"
        } else {
            "$DRIVE_API/files/${item.id}?alt=media"
        }
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 25_000
            readTimeout = 90_000
            setRequestProperty("Authorization", "Bearer $tok")
        }
        val code = conn.responseCode
        if (code !in 200..299) {
            conn.disconnect()
            return null
        }
        return conn to conn.inputStream
    }

    private fun httpGet(url: String, bearerToken: String): Pair<Int, String> {
        return try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 20_000
                readTimeout = 30_000
                setRequestProperty("Authorization", "Bearer $bearerToken")
            }
            val code = conn.responseCode
            val body = readStream(if (code in 200..299) conn.inputStream else conn.errorStream)
            conn.disconnect()
            code to body
        } catch (e: Exception) {
            -1 to (e.message ?: "network error")
        }
    }

    private fun postForm(url: String, formBody: String): Pair<Int, String> {
        return try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 20_000
                readTimeout = 30_000
                doOutput = true
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            }
            conn.outputStream.use { it.write(formBody.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val body = readStream(if (code in 200..299) conn.inputStream else conn.errorStream)
            conn.disconnect()
            code to body
        } catch (e: Exception) {
            -1 to (e.message ?: "network error")
        }
    }

    private fun postJson(url: String, bearerToken: String, jsonBody: String): Pair<Int, String> {
        return try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 20_000
                readTimeout = 30_000
                doOutput = true
                setRequestProperty("Authorization", "Bearer $bearerToken")
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }
            conn.outputStream.use { it.write(jsonBody.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val body = readStream(if (code in 200..299) conn.inputStream else conn.errorStream)
            conn.disconnect()
            code to body
        } catch (e: Exception) {
            -1 to (e.message ?: "network error")
        }
    }

    private fun readStream(s: InputStream?): String {
        if (s == null) return ""
        return try {
            s.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (_: Exception) { "" }
    }

    private fun enc(v: String): String = URLEncoder.encode(v, "UTF-8")

    private fun extractJsonErr(body: String): String {
        return try {
            val j = JSONObject(body)
            j.optJSONObject("error")?.optString("message")
                ?: j.optString("error_description")
                ?: j.optString("error")
                ?: body.take(120)
        } catch (_: Exception) { body.take(120) }
    }
}

/**
 * Bidirectional Transfer Engine between Google Drive and Telegram Channels (v35.6):
 * - Drive -> Telegram: Streams >1.95 GB files directly into 1.90 GB `.tcpart001`, `.tcpart002` chunks
 *   one chunk at a time (low storage footprint!), uploads each chunk to Telegram, deletes temp chunk immediately,
 *   and preserves Drive subfolders as `[dir:/Parent/Child]` caption tags!
 * - Telegram -> Drive: Preserves `[dir:/Parent/Child]` as real Google Drive folders, auto-merges `.tcpartNNN`
 *   split parts back into one single file, and uploads via 4 MB resumable chunks.
 */
object GDriveTransferEngine {

    data class TransferState(
        val running: Boolean = false,
        val title: String = "",
        val detail: String = "",
        val doneFiles: Int = 0,
        val totalFiles: Int = 0,
        val currentFilePct: Int = 0,
        val failedFiles: Int = 0
    )

    @Volatile var state = TransferState()
        private set
    @Volatile private var notifCtx: Context? = null

    private val cancelled = AtomicBoolean(false)
    private val listeners = CopyOnWriteArrayList<(TransferState) -> Unit>()

    fun addListener(l: (TransferState) -> Unit) {
        listeners.addIfAbsent(l)
        Td.mainHandler.post { l(state) }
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
        notifCtx?.let { c ->
            if (next.running) {
                CloudSyncForegroundService.start(c, next.title, next.detail)
                TransferNotificationHelper.showBridgeProgress(
                    c,
                    "${next.title} (${next.doneFiles}/${next.totalFiles})",
                    next.detail,
                    next.currentFilePct
                )
            } else if (next.title.isNotBlank() || next.detail.isNotBlank()) {
                CloudSyncForegroundService.stop(c)
                TransferNotificationHelper.showBridgeDone(c, next.title.ifBlank { "Google Drive Sync" }, next.detail.ifBlank { "Completed" })
            }
        }
        Td.mainHandler.post {
            for (l in listeners) {
                try { l(next) } catch (_: Exception) {}
            }
        }
    }

    /** Copies or moves selected Drive items (or Whole Drive when passing root items) -> Telegram channel. */
    fun startDriveToTelegram(
        ctx: Context,
        items: List<GoogleDriveClient.DriveItem>,
        targetChatId: Long,
        baseSubPath: String = "",
        moveMode: Boolean = false,
        wholeDriveRoot: Boolean = false
    ) {
        if (state.running) return
        cancelled.set(false)
        val appCtx = ctx.applicationContext
        Thread {
            val tmpDir = File(appCtx.cacheDir, "gdrive_bridge_tmp").apply { mkdirs() }
            try {
                val resolvedChatId = if (targetChatId == 0L) Td.savedChatId() else targetChatId
                emit(TransferState(true, if (wholeDriveRoot) "Scanning Whole Google Drive…" else "Preparing Drive transfer…", "Discovering folders & files…"))

                // Flatten folders recursively -> list of (DriveItem, relativeSubfolderPath)
                val queue = mutableListOf<Pair<GoogleDriveClient.DriveItem, String>>()
                fun walk(list: List<GoogleDriveClient.DriveItem>, curPath: String) {
                    for (it in list) {
                        if (cancelled.get()) return
                        if (it.isFolder) {
                            val nextPath = CloudSubfolderHelper.childPath(curPath, it.name)
                            val children = GoogleDriveClient.listAllInFolder(appCtx, it.id)
                            walk(children, nextPath)
                        } else {
                            queue.add(it to curPath)
                        }
                    }
                }
                if (wholeDriveRoot) {
                    val rootChildren = GoogleDriveClient.listAllInFolder(appCtx, "root")
                    walk(rootChildren, CloudSubfolderHelper.normalizePath(baseSubPath))
                } else {
                    walk(items, CloudSubfolderHelper.normalizePath(baseSubPath))
                }

                if (queue.isEmpty()) {
                    emit(TransferState(false, "Nothing to transfer", "No files found"))
                    return@Thread
                }

                var done = 0
                var failed = 0
                val total = queue.size

                for ((item, subPath) in queue) {
                    if (cancelled.get()) break
                    if (subPath.isNotBlank()) {
                        Prefs.addSubFolder(appCtx, resolvedChatId, subPath)
                    }
                    val finalName = if (item.isGoogleWorkspaceDoc) {
                        val (_, ext) = item.exportMimeAndExt()
                        if (item.name.endsWith(ext, true)) item.name else "${item.name}$ext"
                    } else item.name

                    val ok = transferSingleDriveFileToTelegram(
                        appCtx, item, finalName, resolvedChatId, subPath, tmpDir, done, total
                    )
                    if (ok) {
                        done++
                        if (moveMode) {
                            GoogleDriveClient.trashFile(appCtx, item.id)
                        }
                    } else {
                        failed++
                    }
                    emit(TransferState(true, "Google Drive → Telegram", "$done / $total done", done, total, 100, failed))
                }

                val summary = if (cancelled.get()) {
                    "Cancelled ($done/$total transferred)"
                } else if (failed == 0) {
                    "✅ Completed: $done file(s) ${if (moveMode) "moved" else "copied"} to Telegram"
                } else {
                    "Done: $done succeeded, $failed failed"
                }
                emit(TransferState(false, summary, "", done, total, 100, failed))
            } catch (e: Exception) {
                emit(TransferState(false, "Transfer error", e.message ?: "Unknown error"))
            } finally {
                tmpDir.listFiles()?.forEach { runCatching { it.delete() } }
            }
        }.start()
    }

    /**
     * Streams a single Google Drive file directly into Telegram.
     * If size > 1.95 GB, streams chunk-by-chunk (1.90 GB `.tcpart001`, `.tcpart002`...) so phone storage
     * only holds ONE chunk at a time and deletes each chunk immediately after Telegram confirms upload!
     */
    private fun transferSingleDriveFileToTelegram(
        ctx: Context,
        item: GoogleDriveClient.DriveItem,
        displayName: String,
        chatId: Long,
        subPath: String,
        tmpDir: File,
        doneSoFar: Int,
        totalFiles: Int
    ): Boolean {
        val pair = GoogleDriveClient.openDownloadStream(ctx, item) ?: return false
        val (conn, inp) = pair
        val totalSize = item.size
        val needsSplit = LargeFileSplitter.needsSplit(totalSize)
        val totalParts = if (needsSplit) {
            ((totalSize + LargeFileSplitter.CHUNK_SIZE - 1L) / LargeFileSplitter.CHUNK_SIZE).toInt().coerceAtLeast(2)
        } else 1
        val dirTag = CloudSubfolderHelper.buildDirTag(subPath)
        val buf = ByteArray(256 * 1024)

        try {
            inp.use { stream ->
                var partIdx = 1
                var eof = false
                while (!eof && !cancelled.get()) {
                    val partName = if (needsSplit) {
                        String.format(Locale.US, "%s.tcpart%03d", displayName, partIdx)
                    } else displayName
                    val safeFileName = partName.replace(Regex("[/\\\\:*?\"<>|]"), "_")
                    val tmpFile = File(tmpDir, safeFileName)
                    if (tmpFile.exists()) tmpFile.delete()

                    var written = 0L
                    val maxChunk = if (needsSplit) LargeFileSplitter.CHUNK_SIZE else Long.MAX_VALUE
                    BufferedOutputStream(FileOutputStream(tmpFile), 256 * 1024).use { bos ->
                        while (written < maxChunk && !cancelled.get()) {
                            val toRead = minOf(buf.size.toLong(), maxChunk - written).toInt()
                            val n = stream.read(buf, 0, toRead)
                            if (n <= 0) {
                                eof = true
                                break
                            }
                            bos.write(buf, 0, n)
                            written += n
                            if (totalSize > 0L) {
                                val overallRead = (partIdx - 1) * LargeFileSplitter.CHUNK_SIZE + written
                                val pct = ((overallRead * 50L) / totalSize).toInt().coerceIn(0, 50)
                                emit(
                                    TransferState(
                                        true,
                                        "Downloading ${if (needsSplit) "(Part $partIdx/$totalParts) " else ""}$displayName",
                                        "${Media.formatBytes(overallRead)} / ${Media.formatBytes(totalSize)}",
                                        doneSoFar, totalFiles, pct
                                    )
                                )
                            }
                        }
                    }

                    if (cancelled.get()) {
                        tmpFile.delete()
                        return false
                    }
                    if (written == 0L && partIdx > 1) {
                        tmpFile.delete()
                        break
                    }

                    // Build caption with [dir:/SubPath] + split tag if split
                    val captionParts = mutableListOf<String>()
                    if (dirTag.isNotEmpty()) captionParts.add(dirTag)
                    if (needsSplit) captionParts.add("#TC_SPLIT|$displayName|$partIdx|$totalParts")
                    val finalCaption = captionParts.joinToString(" ")

                    emit(
                        TransferState(
                            true,
                            "Uploading to Telegram ${if (needsSplit) "(Part $partIdx/$totalParts) " else ""}$displayName",
                            Media.formatBytes(written),
                            doneSoFar, totalFiles, 55
                        )
                    )
                    val uploaded = sendLocalDocumentToTelegramSync(chatId, tmpFile, finalCaption) { upPct ->
                        emit(
                            TransferState(
                                true,
                                "Uploading to Telegram ${if (needsSplit) "(Part $partIdx/$totalParts) " else ""}$displayName",
                                "$upPct% • ${Media.formatBytes(written)}",
                                doneSoFar, totalFiles, 50 + (upPct / 2)
                            )
                        )
                    }
                    // Immediately delete temp chunk after Telegram upload completes!
                    runCatching { tmpFile.delete() }
                    if (!uploaded) return false
                    partIdx++
                    if (!needsSplit) break
                }
            }
            return !cancelled.get()
        } catch (e: Exception) {
            Log.e("GDriveBridge", "Drive->TG failed for $displayName", e)
            return false
        } finally {
            conn.disconnect()
        }
    }

    /** Sends a local file as a Telegram document and waits until TDLib confirms upload completion. */
    private fun sendLocalDocumentToTelegramSync(
        chatId: Long,
        file: File,
        caption: String,
        onUploadPct: (Int) -> Unit
    ): Boolean {
        var rawResp: TdApi.Object? = null
        var sendAttempts = 0
        while (sendAttempts < 3 && !cancelled.get()) {
            sendAttempts++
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
                val waitSec = Regex("\\d+").find(rawResp.message.orEmpty())?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(3, 120) ?: 10
                for (rem in waitSec downTo 1) {
                    if (cancelled.get()) return false
                    emit(state.copy(detail = "⏳ Telegram rate limit: auto-resuming in ${rem}s…"))
                    try { Thread.sleep(1000L) } catch (_: InterruptedException) { return false }
                }
            } else break
        }
        val sentMsg = Td.cast<TdApi.Message>(rawResp ?: return false) ?: return false

        val docFile = (sentMsg.content as? TdApi.MessageDocument)?.document?.document
        if (docFile?.remote?.isUploadingCompleted == true) {
            onUploadPct(100)
            return true
        }
        val targetFileId = docFile?.id ?: 0
        val latch = CountDownLatch(1)
        val ok = AtomicBoolean(false)
        val fileListener: (TdApi.File) -> Unit = { f ->
            if (f.id == targetFileId) {
                val total = f.size.coerceAtLeast(f.expectedSize).coerceAtLeast(1L)
                val pct = ((f.remote.uploadedSize * 100L) / total).toInt().coerceIn(0, 99)
                onUploadPct(pct)
                if (f.remote.isUploadingCompleted) {
                    ok.set(true)
                    latch.countDown()
                }
            }
        }
        val msgListener: (TdApi.Object) -> Unit = { obj ->
            if (obj is TdApi.UpdateMessageSendSucceeded && obj.oldMessageId == sentMsg.id) {
                ok.set(true)
                latch.countDown()
            } else if (obj is TdApi.UpdateMessageSendFailed && obj.oldMessageId == sentMsg.id) {
                ok.set(false)
                latch.countDown()
            }
        }
        Td.addFileListener(fileListener)
        Td.addRawUpdateHandler(msgListener)
        try {
            // Up to 45 minutes for a 1.9 GB chunk on slow connections
            var waited = 0
            while (waited < 2700 && !cancelled.get()) {
                if (latch.await(1, TimeUnit.SECONDS)) break
                waited++
            }
        } finally {
            Td.removeFileListener(fileListener)
            Td.removeRawUpdateHandler(msgListener)
        }
        return ok.get() && !cancelled.get()
    }

    /** Copies or moves a Telegram channel (or specific selected Media.Items) -> Google Drive folder. */
    fun startTelegramToDrive(
        ctx: Context,
        chatId: Long,
        folderName: String,
        driveParentId: String = "root",
        moveMode: Boolean = false,
        specificItems: List<Media.Item>? = null
    ) {
        if (state.running) return
        cancelled.set(false)
        val appCtx = ctx.applicationContext
        Thread {
            val tmpDir = File(appCtx.cacheDir, "tg_to_gdrive_tmp").apply { mkdirs() }
            try {
                val resolvedChatId = if (chatId == 0L) Td.savedChatId() else chatId
                emit(TransferState(true, "Loading Telegram files…", folderName))

                val items = specificItems ?: fetchAllChannelMedia(resolvedChatId)
                if (items.isEmpty()) {
                    emit(TransferState(false, "No files found in $folderName", ""))
                    return@Thread
                }

                // Create destination folder in Drive when exporting a whole folder
                val destBaseId = if (specificItems == null && folderName.isNotBlank()) {
                    GoogleDriveClient.findOrCreateFolder(appCtx, folderName, driveParentId) ?: driveParentId
                } else driveParentId

                // Group split parts (.tcpart001, .tcpart002...) so they auto-merge into 1 file on Google Drive!
                val splitGroups = LinkedHashMap<String, MutableList<Media.Item>>()
                val normalItems = mutableListOf<Media.Item>()
                for (it in items) {
                    val orig = LargeFileSplitter.originalNameFromPart(it.fileName())
                    if (orig != null) {
                        val key = "${CloudSubfolderHelper.extractPath(it.caption).orEmpty()}|$orig"
                        splitGroups.getOrPut(key) { mutableListOf() }.add(it)
                    } else {
                        normalItems.add(it)
                    }
                }

                val totalUnits = normalItems.size + splitGroups.size
                var done = 0
                var failed = 0

                // 1. Upload normal files (preserving [dir:/...] as real Google Drive folders!)
                for (it in normalItems) {
                    if (cancelled.get()) break
                    val fName = it.fileName()
                    val subPath = CloudSubfolderHelper.extractPath(it.caption)
                    val targetDriveFolder = GoogleDriveClient.ensureNestedFolderPath(appCtx, destBaseId, subPath)
                    val mainFile = it.mainFile()
                    if (mainFile == null) { failed++; continue }

                    // Duplicate Collision Guard: skip if exact file already exists in target Drive folder
                    if (GoogleDriveClient.existsInFolder(appCtx, targetDriveFolder, fName, it.sizeBytes())) {
                        done++
                        emit(TransferState(true, "Skipped duplicate on Drive", fName, done, totalUnits, 100, failed))
                        continue
                    }
                    emit(TransferState(true, "Downloading from Telegram", fName, done, totalUnits, 15, failed))
                    val dl = Td.downloadFileBlocking(resolvedChatId, it.messageId, mainFile.id, 600)
                    val localPath = dl?.local?.path
                    val localFile = if (!localPath.isNullOrEmpty()) File(localPath) else null
                    if (localFile == null || !localFile.exists()) { failed++; continue }

                    emit(TransferState(true, "Uploading to Google Drive", fName, done, totalUnits, 45, failed))
                    val uploadedId = GoogleDriveClient.resumableUploadFile(
                        appCtx, localFile, fName, it.mimeType(), targetDriveFolder, cancelled
                    ) { up, tot ->
                        val pct = if (tot > 0) (45 + ((up * 55L) / tot).toInt()) else 80
                        emit(TransferState(true, "Uploading to Google Drive", "$fName • $pct%", done, totalUnits, pct, failed))
                    }
                    if (!uploadedId.isNullOrBlank()) {
                        done++
                        if (moveMode) {
                            Td.sendSync(TdApi.DeleteMessages().apply {
                                this.chatId = resolvedChatId
                                this.messageIds = longArrayOf(it.messageId)
                                this.revoke = true
                            }, 15)
                        }
                    } else {
                        failed++
                    }
                }

                // 2. Auto-rejoin `.tcpartNNN` split groups and upload as 1 single file to Google Drive!
                for ((key, parts) in splitGroups) {
                    if (cancelled.get()) break
                    val subPath = key.substringBefore('|').ifBlank { null }
                    val origName = key.substringAfter('|')
                    val targetDriveFolder = GoogleDriveClient.ensureNestedFolderPath(appCtx, destBaseId, subPath)
                    val sortedParts = parts.sortedBy { LargeFileSplitter.partNumberFromName(it.fileName()) }

                    emit(TransferState(true, "Rejoining ${sortedParts.size} split parts…", origName, done, totalUnits, 20, failed))
                    val mergedFile = File(tmpDir, origName.replace(Regex("[/\\\\:*?\"<>|]"), "_"))
                    if (mergedFile.exists()) mergedFile.delete()

                    var mergeOk = true
                    val buf = ByteArray(256 * 1024)
                    try {
                        BufferedOutputStream(FileOutputStream(mergedFile), 256 * 1024).use { bos ->
                            for (p in sortedParts) {
                                val mf = p.mainFile()
                                if (mf == null) { mergeOk = false; break }
                                val dl = Td.downloadFileBlocking(resolvedChatId, p.messageId, mf.id, 600)
                                val lf = dl?.local?.path?.let { File(it) }
                                if (lf == null || !lf.exists()) { mergeOk = false; break }
                                FileInputStream(lf).use { fis ->
                                    var n: Int
                                    while (fis.read(buf).also { n = it } > 0) {
                                        bos.write(buf, 0, n)
                                    }
                                }
                            }
                        }
                    } catch (_: Exception) { mergeOk = false }

                    if (mergeOk && mergedFile.exists()) {
                        val uploadedId = GoogleDriveClient.resumableUploadFile(
                            appCtx, mergedFile, origName, "application/octet-stream", targetDriveFolder, cancelled
                        ) { up, tot ->
                            val pct = if (tot > 0) (45 + ((up * 55L) / tot).toInt()) else 80
                            emit(TransferState(true, "Uploading merged file to Drive", "$origName • $pct%", done, totalUnits, pct, failed))
                        }
                        if (!uploadedId.isNullOrBlank()) {
                            done++
                            if (moveMode) {
                                val ids = sortedParts.map { it.messageId }.toLongArray()
                                Td.sendSync(TdApi.DeleteMessages().apply {
                                    this.chatId = resolvedChatId
                                    this.messageIds = ids
                                    this.revoke = true
                                }, 15)
                            }
                        } else failed++
                    } else failed++
                    runCatching { mergedFile.delete() }
                }

                val summary = if (cancelled.get()) {
                    "Cancelled ($done/$totalUnits transferred)"
                } else if (failed == 0) {
                    "✅ Completed: $done item(s) ${if (moveMode) "moved" else "copied"} to Google Drive"
                } else {
                    "Done: $done succeeded, $failed failed"
                }
                emit(TransferState(false, summary, "", done, totalUnits, 100, failed))
            } catch (e: Exception) {
                emit(TransferState(false, "Transfer error", e.message ?: "Unknown error"))
            } finally {
                tmpDir.listFiles()?.forEach { runCatching { it.delete() } }
            }
        }.start()
    }

    private fun fetchAllChannelMedia(chatId: Long): List<Media.Item> {
        val out = mutableListOf<Media.Item>()
        var fromMsgId = 0L
        var pages = 0
        while (pages < 100 && !cancelled.get()) {
            val res = Td.cast<TdApi.Messages>(Td.sendSync(TdApi.GetChatHistory().apply {
                this.chatId = chatId
                this.fromMessageId = fromMsgId
                this.offset = 0
                this.limit = 100
                this.onlyLocal = false
            }, 25)) ?: break
            val arr = res.messages ?: break
            if (arr.isEmpty()) break
            for (m in arr) {
                Media.Item.fromMessage(m)?.let { out.add(it) }
            }
            fromMsgId = arr.last().id
            pages++
        }
        return out
    }
}
