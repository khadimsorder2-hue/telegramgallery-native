package com.md.clouddrive

import android.content.Context
import org.drinkless.tdlib.TdApi

/**
 * Trash / Recycle Bin manager (v11.0):
 * - Creates or reuses a hidden private channel titled "TeleCloud Trash"
 * - Moves deleted messages into Trash before removing from the source folder
 * - Supports 1-tap Restore to any folder and 30-day auto-purge
 */
object TrashHelper {

    private const val TRASH_TITLE = "TeleCloud Trash"
    private const val THIRTY_DAYS_SEC = 30L * 24L * 3600L

    fun ensureTrashChat(ctx: Context): Long {
        val cached = Prefs.trashChatId(ctx)
        if (cached != 0L) {
            val check = Td.sendSync(TdApi.GetChat(cached), 10)
            if (check is TdApi.Chat) return cached
        }

        // Search existing chats for "TeleCloud Trash"
        val chatsRes = Td.cast<TdApi.Chats>(Td.sendSync(TdApi.GetChats(TdApi.ChatListMain(), 100), 15))
        if (chatsRes != null) {
            for (cid in chatsRes.chatIds) {
                val c = Td.cast<TdApi.Chat>(Td.sendSync(TdApi.GetChat(cid), 5)) ?: continue
                if (c.title == TRASH_TITLE) {
                    Prefs.setTrashChatId(ctx, c.id)
                    return c.id
                }
            }
        }

        // Create private channel for Trash
        val create = TdApi.CreateNewSupergroupChat(
            TRASH_TITLE,
            false,
            true,
            "TeleCloud Recycle Bin — deleted items are kept for 30 days",
            null,
            0,
            false
        )
        val created = Td.cast<TdApi.Chat>(Td.sendSync(create, 20))
        if (created != null && created.id != 0L) {
            Prefs.setTrashChatId(ctx, created.id)
            return created.id
        }
        return 0L
    }

    /** Moves messages to Trash channel, then removes them from source chat. */
    fun moveToTrash(ctx: Context, fromChatId: Long, messageIds: LongArray): Boolean {
        if (messageIds.isEmpty()) return false
        val trashId = ensureTrashChat(ctx)
        if (trashId == 0L || trashId == fromChatId) return false

        val fwd = TdApi.ForwardMessages().apply {
            chatId = trashId
            this.fromChatId = fromChatId
            this.messageIds = messageIds
            sendCopy = false
            removeCaption = false
        }
        val res = Td.sendSync(fwd, 25)
        if (res is TdApi.Messages) {
            Td.sendSync(TdApi.DeleteMessages(fromChatId, messageIds, true), 15)
            return true
        }
        return false
    }

    /** Restores messages from Trash back to destination chat (default Saved Messages). */
    fun restoreFromTrash(ctx: Context, destChatId: Long, messageIds: LongArray): Boolean {
        val trashId = Prefs.trashChatId(ctx)
        if (trashId == 0L || messageIds.isEmpty()) return false
        val target = if (destChatId == 0L) Td.ensureSavedMessagesChat() else destChatId
        if (target == 0L) return false

        val fwd = TdApi.ForwardMessages().apply {
            chatId = target
            fromChatId = trashId
            this.messageIds = messageIds
            sendCopy = true
            removeCaption = false
        }
        val res = Td.sendSync(fwd, 25)
        if (res is TdApi.Messages) {
            Td.sendSync(TdApi.DeleteMessages(trashId, messageIds, true), 15)
            return true
        }
        return false
    }

    /** Permanently deletes Trash items older than 30 days. */
    fun purgeExpiredAsync(ctx: Context) {
        val trashId = Prefs.trashChatId(ctx)
        if (trashId == 0L) return
        Thread {
            try {
                val nowSec = System.currentTimeMillis() / 1000L
                val cutoff = nowSec - THIRTY_DAYS_SEC
                val hist = Td.cast<TdApi.Messages>(
                    Td.sendSync(TdApi.GetChatHistory(trashId, 0L, 0, 100, false), 15)
                ) ?: return@Thread
                val expired = hist.messages
                    ?.filter { it != null && it.date > 0 && it.date < cutoff }
                    ?.map { it.id }
                    ?.toLongArray() ?: LongArray(0)
                if (expired.isNotEmpty()) {
                    Td.sendSync(TdApi.DeleteMessages(trashId, expired, true), 15)
                }
            } catch (_: Exception) {}
        }.start()
    }
}
