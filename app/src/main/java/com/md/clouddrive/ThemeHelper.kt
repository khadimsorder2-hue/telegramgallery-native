package com.md.clouddrive

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.view.WindowInsetsControllerCompat
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.card.MaterialCardView
import com.google.android.material.floatingactionbutton.FloatingActionButton

/**
 * Lightweight native Dark / Light Theme engine (v34.5).
 * Keeps full-screen media viewers black while cleanly adapting all app screens,
 * cards, toolbars, inputs, floating nav, and RecyclerView items in Light Mode.
 */
object ThemeHelper {

    const val BG_LIGHT = 0xFFF4F7FB.toInt()
    const val SURFACE_LIGHT = 0xFFFFFFFF.toInt()
    const val SURFACE_TONAL_LIGHT = 0xFFE9EFF7.toInt()
    const val BORDER_LIGHT = 0xFFDCE4EF.toInt()
    const val TEXT_PRIMARY_LIGHT = 0xFF0F172A.toInt()
    const val TEXT_SECONDARY_LIGHT = 0xFF475569.toInt()
    const val ICON_LIGHT = 0xFF1E293B.toInt()

    private val ATTACH_HOOK_TAG = "tc_light_rv_hook".hashCode()

    private val ALWAYS_DARK_ACTIVITIES = setOf(
        "ViewerActivity",
        "LocalMediaViewerActivity",
        "PhotoCompareActivity",
        "SplashActivity",
        "DocScannerActivity",
        "VideoTrimmerActivity",
        "PhotoEditorActivity"
    )

    private val DARK_BG_COLORS = setOf(
        0xFF0B111A.toInt(),
        0xFF070B12.toInt(),
        0xFF0A1018.toInt(),
        0xFF0B121B.toInt(),
        0xFF0E1621.toInt(),
        0xFF101A26.toInt(),
        0xFF111B27.toInt(),
        0xFF121A26.toInt(),
        0xFF121C28.toInt(),
        0xFF151D2A.toInt(),
        0xFF15202B.toInt(),
        0xFF182330.toInt(),
        0xFF1A2433.toInt(),
        0xFF000000.toInt()
    )

    fun isLight(ctx: Context): Boolean = Prefs.isLightTheme(ctx)

    fun accentColor(ctx: Context): Int {
        val hex = Prefs.accentColorHex(ctx)
        if (hex.equals("dynamic", ignoreCase = true) && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            return try {
                androidx.core.content.ContextCompat.getColor(ctx, android.R.color.system_accent1_500)
            } catch (_: Exception) {
                0xFF2AABEE.toInt()
            }
        }
        return try {
            Color.parseColor(hex)
        } catch (_: Exception) {
            0xFF2AABEE.toInt()
        }
    }

