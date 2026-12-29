package com.md.clouddrive

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Flagship In-App Updater via GitHub Releases (v22.0):
 * - Single cohesive Material 3 PremiumSheet with full release info, version transition pill,
 *   ABI badge, exact download size, full release notes, live download progress (bar + % + MB + speed),
 *   and seamless transition to an "Install Update" button upon completion.
 */
object AppUpdater {

    private const val REPO = "khadimsorder2-hue/telegramgallery-native"
    private const val RELEASE_PAGE = "https://github.com/$REPO/releases/latest"

    private data class Release(
        val tag: String,
        val name: String,
        val notes: String,
        val apkUrl: String,
        val apkSize: Long,
        val abiLabel: String
    )

    private fun currentVersion(ctx: Activity): String = try {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "0.0"
    } catch (_: Exception) { "0.0" }

    private fun isNewer(latestTag: String, installed: String): Boolean {
        fun parts(s: String) = s.removePrefix("v").removePrefix("V").split('.').map { it.trim().toIntOrNull() ?: 0 }
        val a = parts(latestTag); val b = parts(installed)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    private fun http(url: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = true
        c.connectTimeout = 15000
        c.readTimeout = 25000
        c.setRequestProperty("Accept", "application/vnd.github+json")
        c.setRequestProperty("User-Agent", "TeleCloud-AppUpdate")
        return c
    }

    private fun fetchLatestRelease(): Release {
        val c = http("https://api.github.com/repos/$REPO/releases/latest")
        if (c.responseCode != 200) throw Exception("GitHub ${c.responseCode}")
        val json = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
        val tag = json.optString("tag_name", "")
        val name = json.optString("name", tag).ifBlank { tag }
        val notes = json.optString("body", "").trim().take(2000)
            .ifBlank { "Performance improvements, bug fixes, and UI/UX polish." }
        val abis = Build.SUPPORTED_ABIS
        val prefer = listOf("arm64-v8a", "armeabi-v7a")
        var url = ""; var size = 0L; var abiLabel = "universal"
        val assets = json.optJSONArray("assets") ?: JSONArray()
        var fallbackUrl = ""; var fallbackSize = 0L
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            val n = a.optString("name", "")
            if (!n.endsWith(".apk")) continue
            val u = a.optString("browser_download_url", "")
            val s = a.optLong("size", 0L)
            if (fallbackUrl.isEmpty() || n.contains("universal")) {
                fallbackUrl = u; fallbackSize = s
            }
            for (p in prefer) {
                if (abis.contains(p) && n.contains(p)) {
                    url = u; size = s; abiLabel = p
                }
            }
        }
        if (url.isEmpty()) { url = fallbackUrl; size = fallbackSize; abiLabel = "universal" }
        if (url.isEmpty()) throw Exception("No APK asset in release")
        return Release(tag, name, notes, url, size, abiLabel)
    }

