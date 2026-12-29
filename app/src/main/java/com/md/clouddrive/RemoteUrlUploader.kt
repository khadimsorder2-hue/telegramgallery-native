package com.md.clouddrive

import android.app.Activity
import android.graphics.Color
import android.os.StatFs
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.bottomsheet.BottomSheetDialog
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Remote Direct URL-to-Cloud Uploader (v31.0) — inspired by Telegram-Drive.
 * - Pure java.net.HttpURLConnection (zero new Gradle dependencies)
 * - Follows HTTP <-> HTTPS redirects manually (up to 5 hops)
 * - Extracts filename from Content-Disposition or URL path
 * - Checks free cache space + Telegram 2 GB limit
 * - Streams to cacheDir/url_staging/ with live progress & cancel, then hands straight to CloudFolderPicker -> UploadQueue
 */
object RemoteUrlUploader {

    private const val MAX_TELEGRAM_BYTES = 1_990_000_000L

    fun showDialog(activity: Activity) {
        PremiumSheet.showInput(
            activity,
            "Remote URL → Cloud",
            "Paste a direct file URL (PDF, MP4, ZIP, APK, JPG). Downloads to temp cache & uploads to your chosen Cloud folder.",
            "https://example.com/file.pdf",
            "",
            "Fetch & Upload"
        ) { raw ->
            val urlStr = raw.trim()
            if (!urlStr.startsWith("http://", ignoreCase = true) && !urlStr.startsWith("https://", ignoreCase = true)) {
                PremiumToast.make(activity, "Enter a valid http:// or https:// URL", Toast.LENGTH_SHORT).show()
                return@showInput
            }
            startDownloadAndPickFolder(activity, urlStr)
        }
    }

