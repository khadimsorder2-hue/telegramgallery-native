package com.md.clouddrive

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.os.Environment
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.io.File

/**
 * Amaze/LocalSend-inspired Installed App Manager (v35.5):
 * - 1-tap APK Backup to Telegram Cloud, Share via Wi-Fi Share, Save Locally, or System Share
 * - Supports direct "Pick for Wi-Fi Share" mode when opened from WifiShareActivity
 */
class AppManagerActivity : AppCompatActivity() {

    companion object {
        const val X_WIFI_PICK = "wifi_pick_mode"

        fun open(ctx: Context, wifiPickMode: Boolean = false) {
            ctx.startActivity(Intent(ctx, AppManagerActivity::class.java).apply {
                putExtra(X_WIFI_PICK, wifiPickMode)
            })
        }
    }

    data class AppItem(
        val name: String,
        val pkg: String,
        val version: String,
        val apkPath: String,
        val sizeBytes: Long,
        val isSystem: Boolean,
        val icon: Drawable?
    )

    private lateinit var subtitle: TextView
    private lateinit var sysToggle: TextView
    private lateinit var searchInput: EditText
    private lateinit var progress: ProgressBar
    private lateinit var recycler: RecyclerView

    private var wifiPickMode = false
    private var showSystem = false
    private var allApps = listOf<AppItem>()
    private var filtered = listOf<AppItem>()
    private val adapter = AppAdapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        setContentView(R.layout.activity_app_manager)
        wifiPickMode = intent.getBooleanExtra(X_WIFI_PICK, false)

        subtitle = findViewById(R.id.amSubtitle)
        sysToggle = findViewById(R.id.amSystemToggle)
        searchInput = findViewById(R.id.amSearchInput)
        progress = findViewById(R.id.amProgress)
        recycler = findViewById(R.id.amRecycler)

        if (wifiPickMode) {
            findViewById<TextView>(R.id.amTitle).text = "Share Installed Apps"
            subtitle.text = "Tap any app to add its APK to Wi-Fi Share"
        }

