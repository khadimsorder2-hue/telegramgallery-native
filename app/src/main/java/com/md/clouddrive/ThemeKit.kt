package com.md.clouddrive

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate

/**
 * Applies the persisted theme mode (system / light / dark / amoled-as-dark).
 * Used at app start and by the FAB theme toggle + Settings.
 */
object ThemeKit {

    fun apply(ctx: Context) {
        val mode = when (Prefs.theme(ctx)) {
            1 -> AppCompatDelegate.MODE_NIGHT_NO            // light
            2, 3 -> AppCompatDelegate.MODE_NIGHT_YES        // dark / amoled
            else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        }
        if (AppCompatDelegate.getDefaultNightMode() != mode) {
            AppCompatDelegate.setDefaultNightMode(mode)
        }
    }

    /** Toggle between light and dark (FAB menu first item). */
    fun toggle(ctx: Context) {
        val next = if (Prefs.theme(ctx) == 1) 2 else 1
        Prefs.setTheme(ctx, next)
        apply(ctx)
    }

    /** Toggle label/icon for the FAB row: shows what you switch TO. */
    fun toggleLabel(ctx: Context): Int =
        if (Prefs.theme(ctx) == 1) R.string.theme_dark else R.string.theme_light

    fun toggleIcon(ctx: Context): Int =
        if (Prefs.theme(ctx) == 1) R.drawable.ic_moon else R.drawable.ic_sun
}