    private fun startDownloadAndPickFolder(activity: Activity, urlStr: String) {
        val cancelled = AtomicBoolean(false)
        val dp = activity.resources.displayMetrics.density

        val dialog = BottomSheetDialog(activity)
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * dp).toInt(), (18 * dp).toInt(), (20 * dp).toInt(), (22 * dp).toInt())
            setBackgroundColor(Color.parseColor("#0E1621"))
        }
        val titleTv = TextView(activity).apply {
            text = "Fetching Remote File..."
            textSize = 16f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(Color.parseColor("#F4F7FB"))
        }
        val statusTv = TextView(activity).apply {
            text = urlStr
            textSize = 12f
            maxLines = 2
            setTextColor(Color.parseColor("#8B9CB0"))
            setPadding(0, (6 * dp).toInt(), 0, (12 * dp).toInt())
        }
        val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            max = 100
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (10 * dp).toInt()
            )
        }
        val cancelTv = TextView(activity).apply {
            text = activity.getString(R.string.cancel)
            textSize = 13f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(Color.parseColor("#EF4444"))
            gravity = Gravity.END
            setPadding((12 * dp).toInt(), (14 * dp).toInt(), (4 * dp).toInt(), (4 * dp).toInt())
            setOnClickListener {
                cancelled.set(true)
                dialog.dismiss()
            }
        }
        root.addView(titleTv)
        root.addView(statusTv)
        root.addView(bar)
        root.addView(cancelTv)
        ThemeHelper.applyLightToDialog(activity, root)
        dialog.setContentView(root)
        dialog.setCancelable(false)
        dialog.show()

        Thread {
            var stagedFile: File? = null
            try {
                val conn = openWithRedirects(urlStr)
                val code = conn.responseCode
                if (code !in 200..299) {
                    throw IllegalStateException("HTTP $code")
                }
                val contentLen = conn.contentLengthLong
                if (contentLen > MAX_TELEGRAM_BYTES) {
                    throw IllegalStateException("File exceeds 2 GB Telegram limit")
                }

                val stagingDir = File(activity.cacheDir, "url_staging").apply { mkdirs() }
                // Clean old staging files > 2 hours old
                stagingDir.listFiles()?.forEach {
                    if (System.currentTimeMillis() - it.lastModified() > 2 * 3600_000L) it.delete()
                }
                val stat = StatFs(stagingDir.absolutePath)
                if (contentLen > 0 && stat.availableBytes < contentLen + 32L * 1024L * 1024L) {
                    throw IllegalStateException("Not enough free cache storage")
                }

                val fileName = resolveFileName(conn, urlStr)
                stagedFile = File(stagingDir, fileName)
                if (stagedFile.exists()) {
                    stagedFile = File(stagingDir, "${System.currentTimeMillis()}_$fileName")
                }

                activity.runOnUiThread {
                    titleTv.text = "Downloading $fileName"
                    bar.isIndeterminate = contentLen <= 0L
                }

                val buf = ByteArray(64 * 1024)
                var totalRead = 0L
                var lastUi = 0L
                conn.inputStream.use { input ->
                    FileOutputStream(stagedFile).use { out ->
                        while (true) {
                            if (cancelled.get()) throw InterruptedException("Cancelled")
                            val r = input.read(buf)
                            if (r <= 0) break
                            out.write(buf, 0, r)
                            totalRead += r
                            if (totalRead > MAX_TELEGRAM_BYTES) {
                                throw IllegalStateException("Stream exceeded 2 GB limit")
                            }
                            val now = System.currentTimeMillis()
                            if (now - lastUi > 160L) {
                                lastUi = now
                                val readSnap = totalRead
                                activity.runOnUiThread {
                                    if (contentLen > 0) {
                                        val pct = ((readSnap * 100L) / contentLen).toInt().coerceIn(0, 100)
                                        bar.progress = pct
                                        statusTv.text = "${Media.formatBytes(readSnap)} / ${Media.formatBytes(contentLen)} ($pct%)"
                                    } else {
                                        statusTv.text = "Downloaded ${Media.formatBytes(readSnap)}..."
                                    }
                                }
                            }
                        }
                    }
                }
                conn.disconnect()

                val finalFile = stagedFile
                activity.runOnUiThread {
                    if (dialog.isShowing) dialog.dismiss()
                    if (!activity.isFinishing && finalFile != null && finalFile.exists()) {
                        UiPolish.hapticConfirm(activity.window.decorView)
                        CloudFolderPicker.show(activity, listOf(finalFile)) { folderName, _ ->
                            PremiumToast.make(
                                activity,
                                "Uploading ${finalFile.name} → $folderName",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
            } catch (e: Exception) {
                try { stagedFile?.delete() } catch (_: Exception) {}
                activity.runOnUiThread {
                    if (dialog.isShowing) dialog.dismiss()
                    if (!cancelled.get()) {
                        UiPolish.hapticReject(activity.window.decorView)
                        PremiumToast.make(activity, "Fetch failed: ${e.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }.start()
    }

    private fun openWithRedirects(initialUrl: String): HttpURLConnection {
        var current = initialUrl
        repeat(6) {
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty("User-Agent", "Mozilla/5.0 (Android; TeleCloud)")
            }
            val code = conn.responseCode
            if (code in listOf(301, 302, 303, 307, 308)) {
                val loc = conn.getHeaderField("Location") ?: return conn
                conn.disconnect()
                current = URL(URL(current), loc).toString()
            } else {
                return conn
            }
        }
        throw IllegalStateException("Too many redirects")
    }

    private fun resolveFileName(conn: HttpURLConnection, urlStr: String): String {
        val cd = conn.getHeaderField("Content-Disposition")
        if (!cd.isNullOrBlank()) {
            val m = Regex("filename\\*?=(?:UTF-8''|\"?)([^\";\\r\\n]+)\"?", RegexOption.IGNORE_CASE).find(cd)
            val raw = m?.groupValues?.getOrNull(1)?.trim()
            if (!raw.isNullOrBlank()) {
                return sanitizeName(try { URLDecoder.decode(raw, "UTF-8") } catch (_: Exception) { raw })
            }
        }
        val path = try { URL(urlStr).path } catch (_: Exception) { "" }
        val seg = path.substringAfterLast('/').substringBefore('?').trim()
        if (seg.isNotBlank() && seg.contains('.')) {
            return sanitizeName(try { URLDecoder.decode(seg, "UTF-8") } catch (_: Exception) { seg })
        }
        val ct = conn.contentType?.substringBefore(';')?.trim()?.lowercase() ?: ""
        val ext = when {
            ct.contains("pdf") -> "pdf"
            ct.contains("mp4") -> "mp4"
            ct.contains("jpeg") || ct.contains("jpg") -> "jpg"
            ct.contains("png") -> "png"
            ct.contains("zip") -> "zip"
            ct.contains("mpeg") || ct.contains("mp3") -> "mp3"
            else -> "bin"
        }
        return "remote_${System.currentTimeMillis()}.$ext"
    }

    private fun sanitizeName(name: String): String =
        name.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(120).ifBlank { "remote_file.bin" }
}
