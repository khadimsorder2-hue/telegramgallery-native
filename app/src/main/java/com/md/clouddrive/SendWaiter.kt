package com.md.clouddrive

import org.drinkless.tdlib.TdApi

/**
 * Matches TDLib send results to our message. A result can arrive on TDLib's thread before
 * SendMessage has returned the temporary id, so early results are kept until bind() is called.
 */
class SendWaiter(private val onResult: (Boolean, TdApi.Error?) -> Unit) : (TdApi.Object) -> Unit {
    private var boundId = 0L
    private val early = HashMap<Long, TdApi.Object>()

    @Synchronized
    override fun invoke(obj: TdApi.Object) {
        val oldId = when (obj) {
            is TdApi.UpdateMessageSendSucceeded -> obj.oldMessageId
            is TdApi.UpdateMessageSendFailed -> obj.oldMessageId
            else -> return
        }
        if (boundId == 0L) early[oldId] = obj else if (oldId == boundId) deliver(obj)
    }

    @Synchronized
    fun bind(messageId: Long) {
        boundId = messageId
        early.remove(messageId)?.let { deliver(it) }
        early.clear()
    }

    private fun deliver(obj: TdApi.Object) {
        if (obj is TdApi.UpdateMessageSendFailed) onResult(false, obj.error) else onResult(true, null)
    }
}