        findViewById<View>(R.id.amBackBtn).setOnClickListener { finish() }
        sysToggle.setOnClickListener {
            showSystem = !showSystem
            sysToggle.text = if (showSystem) "All Apps" else "User Apps"
            applyFilter()
        }
        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { applyFilter() }
            override fun afterTextChanged(s: Editable?) {}
        })

        recycler.layoutManager = LinearLayoutManager(this)
        recycler.adapter = adapter
        ThemeHelper.applyActivitySkin(this)
        loadAppsAsync()
    }

    private fun loadAppsAsync() {
        Thread {
            val pm = packageManager
            val installed = try { pm.getInstalledApplications(0) } catch (_: Exception) { emptyList() }
            val out = mutableListOf<AppItem>()
            for (ai in installed) {
                val src = ai.sourceDir ?: continue
                val f = File(src)
                if (!f.exists()) continue
                val isPureSystem = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                    (ai.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0 &&
                    pm.getLaunchIntentForPackage(ai.packageName) == null
                val isSys = isPureSystem
                val label = try { pm.getApplicationLabel(ai).toString() } catch (_: Exception) { ai.packageName }
                val ver = try { pm.getPackageInfo(ai.packageName, 0).versionName ?: "" } catch (_: Exception) { "" }
                val ic = try { pm.getApplicationIcon(ai) } catch (_: Exception) { null }
                out.add(AppItem(label, ai.packageName, ver, src, f.length(), isSys, ic))
            }
            out.sortBy { it.name.lowercase() }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                progress.visibility = View.GONE
                allApps = out
                applyFilter()
            }
        }.start()
    }

    private fun applyFilter() {
        val q = searchInput.text?.toString()?.trim()?.lowercase().orEmpty()
        filtered = allApps.filter { app ->
            (showSystem || !app.isSystem) &&
                (q.isEmpty() || app.name.lowercase().contains(q) || app.pkg.lowercase().contains(q))
        }
        if (!wifiPickMode) {
            subtitle.text = "${filtered.size} app(s) • Backup APK to Cloud or Wi-Fi Share"
        }
        adapter.notifyDataSetChanged()
    }

    private fun exportApkCopy(app: AppItem, destDir: File): File? {
        return try {
            destDir.mkdirs()
            val clean = "${app.name}_v${app.version}".replace(Regex("[^A-Za-z0-9._-]"), "_")
            val ai = try { packageManager.getApplicationInfo(app.pkg, 0) } catch (_: Exception) { null }
            val splits = ai?.splitSourceDirs?.map { File(it) }?.filter { it.exists() }.orEmpty()
            if (splits.isNotEmpty()) {
                // Modern Split APK bundle (.apks) so WhatsApp/Facebook/Games install properly on other phones!
                val target = File(destDir, "$clean.apks")
                if (target.exists()) target.delete()
                val allParts = mutableListOf(File(app.apkPath)).apply { addAll(splits) }
                net.lingala.zip4j.ZipFile(target).addFiles(allParts)
                target
            } else {
                val target = File(destDir, "$clean.apk")
                File(app.apkPath).copyTo(target, overwrite = true)
                target
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun handleAppClick(app: AppItem) {
        if (wifiPickMode) {
            Thread {
                val apk = exportApkCopy(app, File(cacheDir, "wifi_apks"))
                runOnUiThread {
                    if (apk != null) {
                        WifiShareServer.addSharedFile(apk)
                        PremiumToast.make(this, "Added ${app.name} APK to Wi-Fi Share", Toast.LENGTH_SHORT).show()
                        finish()
                    } else {
                        PremiumToast.make(this, "Could not export APK", Toast.LENGTH_SHORT).show()
                    }
                }
            }.start()
            return
        }

        val opts = listOf(
            PremiumSheet.OptionItem("Backup APK to Cloud", "Upload ${app.name} to Telegram folder", "☁️"),
            PremiumSheet.OptionItem("Share via Wi-Fi Share", "Send APK to PC/Phone over Wi-Fi", "📡"),
            PremiumSheet.OptionItem("Save APK to Downloads", "Export to Downloads/TeleCloud_APKs", "💾"),
            PremiumSheet.OptionItem("System Share", "Share APK with other apps", "📤")
        )
        PremiumSheet.showOptions(this, app.name, "${app.pkg}  •  ${Media.formatBytes(app.sizeBytes)}", "📦", opts) { which ->
            when (which) {
                0 -> Thread {
                    val apk = exportApkCopy(app, File(cacheDir, "cloud_apks"))
                    runOnUiThread {
                        if (apk != null) CloudFolderPicker.show(this, listOf(apk))
                        else PremiumToast.make(this, "APK export failed", Toast.LENGTH_SHORT).show()
                    }
                }.start()
                1 -> Thread {
                    val apk = exportApkCopy(app, File(cacheDir, "wifi_apks"))
                    runOnUiThread {
                        if (apk != null) {
                            WifiShareServer.addSharedFile(apk)
                            startActivity(Intent(this, WifiShareActivity::class.java))
                            PremiumToast.make(this, "${app.name} added to Wi-Fi Share", Toast.LENGTH_SHORT).show()
                        }
                    }
                }.start()
                2 -> Thread {
                    val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "TeleCloud_APKs")
                    val apk = exportApkCopy(app, dir)
                    runOnUiThread {
                        PremiumToast.make(
                            this,
                            if (apk != null) "Saved to Downloads/TeleCloud_APKs/${apk.name}" else "Save failed",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }.start()
                3 -> Thread {
                    val apk = exportApkCopy(app, File(cacheDir, "share_apks")) ?: return@Thread
                    runOnUiThread {
                        try {
                            val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", apk)
                            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                                type = "application/vnd.android.package-archive"
                                putExtra(Intent.EXTRA_STREAM, uri)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }, "Share ${app.name}"))
                        } catch (_: Exception) {}
                    }
                }.start()
            }
        }
    }

    inner class AppAdapter : RecyclerView.Adapter<AppAdapter.VH>() {
        inner class VH(val row: LinearLayout, val iv: ImageView, val title: TextView, val sub: TextView) : RecyclerView.ViewHolder(row)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val dp = resources.displayMetrics.density
            val light = ThemeHelper.isLight(this@AppManagerActivity)
            val row = LinearLayout(this@AppManagerActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((8 * dp).toInt(), (10 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt())
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            val iv = ImageView(this@AppManagerActivity).apply {
                layoutParams = LinearLayout.LayoutParams((46 * dp).toInt(), (46 * dp).toInt()).apply {
                    marginEnd = (12 * dp).toInt()
                }
            }
            val col = LinearLayout(this@AppManagerActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val t = TextView(this@AppManagerActivity).apply {
                textSize = 14.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(if (light) ThemeHelper.TEXT_PRIMARY_LIGHT else Color.WHITE)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
            val s = TextView(this@AppManagerActivity).apply {
                textSize = 11.5f
                setTextColor(if (light) ThemeHelper.TEXT_SECONDARY_LIGHT else Color.parseColor("#8FA0B5"))
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            }
            col.addView(t); col.addView(s)
            row.addView(iv); row.addView(col)
            return VH(row, iv, t, s)
        }

        override fun getItemCount(): Int = filtered.size

        override fun onBindViewHolder(h: VH, position: Int) {
            val app = filtered[position]
            h.iv.setImageDrawable(app.icon)
            h.title.text = app.name
            h.sub.text = "v${app.version}  •  ${Media.formatBytes(app.sizeBytes)}  •  ${app.pkg}"
            UiPolish.attachSpringPress(h.row, 0.97f)
            h.row.setOnClickListener { handleAppClick(app) }
        }
    }
}
