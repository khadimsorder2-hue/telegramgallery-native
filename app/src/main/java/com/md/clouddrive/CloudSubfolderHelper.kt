package com.md.clouddrive

import android.content.Context
import org.drinkless.tdlib.TdApi

/**
 * Nested Virtual Subfolder Engine for Private Telegram Channels (v35.6).
 *
 * Uses a clean caption-path convention: `[dir:/Parent/Child]`
 * - Works on ALL private Telegram channels, Saved Messages, and imported channels.
 * - Unlimited nesting depth (`Trips/2027/CoxsBazar`).
 * - Auto-syncs across devices directly from Telegram message captions.
 * - 100% backward-compatible with legacy `#sub_<Name>` captions & Prefs.subFolders.
 * - Supports 0-byte instant Move-to-Subfolder via TdApi.EditMessageCaption.
 */
object CloudSubfolderHelper {

    private val DIR_TAG_REGEX = Regex("\\[dir:/([^\\]\\r\\n]+)\\]", RegexOption.IGNORE_CASE)
    private val LEGACY_SUB_REGEX = Regex("(?i)#sub_([\\w\\-]+)")

    /** Normalizes a subfolder path like "/Trips//2027/" -> "Trips/2027". */
    fun normalizePath(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return raw.trim()
            .replace('\\', '/')
            .replace("[", "")
            .replace("]", "")
            .replace("#", "")
            .split('/')
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != "." && it != ".." }
            .joinToString("/")
    }

    /** Returns the caption tag `[dir:/Path/Sub]` or empty string if root. */
    fun buildDirTag(path: String?): String {
        val norm = normalizePath(path)
        return if (norm.isEmpty()) "" else "[dir:/$norm]"
    }

    /** Extracts the normalized subfolder path from a Telegram message caption (or null if root). */
    fun extractPath(caption: String?): String? {
        if (caption.isNullOrBlank()) return null
        val m = DIR_TAG_REGEX.find(caption)
        if (m != null) {
            val norm = normalizePath(m.groupValues[1])
            if (norm.isNotEmpty()) return norm
        }
        val leg = LEGACY_SUB_REGEX.find(caption)
        if (leg != null) {
            val norm = normalizePath(leg.groupValues[1].replace('_', ' '))
            if (norm.isNotEmpty()) return norm
        }
        return null
    }

    /** Returns caption without `[dir:/...]` tag for cleaner UI display. */
    fun stripDirTag(caption: String?): String {
        if (caption.isNullOrBlank()) return ""
        return DIR_TAG_REGEX.replace(caption, "").replace(Regex("\\s{2,}"), " ").trim()
    }

    /** Replaces or removes the subfolder tag on an existing caption while keeping user text & hashtags. */
    fun applySubfolderToCaption(existingCaption: String?, targetPath: String?): String {
        val cleaned = DIR_TAG_REGEX.replace(existingCaption.orEmpty(), "")
            .let { LEGACY_SUB_REGEX.replace(it, "") }
            .replace(Regex("\\s{2,}"), " ")
            .trim()
        val tag = buildDirTag(targetPath)
        return when {
            tag.isEmpty() -> cleaned
            cleaned.isEmpty() -> tag
            else -> "$tag $cleaned"
        }
    }

    /** Returns parent path of "A/B/C" -> "A/B", or null for top-level "A". */
    fun parentPath(path: String?): String? {
        val norm = normalizePath(path)
        val idx = norm.lastIndexOf('/')
        return if (idx <= 0) null else norm.substring(0, idx)
    }

    /** Returns leaf folder name of "A/B/C" -> "C". */
    fun leafName(path: String): String {
        val norm = normalizePath(path)
        return norm.substringAfterLast('/', norm)
    }

    /** Combines current active path + new child name cleanly. */
    fun childPath(currentPath: String?, childName: String): String {
        val cleanChild = normalizePath(childName)
        if (cleanChild.isEmpty()) return normalizePath(currentPath)
        val cur = normalizePath(currentPath)
        return if (cur.isEmpty()) cleanChild else "$cur/$cleanChild"
    }

    /**
     * Merges locally saved subfolders with all `[dir:/...]` paths auto-discovered from
     * loaded Telegram messages (including ancestor segments), sorted alphabetically.
     */
    fun discoverAllSubfolders(ctx: Context, chatId: Long, items: List<Media.Item>): List<String> {
        val map = LinkedHashMap<String, String>() // lowercase -> canonical
        fun addWithAncestors(raw: String) {
            val norm = normalizePath(raw)
            if (norm.isEmpty()) return
            val parts = norm.split('/')
            val sb = StringBuilder()
            for (p in parts) {
                if (sb.isNotEmpty()) sb.append('/')
                sb.append(p)
                val full = sb.toString()
                map.putIfAbsent(full.lowercase(), full)
            }
        }
        for (saved in Prefs.subFolders(ctx, chatId)) {
            addWithAncestors(saved)
        }
        for (it in items) {
            val p = extractPath(it.caption)
            if (p != null) addWithAncestors(p)
        }
        return map.values.sortedWith(String.CASE_INSENSITIVE_ORDER)
    }

    /** Returns immediate child subfolder paths under `currentPath` (null = channel root). */
    fun directChildren(allPaths: List<String>, currentPath: String?): List<String> {
        val cur = normalizePath(currentPath)
        val curLower = cur.lowercase()
        val out = LinkedHashMap<String, String>()
        for (p in allPaths) {
            val norm = normalizePath(p)
            if (norm.isEmpty()) continue
            if (cur.isEmpty()) {
                val top = norm.substringBefore('/')
                out.putIfAbsent(top.lowercase(), top)
            } else {
                val prefix = "$curLower/"
                if (norm.lowercase().startsWith(prefix)) {
                    val rest = norm.substring(cur.length + 1)
                    val nextSeg = rest.substringBefore('/')
                    val full = "$cur/$nextSeg"
                    out.putIfAbsent(full.lowercase(), full)
                }
            }
        }
        return out.values.sortedWith(String.CASE_INSENSITIVE_ORDER)
    }

    /**
     * Checks whether a Media.Item belongs inside `activePath` (including nested child folders
     * unless `includeDescendants` is false), plus backward-compat for legacy `#sub_` & filename match.
     */
    fun matchesFolder(item: Media.Item, activePath: String?, includeDescendants: Boolean = true): Boolean {
        val active = normalizePath(activePath)
        if (active.isEmpty()) return true
        val activeLower = active.lowercase()
        val itemPath = extractPath(item.caption)?.lowercase()
        if (itemPath != null) {
            if (itemPath == activeLower) return true
            if (includeDescendants && itemPath.startsWith("$activeLower/")) return true
        }
        // Backward compatibility for legacy #sub_<name> or caption/filename match on top-level folders
        if (!activeLower.contains('/')) {
            val legacyTag = "#sub_${activeLower.replace(' ', '_')}"
            val capLower = item.caption.lowercase()
            if (capLower.contains(legacyTag)) return true
        }
        return false
    }

    /**
     * 0-Byte Instant Move to Subfolder using TDLib EditMessageCaption.
     * Runs on a background thread and invokes `onDone` with count + map of messageId -> newCaption.
     */
    fun moveMessagesToSubfolder(
        ctx: Context,
        chatId: Long,
        items: List<Media.Item>,
        targetPath: String?,
        onDone: (updatedCount: Int, updatedCaptions: Map<Long, String>) -> Unit
    ) {
        val normTarget = normalizePath(targetPath).ifEmpty { null }
        if (normTarget != null) {
            Prefs.addSubFolder(ctx, chatId, normTarget)
        }
        Thread {
            val updated = HashMap<Long, String>()
            var okCount = 0
            for (item in items) {
                val newCap = applySubfolderToCaption(item.caption, normTarget)
                val targetChatId = if (item.chatId != 0L) item.chatId else chatId
                val res = Td.sendSync(TdApi.EditMessageCaption().apply {
                    this.chatId = targetChatId
                    this.messageId = item.messageId
                    this.caption = TdApi.FormattedText(newCap, emptyArray())
                }, 15)
                if (res !is TdApi.Error) {
                    okCount++
                    updated[item.messageId] = newCap
                }
            }
            Td.mainHandler.post { onDone(okCount, updated) }
        }.start()
    }

    /** Returns (fileCount, totalBytes) inside a subfolder including nested children. */
    fun statsForSubfolder(items: List<Media.Item>, subPath: String): Pair<Int, Long> {
        var cnt = 0
        var bytes = 0L
        for (it in items) {
            if (matchesFolder(it, subPath, includeDescendants = true)) {
                cnt++
                bytes += it.sizeBytes()
            }
        }
        return cnt to bytes
    }

    /**
     * 0-byte instant Subfolder Rename: updates `[dir:/oldPath]` (and any nested `[dir:/oldPath/...]`)
     * to `[dir:/newPath]` via TdApi.EditMessageCaption and syncs saved Prefs subfolders.
     */
    fun renameSubfolder(
        ctx: Context,
        chatId: Long,
        oldPath: String,
        newLeafName: String,
        allItems: List<Media.Item>,
        onDone: (Int, String) -> Unit
    ) {
        val normOld = normalizePath(oldPath)
        val cleanLeaf = normalizePath(newLeafName).replace("/", "")
        if (normOld.isEmpty() || cleanLeaf.isEmpty()) {
            onDone(0, normOld)
            return
        }
        val parent = parentPath(normOld)
        val normNew = childPath(parent, cleanLeaf)
        if (normNew.equals(normOld, ignoreCase = true)) {
            onDone(0, normNew)
            return
        }

        // Update Prefs stored subfolders
        val existingSaved = Prefs.subFolders(ctx, chatId)
        for (p in existingSaved) {
            val np = normalizePath(p)
            if (np.equals(normOld, ignoreCase = true)) {
                Prefs.removeSubFolder(ctx, chatId, p)
                Prefs.addSubFolder(ctx, chatId, normNew)
            } else if (np.startsWith("$normOld/", ignoreCase = true)) {
                val suffix = np.substring(normOld.length)
                Prefs.removeSubFolder(ctx, chatId, p)
                Prefs.addSubFolder(ctx, chatId, normNew + suffix)
            }
        }
        Prefs.addSubFolder(ctx, chatId, normNew)

        val targets = allItems.filter { matchesFolder(it, normOld, includeDescendants = true) }
        if (targets.isEmpty()) {
            onDone(0, normNew)
            return
        }

        var remaining = targets.size
        var updated = 0
        for (item in targets) {
            val cur = extractPath(item.caption) ?: normOld
            val nextSub = if (cur.equals(normOld, ignoreCase = true)) {
                normNew
            } else if (cur.startsWith("$normOld/", ignoreCase = true)) {
                normNew + cur.substring(normOld.length)
            } else {
                normNew
            }
            val newCap = applySubfolderToCaption(item.caption, nextSub)
            val req = TdApi.EditMessageCaption().apply {
                this.chatId = chatId
                this.messageId = item.messageId
                this.caption = TdApi.FormattedText().apply { text = newCap }
            }
            Td.send(req) { res ->
                if (res !is TdApi.Error) updated++
                remaining--
                if (remaining <= 0) onDone(updated, normNew)
            }
        }
    }

    fun extractSubFolderFromCaption(caption: String?): String {
        if (caption.isNullOrBlank()) return ""
        val m = Regex("""\[dir:/([^\]]+)\]""").find(caption) ?: return ""
        return normalizePath(m.groupValues[1])
    }
}
