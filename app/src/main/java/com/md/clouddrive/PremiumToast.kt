package com.md.clouddrive

import android.app.ActivityManager
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.TextView
import android.widget.Toast

/**
 * Premium branded toast — soft elevated surface, no hard border.
 */
object PremiumToast {
    fun make(ctx: Context, resId: Int, duration: Int): Toast =
        make(ctx, ctx.getText(resId), duration)

    fun make(ctx: Context, message: CharSequence?, duration: Int): Toast {
        val text: CharSequence = message ?: ""
        val state = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(state)
        if (state.importance != ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND) {
            return Toast.makeText(ctx, text, duration)
        }
        val d = ctx.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val light = ThemeHelper.isLight(ctx)
        val view = TextView(ctx.applicationContext).apply {
            this.text = text
            setTextColor(if (light) ThemeHelper.TEXT_PRIMARY_LIGHT else Color.WHITE)
            textSize = 14f
            maxLines = 4
            maxWidth = dp(320)
            setPadding(dp(20), dp(14), dp(20), dp(14))
            background = GradientDrawable().apply {
                if (light) {
                    setColor(0xF8FFFFFF.toInt())
                    setStroke(dp(1), ThemeHelper.BORDER_LIGHT)
                } else {
                    colors = intArrayOf(0xF21A2535.toInt(), 0xF0121A26.toInt())
                    orientation = GradientDrawable.Orientation.TL_BR
                }
                cornerRadius = 24 * d
            }
            elevation = 8 * d
        }
        @Suppress("DEPRECATION")
        return Toast(ctx.applicationContext).apply {
            this.duration = duration
            this.view = view
            setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, dp(100))
        }
    }
}
