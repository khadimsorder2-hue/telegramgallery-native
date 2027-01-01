package com.md.clouddrive

import java.io.*
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Pro Wi-Fi / Hotspot LAN HTTP File Server (v34.0):
 * - Zero external dependencies (ServerSocket + bounded thread pool)
 * - Serves a premium dark glassmorphic Web UI that works in ANY browser (no app needed!)
 * - Supports Quick-Shared files, full storage browsing, inline preview (/preview with Range support),
 *   1-click Download (/download), and Multi-File Browser Upload (/upload) with live Speed & ETA telemetry!
 */
object WifiShareServer {

    data class TransferState(
        val active: Boolean = false,
        val direction: String = "", // "SENDING" or "RECEIVING"
        val fileName: String = "",
        val transferredBytes: Long = 0L,
        val totalBytes: Long = 0L,
        val bytesPerSec: Long = 0L,
        val etaSeconds: Long = 0L
    )

    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var pool = Executors.newFixedThreadPool(6)
    private val requestCount = AtomicInteger(0)

    val sharedFiles = CopyOnWriteArrayList<File>()
    val clipboardTexts = CopyOnWriteArrayList<String>()
    @Volatile var appContext: android.content.Context? = null
    @Volatile var onTextReceived: ((String) -> Unit)? = null

    @Volatile var port: Int = 8088
        private set
    @Volatile var sessionPin: String = "1234"
        private set
    @Volatile var rootDir: File = LocalFileScanner.primaryRoot()
        private set
    @Volatile var currentTransfer: TransferState = TransferState()
        private set
    @Volatile var onRequestServed: ((Int) -> Unit)? = null
    @Volatile var onTransferUpdate: ((TransferState) -> Unit)? = null
    @Volatile var onFileReceived: ((File) -> Unit)? = null
    @Volatile var quickSaveEnabled: Boolean = true
    @Volatile var onIncomingOffer: ((sender: String, fileName: String, count: Int, sizeBytes: Long, decide: (Boolean) -> Unit) -> Unit)? = null

