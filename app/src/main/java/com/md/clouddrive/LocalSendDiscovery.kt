package com.md.clouddrive

import android.content.Context
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * LocalSend-Style LAN Peer Discovery & Direct Phone-to-Phone Transfer Engine (v35.9):
 * - Holds WifiManager.MulticastLock + WifiLock so Android never drops UDP discovery or sleeps mid-transfer
 * - Broadcasts & listens on UDP 45331 (255.255.255.255 + /24 subnet broadcast for Mobile Hotspots)
 * - Fast parallel HTTP /24 Subnet Scan fallback when routers block UDP
 * - /p2p-offer Accept/Decline handshake + /p2p-receive streaming push
 * - Pull-from-Sender (/p2p-shared-list -> /shared/{idx}) for Receive-initiated transfers
 */
object LocalSendDiscovery {

    private const val UDP_PORT = 45331

    data class Peer(
        val name: String,
        val ip: String,
        val port: Int,
        val pin: String,
        val lastSeenMs: Long = System.currentTimeMillis()
    )

    private val running = AtomicBoolean(false)
    private val peers = ConcurrentHashMap<String, Peer>()
    @Volatile private var rxSocket: DatagramSocket? = null
    @Volatile private var multicastLock: WifiManager.MulticastLock? = null
    @Volatile private var wifiLock: WifiManager.WifiLock? = null
    @Volatile var onPeersUpdated: ((List<Peer>) -> Unit)? = null

    fun deviceDisplayName(): String {
        val m = Build.MODEL?.trim().orEmpty()
        val man = Build.MANUFACTURER?.trim().orEmpty()
        return if (m.startsWith(man, true)) m.ifBlank { "Android Phone" }
        else "$man $m".trim().ifBlank { "Android Phone" }
    }

    fun currentPeers(): List<Peer> {
        val cutoff = System.currentTimeMillis() - 15_000L
        peers.entries.removeIf { it.value.lastSeenMs < cutoff }
        return peers.values.sortedBy { it.name.lowercase() }
    }

    fun start(ctx: Context? = null) {
        if (ctx != null) acquireLocks(ctx.applicationContext)
        if (!running.compareAndSet(false, true)) return
        peers.clear()

        // Receiver thread
        Thread {
            var sock: DatagramSocket? = null
            try {
                sock = DatagramSocket(null).apply {
                    reuseAddress = true
                    bind(InetSocketAddress(UDP_PORT))
                    broadcast = true
                    soTimeout = 2000
                }
                rxSocket = sock
                val buf = ByteArray(1024)
                while (running.get()) {
                    try {
                        val pkt = DatagramPacket(buf, buf.size)
                        sock.receive(pkt)
                        val msg = String(pkt.data, 0, pkt.length, Charsets.UTF_8)
                        val j = JSONObject(msg)
                        if (j.optString("app") != "TeleCloud") continue
                        val ip = pkt.address?.hostAddress ?: j.optString("ip")
                        val myIp = WifiShareServer.localIpAddress()
                        if (ip.isBlank() || ip == myIp || ip == "127.0.0.1") continue
                        val port = j.optInt("port", 0)
                        val pin = j.optString("pin")
                        val name = j.optString("name", "TeleCloud Device")
                        if (port > 0 && pin.isNotBlank()) {
                            peers["$ip:$port"] = Peer(name, ip, port, pin, System.currentTimeMillis())
                            notifyPeers()
                        }
                    } catch (_: Exception) {
                        val before = peers.size
                        val list = currentPeers()
                        if (list.size != before) notifyPeers()
                    }
                }
            } catch (_: Exception) {
            } finally {
                try { sock?.close() } catch (_: Exception) {}
                rxSocket = null
            }
        }.start()

        // Announcer thread
        Thread {
            while (running.get()) {
                try {
                    if (WifiShareServer.isRunning()) {
                        val myIp = WifiShareServer.localIpAddress()
                        if (myIp != "127.0.0.1") {
                            val payload = JSONObject().apply {
                                put("app", "TeleCloud")
                                put("name", deviceDisplayName())
                                put("ip", myIp)
                                put("port", WifiShareServer.port)
                                put("pin", WifiShareServer.sessionPin)
                            }.toString().toByteArray(Charsets.UTF_8)
                            DatagramSocket().use { ds ->
                                ds.broadcast = true
                                val bcast = InetAddress.getByName("255.255.255.255")
                                ds.send(DatagramPacket(payload, payload.size, bcast, UDP_PORT))
                                val parts = myIp.split('.')
                                if (parts.size == 4) {
                                    val sub = InetAddress.getByName("${parts[0]}.${parts[1]}.${parts[2]}.255")
                                    ds.send(DatagramPacket(payload, payload.size, sub, UDP_PORT))
                                }
                            }
                        }
                    }
                } catch (_: Exception) {}
                try { Thread.sleep(2000L) } catch (_: InterruptedException) { break }
            }
        }.start()
    }