    /** Entry point from Menu / Settings. */
    fun checkAndOfferUpdate(activity: Activity) {
        PremiumToast.make(activity, "Checking for updates…", android.widget.Toast.LENGTH_SHORT).show()
        Thread {
            try {
                val rel = fetchLatestRelease()
                val cur = currentVersion(activity)
                activity.runOnUiThread {
                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    if (isNewer(rel.tag, cur)) {
                        showPremiumUpdateSheet(activity, rel, cur)
                    } else {
                        PremiumSheet.showConfirm(
                            activity,
                            "You're Up to Date",
                            "TeleCloud v$cur is the latest version.\nLatest GitHub release: ${rel.tag}",
                            "✅",
                            positiveText = activity.getString(R.string.ok)
                        ) { }
                    }
                }
            } catch (e: Exception) {
                activity.runOnUiThread {
                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    PremiumSheet.showOptions(
                        activity,
                        "Couldn't Check for Updates",
                        "${e.message ?: "Network error"}\nOpen GitHub Releases in your browser instead.",
                        "⚠️",
                        listOf(PremiumSheet.OptionItem("Open GitHub Releases", "View & download manually", "🌐"))
                    ) { _ ->
                        try {
                            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(RELEASE_PAGE)))
                        } catch (_: Exception) {}
                    }
                }
            }
        }.start()
    }

    private fun showPremiumUpdateSheet(activity: Activity, rel: Release, cur: String) {
        val d = activity.resources.displayMetrics.density
        fun px(v: Int) = (v * d).toInt()

        val (dlg, body, _) = PremiumSheet.create(
            activity,
            "Update Available",
            rel.name,
            "🚀"
        )

        // 1. Metadata Pills Row (Version Transition + Size + ABI)
        val badgeRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = px(12) }
        }
        fun makePill(textStr: String, colorInt: Int): TextView = TextView(activity).apply {
            text = textStr
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(colorInt)
            setBackgroundResource(R.drawable.bg_pill_button_tonal)
            setPadding(px(10), px(5), px(10), px(5))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = px(7) }
        }
        badgeRow.addView(makePill("v$cur → ${rel.tag}", 0xFF2AABEE.toInt()))
        if (rel.apkSize > 0L) {
            badgeRow.addView(makePill(Media.formatBytes(rel.apkSize), 0xFF00D4A8.toInt()))
        }
        badgeRow.addView(makePill(rel.abiLabel, 0xFFCBD5E1.toInt()))
        body.addView(badgeRow)

        // 2. Full Release Notes Card
        val notesCard = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_surface_card)
            setPadding(px(14), px(12), px(14), px(12))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = px(14) }
        }
        notesCard.addView(TextView(activity).apply {
            text = "What's New"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(0xFF2AABEE.toInt())
            setPadding(0, 0, 0, px(5))
        })
        notesCard.addView(TextView(activity).apply {
            text = rel.notes
            textSize = 13f
            setTextColor(0xFFE2E8F0.toInt())
            setLineSpacing(px(3).toFloat(), 1f)
        })
        body.addView(notesCard)

        // 3. Live Download Progress Panel (revealed while downloading / downloaded)
        val progPanel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_surface_card)
            setPadding(px(14), px(12), px(14), px(12))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = px(14) }
        }
        val progTop = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val progStatus = TextView(activity).apply {
            text = "Preparing download…"
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val progPct = TextView(activity).apply {
            text = "0%"
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(0xFF00D4A8.toInt())
        }
        progTop.addView(progStatus)
        progTop.addView(progPct)
        progPanel.addView(progTop)

        val progBar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            progressDrawable = ContextCompat.getDrawable(activity, R.drawable.bg_progress_modern)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, px(6)
            ).apply { topMargin = px(9); bottomMargin = px(7) }
        }
        progPanel.addView(progBar)

        val progMeta = TextView(activity).apply {
            text = "0 B / ${Media.formatBytes(rel.apkSize)}"
            textSize = 11.5f
            setTextColor(0xFF94A3B8.toInt())
        }
        progPanel.addView(progMeta)
        body.addView(progPanel)

        // 4. Primary Action Button (Download -> Downloading -> Install Update) + Secondary Button
        val btnRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val secondaryBtn = TextView(activity).apply {
            text = "Later"
            textSize = 13.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(0xFF94A3B8.toInt())
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.bg_pill_button_tonal)
            layoutParams = LinearLayout.LayoutParams(0, px(46), 0.9f).apply { marginEnd = px(8) }
        }
        val primaryBtn = TextView(activity).apply {
            val szLabel = if (rel.apkSize > 0L) " (${Media.formatBytes(rel.apkSize)})" else ""
            text = "Download Update$szLabel"
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.bg_pill_button_primary)
            layoutParams = LinearLayout.LayoutParams(0, px(46), 1.6f)
        }
        btnRow.addView(secondaryBtn)
        btnRow.addView(primaryBtn)
        body.addView(btnRow)

        val cancelled = AtomicBoolean(false)
        var downloadedApk: File? = null
        var isDownloading = false

        // Check if already downloaded in cache
        val cachedApk = File(File(activity.cacheDir, "tc_updates"), "telecloud-update-${rel.tag.removePrefix("v")}.apk")
        if (cachedApk.exists() && rel.apkSize > 0L && cachedApk.length() == rel.apkSize) {
            downloadedApk = cachedApk
            progPanel.visibility = View.VISIBLE
            progBar.progress = 100
            progPct.text = "100%"
            progStatus.text = "Ready to install"
            progMeta.text = "${Media.formatBytes(cachedApk.length())} downloaded"
            primaryBtn.text = "Install Update"
        }

        secondaryBtn.setOnClickListener {
            cancelled.set(true)
            dlg.dismiss()
        }
        dlg.setOnDismissListener { cancelled.set(true) }

        primaryBtn.setOnClickListener {
            val ready = downloadedApk
            if (ready != null && ready.exists()) {
                install(activity, ready)
                return@setOnClickListener
            }
            if (isDownloading) return@setOnClickListener
            isDownloading = true
            cancelled.set(false)
            dlg.setCancelable(false)
            progPanel.visibility = View.VISIBLE
            progStatus.text = "Downloading update…"
            secondaryBtn.text = "Cancel"
            primaryBtn.text = "Downloading… 0%"
            primaryBtn.alpha = 0.72f

            Thread {
                try {
                    val apk = downloadApkWithProgress(activity, rel, cancelled) { done, total, speedBps ->
                        val pct = if (total > 0L) ((done * 100L) / total).toInt().coerceIn(0, 100) else 0
                        activity.runOnUiThread {
                            if (activity.isFinishing || activity.isDestroyed || cancelled.get()) return@runOnUiThread
                            progBar.progress = pct
                            progPct.text = "$pct%"
                            progMeta.text = "${Media.formatBytes(done)} / ${Media.formatBytes(total)}  •  ${Media.formatBytes(speedBps)}/s"
                            primaryBtn.text = "Downloading… $pct%"
                        }
                    }
                    activity.runOnUiThread {
                        if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                        isDownloading = false
                        dlg.setCancelable(true)
                        if (cancelled.get() || apk == null) return@runOnUiThread
                        downloadedApk = apk
                        progBar.progress = 100
                        progPct.text = "100%"
                        progStatus.text = "Download complete — ready to install"
                        progMeta.text = "${Media.formatBytes(apk.length())} verified"
                        secondaryBtn.text = "Close"
                        primaryBtn.alpha = 1f
                        primaryBtn.text = "Install Update"
                    }
                } catch (e: Exception) {
                    activity.runOnUiThread {
                        if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                        isDownloading = false
                        dlg.setCancelable(true)
                        progStatus.text = "Download failed"
                        progMeta.text = e.message ?: "Connection error"
                        secondaryBtn.text = "Close"
                        primaryBtn.alpha = 1f
                        primaryBtn.text = "Retry Download"
                    }
                }
            }.start()
        }

        dlg.show()
    }

    private fun downloadApkWithProgress(
        activity: Activity,
        rel: Release,
        cancelled: AtomicBoolean,
        onProgress: (done: Long, total: Long, speedBps: Long) -> Unit
    ): File? {
        val dir = File(activity.cacheDir, "tc_updates").apply { mkdirs() }
        val tmp = File(dir, "telecloud-update-${rel.tag.removePrefix("v")}.tmp")
        val out = File(dir, "telecloud-update-${rel.tag.removePrefix("v")}.apk")
        val c = http(rel.apkUrl)
        try {
            c.connectTimeout = 20000
            c.readTimeout = 60000
            val total = c.contentLengthLong.takeIf { it > 0L } ?: rel.apkSize
            val startMs = System.currentTimeMillis()
            var lastEmit = 0L
            var done = 0L
            c.inputStream.use { input ->
                FileOutputStream(tmp).use { fo ->
                    val buf = ByteArray(64 * 1024)
                    while (!cancelled.get()) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        fo.write(buf, 0, n)
                        done += n
                        val now = System.currentTimeMillis()
                        if (now - lastEmit >= 140L) {
                            lastEmit = now
                            val elapsedSec = ((now - startMs).coerceAtLeast(1L)) / 1000.0
                            onProgress(done, total, (done / elapsedSec).toLong())
                        }
                    }
                }
            }
        } finally {
            try { c.disconnect() } catch (_: Exception) {}
        }
        if (cancelled.get()) {
            try { tmp.delete() } catch (_: Exception) {}
            return null
        }
        if (tmp.length() < 1_000_000L) {
            try { tmp.delete() } catch (_: Exception) {}
            throw Exception("Download incomplete")
        }
        if (out.exists()) out.delete()
        tmp.renameTo(out)
        onProgress(out.length(), out.length(), 0L)
        return out
    }

    private fun install(activity: Activity, apk: File) {
        try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O &&
                !activity.packageManager.canRequestPackageInstalls()
            ) {
                PremiumToast.make(activity, "Allow 'Install unknown apps' for TeleCloud, then tap Install", android.widget.Toast.LENGTH_LONG).show()
                val permIntent = Intent(
                    android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${activity.packageName}")
                )
                activity.startActivity(permIntent)
                return
            }
            val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", apk)
            val i = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            activity.startActivity(i)
        } catch (_: Exception) {
            try { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(RELEASE_PAGE))) } catch (_: Exception) {}
        }
    }
}
