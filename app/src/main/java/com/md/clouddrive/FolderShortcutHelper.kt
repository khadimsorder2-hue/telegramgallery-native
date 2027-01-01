package com.md.clouddrive

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.widget.Toast
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat

/**
 * Pins any Telegram Cloud Folder directly onto the Android Home Screen (v35.7).
 */
object FolderShortcutHelper {

    fun pinFolderShortcut(ctx: Context, folder: Prefs.CloudFolder) {
        if (!ShortcutManagerCompat.isRequestPinShortcutSupported(ctx)) {
            PremiumToast.make(ctx, "Launcher does not support pinned shortcuts", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(ctx, FolderTabsActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            putExtra("chatId", folder.chatId)
            putExtra("title", folder.title)
            putExtra("isSaved", folder.chatId == 0L)
        }
        val iconBmp = renderBadgeBitmap(folder.emoji.ifBlank { "📁" }, folder.colorHex)
        val info = ShortcutInfoCompat.Builder(ctx, "tc_folder_${folder.chatId}")
            .setShortLabel(folder.title.take(18))
            .setLongLabel("${folder.title} • TeleCloud")
            .setIcon(IconCompat.createWithBitmap(iconBmp))
            .setIntent(intent)
            .build()
        ShortcutManagerCompat.requestPinShortcut(ctx, info, null)
        PremiumToast.make(ctx, "Pinned \"${folder.title}\" to Home Screen", Toast.LENGTH_SHORT).show()
    }

    private fun renderBadgeBitmap(emoji: String, colorHex: String): Bitmap {
        val size = 192
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val bg = try { Color.parseColor(colorHex) } catch (_: Exception) { Color.parseColor("#2AABEE") }
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = bg }
        canvas.drawRoundRect(RectF(8f, 8f, size - 8f, size - 8f), 46f, 46f, p)
        val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 92f
            textAlign = Paint.Align.CENTER
            color = Color.WHITE
        }
        val y = (size / 2f) - ((tp.descent() + tp.ascent()) / 2f)
        canvas.drawText(emoji, size / 2f, y, tp)
        return bmp
    }
}
