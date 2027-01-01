package com.md.clouddrive

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.Executors
import java.util.zip.ZipFile

/**
 * TeleCloud Built-in Split APK Installer (v36.0).
 *
 * Installs `.apks`, `.xapk`, `.apkm`, and standard `.apk` files directly using Android's
 * native `PackageInstaller.Session` API (MODE_FULL_INSTALL) with zero external dependencies.
 */
object SplitApkInstaller {

    const val ACTION_INSTALL_RESULT = "com.md.clouddrive.ACTION_SPLIT_APK_INSTALL_RESULT"
    private val io = Executors.newSingleThreadExecutor()

    @Volatile
    private var activeCallback: ((Boolean, String) -> Unit)? = null

    data class BundleMeta(
        val appName: String,
        val packageName: String,
        val versionName: String,
        val icon: Drawable?,
        val apkEntryNames: List<String>,
        val totalBytes: Long,
        val isSplit: Boolean
    )

    fun isSplitBundle(fileName: String): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
        return ext == "apks" || ext == "xapk" || ext == "apkm"
    }

    fun isInstallableBundle(fileName: String): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
        return ext == "apk" || ext == "apks" || ext == "xapk" || ext == "apkm"
    }

    internal fun dispatchResult(success: Boolean, message: String) {
        val cb = activeCallback
        activeCallback = null
        cb?.invoke(success, message)
    }

    fun inspectBundle(ctx: Context, file: File): BundleMeta? {
        if (!file.exists() || !file.isFile) return null
        val pm = ctx.packageManager
        val lower = file.name.lowercase(Locale.US)
        if (lower.endsWith(".apk")) {
            val info = try { pm.getPackageArchiveInfo(file.absolutePath, 0) } catch (_: Throwable) { null }
            info?.applicationInfo?.sourceDir = file.absolutePath
            info?.applicationInfo?.publicSourceDir = file.absolutePath
            val appName = info?.applicationInfo?.loadLabel(pm)?.toString()?.takeIf { it.isNotBlank() }
                ?: file.nameWithoutExtension
            val pkg = info?.packageName ?: "Unknown package"
            val ver = info?.versionName ?: "1.0"
            val icon = try { info?.applicationInfo?.loadIcon(pm) } catch (_: Throwable) { null }
            return BundleMeta(appName, pkg, ver, icon, listOf(file.name), file.length(), isSplit = false)
        }

        // Split bundle (.apks / .xapk / .apkm) -> inspect zip entries
        return try {
            ZipFile(file).use { zf ->
                val entries = zf.entries().toList()
                    .filter { !it.isDirectory && it.name.lowercase(Locale.US).endsWith(".apk") }
                if (entries.isEmpty()) return null
                // Prefer base.apk or shortest/largest non-config apk for metadata inspection
                val baseEntry = entries.firstOrNull {
                    val n = it.name.substringAfterLast('/').lowercase(Locale.US)
                    n == "base.apk" || n == "base-master.apk"
                } ?: entries.firstOrNull {
                    !it.name.substringAfterLast('/').lowercase(Locale.US).startsWith("config.")
                } ?: entries.first()

                val tmpDir = File(ctx.cacheDir, "split_apk_inspect").apply { mkdirs() }
                val tmpBase = File(tmpDir, "inspect_${System.currentTimeMillis()}.apk")
                var appName = file.nameWithoutExtension
                var pkg = "Split APK Bundle"
                var ver = "—"
                var icon: Drawable? = null
                try {
                    zf.getInputStream(baseEntry).use { inp ->
                        FileOutputStream(tmpBase).use { out -> inp.copyTo(out) }
                    }
                    val info = pm.getPackageArchiveInfo(tmpBase.absolutePath, 0)
                    info?.applicationInfo?.sourceDir = tmpBase.absolutePath
                    info?.applicationInfo?.publicSourceDir = tmpBase.absolutePath
                    info?.applicationInfo?.loadLabel(pm)?.toString()?.takeIf { it.isNotBlank() }?.let { appName = it }
                    info?.packageName?.let { pkg = it }
                    info?.versionName?.let { ver = it }
                    icon = try { info?.applicationInfo?.loadIcon(pm) } catch (_: Throwable) { null }
                } catch (_: Throwable) {
                } finally {
                    try { tmpBase.delete() } catch (_: Throwable) {}
                }

                val totalUncompressed = entries.sumOf { if (it.size > 0) it.size else 0L }
                    .let { if (it > 0L) it else file.length() }
                BundleMeta(
                    appName = appName,
                    packageName = pkg,
                    versionName = ver,
                    icon = icon,
                    apkEntryNames = entries.map { it.name },
                    totalBytes = totalUncompressed,
                    isSplit = entries.size > 1 || isSplitBundle(file.name)
                )
            }
        } catch (_: Throwable) {
            null
        }
    }

    fun showInstallSheet(
        activity: AppCompatActivity,
        file: File,
        onDismiss: (() -> Unit)? = null
    ) {
        if (!file.exists() || !file.isFile) {
            PremiumToast.make(activity, "File not found", Toast.LENGTH_SHORT).show()
            onDismiss?.invoke()
            return
        }

        // 1. Check Unknown Sources permission on Android 8+
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !activity.packageManager.canRequestPackageInstalls()) {
            AlertDialog.Builder(activity)
                .setTitle("Allow App Installs")
                .setMessage("To install ${file.name}, enable \"Allow from this source\" for TeleCloud in Android Settings, then tap Install again.")
                .setPositiveButton("Open Settings") { _, _ ->
                    try {
                        val intent = Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:${activity.packageName}")
                        )
                        activity.startActivity(intent)
                    } catch (_: Throwable) {
                        PremiumToast.make(activity, "Open Settings → Apps → TeleCloud → Install unknown apps", Toast.LENGTH_LONG).show()
                    }
                    onDismiss?.invoke()
                }
                .setNegativeButton("Cancel") { _, _ -> onDismiss?.invoke() }
                .setOnCancelListener { onDismiss?.invoke() }
                .show()
            return
        }

        val dp = activity.resources.displayMetrics.density
        val dark = !ThemeHelper.isLight(activity)
        val textPrimary = if (dark) Color.WHITE else Color.parseColor("#0F172A")
        val textSecondary = if (dark) Color.parseColor("#94A3B8") else Color.parseColor("#475569")
        val accent = Color.parseColor("#38BDF8")

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * dp).toInt(), (18 * dp).toInt(), (20 * dp).toInt(), (10 * dp).toInt())
        }

        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val iconView = ImageView(activity).apply {
            layoutParams = LinearLayout.LayoutParams((52 * dp).toInt(), (52 * dp).toInt()).apply {
                marginEnd = (14 * dp).toInt()
            }
            setImageResource(R.drawable.ic_attachment)
        }
        val metaCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val titleTv = TextView(activity).apply {
            text = file.name
            textSize = 16.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(textPrimary)
            maxLines = 2
        }
        val subTv = TextView(activity).apply {
            text = "Inspecting package…"
            textSize = 12.5f
            setTextColor(textSecondary)
            setPadding(0, (3 * dp).toInt(), 0, 0)
        }
        val badgeTv = TextView(activity).apply {
            text = if (isSplitBundle(file.name)) "SPLIT APK BUNDLE" else "ANDROID APK"
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(accent)
            setPadding((8 * dp).toInt(), (3 * dp).toInt(), (8 * dp).toInt(), (3 * dp).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 8 * dp
                setColor(Color.parseColor("#1E38BDF8"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (6 * dp).toInt() }
        }
        metaCol.addView(titleTv)
        metaCol.addView(subTv)
        metaCol.addView(badgeTv)
        header.addView(iconView)
        header.addView(metaCol)
        root.addView(header)

        val progressBar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            isIndeterminate = true
            visibility = View.VISIBLE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (14 * dp).toInt() }
        }
        val statusTv = TextView(activity).apply {
            text = "Reading APK splits…"
            textSize = 12.5f
            setTextColor(textSecondary)
            setPadding(0, (6 * dp).toInt(), 0, 0)
        }
        root.addView(progressBar)
        root.addView(statusTv)

        val dlg = AlertDialog.Builder(activity)
            .setView(root)
            .setPositiveButton("Install", null)
            .setNegativeButton("Close") { _, _ -> onDismiss?.invoke() }
            .setOnCancelListener { onDismiss?.invoke() }
            .create()

        var inspectedMeta: BundleMeta? = null
        var installing = false

        dlg.setOnShowListener {
            val installBtn = dlg.getButton(AlertDialog.BUTTON_POSITIVE)
            installBtn.isEnabled = false
            installBtn.setOnClickListener {
                val meta = inspectedMeta ?: return@setOnClickListener
                if (installing) return@setOnClickListener
                installing = true
                installBtn.isEnabled = false
                root.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                progressBar.visibility = View.VISIBLE
                progressBar.isIndeterminate = false
                progressBar.progress = 0
                statusTv.text = "Staging ${meta.apkEntryNames.size} APK part(s)…"

                activeCallback = { ok, msg ->
                    activity.runOnUiThread {
                        installing = false
                        progressBar.visibility = View.GONE
                        statusTv.text = if (ok) "✅ $msg" else "⚠️ $msg"
                        statusTv.setTextColor(if (ok) Color.parseColor("#22C55E") else Color.parseColor("#F87171"))
                        if (ok) {
                            root.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                            PremiumToast.make(activity, "${meta.appName} installed!", Toast.LENGTH_LONG).show()
                            dlg.dismiss()
                            onDismiss?.invoke()
                        } else {
                            installBtn.isEnabled = true
                            installBtn.text = "Retry"
                        }
                    }
                }

                io.execute {
                    installViaSession(activity, file, meta) { pct, msg ->
                        activity.runOnUiThread {
                            if (!activity.isFinishing && !activity.isDestroyed) {
                                progressBar.isIndeterminate = pct < 0
                                if (pct >= 0) progressBar.progress = pct.coerceIn(0, 100)
                                statusTv.text = msg
                            }
                        }
                    }
                }
            }
        }

        dlg.show()

        // Inspect bundle asynchronously
        io.execute {
            val meta = inspectBundle(activity, file)
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                progressBar.visibility = View.GONE
                if (meta == null) {
                    subTv.text = "Invalid or empty APK archive"
                    statusTv.text = "No .apk files found inside ${file.name}"
                    statusTv.setTextColor(Color.parseColor("#F87171"))
                } else {
                    inspectedMeta = meta
                    titleTv.text = meta.appName
                    subTv.text = "${meta.packageName} · v${meta.versionName}"
                    if (meta.icon != null) iconView.setImageDrawable(meta.icon)
                    val splitInfo = if (meta.apkEntryNames.size > 1) {
                        "base.apk + ${meta.apkEntryNames.size - 1} splits · ${Media.formatBytes(meta.totalBytes)}"
                    } else {
                        "Single APK · ${Media.formatBytes(meta.totalBytes)}"
                    }
                    badgeTv.text = splitInfo
                    statusTv.text = "Ready to install via TeleCloud Package Installer"
                    dlg.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = true
                }
            }
        }
    }

    private fun installViaSession(
        ctx: Context,
        file: File,
        meta: BundleMeta,
        onProgress: (Int, String) -> Unit
    ) {
        val installer = ctx.packageManager.packageInstaller
        var session: PackageInstaller.Session? = null
        try {
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                params.setInstallReason(PackageManager.INSTALL_REASON_USER)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
            val sessionId = installer.createSession(params)
            session = installer.openSession(sessionId)
            val ses = session!!

            val total = meta.totalBytes.coerceAtLeast(1L)
            var written = 0L
            val buf = ByteArray(64 * 1024)

            if (!isSplitBundle(file.name) && file.name.lowercase(Locale.US).endsWith(".apk")) {
                ses.openWrite("base.apk", 0, file.length()).use { out ->
                    FileInputStream(file).use { inp ->
                        while (true) {
                            val r = inp.read(buf)
                            if (r <= 0) break
                            out.write(buf, 0, r)
                            written += r
                            val pct = ((written * 100L) / total).toInt().coerceIn(0, 99)
                            onProgress(pct, "Staging base.apk ($pct%)…")
                        }
                    }
                    ses.fsync(out)
                }
            } else {
                ZipFile(file).use { zf ->
                    val entries = zf.entries().toList()
                        .filter { !it.isDirectory && it.name.lowercase(Locale.US).endsWith(".apk") }
                    entries.forEachIndexed { idx, entry ->
                        val safeName = "split_${idx}_" + entry.name.substringAfterLast('/').replace(Regex("[^A-Za-z0-9._-]"), "_")
                        val entryLen = if (entry.size > 0L) entry.size else -1L
                        ses.openWrite(safeName, 0, entryLen).use { out ->
                            zf.getInputStream(entry).use { inp ->
                                while (true) {
                                    val r = inp.read(buf)
                                    if (r <= 0) break
                                    out.write(buf, 0, r)
                                    written += r
                                    val pct = ((written * 100L) / total).toInt().coerceIn(0, 99)
                                    onProgress(pct, "Staging ${idx + 1}/${entries.size}: ${entry.name.substringAfterLast('/')} ($pct%)…")
                                }
                            }
                            ses.fsync(out)
                        }
                    }
                }
            }

            onProgress(-1, "Waiting for Android confirmation…")
            val intent = Intent(ctx, SplitApkInstallReceiver::class.java).apply {
                action = ACTION_INSTALL_RESULT
            }
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val pi = PendingIntent.getBroadcast(ctx, sessionId, intent, flags)
            session.commit(pi.intentSender)
            session.close()
            session = null
        } catch (t: Throwable) {
            try { session?.abandon() } catch (_: Throwable) {}
            dispatchResult(false, t.message ?: "Failed to stage APK session")
        }
    }
}

class SplitApkInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val rawMsg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: ""
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirmIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                if (confirmIntent != null) {
                    confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    try {
                        context.startActivity(confirmIntent)
                    } catch (t: Throwable) {
                        SplitApkInstaller.dispatchResult(false, "Could not launch system installer: ${t.message}")
                    }
                } else {
                    SplitApkInstaller.dispatchResult(false, "System confirmation intent missing")
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                SplitApkInstaller.dispatchResult(true, "Installed successfully")
            }
            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                SplitApkInstaller.dispatchResult(false, "Installation cancelled by user")
            }
            PackageInstaller.STATUS_FAILURE_CONFLICT -> {
                SplitApkInstaller.dispatchResult(false, "Signature conflict — uninstall the existing app first ($rawMsg)")
            }
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> {
                SplitApkInstaller.dispatchResult(false, "Incompatible device ABI or Android version ($rawMsg)")
            }
            PackageInstaller.STATUS_FAILURE_STORAGE -> {
                SplitApkInstaller.dispatchResult(false, "Not enough storage space to install")
            }
            PackageInstaller.STATUS_FAILURE_INVALID -> {
                SplitApkInstaller.dispatchResult(false, "Corrupted or invalid APK split ($rawMsg)")
            }
            PackageInstaller.STATUS_FAILURE_BLOCKED -> {
                SplitApkInstaller.dispatchResult(false, "Blocked by Play Protect or device policy")
            }
            else -> {
                SplitApkInstaller.dispatchResult(false, if (rawMsg.isNotBlank()) rawMsg else "Install failed (code $status)")
            }
        }
    }
}