    fun resolveReceiveDir(): File {
        val primary = File(rootDir, "Download/TeleCloud_WiFi")
        try {
            if (primary.mkdirs() || (primary.exists() && primary.canWrite())) return primary
        } catch (_: Exception) {}
        val ctx = appContext
        val fallback = ctx?.getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS)?.let { File(it, "TeleCloud_WiFi") }
            ?: File(rootDir, "TeleCloud_WiFi")
        fallback.mkdirs()
        return fallback
    }

    fun isRunning(): Boolean = running.get()
    fun servedCount(): Int = requestCount.get()

    fun addSharedFile(f: File) {
        if (f.exists() && f.isFile && sharedFiles.none { it.absolutePath == f.absolutePath }) {
            sharedFiles.add(f)
        }
    }

    fun clearSharedFiles() {
        sharedFiles.clear()
    }

    fun pushClipboardText(text: String) {
        val clean = text.trim()
        if (clean.isNotEmpty()) {
            clipboardTexts.add(0, clean)
            while (clipboardTexts.size > 20) clipboardTexts.removeAt(clipboardTexts.size - 1)
        }
    }

    fun localIpAddress(): String {
        var fallback = "127.0.0.1"
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces()
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val ifName = (iface.name ?: "").lowercase(Locale.US)
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (ip.startsWith("192.168.") || ip.startsWith("10.") || ip.startsWith("172.")) {
                            if (ifName.contains("wlan") || ifName.contains("ap") || ifName.contains("swlan")) {
                                return ip
                            }
                            fallback = ip
                        }
                    }
                }
            }
        } catch (_: Exception) {}
        return fallback
    }

    fun hasLanConnection(): Boolean = localIpAddress() != "127.0.0.1"

    fun currentUrl(): String = "http://${localIpAddress()}:$port/?pin=$sessionPin"

    fun start(root: File = LocalFileScanner.primaryRoot()): Boolean {
        if (running.get()) return true
        rootDir = root
        sessionPin = (1000..9999).random().toString()
        requestCount.set(0)
        currentTransfer = TransferState()

        var sock: ServerSocket? = null
        for (p in 8088..8099) {
            try {
                sock = ServerSocket(p)
                port = p
                break
            } catch (_: Exception) {}
        }
        if (sock == null) return false
        serverSocket = sock
        running.set(true)
        if (pool.isShutdown) pool = Executors.newFixedThreadPool(6)

        Thread {
            while (running.get()) {
                try {
                    val client = sock.accept()
                    pool.execute { handleClient(client) }
                } catch (_: Exception) {
                    if (!running.get()) break
                }
            }
        }.start()
        return true
    }

    fun stop() {
        running.set(false)
        currentTransfer = TransferState()
        onTransferUpdate?.invoke(currentTransfer)
        try { serverSocket?.close() } catch (_: Exception) {}
        serverSocket = null
    }

    private fun emitTransfer(st: TransferState) {
        currentTransfer = st
        onTransferUpdate?.invoke(st)
    }

    private fun handleClient(socket: Socket) {
        try {
            socket.soTimeout = 30000
            val rawIn = BufferedInputStream(socket.getInputStream())
            val out = BufferedOutputStream(socket.getOutputStream())

            val reqLine = readAsciiLine(rawIn) ?: return
            val parts = reqLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0].uppercase(Locale.US)
            val fullTarget = parts[1]

            val headers = HashMap<String, String>()
            while (true) {
                val line = readAsciiLine(rawIn) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase(Locale.US)] =
                        line.substring(colon + 1).trim()
                }
            }

            val qIdx = fullTarget.indexOf('?')
            val rawPath = if (qIdx >= 0) fullTarget.substring(0, qIdx) else fullTarget
            val queryStr = if (qIdx >= 0) fullTarget.substring(qIdx + 1) else ""
            val queryParams = parseQuery(queryStr)

            // HTTP Subnet Discovery Ping: GET /p2p-ping (for routers blocking UDP broadcast)
            if (rawPath == "/p2p-ping" && method == "GET") {
                val payload = org.json.JSONObject().apply {
                    put("app", "TeleCloud")
                    put("name", LocalSendDiscovery.deviceDisplayName())
                    put("port", port)
                    put("pin", sessionPin)
                }.toString()
                sendJson(out, 200, payload)
                return
            }

            // Local WebDAV endpoint (RFC 4918): /webdav/{pin}/... for Windows Explorer / macOS Finder / VLC
            if (rawPath.startsWith("/webdav/$sessionPin")) {
                handleWebDav(method, rawPath.removePrefix("/webdav/$sessionPin"), headers, rawIn, out)
                return
            }

            if (queryParams["pin"] != sessionPin) {
                sendHtml(
                    out, 403, "403 Forbidden",
                    "<html><body style='background:#0B111A;color:#F8FAFC;font-family:sans-serif;text-align:center;padding:60px'><h2>TeleCloud Wi-Fi Share</h2><p style='color:#94A3B8'>Invalid or missing PIN. Scan the QR code or copy the full link from TeleCloud.</p></body></html>"
                )
                return
            }

            val reqNum = requestCount.incrementAndGet()
            onRequestServed?.invoke(reqNum)

            // LocalSend-style Incoming Offer Handshake (Accept/Decline when Quick Save is OFF)
            if (rawPath == "/p2p-offer" && method == "POST") {
                if (quickSaveEnabled || onIncomingOffer == null) {
                    sendJson(out, 200, """{"accepted":true}""")
                } else {
                    val sender = URLDecoder.decode(queryParams["sender"].orEmpty(), "UTF-8").ifBlank { "Nearby Device" }
                    val name = URLDecoder.decode(queryParams["name"].orEmpty(), "UTF-8").ifBlank { "File" }
                    val count = queryParams["count"]?.toIntOrNull() ?: 1
                    val sz = queryParams["size"]?.toLongOrNull() ?: 0L
                    val latch = java.util.concurrent.CountDownLatch(1)
                    var accepted = false
                    onIncomingOffer?.invoke(sender, name, count, sz) { decision ->
                        accepted = decision
                        latch.countDown()
                    }
                    latch.await(45, java.util.concurrent.TimeUnit.SECONDS)
                    if (accepted) sendJson(out, 200, """{"accepted":true}""")
                    else sendJson(out, 406, """{"accepted":false}""")
                }
                return
            }

            // Staged Send List JSON for Pull-from-Sender: GET /p2p-shared-list?pin=...
            if (rawPath == "/p2p-shared-list" && method == "GET") {
                val arr = org.json.JSONArray()
                sharedFiles.forEachIndexed { idx, f ->
                    if (f.exists() && f.isFile) {
                        arr.put(org.json.JSONObject().apply {
                            put("idx", idx)
                            put("name", f.name)
                            put("size", f.length())
                        })
                    }
                }
                sendJson(out, 200, arr.toString())
                return
            }

            // LocalSend-style direct Phone-to-Phone Receiver: POST /p2p-receive?pin=...&name=...
            if (rawPath == "/p2p-receive" && method == "POST") {
                handleP2pReceive(rawIn, out, headers, queryParams["name"].orEmpty())
                return
            }

            // Browser 2-Way Instant Text / Clipboard endpoint: POST /text?pin=...
            if (rawPath == "/text" && method == "POST") {
                val len = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 65536) ?: 0
                val buf = ByteArray(len)
                var read = 0
                while (read < len) {
                    val r = rawIn.read(buf, read, len - read)
                    if (r <= 0) break
                    read += r
                }
                val body = String(buf, 0, read, Charsets.UTF_8).trim()
                if (body.isNotEmpty()) {
                    pushClipboardText(body)
                    try { onTextReceived?.invoke(body) } catch (_: Exception) {}
                }
                sendJson(out, 200, """{"ok":true}""")
                return
            }

            // Browser Telegram Cloud Portal: GET /cloud & /cloud/{chatId}?pin=...&sub=...
            if (rawPath == "/cloud" || rawPath.startsWith("/cloud/")) {
                sendHtml(out, 200, "200 OK", renderCloudPortalPage(rawPath, queryParams["sub"].orEmpty()))
                return
            }
            // Stream or Download Telegram Cloud file directly to PC/TV browser: GET /cloud-file/{chatId}/{msgId}?pin=...
            if (rawPath.startsWith("/cloud-file/")) {
                serveCloudFile(rawPath.removePrefix("/cloud-file/"), headers, out, queryParams["dl"] == "1")
                return
            }

            // Browser Installed Apps Explorer: GET /apps?pin=...
            if (rawPath == "/apps") {
                sendHtml(out, 200, "200 OK", renderInstalledAppsPage())
                return
            }

            // Direct APK / Split APKS Download from Browser: GET /apk/{packageName}?pin=...
            if (rawPath.startsWith("/apk/")) {
                val pkg = URLDecoder.decode(rawPath.removePrefix("/apk/"), "UTF-8").trim()
                val ctx = appContext
                var tempBundle: File? = null
                val apkFile = try {
                    val pm = ctx?.packageManager
                    val ai = pm?.getApplicationInfo(pkg, 0)
                    val base = ai?.sourceDir?.let { File(it) }
                    val splits = ai?.splitSourceDirs?.map { File(it) }?.filter { it.exists() }.orEmpty()
                    if (base != null && base.exists() && splits.isNotEmpty() && ctx != null) {
                        val safeName = (pm.getApplicationLabel(ai)?.toString() ?: pkg)
                            .replace(Regex("[^A-Za-z0-9._-]"), "_")
                        val cacheDir = File(ctx.cacheDir, "wifi_apks_out").apply { mkdirs() }
                        val outApks = File(cacheDir, "${safeName}.apks")
                        if (outApks.exists()) outApks.delete()
                        net.lingala.zip4j.ZipFile(outApks).addFiles(listOf(base) + splits)
                        tempBundle = outApks
                        outApks
                    } else {
                        base
                    }
                } catch (_: Exception) { null }
                if (apkFile != null && apkFile.exists()) {
                    serveFile(out, apkFile, headers, false)
                    try { tempBundle?.delete() } catch (_: Exception) {}
                } else {
                    sendHtml(out, 404, "404 Not Found", "<h3>APK not found</h3>")
                }
                return
            }

            // Quick-shared file endpoint by index: /shared/{idx}?pin=...&mode=view|dl
            if (rawPath.startsWith("/shared/")) {
                val idx = rawPath.removePrefix("/shared/").toIntOrNull()
                val sf = if (idx != null && idx in sharedFiles.indices) sharedFiles[idx] else null
                if (sf != null && sf.exists() && sf.isFile) {
                    val inline = queryParams["mode"] == "view"
                    serveFile(out, sf, headers, inline)
                } else {
                    sendHtml(out, 404, "404 Not Found", "<h3>Shared file not found</h3>")
                }
                return
            }

            val decodedPath = URLDecoder.decode(rawPath, "UTF-8").trimStart('/')
            val targetFile = safeResolve(decodedPath)
            if (targetFile == null) {
                sendHtml(out, 403, "403 Forbidden", "<h3>Access denied</h3>")
                return
            }

            if (method == "POST" && queryParams["action"] == "upload") {
                handleUpload(rawIn, out, headers, targetFile)
                return
            }

            if (targetFile.isFile) {
                val inline = queryParams["mode"] == "view"
                serveFile(out, targetFile, headers, inline)
            } else if (targetFile.isDirectory) {
                sendHtml(out, 200, "200 OK", renderPremiumBrowserPage(targetFile, decodedPath))
            } else {
                sendHtml(out, 404, "404 Not Found", "<h3>File not found</h3>")
            }
        } catch (_: Exception) {
        } finally {
            try { socket.close() } catch (_: Exception) {}
        }
    }

    private fun safeResolve(relPath: String): File? {
        val canonRoot = rootDir.canonicalFile
        val target = if (relPath.isEmpty()) canonRoot else File(canonRoot, relPath).canonicalFile
        return if (target.path == canonRoot.path || target.path.startsWith(canonRoot.path + File.separator)) target else null
    }

    private fun serveFile(out: OutputStream, file: File, headers: Map<String, String>, inline: Boolean) {
        val len = file.length()
        val mime = guessMime(file.name)
        val rangeHdr = headers["range"]
        var start = 0L
        var end = (len - 1L).coerceAtLeast(0L)
        var partial = false

        if (rangeHdr != null && rangeHdr.startsWith("bytes=")) {
            val spec = rangeHdr.removePrefix("bytes=").split(",")[0].trim()
            val dash = spec.indexOf('-')
            if (dash >= 0) {
                val s = spec.substring(0, dash).toLongOrNull()
                val e = spec.substring(dash + 1).toLongOrNull()
                if (s != null) {
                    start = s.coerceIn(0L, (len - 1L).coerceAtLeast(0L))
                    if (e != null && e >= start) end = e.coerceAtMost(len - 1L)
                    partial = true
                }
            }
        }

        val toSend = (end - start + 1L).coerceAtLeast(0L)
        val safeDispName = file.name.replace("\"", "_")
        val disp = if (inline) "inline" else "attachment; filename=\"$safeDispName\""
        val sb = StringBuilder()
        sb.append(if (partial) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
        sb.append("Content-Type: $mime\r\n")
        sb.append("Accept-Ranges: bytes\r\n")
        if (partial) sb.append("Content-Range: bytes $start-$end/$len\r\n")
        sb.append("Content-Length: $toSend\r\n")
        sb.append("Content-Disposition: $disp\r\n")
        sb.append("Connection: close\r\n\r\n")
        out.write(sb.toString().toByteArray(Charsets.UTF_8))
        out.flush()

        val startMs = System.currentTimeMillis()
        var sent = 0L
        var lastEmit = 0L
        try {
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(start)
                val buf = ByteArray(65536)
                var rem = toSend
                while (rem > 0L) {
                    val r = raf.read(buf, 0, minOf(buf.size.toLong(), rem).toInt())
                    if (r <= 0) break
                    out.write(buf, 0, r)
                    rem -= r
                    sent += r
                    val now = System.currentTimeMillis()
                    if (now - lastEmit >= 250L && toSend > 256 * 1024L) {
                        lastEmit = now
                        val elapsedMs = (now - startMs).coerceAtLeast(1L)
                        val bps = (sent * 1000L) / elapsedMs
                        val eta = if (bps > 0L) ((toSend - sent) / bps).coerceAtLeast(0L) else 0L
                        emitTransfer(TransferState(true, "SENDING", file.name, sent, toSend, bps, eta))
                    }
                }
            }
            out.flush()
        } finally {
            if (toSend > 256 * 1024L) emitTransfer(TransferState())
        }
    }

    private fun handleUpload(
        rawIn: BufferedInputStream,
        out: OutputStream,
        headers: Map<String, String>,
        destDir: File
    ) {
        val contentLen = headers["content-length"]?.toLongOrNull() ?: 0L
        if (contentLen <= 0L) {
            sendJson(out, 400, """{"ok":false,"error":"Empty upload"}""")
            return
        }
        val rawName = headers["x-file-name"]?.let {
            try { URLDecoder.decode(it, "UTF-8") } catch (_: Exception) { it }
        } ?: "upload_${System.currentTimeMillis()}.bin"
        val cleanName = rawName.replace(Regex("[/\\\\:*?\"<>|]"), "_").ifBlank { "upload.bin" }

        // Save into Download/TeleCloud_WiFi when uploading from root, or current browsed folder
        val saveDir = if (destDir.canonicalPath == rootDir.canonicalPath) {
            File(rootDir, "Download/TeleCloud_WiFi").apply { mkdirs() }
        } else {
            destDir.apply { mkdirs() }
        }
        val outFile = uniqueFile(saveDir, cleanName)
        val startMs = System.currentTimeMillis()
        var received = 0L
        var lastEmit = 0L

        try {
            FileOutputStream(outFile).use { fos ->
                val buf = ByteArray(65536)
                var rem = contentLen
                while (rem > 0L) {
                    val r = rawIn.read(buf, 0, minOf(buf.size.toLong(), rem).toInt())
                    if (r <= 0) break
                    fos.write(buf, 0, r)
                    rem -= r
                    received += r
                    val now = System.currentTimeMillis()
                    if (now - lastEmit >= 200L) {
                        lastEmit = now
                        val elapsedMs = (now - startMs).coerceAtLeast(1L)
                        val bps = (received * 1000L) / elapsedMs
                        val eta = if (bps > 0L) ((contentLen - received) / bps).coerceAtLeast(0L) else 0L
                        emitTransfer(TransferState(true, "RECEIVING", cleanName, received, contentLen, bps, eta))
                    }
                }
            }
            val safeJsonName = cleanName.replace("\"", "")
            try { onFileReceived?.invoke(outFile) } catch (_: Exception) {}
            sendJson(out, 200, """{"ok":true,"name":"$safeJsonName","size":$received,"savedTo":"${saveDir.name}"}""")
        } catch (e: Exception) {
            val safeErr = (e.message ?: "Write error").replace("\"", "")
            sendJson(out, 500, """{"ok":false,"error":"$safeErr"}""")
        } finally {
            emitTransfer(TransferState())
        }
    }

    private fun uniqueFile(dir: File, name: String): File {
        var f = File(dir, name)
        if (!f.exists()) return f
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 1
        while (f.exists()) {
            f = File(dir, "${base}_$i$ext")
            i++
        }
        return f
    }

    private fun renderPremiumBrowserPage(dir: File, relPath: String): String {
        val entries = (dir.listFiles() ?: emptyArray())
            .filter { !it.name.startsWith(".") }
            .sortedWith(compareByDescending<File> { it.isDirectory }.thenBy { it.name.lowercase(Locale.US) })

        val sb = StringBuilder()
        sb.append("""<!DOCTYPE html><html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1">
<title>TeleCloud Wi-Fi Share</title>
<style>
*{box-sizing:border-box;margin:0;padding:0}
body{background:#0B111A;color:#F8FAFC;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif;min-height:100vh;padding-bottom:60px}
.top{position:sticky;top:0;z-index:20;background:rgba(11,17,26,.92);backdrop-filter:blur(16px);border-bottom:1px solid rgba(56,189,248,.16);padding:14px 16px;display:flex;align-items:center;gap:12px;flex-wrap:wrap}
.logo{font-size:18px;font-weight:800;letter-spacing:-.3px;color:#F8FAFC;display:flex;align-items:center;gap:8px}
.badge{background:rgba(56,189,248,.15);color:#38BDF8;font-size:11px;font-weight:700;padding:4px 10px;border-radius:999px}
.spacer{flex:1}
.btn{background:linear-gradient(135deg,#2AABEE,#0EA5E9);color:#fff;border:none;border-radius:12px;padding:9px 14px;font-size:13px;font-weight:700;cursor:pointer;text-decoration:none;display:inline-flex;align-items:center;gap:6px}
.btn2{background:#162235;color:#E2E8F0;border:1px solid rgba(255,255,255,.08);border-radius:12px;padding:8px 12px;font-size:12px;font-weight:600;cursor:pointer;text-decoration:none;display:inline-flex;align-items:center;gap:5px}
.wrap{max-width:980px;margin:0 auto;padding:16px}
.upload-box{background:linear-gradient(135deg,#132033,#0F1929);border:1.5px dashed rgba(56,189,248,.45);border-radius:18px;padding:20px;text-align:center;margin-bottom:18px;cursor:pointer;transition:.2s}
.upload-box:hover{border-color:#38BDF8;background:#16263D}
.prog{display:none;background:#121D2E;border:1px solid rgba(56,189,248,.25);border-radius:14px;padding:14px;margin-bottom:16px}
.bar-bg{height:8px;background:#1E293B;border-radius:99px;overflow:hidden;margin:8px 0}
.bar-fill{height:100%;width:0%;background:linear-gradient(90deg,#2AABEE,#22C55E);transition:width .15s}
.sec-title{font-size:13px;font-weight:700;color:#94A3B8;text-transform:uppercase;letter-spacing:.7px;margin:16px 0 10px;display:flex;align-items:center;justify-content:space-between}
.grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(260px,1fr));gap:10px}
.card{background:#111B2B;border:1px solid rgba(255,255,255,.06);border-radius:16px;padding:12px;display:flex;align-items:center;gap:12px}
.ico{width:46px;height:46px;border-radius:13px;background:#1B2A40;display:flex;align-items:center;justify-content:center;font-size:22px;flex-shrink:0;overflow:hidden}
.ico img{width:100%;height:100%;object-fit:cover}
.meta{flex:1;min-width:0}
.name{font-size:13.5px;font-weight:700;color:#F8FAFC;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.sub{font-size:11.5px;color:#8FA0B8;margin-top:2px}
.acts{display:flex;gap:6px;margin-top:8px;flex-wrap:wrap}
.pill{padding:5px 10px;border-radius:9px;font-size:11.5px;font-weight:700;text-decoration:none;cursor:pointer;border:none}
.p-view{background:rgba(56,189,248,.16);color:#38BDF8}
.p-dl{background:rgba(34,197,94,.16);color:#4ADE80}
.p-sh{background:rgba(168,85,247,.16);color:#C084FC}
.modal{display:none;position:fixed;inset:0;background:rgba(5,9,15,.92);z-index:99;align-items:center;justify-content:center;flex-direction:column;padding:18px}
.modal-box{max-width:95vw;max-height:82vh;display:flex;align-items:center;justify-content:center}
.modal-box img,.modal-box video{max-width:92vw;max-height:78vh;border-radius:14px;background:#000}
.modal-bar{display:flex;gap:10px;margin-top:14px}
.crumb{font-size:12.5px;color:#94A3B8;margin-bottom:12px;display:flex;align-items:center;gap:8px;flex-wrap:wrap}
.search{width:100%;background:#111B2B;border:1px solid rgba(255,255,255,.08);color:#fff;padding:10px 14px;border-radius:12px;font-size:13.5px;margin-bottom:14px;outline:none}
</style></head><body>
<div class="top">
  <div class="logo">📡 TeleCloud <span class="badge">Wi-Fi Share</span></div>
  <span class="badge" style="background:rgba(34,197,94,.14);color:#4ADE80">${LocalFileScanner.freeSpaceSummary(rootDir)}</span>
  <div class="spacer"></div>
  <a class="btn2" href="/cloud?pin=$sessionPin">☁️ Cloud</a>
  <a class="btn2" href="/apps?pin=$sessionPin">📱 Apps</a>
  <a class="btn2" href="/Download/TeleCloud_WiFi?pin=$sessionPin">📥 Received</a>
  <button class="btn2" onclick="copyPortal()">🔗 Copy Link</button>
  <button class="btn" onclick="document.getElementById('upInput').click()">⬆️ Upload</button>
</div>
<div class="wrap">
  <div class="upload-box" id="dropZone" onclick="document.getElementById('upInput').click()">
    <div style="font-size:28px;margin-bottom:6px">📤</div>
    <div style="font-weight:700;font-size:15px">Tap or Drop Files Here to Send to Phone</div>
    <div style="color:#94A3B8;font-size:12px;margin-top:4px">No app needed · Full Wi-Fi LAN speed · Live speed &amp; time remaining</div>
    <input id="upInput" type="file" multiple style="display:none" onchange="uploadFiles(this.files)">
  </div>
  <div class="prog" id="progBox">
    <div style="display:flex;justify-content:space-between;font-size:13px;font-weight:700">
      <span id="progName">Uploading…</span><span id="progPct" style="color:#38BDF8">0%</span>
    </div>
    <div class="bar-bg"><div class="bar-fill" id="progFill"></div></div>
    <div style="display:flex;justify-content:space-between;font-size:11.5px;color:#94A3B8">
      <span id="progSpeed">0 MB/s</span><span id="progEta">Calculating…</span>
    </div>
  </div>
""")

        // 2-Way Live Clipboard / Text Share Box (LocalSend/KDE Connect style)
        sb.append("""<div class="sec-title"><span>📋 Instant Clipboard / Text Sync</span></div>
<div style="display:flex;gap:8px;margin-bottom:10px">
  <input id="clipInput" class="search" style="margin:0;flex:1" placeholder="Paste text or link to send to phone clipboard…">
  <button class="btn" onclick="sendClip()">Send</button>
</div>
<script>
function sendClip(){
  var el=document.getElementById('clipInput'); var v=el.value.trim(); if(!v) return;
  fetch('/text?pin=$sessionPin',{method:'POST',body:v}).then(function(){el.value='';location.reload();});
}
function copyTxt(t){navigator.clipboard&&navigator.clipboard.writeText(t);}
</script>""")
        if (clipboardTexts.isNotEmpty()) {
            sb.append("""<div style="display:flex;flex-direction:column;gap:6px;margin-bottom:16px">""")
            for (txt in clipboardTexts.take(5)) {
                val esc = htmlEsc(txt)
                sb.append("""<div class="card" style="padding:10px 14px"><div style="flex:1;font-size:13px;word-break:break-word">$esc</div><button class="pill p-view" onclick="copyTxt(this.previousSibling.textContent)">📋 Copy</button></div>""")
            }
            sb.append("</div>")
        }

        // Quick-shared files section (if user picked files in Send mode)
        if (sharedFiles.isNotEmpty() && relPath.isEmpty()) {
            sb.append("""<div class="sec-title"><span>⚡ Shared With You (${sharedFiles.size})</span></div><div class="grid">""")
            sharedFiles.forEachIndexed { idx, sf ->
                if (!sf.exists()) return@forEachIndexed
                val safeName = htmlEsc(sf.name)
                val sz = formatSize(sf.length())
                val viewUrl = "/shared/$idx?pin=$sessionPin&mode=view"
                val dlUrl = "/shared/$idx?pin=$sessionPin&mode=dl"
                val isImg = isImage(sf.name)
                val isVid = isVideo(sf.name)
                val isAud = isAudio(sf.name)
                val ico = if (isImg) "<img src='$viewUrl' loading='lazy'>" else fileEmoji(sf.name)
                val kind = when { isImg -> "img"; isVid -> "vid"; isAud -> "aud"; else -> "other" }
                sb.append("""<div class="card"><div class="ico">$ico</div><div class="meta"><div class="name">$safeName</div><div class="sub">$sz</div><div class="acts"><button class="pill p-view" onclick="previewFile('$viewUrl','$kind','$safeName','$dlUrl')">👁 View</button><a class="pill p-dl" href="$dlUrl" download>⬇ Download</a><button class="pill p-sh" onclick="shareUrl('$dlUrl','$safeName')">🔗 Share</button></div></div></div>""")
            }
            sb.append("</div>")
        }

        // Breadcrumb + Search
        sb.append("""<div class="sec-title"><span>📁 Phone Storage: /${htmlEsc(relPath)}</span>""")
        if (relPath.isNotEmpty()) {
            val parent = relPath.substringBeforeLast('/', "")
            val upUrl = if (parent.isEmpty()) "/?pin=$sessionPin" else "/${encodePath(parent)}?pin=$sessionPin"
            sb.append("""<a class="btn2" href="$upUrl">⬆ Up Folder</a>""")
        }
        sb.append("""</div><input class="search" id="q" placeholder="Search files or folders here…" oninput="filterItems()">
<div style="display:flex;gap:6px;flex-wrap:wrap;margin-bottom:14px">
  <button class="pill p-view cat-btn" onclick="setCat('all',this)">✨ All</button>
  <button class="pill p-sh cat-btn" onclick="setCat('img',this)">🖼️ Photos</button>
  <button class="pill p-sh cat-btn" onclick="setCat('vid',this)">🎬 Videos</button>
  <button class="pill p-sh cat-btn" onclick="setCat('aud',this)">🎵 Audio</button>
  <button class="pill p-sh cat-btn" onclick="setCat('doc',this)">📄 Docs/PDF</button>
  <button class="pill p-sh cat-btn" onclick="setCat('dir',this)">📁 Folders</button>
</div>""")
        sb.append("""<div class="grid" id="fileGrid">""")

        for (e in entries.take(300)) {
            val childRel = if (relPath.isEmpty()) e.name else "$relPath/${e.name}"
            val enc = encodePath(childRel)
            val safeName = htmlEsc(e.name)
            if (e.isDirectory) {
                val url = "/$enc?pin=$sessionPin"
                val kids = try { e.list()?.size ?: 0 } catch (_: Exception) { 0 }
                sb.append("""<a class="card item-row" data-cat="dir" data-name="${safeName.lowercase(Locale.US)}" href="$url" style="text-decoration:none"><div class="ico">📁</div><div class="meta"><div class="name">$safeName</div><div class="sub">Folder · $kids items</div></div></a>""")
            } else {
                val viewUrl = "/$enc?pin=$sessionPin&mode=view"
                val dlUrl = "/$enc?pin=$sessionPin&mode=dl"
                val sz = formatSize(e.length())
                val isImg = isImage(e.name)
                val isVid = isVideo(e.name)
                val isAud = isAudio(e.name)
                val ico = if (isImg) "<img src='$viewUrl' loading='lazy'>" else fileEmoji(e.name)
                val extUp = e.extension.uppercase(Locale.US).ifBlank { "FILE" }
                val isPdf = extUp == "PDF"
                val isTxt = extUp in setOf("TXT", "MD", "JSON", "XML", "LOG", "CSV", "KT", "JAVA", "PY", "JS", "HTML")
                val kind = when { isImg -> "img"; isVid -> "vid"; isAud -> "aud"; isPdf -> "pdf"; isTxt -> "txt"; else -> "other" }
                val catTag = when { isImg -> "img"; isVid -> "vid"; isAud -> "aud"; else -> "doc" }
                val dt = java.text.SimpleDateFormat("MMM d, HH:mm", Locale.US).format(java.util.Date(e.lastModified()))
                sb.append("""<div class="card item-row" data-cat="$catTag" data-name="${safeName.lowercase(Locale.US)}"><div class="ico">$ico</div><div class="meta"><div class="name">$safeName</div><div class="sub">$sz · $extUp · $dt</div><div class="acts"><button class="pill p-view" onclick="previewFile('$viewUrl','$kind','$safeName','$dlUrl','$sz · $extUp · $dt')">👁 Preview</button><a class="pill p-dl" href="$dlUrl" download>⬇ Download</a><button class="pill p-sh" onclick="shareUrl('$dlUrl','$safeName')">🔗 Share</button></div></div></div>""")
            }
        }
        sb.append("</div></div>")

        // Preview modal + JS upload with live speed & ETA
        sb.append("""
<div class="modal" id="prevModal" onclick="if(event.target===this)closePrev()">
  <div id="prevTitle" style="font-weight:700;margin-bottom:10px;text-align:center"></div>
  <div class="modal-box" id="prevBox"></div>
  <div class="modal-bar">
    <a class="btn" id="prevDl" href="#" download>⬇ Download</a>
    <button class="btn2" onclick="closePrev()">✕ Close</button>
  </div>
</div>
<script>
const PIN='$sessionPin';
function fmtBytes(b){if(b<1024)return b+' B';if(b<1048576)return (b/1024).toFixed(1)+' KB';if(b<1073741824)return (b/1048576).toFixed(2)+' MB';return (b/1073741824).toFixed(2)+' GB';}
function fmtEta(s){if(!isFinite(s)||s<=0)return 'Finishing…';if(s<60)return Math.ceil(s)+'s left';return Math.floor(s/60)+'m '+Math.ceil(s%60)+'s left';}
function copyPortal(){navigator.clipboard?navigator.clipboard.writeText(location.href).then(()=>alert('Link copied!')):prompt('Copy link:',location.href);}
function shareUrl(rel,name){const full=location.origin+rel;if(navigator.share){navigator.share({title:name,url:full}).catch(()=>{});}else if(navigator.clipboard){navigator.clipboard.writeText(full).then(()=>alert('Download link copied!'));}}
let activeCat='all';
function setCat(c,btn){activeCat=c;document.querySelectorAll('.cat-btn').forEach(b=>{b.className='pill p-sh cat-btn';});if(btn)btn.className='pill p-view cat-btn';filterItems();}
function filterItems(){const q=(document.getElementById('q').value||'').toLowerCase();document.querySelectorAll('.item-row').forEach(el=>{const okName=el.dataset.name.includes(q);const okCat=(activeCat==='all'||el.dataset.cat===activeCat);el.style.display=(okName&&okCat)?'flex':'none';});}
function previewFile(url,kind,name,dlUrl,meta){
  const box=document.getElementById('prevBox');
  document.getElementById('prevTitle').innerHTML=name+(meta?'<div style="font-size:12px;color:#94A3B8;font-weight:500;margin-top:3px">'+meta+'</div>':'');
  document.getElementById('prevDl').href=dlUrl;
  if(kind==='img'){box.innerHTML='<img src="'+url+'" style="cursor:zoom-in" onclick="this.style.maxHeight=this.style.maxHeight==='none'?'78vh':'none'">';}
  else if(kind==='vid'){box.innerHTML='<video src="'+url+'" controls autoplay playsinline></video>';}
  else if(kind==='aud'){box.innerHTML='<div style="text-align:center;padding:24px;background:#111B2B;border-radius:16px"><div style="font-size:48px;margin-bottom:12px">🎵</div><audio src="'+url+'" controls autoplay style="width:300px"></audio></div>';}
  else if(kind==='pdf'){box.innerHTML='<iframe src="'+url+'" style="width:88vw;height:74vh;border:none;border-radius:12px;background:#fff"></iframe>';}
  else if(kind==='txt'){box.innerHTML='<pre id="txtPre" style="width:88vw;max-height:74vh;overflow:auto;background:#111B2B;color:#E2E8F0;padding:16px;border-radius:12px;font-size:12.5px;white-space:pre-wrap">Loading preview…</pre>';fetch(url).then(r=>r.text()).then(t=>{const p=document.getElementById('txtPre');if(p)p.textContent=t.slice(0,50000);});}
  else{window.open(url,'_blank');return;}
  document.getElementById('prevModal').style.display='flex';
}
function closePrev(){document.getElementById('prevBox').innerHTML='';document.getElementById('prevModal').style.display='none';}
const dz=document.getElementById('dropZone');
dz.addEventListener('dragover',e=>{e.preventDefault();dz.style.borderColor='#38BDF8';});
dz.addEventListener('dragleave',()=>{dz.style.borderColor='rgba(56,189,248,.45)';});
dz.addEventListener('drop',e=>{e.preventDefault();dz.style.borderColor='rgba(56,189,248,.45)';if(e.dataTransfer.files.length)uploadFiles(e.dataTransfer.files);});
async function uploadFiles(files){
  const box=document.getElementById('progBox');
  box.style.display='block';
  for(let i=0;i<files.length;i++){
    const f=files[i];
    await new Promise((res)=>{
      const xhr=new XMLHttpRequest();
      const t0=Date.now();
      document.getElementById('progName').textContent='Uploading ('+(i+1)+'/'+files.length+'): '+f.name;
      xhr.upload.onprogress=(ev)=>{
        if(!ev.lengthComputable)return;
        const pct=Math.round((ev.loaded/ev.total)*100);
        const dt=Math.max(0.1,(Date.now()-t0)/1000);
        const spd=ev.loaded/dt;
        const eta=(ev.total-ev.loaded)/Math.max(1,spd);
        document.getElementById('progPct').textContent=pct+'%';
        document.getElementById('progFill').style.width=pct+'%';
        document.getElementById('progSpeed').textContent=fmtBytes(spd)+'/s · '+fmtBytes(ev.loaded)+' / '+fmtBytes(ev.total);
        document.getElementById('progEta').textContent=fmtEta(eta);
      };
      xhr.onload=()=>res();
      xhr.onerror=()=>res();
      xhr.open('POST',location.pathname+'?pin='+PIN+'&action=upload');
      xhr.setRequestHeader('X-File-Name',encodeURIComponent(f.name));
      xhr.send(f);
    });
  }
  document.getElementById('progName').textContent='✅ All files sent to phone!';
  document.getElementById('progEta').textContent='Done';
  setTimeout(()=>location.reload(),900);
}
</script></body></html>""")
        return sb.toString()
    }

    private fun isImage(n: String) = n.substringAfterLast('.', "").lowercase(Locale.US) in setOf("jpg", "jpeg", "png", "webp", "gif", "bmp")
    private fun isVideo(n: String) = n.substringAfterLast('.', "").lowercase(Locale.US) in setOf("mp4", "mkv", "webm", "mov", "3gp", "m4v")
    private fun isAudio(n: String) = n.substringAfterLast('.', "").lowercase(Locale.US) in setOf("mp3", "m4a", "wav", "ogg", "aac", "flac")

    private fun fileEmoji(n: String): String = when (n.substringAfterLast('.', "").lowercase(Locale.US)) {
        "mp4", "mkv", "webm", "mov", "avi" -> "🎬"
        "mp3", "m4a", "wav", "ogg", "flac" -> "🎵"
        "pdf" -> "📕"
        "zip", "rar", "7z", "tar" -> "📦"
        "apk" -> "🤖"
        "doc", "docx", "txt", "md" -> "📄"
        else -> "📎"
    }

    private fun guessMime(n: String): String = when (n.substringAfterLast('.', "").lowercase(Locale.US)) {
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "mp4", "m4v" -> "video/mp4"
        "webm" -> "video/webm"
        "mkv" -> "video/x-matroska"
        "mp3" -> "audio/mpeg"
        "m4a" -> "audio/mp4"
        "wav" -> "audio/wav"
        "pdf" -> "application/pdf"
        "txt", "md", "log", "json", "xml" -> "text/plain; charset=utf-8"
        "html", "htm" -> "text/html; charset=utf-8"
        else -> "application/octet-stream"
    }

    private fun formatSize(b: Long): String = Media.formatBytes(b)
    private fun htmlEsc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")
    private fun encodePath(p: String) = p.split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }

    private fun sendHtml(out: OutputStream, code: Int, status: String, html: String) {
        val bytes = html.toByteArray(Charsets.UTF_8)
        val hdr = "HTTP/1.1 $status\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        out.write(hdr.toByteArray(Charsets.UTF_8))
        out.write(bytes)
        out.flush()
    }

    private fun sendJson(out: OutputStream, code: Int, json: String) {
        val bytes = json.toByteArray(Charsets.UTF_8)
        val status = if (code == 200) "200 OK" else "$code Error"
        val hdr = "HTTP/1.1 $status\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        out.write(hdr.toByteArray(Charsets.UTF_8))
        out.write(bytes)
        out.flush()
    }

    private fun readAsciiLine(inStream: InputStream): String? {
        val baos = ByteArrayOutputStream()
        var prev = -1
        while (true) {
            val b = inStream.read()
            if (b == -1) return if (baos.size() == 0) null else baos.toString("UTF-8")
            if (b == '\n'.code) {
                val arr = baos.toByteArray()
                val len = if (arr.isNotEmpty() && arr[arr.size - 1] == '\r'.code.toByte()) arr.size - 1 else arr.size
                return String(arr, 0, len, Charsets.UTF_8)
            }
            baos.write(b)
            prev = b
        }
    }

    private fun parseQuery(q: String): Map<String, String> {
        val map = HashMap<String, String>()
        if (q.isBlank()) return map
        for (pair in q.split('&')) {
            val eq = pair.indexOf('=')
            if (eq > 0) {
                val k = URLDecoder.decode(pair.substring(0, eq), "UTF-8")
                val v = URLDecoder.decode(pair.substring(eq + 1), "UTF-8")
                map[k] = v
            }
        }
        return map
    }

    private fun renderInstalledAppsPage(): String {
        val sb = StringBuilder()
        sb.append("""<!DOCTYPE html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>TeleCloud Apps — Wi-Fi Share</title>
<style>
body{margin:0;background:#0B111A;color:#F8FAFC;font-family:-apple-system,Segoe UI,Roboto,sans-serif}
.top{display:flex;align-items:center;gap:10px;padding:14px 18px;background:#101A28;position:sticky;top:0;z-index:10}
.btn2{background:#1B2A3E;color:#E2E8F0;border:none;border-radius:10px;padding:8px 14px;text-decoration:none;font-size:13px;font-weight:700}
.wrap{max-width:960px;margin:0 auto;padding:16px}
.search{width:100%;box-sizing:border-box;padding:11px 14px;border-radius:12px;border:none;background:#142030;color:#fff;font-size:14px;margin-bottom:14px}
.grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(260px,1fr));gap:10px}
.card{display:flex;align-items:center;gap:12px;background:#131E2E;border-radius:16px;padding:12px}
.name{font-weight:700;font-size:14px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.sub{font-size:11.5px;color:#94A3B8;margin-top:2px}
.dl{display:inline-block;margin-top:6px;background:#2AABEE;color:#fff;text-decoration:none;padding:5px 11px;border-radius:9px;font-size:12px;font-weight:700}
</style></head><body>
<div class="top">
  <a class="btn2" href="/?pin=$sessionPin">← Back to Files</a>
  <div style="font-weight:800;font-size:16px">📱 Installed Apps</div>
</div>
<div class="wrap">
  <input class="search" id="aq" placeholder="Search installed apps on phone…" oninput="filterApps()">
  <div class="grid" id="appGrid">
""")
        val ctx = appContext
        val pm = ctx?.packageManager
        val list = try { pm?.getInstalledApplications(0) ?: emptyList() } catch (_: Exception) { emptyList() }
        val userApps = list.filter { ((it.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) == 0 || (it.flags and android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0 || pm?.getLaunchIntentForPackage(it.packageName) != null) }
            .sortedBy { try { pm?.getApplicationLabel(it).toString().lowercase(Locale.US) } catch (_: Exception) { it.packageName } }
        for (ai in userApps) {
            val src = ai.sourceDir ?: continue
            val f = File(src)
            if (!f.exists()) continue
            val name = try { pm?.getApplicationLabel(ai).toString() ?: ai.packageName } catch (_: Exception) { ai.packageName }
            val ver = try { pm?.getPackageInfo(ai.packageName, 0)?.versionName ?: "" } catch (_: Exception) { "" }
            val sz = formatSize(f.length())
            val dl = "/apk/${URLEncoder.encode(ai.packageName, "UTF-8")}?pin=$sessionPin"
            sb.append("""<div class="card app-item" data-name="${htmlEsc(name.lowercase(Locale.US))} ${htmlEsc(ai.packageName.lowercase(Locale.US))}"><div style="font-size:28px">📦</div><div style="min-width:0;flex:1"><div class="name">${htmlEsc(name)}</div><div class="sub">v${htmlEsc(ver)} · $sz</div><a class="dl" href="$dl" download="${htmlEsc(name)}.apk">⬇ Download APK</a></div></div>""")
        }
        sb.append("""</div></div>
<script>
function filterApps(){var q=document.getElementById('aq').value.toLowerCase();document.querySelectorAll('.app-item').forEach(function(el){el.style.display=el.dataset.name.indexOf(q)>=0?'flex':'none';});}
</script></body></html>""")
        return sb.toString()
    }

    // ------------------------------------------------------------------
    // Browser /cloud Portal (Telegram Channels + Nested Subfolders) v35.7
    // ------------------------------------------------------------------
    private fun renderCloudPortalPage(rawPath: String, subFilter: String): String {
        val ctx = appContext
        val sb = StringBuilder()
        sb.append("<!doctype html><html><head><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'>")
        sb.append("<title>TeleCloud • Cloud Portal</title><style>")
        sb.append("body{margin:0;background:#080E16;color:#F8FAFC;font-family:-apple-system,Segoe UI,Roboto,sans-serif;}")
        sb.append(".top{display:flex;align-items:center;gap:10px;padding:14px 18px;background:#0E1726;border-bottom:1px solid rgba(255,255,255,.08);}")
        sb.append(".btn{background:#1E293B;color:#fff;text-decoration:none;padding:8px 14px;border-radius:10px;font-size:13px;font-weight:600;}")
        sb.append(".wrap{max-width:960px;margin:18px auto;padding:0 16px;}")
        sb.append(".row{display:flex;align-items:center;justify-content:space-between;padding:12px 14px;background:#111B2B;border-radius:12px;margin-bottom:8px;text-decoration:none;color:#fff;}")
        sb.append(".sub{color:#94A3B8;font-size:12px;}")
        sb.append("</style></head><body><div class='top'><a class='btn' href='/?pin=$sessionPin'>⬅️ Local</a>")
        sb.append("<a class='btn' href='/cloud?pin=$sessionPin'>☁️ All Cloud Folders</a>")
        sb.append("<span class='sub' style='margin-left:auto'>WebDAV: /webdav/$sessionPin/</span></div><div class='wrap'>")

        if (ctx == null) {
            sb.append("<p>Context unavailable.</p></div></body></html>")
            return sb.toString()
        }

        if (rawPath == "/cloud") {
            sb.append("<h2>☁️ Telegram Cloud Folders</h2>")
            sb.append("<a class='row' href='/cloud/0?pin=$sessionPin'><div><b>☁️ Saved Messages</b><div class='sub'>Default Telegram Cloud</div></div><span>Open →</span></a>")
            for (f in Prefs.folders(ctx)) {
                sb.append("<a class='row' href='/cloud/${f.chatId}?pin=$sessionPin'><div><b>${f.emoji.ifBlank { "📁" }} ${escapeHtml(f.title)}</b><div class='sub'>Private Cloud Channel</div></div><span>Open →</span></a>")
            }
        } else {
            val cid = rawPath.removePrefix("/cloud/").trim('/').toLongOrNull() ?: 0L
            val entries = CloudIndexCache.loadChannelEntries(ctx, cid)
            val normSub = CloudSubfolderHelper.normalizePath(subFilter)
            val allSubs = entries.mapNotNull { it.subPath.ifBlank { null } }.distinct().sorted()
            val childSubs = CloudSubfolderHelper.directChildren(allSubs, normSub.ifBlank { null })
            sb.append("<h2>📂 Cloud Folder ${if (normSub.isNotBlank()) "/$normSub" else ""}</h2>")
            if (normSub.isNotBlank()) {
                val parent = CloudSubfolderHelper.parentPath(normSub).orEmpty()
                sb.append("<a class='row' href='/cloud/$cid?pin=$sessionPin&sub=${URLEncoder.encode(parent, "UTF-8")}'><b>⬆️ Back</b></a>")
            }
            for (cs in childSubs) {
                sb.append("<a class='row' href='/cloud/$cid?pin=$sessionPin&sub=${URLEncoder.encode(cs, "UTF-8")}'><div><b>📁 ${escapeHtml(CloudSubfolderHelper.leafName(cs))}</b><div class='sub'>Subfolder</div></div><span>Open →</span></a>")
            }
            val visible = entries.filter { e ->
                if (normSub.isBlank()) true
                else e.subPath.equals(normSub, true) || e.subPath.lowercase().startsWith("${normSub.lowercase()}/")
            }
            if (visible.isEmpty()) {
                sb.append("<p class='sub'>Open this folder once in TeleCloud on your phone to sync its offline index for browser streaming.</p>")
            }
            for (e in visible.take(250)) {
                val url = "/cloud-file/$cid/${e.messageId}?pin=$sessionPin"
                sb.append("<div class='row'><div><b>📄 ${escapeHtml(e.fileName)}</b><div class='sub'>${Media.formatBytes(e.sizeBytes)} ${if (e.subPath.isNotBlank()) "• /${escapeHtml(e.subPath)}" else ""}</div></div>")
                sb.append("<div style='display:flex;gap:8px'><a class='btn' href='$url' target='_blank'>👁️ View</a><a class='btn' href='$url&dl=1'>⬇️ Save</a></div></div>")
            }
        }
        sb.append("</div></body></html>")
        return sb.toString()
    }

    private fun escapeHtml(s: String): String =
        try { android.text.TextUtils.htmlEncode(s) } catch (_: Exception) { s.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;") }

    /** Resolve a WebDAV relative path inside rootDir, blocking path traversal. */
    private fun resolveSafe(rel: String): File? = try {
        val base = rootDir.canonicalFile
        val f = File(base, rel.trimStart('/')).canonicalFile
        if (f.path == base.path || f.path.startsWith(base.path + File.separator)) f else null
    } catch (_: Exception) { null }

    private fun serveCloudFile(spec: String, headers: Map<String, String>, out: OutputStream, forceDownload: Boolean) {
        val parts = spec.trim('/').split('/')
        val rawCid = parts.getOrNull(0)?.toLongOrNull() ?: 0L
        val mid = parts.getOrNull(1)?.toLongOrNull()
        if (mid == null) {
            sendHtml(out, 404, "404 Not Found", "<h3>Invalid file reference</h3>")
            return
        }
        val cid = if (rawCid == 0L) Td.savedChatId() else rawCid
        val msg = Td.cast<org.drinkless.tdlib.TdApi.Message>(
            Td.sendSync(org.drinkless.tdlib.TdApi.GetMessage(cid, mid), 15)
        )
        val item = msg?.let { Media.Item.fromMessage(it) }
        val mf = item?.mainFile()
        val dl = if (mf != null) Td.downloadFileBlocking(cid, mid, mf.id, 180) else null
        val path = dl?.local?.path
        val f = if (!path.isNullOrEmpty()) File(path) else null
        if (f != null && f.exists()) {
            serveFile(out, f, headers, forceDownload)
        } else {
            sendHtml(out, 404, "404 Not Found", "<h3>Could not fetch file from Telegram</h3>")
        }
    }

    // ------------------------------------------------------------------
    // RFC 4918 Lightweight Local WebDAV Server (/webdav/{pin}/...) v35.7
    // ------------------------------------------------------------------
    private fun handleWebDav(
        method: String,
        subPath: String,
        headers: Map<String, String>,
        rawIn: InputStream,
        out: OutputStream
    ) {
        val decoded = URLDecoder.decode(subPath.ifBlank { "/" }, "UTF-8").trimStart('/')
        val target = resolveSafe(decoded)
        when (method.uppercase(Locale.US)) {
            "OPTIONS" -> {
                val resp = "HTTP/1.1 200 OK\r\nDAV: 1, 2\r\nAllow: OPTIONS, PROPFIND, GET, HEAD, MKCOL, DELETE\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                out.write(resp.toByteArray(Charsets.US_ASCII))
                out.flush()
            }
            "PROPFIND" -> {
                if (target == null || !target.exists()) {
                    sendHtml(out, 404, "404 Not Found", "Not found")
                    return
                }
                val depth = headers["depth"] ?: "1"
                val xml = StringBuilder("<?xml version=\"1.0\" encoding=\"utf-8\"?><D:multistatus xmlns:D=\"DAV:\">")
                fun appendEntry(f: File, href: String) {
                    xml.append("<D:response><D:href>").append(href).append("</D:href><D:propstat><D:prop>")
                    if (f.isDirectory) xml.append("<D:resourcetype><D:collection/></D:resourcetype>")
                    else xml.append("<D:resourcetype/><D:getcontentlength>").append(f.length()).append("</D:getcontentlength>")
                    xml.append("<D:displayname>").append(escapeHtml(f.name)).append("</D:displayname>")
                    xml.append("</D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>")
                }
                val baseHref = "/webdav/$sessionPin/${decoded.trimEnd('/')}" + if (target.isDirectory && decoded.isNotEmpty()) "/" else ""
                appendEntry(target, baseHref)
                if (target.isDirectory && depth != "0") {
                    target.listFiles()?.filter { !it.name.startsWith(".") }?.take(300)?.forEach { child ->
                        val childHref = baseHref.trimEnd('/') + "/" + URLEncoder.encode(child.name, "UTF-8").replace("+", "%20") + if (child.isDirectory) "/" else ""
                        appendEntry(child, childHref)
                    }
                }
                xml.append("</D:multistatus>")
                val bytes = xml.toString().toByteArray(Charsets.UTF_8)
                val hdr = "HTTP/1.1 207 Multi-Status\r\nContent-Type: application/xml; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                out.write(hdr.toByteArray(Charsets.US_ASCII))
                out.write(bytes)
                out.flush()
            }
            "GET", "HEAD" -> {
                if (target != null && target.exists() && target.isFile) {
                    serveFile(out, target, headers, false)
                } else {
                    sendHtml(out, 404, "404 Not Found", "Not found")
                }
            }
            "MKCOL" -> {
                val ok = target != null && target.mkdirs()
                val code = if (ok) "201 Created" else "405 Method Not Allowed"
                out.write("HTTP/1.1 $code\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
                out.flush()
            }
            "DELETE" -> {
                val ok = target != null && target.exists() && target.deleteRecursively()
                val code = if (ok) "204 No Content" else "404 Not Found"
                out.write("HTTP/1.1 $code\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
                out.flush()
            }
            else -> {
                out.write("HTTP/1.1 405 Method Not Allowed\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
                out.flush()
            }
        }
    }

    // ------------------------------------------------------------------
    // LocalSend-style Direct Phone-to-Phone Receiver: POST /p2p-receive
    // ------------------------------------------------------------------
    private fun handleP2pReceive(
        rawIn: InputStream,
        out: OutputStream,
        headers: Map<String, String>,
        rawName: String
    ) {
        val total = headers["content-length"]?.toLongOrNull() ?: 0L
        val decodedName = try { URLDecoder.decode(rawName, "UTF-8") } catch (_: Exception) { rawName }
        val safeName = decodedName.ifBlank { "received_${System.currentTimeMillis()}.bin" }
            .replace(Regex("[/\\\\:*?\"<>|]"), "_")
        val destDir = resolveReceiveDir()
        var dst = File(destDir, safeName)
        if (dst.exists()) {
            val base = safeName.substringBeforeLast('.', safeName)
            val ext = if (safeName.contains('.')) ".${safeName.substringAfterLast('.')}" else ""
            dst = File(destDir, "${base}_${System.currentTimeMillis() % 10000}$ext")
        }
        val startMs = System.currentTimeMillis()
        var received = 0L
        var lastEmit = 0L
        try {
            val buf = ByteArray(128 * 1024)
            java.io.BufferedOutputStream(java.io.FileOutputStream(dst), 128 * 1024).use { bos ->
                var remaining = if (total > 0L) total else Long.MAX_VALUE
                while (remaining > 0L) {
                    val toRead = minOf(buf.size.toLong(), remaining).toInt()
                    val n = rawIn.read(buf, 0, toRead)
                    if (n <= 0) break
                    bos.write(buf, 0, n)
                    received += n
                    if (total > 0L) remaining -= n
                    val now = System.currentTimeMillis()
                    if (now - lastEmit >= 180L || (total > 0L && received >= total)) {
                        lastEmit = now
                        val sec = ((now - startMs).coerceAtLeast(1L)) / 1000.0
                        val bps = (received / sec).toLong().coerceAtLeast(1L)
                        val eta = if (total > received) ((total - received) / bps) else 0L
                        val st = TransferState(true, "RECEIVING", dst.name, received, total.coerceAtLeast(received), bps, eta)
                        currentTransfer = st
                        try { onTransferUpdate?.invoke(st) } catch (_: Exception) {}
                    }
                }
                bos.flush()
            }
            val doneSt = TransferState(active = false)
            currentTransfer = doneSt
            try { onTransferUpdate?.invoke(doneSt) } catch (_: Exception) {}
            try { onFileReceived?.invoke(dst) } catch (_: Exception) {}
            sendJson(out, 200, """{"ok":true,"name":"${dst.name}","bytes":$received}""")
        } catch (e: Exception) {
            runCatching { dst.delete() }
            val doneSt = TransferState(active = false)
            currentTransfer = doneSt
            try { onTransferUpdate?.invoke(doneSt) } catch (_: Exception) {}
            sendJson(out, 500, """{"ok":false,"error":"${e.message}"}""")
        }
    }
}
