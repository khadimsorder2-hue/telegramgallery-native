package com.md.clouddrive

import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors

/**
 * External/System handler for `.apks`, `.xapk`, and `.apkm` files.
 * Lets users tap any split APK bundle from File Managers, Browsers, or Telegram
 * and install it directly with TeleCloud's built-in PackageInstaller engine.
 */
class SplitApkInstallerActivity : AppCompatActivity() {

    private val io = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeHelper.applyActivitySkin(this)
        super.onCreate(savedInstanceState)

        val uri = intent?.data
        if (uri == null) {
            finish()
            return
        }

        if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
            val f = File(uri.path!!)
            SplitApkInstaller.showInstallSheet(this, f) { finish() }
            return
        }

        PremiumToast.make(this, "Preparing split APK package…", Toast.LENGTH_SHORT).show()
        io.execute {
            val localFile = copyUriToCache(uri)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (localFile == null) {
                    PremiumToast.make(this, "Could not read APK bundle", Toast.LENGTH_LONG).show()
                    finish()
                } else {
                    SplitApkInstaller.showInstallSheet(this, localFile) {
                        try { localFile.delete() } catch (_: Throwable) {}
                        finish()
                    }
                }
            }
        }
    }

    private fun copyUriToCache(uri: Uri): File? {
        return try {
            var name = "package.apks"
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val n = c.getString(0)
                    if (!n.isNullOrBlank()) name = n
                }
            }
            val safeName = name.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val dir = File(cacheDir, "split_install_incoming").apply { mkdirs() }
            val outFile = File(dir, "${System.currentTimeMillis()}_$safeName")
            contentResolver.openInputStream(uri)?.use { inp ->
                FileOutputStream(outFile).use { out -> inp.copyTo(out) }
            } ?: return null
            outFile
        } catch (_: Throwable) {
            null
        }
    }
}
