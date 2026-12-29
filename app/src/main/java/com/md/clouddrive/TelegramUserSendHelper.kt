package com.md.clouddrive

import android.app.Activity
import android.widget.Toast
import org.drinkless.tdlib.TdApi

/**
 * Direct Send to Any Telegram User by Phone Number or @username (v26.0):
 * - Resolves phone numbers via SearchUserByPhoneNumber (+ ImportContacts fallback)
 * - Resolves @usernames via SearchPublicChat
 * - Confirms resolved Telegram user name before forwarding copy directly to their private chat
 */
object TelegramUserSendHelper {

    fun promptAndSend(
        activity: Activity,
        srcChatId: Long,
        messageIds: LongArray,
        label: String
    ) {
        if (srcChatId == 0L || messageIds.isEmpty()) {
            PremiumToast.make(activity, "Cloud file required to send via Telegram", Toast.LENGTH_SHORT).show()
            return
        }
        PremiumSheet.showInput(
            activity,
            "Send to Telegram User",
            "Enter phone number (with country code, e.g. +88017…) or @username",
            "+88017XXXXXXXX or @username",
            "",
            "Find User"
        ) { raw ->
            val query = raw.trim()
            if (query.length < 3) {
                PremiumToast.make(activity, "Enter a valid phone number or @username", Toast.LENGTH_SHORT).show()
                return@showInput
            }
            PremiumToast.make(activity, "Searching Telegram user…", Toast.LENGTH_SHORT).show()
            Thread {
                try {
                    var targetChatId = 0L
                    var targetName = query

                    val isUsername = query.startsWith("@") || query.any { it.isLetter() }
                    if (isUsername) {
                        val uname = query.removePrefix("@").trim()
                        val chat = Td.cast<TdApi.Chat>(
                            Td.sendSync(TdApi.SearchPublicChat().apply { username = uname }, 15)
                        )
                        if (chat != null) {
                            targetChatId = chat.id
                            targetName = "${chat.title} (@$uname)"
                        }
                    } else {
                        val cleanPhone = query.replace(Regex("[\\s\\-()]"), "")
                        var user = Td.cast<TdApi.User>(
                            Td.sendSync(TdApi.SearchUserByPhoneNumber().apply { phoneNumber = cleanPhone }, 15)
                        )
                        if (user == null) {
                            val imported = Td.cast<TdApi.ImportedContacts>(
                                Td.sendSync(TdApi.ImportContacts().apply {
                                    contacts = arrayOf(TdApi.ImportedContact().apply {
                                        phoneNumber = cleanPhone
                                        firstName = cleanPhone
                                    })
                                }, 15)
                            )
                            val uid = imported?.userIds?.firstOrNull { it != 0L } ?: 0L
                            if (uid != 0L) {
                                user = Td.cast<TdApi.User>(Td.sendSync(TdApi.GetUser(uid), 10))
                            }
                        }
                        if (user != null && user.id != 0L) {
                            val priv = Td.cast<TdApi.Chat>(
                                Td.sendSync(TdApi.CreatePrivateChat().apply {
                                    userId = user.id
                                    force = false
                                }, 15)
                            )
                            if (priv != null) {
                                targetChatId = priv.id
                                val full = listOf(user.firstName, user.lastName)
                                    .filter { !it.isNullOrBlank() }
                                    .joinToString(" ")
                                    .ifBlank { cleanPhone }
                                targetName = "$full ($cleanPhone)"
                            }
                        }
                    }

                    activity.runOnUiThread {
                        if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                        if (targetChatId == 0L) {
                            PremiumToast.make(
                                activity,
                                "No Telegram user found for \"$query\". Include country code (e.g. +880…).",
                                Toast.LENGTH_LONG
                            ).show()
                            return@runOnUiThread
                        }
                        PremiumSheet.showConfirm(
                            activity,
                            "Send to $targetName?",
                            "Send $label directly to this Telegram user.",
                            "✈️",
                            "Send Now",
                            isDanger = false
                        ) {
                            Thread {
                                val res = Td.sendSync(TdApi.ForwardMessages().apply {
                                    chatId = targetChatId
                                    fromChatId = srcChatId
                                    this.messageIds = messageIds
                                    sendCopy = true
                                }, 25)
                                activity.runOnUiThread {
                                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                                    if (res is TdApi.Error || res == null) {
                                        PremiumToast.make(
                                            activity,
                                            (res as? TdApi.Error)?.message ?: "Failed to send",
                                            Toast.LENGTH_LONG
                                        ).show()
                                    } else {
                                        PremiumToast.make(
                                            activity,
                                            "Sent directly to $targetName",
                                            Toast.LENGTH_LONG
                                        ).show()
                                    }
                                }
                            }.start()
                        }
                    }
                } catch (e: Exception) {
                    activity.runOnUiThread {
                        if (!activity.isFinishing && !activity.isDestroyed) {
                            PremiumToast.make(activity, "Search failed: ${e.message}", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }.start()
        }
    }
}