    fun stop() {
        running.set(false)
        try { rxSocket?.close() } catch (_: Exception) {}
        rxSocket = null
        releaseLocks()
    }

    @Suppress("DEPRECATION")
    private fun acquireLocks(appCtx: Context) {
        try {
            val wm = appCtx.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
            if (multicastLock == null) {
                multicastLock = wm.createMulticastLock("telecloud_lan_mc").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
            if (wifiLock == null) {
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm.createWifiLock(mode, "telecloud_lan_wl").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
        } catch (_: Exception) {}
    }

    private fun releaseLocks() {
        try { multicastLock?.let { if (it.isHeld) it.release() } } catch (_: Exception) {}
        try { wifiLock?.let { if (it.isHeld) it.release() } } catch (_: Exception) {}
        multicastLock = null
        wifiLock = null
    }

    private fun notifyPeers() {
        val list = currentPeers()
        try { onPeersUpdated?.invoke(list) } catch (_: Exception) {}
    }

    /** Fast parallel HTTP /24 subnet scan fallback when routers block UDP broadcast. */
    fun scanSubnetHttp(onDone: (Int) -> Unit) {
        Thread {
            val myIp = WifiShareServer.localIpAddress()
            val parts = myIp.split('.')
            if (parts.size != 4) {
                onDone(0)
                return@Thread
            }
            val prefix = "${parts[0]}.${parts[1]}.${parts[2]}."
            val port = WifiShareServer.port.takeIf { it > 0 } ?: 8888
            val pool = Executors.newFixedThreadPool(24)
            var found = 0
            for (host in 1..254) {
                val ip = "$prefix$host"
                if (ip == myIp) continue
                pool.execute {
                    try {
                        val conn = (URL("http://$ip:$port/p2p-ping").openConnection() as HttpURLConnection).apply {
                            requestMethod = "GET"
                            connectTimeout = 280
                            readTimeout = 350
                        }
                        if (conn.responseCode == 200) {
                            val body = conn.inputStream.bufferedReader().use { it.readText() }
                            val j = JSONObject(body)
                            if (j.optString("app") == "TeleCloud") {
                                val nm = j.optString("name", "TeleCloud ($ip)")
                                val pin = j.optString("pin")
                                if (pin.isNotBlank()) {
                                    peers["$ip:$port"] = Peer(nm, ip, port, pin, System.currentTimeMillis())
                                    found++
                                    notifyPeers()
                                }
                            }
                        }
                        conn.disconnect()
                    } catch (_: Exception) {}
                }
            }
            pool.shutdown()
            try { pool.awaitTermination(3, TimeUnit.SECONDS) } catch (_: Exception) {}
            notifyPeers()
            onDone(found)
        }.start()
    }

    /** Parses a pasted TeleCloud Wi-Fi URL like `http://192.168.1.5:8888/?pin=4829` into a Peer. */
    fun parseManualPeer(rawInput: String): Peer? {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return null
        return try {
            val normalized = if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) trimmed
            else "http://$trimmed"
            val u = Uri.parse(normalized)
            val host = u.host ?: return null
            val port = if (u.port > 0) u.port else 8888
            val pin = u.getQueryParameter("pin").orEmpty()
            Peer("Device ($host)", host, port, pin)
        } catch (_: Exception) { null }
    }

    /**
     * LocalSend-style Send with /p2p-offer Accept/Decline handshake -> /p2p-receive streaming push.
     */
    fun sendFilesToPeer(
        peer: Peer,
        files: List<File>,
        onProgress: (WifiShareServer.TransferState) -> Unit,
        onComplete: (sentCount: Int, failedCount: Int, errorMsg: String?) -> Unit
    ) {
        Thread {
            val valid = files.filter { it.exists() && it.isFile }
            if (valid.isEmpty()) {
                onComplete(0, 0, "No readable files")
                return@Thread
            }
            // Step 1: Send /p2p-offer so receiver can Accept/Decline if Quick Save is OFF
            try {
                val totalSz = valid.sumOf { it.length() }
                val firstName = if (valid.size == 1) valid[0].name else "${valid[0].name} +${valid.size - 1} more"
                val offerUrl = "http://${peer.ip}:${peer.port}/p2p-offer?pin=${enc(peer.pin)}" +
                    "&sender=${enc(deviceDisplayName())}&count=${valid.size}&size=$totalSz&name=${enc(firstName)}"
                val offerConn = (URL(offerUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 8_000
                    readTimeout = 48_000 // waits for receiver user to tap Accept/Decline
                }
                val offerCode = offerConn.responseCode
                offerConn.disconnect()
                if (offerCode == 403 || offerCode == 406) {
                    onComplete(0, valid.size, if (offerCode == 406) "Declined by ${peer.name}" else "Invalid PIN")
                    return@Thread
                }
            } catch (_: Exception) {
                // Older TeleCloud receiver without /p2p-offer -> proceed directly to /p2p-receive
            }

            var sent = 0
            var failed = 0
            var lastErr: String? = null
            for (f in valid) {
                val total = f.length()
                val startMs = System.currentTimeMillis()
                try {
                    val urlStr = "http://${peer.ip}:${peer.port}/p2p-receive?pin=${enc(peer.pin)}&name=${enc(f.name)}"
                    val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        connectTimeout = 10_000
                        readTimeout = 60_000
                        doOutput = true
                        setFixedLengthStreamingMode(total)
                        setRequestProperty("Content-Type", "application/octet-stream")
                    }
                    val buf = ByteArray(128 * 1024)
                    var written = 0L
                    var lastEmit = 0L
                    BufferedInputStream(FileInputStream(f), 128 * 1024).use { bis ->
                        conn.outputStream.use { os ->
                            var n: Int
                            while (bis.read(buf).also { n = it } > 0) {
                                os.write(buf, 0, n)
                                written += n
                                val now = System.currentTimeMillis()
                                if (now - lastEmit >= 180L || written == total) {
                                    lastEmit = now
                                    val elapsedSec = ((now - startMs).coerceAtLeast(1L)) / 1000.0
                                    val bps = (written / elapsedSec).toLong().coerceAtLeast(1L)
                                    val eta = if (total > written) ((total - written) / bps) else 0L
                                    onProgress(
                                        WifiShareServer.TransferState(
                                            active = true,
                                            direction = "SENDING",
                                            fileName = "${f.name} → ${peer.name}",
                                            transferredBytes = written,
                                            totalBytes = total,
                                            bytesPerSec = bps,
                                            etaSeconds = eta
                                        )
                                    )
                                }
                            }
                            os.flush()
                        }
                    }
                    val code = conn.responseCode
                    conn.disconnect()
                    if (code in 200..299) sent++
                    else {
                        failed++
                        lastErr = "HTTP $code (check PIN)"
                    }
                } catch (e: Exception) {
                    failed++
                    lastErr = e.message ?: "Connection failed"
                }
            }
            onProgress(WifiShareServer.TransferState(active = false))
            onComplete(sent, failed, lastErr)
        }.start()
    }

    /** Receive-initiated Pull: downloads all staged files from a Sender phone's portal link into Download/TeleCloud_WiFi. */
    fun pullStagedFilesFromSender(
        peer: Peer,
        destDir: File,
        onProgress: (WifiShareServer.TransferState) -> Unit,
        onComplete: (receivedCount: Int, errorMsg: String?) -> Unit
    ) {
        Thread {
            try {
                val listUrl = "http://${peer.ip}:${peer.port}/p2p-shared-list?pin=${enc(peer.pin)}"
                val c = (URL(listUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 8_000
                    readTimeout = 15_000
                }
                if (c.responseCode != 200) {
                    val code = c.responseCode
                    c.disconnect()
                    onComplete(0, "Sender returned HTTP $code")
                    return@Thread
                }
                val body = c.inputStream.bufferedReader().use { it.readText() }
                c.disconnect()
                val arr = JSONArray(body)
                if (arr.length() == 0) {
                    onComplete(0, "Sender has no staged files in Send tab")
                    return@Thread
                }
                destDir.mkdirs()
                var ok = 0
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val idx = o.optInt("idx", i)
                    val name = o.optString("name", "file_$idx").replace(Regex("[/\\\\:*?\"<>|]"), "_")
                    val total = o.optLong("size", 0L)
                    val dlUrl = "http://${peer.ip}:${peer.port}/shared/$idx?pin=${enc(peer.pin)}&mode=dl"
                    val dl = (URL(dlUrl).openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = 10_000
                        readTimeout = 60_000
                    }
                    if (dl.responseCode in 200..299) {
                        val dst = File(destDir, name)
                        val startMs = System.currentTimeMillis()
                        val buf = ByteArray(128 * 1024)
                        var read = 0L
                        var lastEmit = 0L
                        dl.inputStream.use { inp ->
                            BufferedOutputStream(FileOutputStream(dst), 128 * 1024).use { bos ->
                                var n: Int
                                while (inp.read(buf).also { n = it } > 0) {
                                    bos.write(buf, 0, n)
                                    read += n
                                    val now = System.currentTimeMillis()
                                    if (now - lastEmit >= 180L) {
                                        lastEmit = now
                                        val sec = ((now - startMs).coerceAtLeast(1L)) / 1000.0
                                        val bps = (read / sec).toLong().coerceAtLeast(1L)
                                        val eta = if (total > read) ((total - read) / bps) else 0L
                                        onProgress(WifiShareServer.TransferState(true, "RECEIVING", name, read, total.coerceAtLeast(read), bps, eta))
                                    }
                                }
                                bos.flush()
                            }
                        }
                        ok++
                    }
                    dl.disconnect()
                }
                onProgress(WifiShareServer.TransferState(active = false))
                onComplete(ok, null)
            } catch (e: Exception) {
                onProgress(WifiShareServer.TransferState(active = false))
                onComplete(0, e.message ?: "Pull failed")
            }
        }.start()
    }

    private fun enc(v: String): String = URLEncoder.encode(v, "UTF-8")
}
