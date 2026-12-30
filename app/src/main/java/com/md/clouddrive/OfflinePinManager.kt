package com.md.clouddrive

import android.content.Context
import org.drinkless.tdlib.TdApi

/**
 * 1-Tap "Keep Folder Offline" Manager (v35.3):
 * - Pins a Cloud Folder for offline availability
 * - Background caches recent files via TDLib up to a 500 MB safety cap
 */
object OfflinePinManager {

    private const val PREF = "telecloud_offline_pins_v353"
    private const val K_PINS = "pinned_chat_ids"
    private const val MAX_CACHE_BYTES = 500L * 1024L * 1024L // 500 MB safety cap

    fun isPinned(ctx: Context, chatId: Long): Boolean {
        val sp = ctx.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val set = sp.getStringSet(K_PINS, emptySet()) ?: emptySet()
        return set.contains(chatId.toString())
    }

    fun togglePin(ctx: Context, chatId: Long): Boolean {
        val sp = ctx.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val next = (sp.getStringSet(K_PINS, emptySet()) ?: emptySet()).toMutableSet()
        val key = chatId.toString()
        val nowPinned = if (next.contains(key)) {
            next.remove(key)
            false
        } else {
            next.add(key)
            true
        }
        sp.edit().putStringSet(K_PINS, next).apply()
        if (nowPinned) {
            prefetchFolderAsync(chatId)
        }
        return nowPinned
    }

    fun prefetchFolderAsync(chatId: Long) {
        if (chatId == 0L) return
        Thread {
            try {
                if (!Td.ensureReady(10)) return@Thread
                val res = Td.sendSync(TdApi.GetChatHistory(chatId, 0L, 0, 60, false), 15)
                val msgs = Td.cast<TdApi.Messages>(res)?.messages ?: return@Thread
                var queuedBytes = 0L
                for (m in msgs) {
                    val file = extractMainFile(m) ?: continue
                    val sz = file.expectedSize.takeIf { it > 0L } ?: file.size
                    if (file.local?.isDownloadingCompleted == true) continue
                    if (queuedBytes + sz > MAX_CACHE_BYTES) break
                    queuedBytes += sz
                    Td.send(TdApi.DownloadFile(file.id, 4, 0, 0, false))
                }
            } catch (_: Exception) {}
        }.start()
    }

    private fun extractMainFile(m: TdApi.Message): TdApi.File? {
        return when (val c = m.content) {
            is TdApi.MessagePhoto -> c.photo.sizes.maxByOrNull { it.width * it.height }?.photo
            is TdApi.MessageVideo -> c.video.video
            is TdApi.MessageDocument -> c.document.document
            is TdApi.MessageAudio -> c.audio.audio
            is TdApi.MessageVoiceNote -> c.voiceNote.voice
            else -> null
        }
    }
}