    fun applyLightToDialog(ctx: Context, root: View?) {
        if (root == null || !isLight(ctx)) return
        val d = ctx.resources.displayMetrics.density
        root.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(SURFACE_LIGHT)
            cornerRadii = floatArrayOf(24f * d, 24f * d, 24f * d, 24f * d, 0f, 0f, 0f, 0f)
        }
        applyLightTree(root, onAccentSurface = false)
    }

    fun applyNightMode(ctx: Context) {
        val mode = when (Prefs.theme(ctx)) {
            1 -> AppCompatDelegate.MODE_NIGHT_NO
            0 -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            else -> AppCompatDelegate.MODE_NIGHT_YES
        }
        if (AppCompatDelegate.getDefaultNightMode() != mode) {
            AppCompatDelegate.setDefaultNightMode(mode)
        }
    }

    fun isAlwaysDarkActivity(activity: Activity): Boolean =
        ALWAYS_DARK_ACTIVITIES.contains(activity.javaClass.simpleName)

    fun applySystemBars(activity: Activity) {
        val w = activity.window ?: return
        if (isAlwaysDarkActivity(activity)) return
        val light = isLight(activity)
        val ctrl = WindowInsetsControllerCompat(w, w.decorView)
        if (light) {
            w.statusBarColor = BG_LIGHT
            w.navigationBarColor = SURFACE_LIGHT
            ctrl.isAppearanceLightStatusBars = true
            ctrl.isAppearanceLightNavigationBars = true
        } else {
            val darkBg = if (Prefs.theme(activity) == 3) Color.BLACK else 0xFF0B111A.toInt()
            w.statusBarColor = darkBg
            w.navigationBarColor = darkBg
            ctrl.isAppearanceLightStatusBars = false
            ctrl.isAppearanceLightNavigationBars = false
        }
    }

    fun isAmoled(ctx: Context): Boolean = Prefs.theme(ctx) == 3

    fun applyActivitySkin(activity: Activity) {
        if (isAlwaysDarkActivity(activity)) return
        applySystemBars(activity)
        val content = activity.findViewById<View>(android.R.id.content) ?: return
        val accent = accentColor(activity)
        applyAccentToTree(content, accent, isLight(activity))
        if (isAmoled(activity)) {
            content.setBackgroundColor(Color.BLACK)
            applyAmoledTree(content)
            return
        }
        if (!isLight(activity)) return
        content.setBackgroundColor(BG_LIGHT)
        applyLightTree(content, onAccentSurface = false)
    }

    private fun applyAmoledTree(view: View?) {
        if (view == null) return
        val bg = view.background
        if (bg is ColorDrawable && DARK_BG_COLORS.contains(bg.color)) {
            view.setBackgroundColor(Color.BLACK)
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                applyAmoledTree(view.getChildAt(i))
            }
        }
    }

    private fun applyAccentToTree(view: View?, accent: Int, light: Boolean) {
        if (view == null) return
        when (view) {
            is FloatingActionButton -> view.backgroundTintList = ColorStateList.valueOf(accent)
            is SwipeRefreshLayout -> {
                view.setColorSchemeColors(accent, 0xFF00D4A8.toInt())
                view.setProgressBackgroundColorSchemeColor(if (light) SURFACE_LIGHT else 0xFF121C2A.toInt())
            }
            is ProgressBar -> {
                if (view.id == R.id.lfStorageBar || view.id == R.id.lfProgress) {
                    view.progressTintList = ColorStateList.valueOf(accent)
                    view.indeterminateTintList = ColorStateList.valueOf(accent)
                }
            }
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                applyAccentToTree(view.getChildAt(i), accent, light)
            }
        }
    }

    fun applyLightTree(view: View?, onAccentSurface: Boolean = false) {
        if (view == null) return
        if (view.id == R.id.fabGlassBackdrop) return

        val density = view.resources.displayMetrics.density
        val idName = safeIdName(view)

        // Never invert colors inside FAB, colored accent buttons, badges, or icon squircles
        val isAccentContainer = view is FloatingActionButton ||
            isColoredActionOrBadge(idName, view)

        val childOnAccent = onAccentSurface || isAccentContainer

        // 1. Background adaptation
        if (!isAccentContainer) {
            adaptBackground(view, idName, density)
        }

        // 2. Text adaptation
        if (view is TextView && !childOnAccent) {
            adaptTextColors(view, idName)
        }

        // 3. Icon tint adaptation
        if (view is ImageView && !childOnAccent && !isThumbnailOrPhoto(idName)) {
            adaptImageTint(view, idName)
        }

        // 4. Hook RecyclerViews so dynamically bound items also get light skin
        if (view is RecyclerView && view.getTag(ATTACH_HOOK_TAG) != true) {
            view.setTag(ATTACH_HOOK_TAG, true)
            view.addOnChildAttachStateChangeListener(object : RecyclerView.OnChildAttachStateChangeListener {
                override fun onChildViewAttachedToWindow(child: View) {
                    if (isLight(child.context)) {
                        applyLightTree(child, onAccentSurface = false)
                    }
                }
                override fun onChildViewDetachedFromWindow(child: View) {}
            })
        }

        // 5. Recurse into children
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                applyLightTree(view.getChildAt(i), childOnAccent)
            }
        }
    }

    private fun safeIdName(view: View): String {
        val id = view.id
        if (id == View.NO_ID) return ""
        return try {
            view.resources.getResourceEntryName(id)
        } catch (_: Exception) {
            ""
        }
    }

    private fun isColoredActionOrBadge(idName: String, view: View): Boolean {
        val lower = idName.lowercase()
        if (lower.contains("badge") ||
            lower.contains("iconcircle") ||
            lower.contains("iconbg") ||
            lower.contains("tileicon") ||
            lower.contains("cardicon") ||
            lower.contains("avatar") ||
            lower.contains("playbadge") ||
            lower.contains("uploaded") ||
            lower.contains("selectcheck") ||
            lower.contains("selectbox") ||
            lower.contains("checkwrap") ||
            lower.contains("batchupload") ||
            lower.contains("permgrant") ||
            lower.contains("pastehere") ||
            lower.contains("fab") ||
            lower.contains("speeddial")
        ) {
            return true
        }
        val tint = view.backgroundTintList?.defaultColor
        if (tint != null && isSaturatedColor(tint)) return true
        return false
    }

    private fun isThumbnailOrPhoto(idName: String): Boolean {
        val lower = idName.lowercase()
        return lower.contains("thumb") || lower.contains("photo") || lower.contains("image") ||
            lower.contains("preview") || lower.contains("cover") || lower.contains("lficon") || lower.contains("ogicon") || lower.contains("aficon") || lower.contains("zipentryicon") || lower.contains("fileicon")
    }

    private fun adaptBackground(view: View, idName: String, density: Float) {
        val lower = idName.lowercase()

        // Explicit well-known containers
        when (idName) {
            "mainRoot", "mainContentRoot" -> {
                view.setBackgroundColor(BG_LIGHT)
                return
            }
            "floatingNavBar" -> {
                view.background = roundedRect(SURFACE_LIGHT, 28f * density)
                return
            }
            "homeStorageSummaryCard", "liveTransferCard", "lfPermBanner", "lfPasteBar", "aiGalleryBanner" -> {
                view.background = roundedRect(SURFACE_LIGHT, 20f * density)
                return
            }
            "homeSearchBar", "searchBar" -> {
                view.background = roundedRect(SURFACE_TONAL_LIGHT, 22f * density)
                return
            }
            "searchToggleBtn", "settingsBtn" -> {
                view.background = roundedRect(SURFACE_LIGHT, 20f * density)
                return
            }
            "albumHeaderRoot" -> {
                view.setBackgroundColor(Color.TRANSPARENT)
                return
            }
            "lfSelectionDock", "selectionBar", "lfScrollTopPill", "scrollTopPill" -> {
                view.background = roundedRect(SURFACE_LIGHT, 22f * density)
                return
            }
            "homeSummaryPctBadge", "storageLivePill", "lfSelectAllBtn", "lfPasteCancelBtn",
            "albumSelectAllBtn", "albumDownloadAllBtn", "albumCollapseBtn" -> {
                view.background = roundedRect(SURFACE_TONAL_LIGHT, 16f * density)
                return
            }
        }

        if (view is MaterialCardView) {
            val bg = view.cardBackgroundColor.defaultColor
            if (isDarkColor(bg) && bg != Color.TRANSPARENT) {
                view.setCardBackgroundColor(SURFACE_LIGHT)
                if (view.strokeWidth > 0) {
                    view.strokeColor = BORDER_LIGHT
                }
            }
            return
        }

        val bg = view.background ?: return
        if (bg is ColorDrawable) {
            val c = bg.color
            if (c in DARK_BG_COLORS || (Color.alpha(c) >= 220 && isDarkColor(c))) {
                view.setBackgroundColor(if (lower.contains("card") || lower.contains("row") || lower.contains("toolbar")) SURFACE_LIGHT else BG_LIGHT)
            }
            return
        }

        // Handle dark drawable resources by matching container roles
        if (lower.contains("search") && view is ViewGroup) {
            view.background = roundedRect(SURFACE_TONAL_LIGHT, 20f * density)
        } else if (lower.contains("card") || lower.contains("storageact") || lower.contains("row") || lower.contains("panel") || lower.contains("banner")) {
            if (bg is GradientDrawable) {
                view.background = roundedRect(SURFACE_LIGHT, 16f * density)
            }
        } else if (bg is GradientDrawable && isDarkGradientContainer(view, lower)) {
            view.background = ColorDrawable(BG_LIGHT)
        }
    }

    private fun isDarkGradientContainer(view: View, lower: String): Boolean {
        if (view.parent != null && view.id == View.NO_ID) {
            val p = view.parent
            if (p is View && p.id == android.R.id.content) return true
        }
        return lower.contains("root") || lower.contains("toolbar") || lower.contains("header")
    }

    private fun adaptTextColors(tv: TextView, idName: String) {
        val c = tv.currentTextColor
        val alpha = Color.alpha(c)
        if (alpha == 0) return

        // Preserve saturated accent colors (blue, green, amber, red, purple)
        if (isSaturatedColor(c)) return

        val lum = luminance(c)
        if (lum > 0.72) {
            // White / bright text on dark background -> primary or secondary dark text on light background
            tv.setTextColor(if (alpha >= 230) TEXT_PRIMARY_LIGHT else TEXT_SECONDARY_LIGHT)
        } else if (lum > 0.45 && alpha < 235) {
            tv.setTextColor(TEXT_SECONDARY_LIGHT)
        } else if (c == 0xFF8B9CB0.toInt() || c == 0xFFCBD5E1.toInt() || c == 0xFFB8C7D9.toInt() || c == 0xFF94A3B8.toInt()) {
            tv.setTextColor(TEXT_SECONDARY_LIGHT)
        }

        if (tv is EditText) {
            val hc = tv.currentHintTextColor
            if (luminance(hc) > 0.5 || Color.alpha(hc) < 200) {
                tv.setHintTextColor(0xFF64748B.toInt())
            }
        }
    }

    private fun adaptImageTint(iv: ImageView, idName: String) {
        val tint = iv.imageTintList?.defaultColor ?: return
        if (isSaturatedColor(tint)) return
        if (luminance(tint) > 0.65) {
            val alpha = Color.alpha(tint)
            iv.imageTintList = ColorStateList.valueOf(
                if (alpha >= 200) ICON_LIGHT else TEXT_SECONDARY_LIGHT
            )
        }
    }

    fun roundedRect(fill: Int, radiusPx: Float, strokeColor: Int = 0, strokeWidthPx: Int = 0): Drawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(fill)
            if (strokeWidthPx > 0) setStroke(strokeWidthPx, strokeColor)
        }
    }

    private fun luminance(color: Int): Double {
        val r = Color.red(color) / 255.0
        val g = Color.green(color) / 255.0
        val b = Color.blue(color) / 255.0
        return 0.299 * r + 0.587 * g + 0.114 * b
    }

    private fun isDarkColor(color: Int): Boolean = luminance(color) < 0.22

    private fun isSaturatedColor(color: Int): Boolean {
        val r = Color.red(color)
        val g = Color.green(color)
        val b = Color.blue(color)
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        return (max - min) > 42
    }
}
