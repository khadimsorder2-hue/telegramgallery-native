package com.md.clouddrive

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File

/**
 * Reverse / visual image search entry points (v32.2).
 * Works seamlessly for BOTH Local/Offline photos AND Online/Cloud photos via dedicated VisualSearchWebActivity.
 */
object VisualSearch {

    fun showSheet(activity: Activity, localPath: String, fileName: String = "photo.jpg") {
        val file = File(localPath)
        if (!file.exists()) {
            PremiumToast.make(activity, "Photo file not found on device", Toast.LENGTH_SHORT).show()
            return
        }
        VisualSearchWebActivity.open(activity, localPath, "yandex", fileName)
    }

    fun openCloud(
        activity: Activity,
        chatId: Long,
        messageId: Long,
        fileId: Int,
        cachedPath: String?,
        fileName: String = "photo.jpg",
        engine: String = "yandex"
    ) {
        VisualSearchWebActivity.openCloud(activity, chatId, messageId, fileId, cachedPath, fileName, engine)
    }

    private fun contentUri(activity: Activity, file: File): Uri =
        FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", file)

    fun openGoogleLens(activity: Activity, file: File) {
        val uri = contentUri(activity, file)
        val attempts = listOf(
            Intent(Intent.ACTION_SEND).apply {
                type = "image/*"
                putExtra(Intent.EXTRA_STREAM, uri)
                setPackage("com.google.ar.lens")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            },
            Intent(Intent.ACTION_SEND).apply {
                type = "image/*"
                putExtra(Intent.EXTRA_STREAM, uri)
                setPackage("com.google.android.googlequicksearchbox")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        )
        for (intent in attempts) {
            try {
                if (intent.resolveActivity(activity.packageManager) != null) {
                    activity.startActivity(intent)
                    return
                }
            } catch (_: Exception) {}
        }
        shareImage(activity, file, file.name)
    }

    private fun shareImage(activity: Activity, file: File, fileName: String) {
        try {
            val uri = contentUri(activity, file)
            activity.startActivity(
                Intent.createChooser(
                    Intent(Intent.ACTION_SEND).apply {
                        type = "image/*"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        putExtra(Intent.EXTRA_SUBJECT, fileName)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    },
                    "Visual search / share"
                )
            )
        } catch (_: Exception) {
            PremiumToast.make(activity, "Could not share photo", Toast.LENGTH_SHORT).show()
        }
    }
}
