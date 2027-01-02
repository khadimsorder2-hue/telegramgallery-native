package com.md.clouddrive

import android.app.Activity
import android.net.Uri
import android.widget.Toast

/**
 * Shared "add sync folder" flow (v37.2):
 * - Maps the synced local folder directly to a real clickable subfolder inside the chosen Telegram folder.
 * - Detects same-name subfolder conflicts and offers Add/Merge, Rename, or Overwrite/Re-sync.
 */
object SyncFolderSetup {

    fun cleanSubFolderName(tree: Uri): String {
        val raw = try {
            Uri.parse(tree.toString()).lastPathSegment?.substringAfterLast(':')?.substringAfterLast('/') ?: "Folder"
        } catch (_: Exception) { "Folder" }
        return CloudSubfolderHelper.normalizePath(raw).ifBlank { "Folder" }
    }

    fun addFolderWithChoice(activity: Activity, tree: Uri, destId: Long, destName: String) {
        val baseSub = cleanSubFolderName(tree)
        val existingSubs = Prefs.subFolders(activity, destId)
        val conflict = existingSubs.firstOrNull { it.equals(baseSub, ignoreCase = true) }
        if (conflict != null) {
            val conflictOpts = listOf(
                PremiumSheet.OptionItem(
                    "Add into existing /$conflict",
                    "Keep old files & sync new ones into this subfolder",
                    "➕"
                ),
                PremiumSheet.OptionItem(
                    "Rename subfolder",
                    "Create a separate subfolder (e.g. ${baseSub}_2)",
                    "✏️"
                ),
                PremiumSheet.OptionItem(
                    "Overwrite / Re-sync all",
                    "Replace sync baseline and re-upload into /$conflict",
                    "🔄"
                )
            )
            PremiumSheet.showOptions(
                activity,
                "Subfolder /$conflict already exists",
                "Inside $destName",
                "📂",
                conflictOpts
            ) { cIdx ->
                when (cIdx) {
                    0 -> promptUploadMode(activity, tree, destId, destName, conflict, forceOverwrite = false)
                    1 -> PremiumSheet.showInput(
                        activity,
                        "Rename Sync Subfolder",
                        "Files will sync into $destName › /your-name",
                        "Subfolder name",
                        "${baseSub}_2",
                        "Continue"
                    ) { nm ->
                        val clean = CloudSubfolderHelper.normalizePath(nm).ifBlank { "${baseSub}_2" }
                        promptUploadMode(activity, tree, destId, destName, clean, forceOverwrite = false)
                    }
                    2 -> promptUploadMode(activity, tree, destId, destName, conflict, forceOverwrite = true)
                }
            }
        } else {
            promptUploadMode(activity, tree, destId, destName, baseSub, forceOverwrite = false)
        }
    }

    private fun promptUploadMode(
        activity: Activity,
        tree: Uri,
        destId: Long,
        destName: String,
        subFolderName: String,
        forceOverwrite: Boolean
    ) {
        Thread {
            val probe = Prefs.SyncFolder(tree.toString(), subFolderName, destId, 0L, 0, true, true, subFolderName)
            val stats = try { SyncEngine.computeFolderStats(activity, probe) } catch (_: Exception) { null }
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                val existing = stats?.remainingFiles ?: 0
                val existingBytes = stats?.remainingBytes ?: 0L
                val opts = mutableListOf(
                    PremiumSheet.OptionItem(
                        "Upload existing files ($existing)",
                        "${Media.formatBytes(existingBytes)} → $destName › /$subFolderName",
                        "⬆️"
                    ),
                    PremiumSheet.OptionItem(
                        "Only new files from now",
                        "New files added later auto-upload → /$subFolderName",
                        "🕒"
                    )
                )
                PremiumSheet.showOptions(
                    activity,
                    "Sync → /$subFolderName",
                    "Found $existing file(s) not yet in Telegram.",
                    "🔄",
                    opts
                ) { which ->
                    val uploadExisting = forceOverwrite || which == 0
                    val cleanSub = CloudSubfolderHelper.normalizePath(subFolderName).ifBlank { "Folder" }
                    Prefs.addSubFolder(activity, destId, cleanSub)
                    SyncEngine.addFolder(
                        activity,
                        tree,
                        destId,
                        autoUpload = true,
                        uploadExisting = uploadExisting,
                        subFolder = cleanSub
                    )
                    if (!Prefs.syncOn(activity)) Prefs.setSyncOn(activity, true)
                    SyncEngine.schedule(activity)
                    PremiumToast.make(activity, "Syncing into $destName › /$cleanSub", Toast.LENGTH_SHORT).show()
                    SyncEngine.syncNow(activity, forceAll = uploadExisting)
                    UploadActivity.openMonitor(activity)
                }
            }
        }.start()
    }
}
