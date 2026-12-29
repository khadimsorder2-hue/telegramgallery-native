package com.md.clouddrive

import android.app.Activity
import android.net.Uri

/**
 * Shared "add sync folder" flow used by Settings & Main menu:
 * count existing files → ask upload-existing choice (premium sheet) →
 * add folder → kick off the first sync immediately.
 */
object SyncFolderSetup {

    fun addFolderWithChoice(activity: Activity, tree: Uri, destId: Long, destName: String) {
        Thread {
            val probe = Prefs.SyncFolder(tree.toString(), "probe", destId, 0L, 0, true, true)
            val stats = try { SyncEngine.computeFolderStats(activity, probe) } catch (_: Exception) { null }
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                val existing = stats?.remainingFiles ?: 0
                val existingBytes = stats?.remainingBytes ?: 0L
                val opts = mutableListOf(
                    PremiumSheet.OptionItem(
                        "Upload existing files ($existing)",
                        "${Media.formatBytes(existingBytes)} will start uploading right now → $destName",
                        "⬆️"
                    ),
                    PremiumSheet.OptionItem(
                        "Only new files from now",
                        "Files added to this folder after today will auto-upload",
                        "🕒"
                    )
                )
                PremiumSheet.showOptions(
                    activity,
                    "Sync this folder",
                    "Found $existing file(s) not yet in Telegram.",
                    "🔄",
                    opts
                ) { which ->
                    val uploadExisting = which == 0
                    SyncEngine.addFolder(activity, tree, destId, autoUpload = true, uploadExisting = uploadExisting)
                    if (!Prefs.syncOn(activity)) Prefs.setSyncOn(activity, true)
                    SyncEngine.schedule(activity)
                    PremiumToast.make(activity, R.string.sync_folder_added, android.widget.Toast.LENGTH_SHORT).show()
                    // First sync runs right away so real progress is visible immediately
                    SyncEngine.syncNow(activity, forceAll = uploadExisting)
                    UploadActivity.openMonitor(activity)
                }
            }
        }.start()
    }
}
