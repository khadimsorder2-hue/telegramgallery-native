package com.md.clouddrive

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.view.WindowInsetsControllerCompat
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.google.android.material.card.MaterialCardView
import com.google.android.material.floatingactionbutton.FloatingActionButton

/**
 * Bidirectional Material 3 Theme Engine (v37.4):
 * - Light Mode: Vibrant Material 3 Colorful palette (luminous #F0F4FF canvas, soft sky/violet/mint/amber tonal surfaces).
 * - Dark Mode: Deep slate #0B111A canvas with crisp elevated #151D2A cards and full light-to-dark normalization.
 * - AMOLED Black Mode: True #000000 black with subtle #0E0E0E elevated cards.
 */
object ThemeHelper {

    // Material 3 Colorful Light palette
    const val BG_LIGHT = 0xFFF0F4FF.toInt()
    const val SURFACE_LIGHT = 0xFFFFFFFF.toInt()
    const val SURFACE_TONAL_LIGHT = 0xFFE4ECFA.toInt()
    const val BORDER_LIGHT = 0xFFD4E0F5.toInt()
    const val TEXT_PRIMARY_LIGHT = 0xFF0F172A.toInt()
    const val TEXT_SECONDARY_LIGHT = 0xFF43536B.toInt()
    const val ICON_LIGHT = 0xFF1E293B.toInt()

    // Material 3 Colorful tonal container washes (Light)
    private val M3_LIGHT_CONTAINERS = intArrayOf(
        0xFFDDF2FF.toInt(), // Sky
        0xFFECE6FF.toInt(), // Violet
        0xFFD7F7EE.toInt(), // Mint
        0xFFFFF1D6.toInt(), // Amber
        0xFFFFE4EC.toInt()  // Rose
    )

    // Dark palette
    const val BG_DARK = 0xFF0B111A.toInt()
    const val SURFACE_DARK = 0xFF151D2A.toInt()
    const val SURFACE_TONAL_DARK = 0xFF131E2E.toInt()
    const val BORDER_DARK = 0xFF1E2E44.toInt()
    const val TEXT_PRIMARY_DARK = 0xFFF4F7FB.toInt()
    const val TEXT_SECONDARY_DARK = 0xFF94A3B8.toInt()
    const val ICON_DARK = 0xFFE2E8F0.toInt()

    private val ATTACH_HOOK_TAG = "tc_theme_rv_hook".hashCode()

    // Only brand/scan screens stay dark; every viewer now follows the same
    // theme (light / dark / AMOLED) as Home for a consistent look.
    private val ALWAYS_DARK_ACTIVITIES = setOf(
        "SplashActivity",
        "DocScannerActivity"
    )

    private val DARK_BG_COLORS = setOf(
        0xFF0B111A.toInt(),
        0xFF070B12.toInt(),
        0xFF0A1018.toInt(),
        0xFF0B121B.toInt(),
        0xFF0E1621.toInt(),
        0xFF0E1623.toInt(),
        0xFF101A26.toInt(),
        0xFF111827.toInt(),
        0xFF111B27.toInt(),
        0xFF121A26.toInt(),
        0xFF121C28.toInt(),
        0xFF14202E.toInt(),
        0xFF151D2A.toInt(),
        0xFF15202B.toInt(),
        0xFF182330.toInt(),
        0xFF1A2433.toInt(),
        0xFF1A2639.toInt(),
        0xFF1C2636.toInt(),
        0xFF1E2A3B.toInt(),
        0xFF000000.toInt()
    )

    fun isLight(ctx: Context): Boolean = Prefs.isLightTheme(ctx)

    fun isAmoled(ctx: Context): Boolean = Prefs.theme(ctx) == 3

    fun accentColor(ctx: Context): Int {
        val hex = Prefs.accentColorHex(ctx)
        if (hex.equals("dynamic", ignoreCase = true) && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            return try {
                androidx.core.content.ContextCompat.getColor(ctx, android.R.color.system_accent1_500)
            } catch (_: Exception) {
                0xFF1E88E5.toInt()
            }
        }
        return try {
            Color.parseColor(hex)
        } catch (_: Exception) {
            0xFF1E88E5.toInt()
        }
    }

    fun applyLightToDialog(ctx: Context, root: View?) {
        if (root == null) return
        val d = ctx.resources.displayMetrics.density
        if (isLight(ctx)) {
            root.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(SURFACE_LIGHT)
                cornerRadii = floatArrayOf(26f * d, 26f * d, 26f * d, 26f * d, 0f, 0f, 0f, 0f)
            }
            applyLightTree(root, onAccentSurface = false)
        } else {
            val bg = if (isAmoled(ctx)) 0xFF0A0A0A.toInt() else 0xFF111B27.toInt()
            root.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(bg)
                cornerRadii = floatArrayOf(26f * d, 26f * d, 26f * d, 26f * d, 0f, 0f, 0f, 0f)
            }
            if (isAmoled(ctx)) applyAmoledTree(root) else applyDarkTree(root, onAccentSurface = false)
        }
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
            val darkBg = if (isAmoled(activity)) Color.BLACK else BG_DARK
            w.statusBarColor = darkBg
            w.navigationBarColor = darkBg
            ctrl.isAppearanceLightStatusBars = false
            ctrl.isAppearanceLightNavigationBars = false
        }
    }

    fun applyActivitySkin(activity: Activity) {
        if (isAlwaysDarkActivity(activity)) return
        applySystemBars(activity)
        val content = activity.findViewById<View>(android.R.id.content) ?: return
        MotionHelper.attachInteractiveTree(content)
        val accent = accentColor(activity)
        val light = isLight(activity)
        applyAccentToTree(content, accent, light)
        when {
            isAmoled(activity) -> {
                content.setBackgroundColor(Color.BLACK)
                applyAmoledTree(content)
            }
            light -> {
                content.setBackgroundColor(BG_LIGHT)
                applyLightTree(content, onAccentSurface = false)
            }
            else -> {
                content.setBackgroundColor(BG_DARK)
                applyDarkTree(content, onAccentSurface = false)
            }
        }
    }

    private fun isDarkColorValue(c: Int): Boolean {
        if (DARK_BG_COLORS.contains(c)) return true
        if (Color.alpha(c) < 180) return false
        val r = Color.red(c)
        val g = Color.green(c)
        val b = Color.blue(c)
        return r <= 44 && g <= 54 && b <= 82
    }

    private fun isNeutralLightColor(c: Int): Boolean {
        if (Color.alpha(c) < 200) return false
        if (isSaturatedColor(c)) return false
        return luminance(c) > 0.78
    }

    private fun applyAmoledTree(view: View?) {
        if (view == null) return
        if (view.id == R.id.fabGlassBackdrop) return
        val idName = safeIdName(view)
        val lower = idName.lowercase()
        val isAccent = view is FloatingActionButton || isColoredActionOrBadge(idName, view)
        if (!isAccent) {
            val isCard = lower.contains("card") || lower.contains("hero") || lower.contains("dock") ||
                lower.contains("row") || lower.contains("panel") || lower.contains("sheet") ||
                lower.contains("floatingnav")
            val targetColor = if (isCard) 0xFF0E0E0E.toInt() else Color.BLACK
            when (val bg = view.background) {
                is ColorDrawable -> {
                    if (isDarkColorValue(bg.color) || isNeutralLightColor(bg.color)) {
                        view.setBackgroundColor(targetColor)
                    }
                }
                is GradientDrawable -> {
                    val c = try { bg.color?.defaultColor } catch (_: Exception) { null }
                    val colors = try { bg.colors } catch (_: Exception) { null }
                    val isDarkOrLightGrad = colors != null && colors.isNotEmpty() &&
                        colors.all { isDarkColorValue(it) || isNeutralLightColor(it) }
                    val isDarkOrLightSolid = c != null && (isDarkColorValue(c) || isNeutralLightColor(c))
                    if (isDarkOrLightGrad || isDarkOrLightSolid) {
                        val mutated = bg.mutate() as? GradientDrawable
                        if (mutated != null) {
                            if (isDarkOrLightGrad) mutated.colors = intArrayOf(targetColor, targetColor)
                            else mutated.setColor(targetColor)
                        }
                    }
                }
            }
            if (view is MaterialCardView) {
                val bg = view.cardBackgroundColor.defaultColor
                if (bg != Color.TRANSPARENT && !isSaturatedColor(bg)) {
                    view.setCardBackgroundColor(0xFF0E0E0E.toInt())
                }
            }
            if (view is TextView && !isSaturatedColor(view.currentTextColor) && luminance(view.currentTextColor) < 0.25) {
                view.setTextColor(TEXT_PRIMARY_DARK)
            }
            if (view is ImageView && !isThumbnailOrPhoto(idName)) {
                val tint = view.imageTintList?.defaultColor
                if (tint != null && !isSaturatedColor(tint) && luminance(tint) < 0.25) {
                    view.imageTintList = ColorStateList.valueOf(ICON_DARK)
                }
            }
        }
        hookRecyclerView(view)
        if (view is ViewGroup && !isAccent) {
            for (i in 0 until view.childCount) applyAmoledTree(view.getChildAt(i))
        }
    }

    /**
     * Dark Mode normalizer: guarantees zero stray light cards, pills, or dark-on-dark text
     * even when switching back from Light Mode or binding un-themed views.
     */
    private fun applyDarkTree(view: View?, onAccentSurface: Boolean) {
        if (view == null) return
        if (view.id == R.id.fabGlassBackdrop) return
        val idName = safeIdName(view)
        val lower = idName.lowercase()
        val isAccent = view is FloatingActionButton || isColoredActionOrBadge(idName, view)
        val childOnAccent = onAccentSurface || isAccent

        if (!isAccent) {
            val isCard = lower.contains("card") || lower.contains("hero") || lower.contains("dock") ||
                lower.contains("row") || lower.contains("panel") || lower.contains("sheet") ||
                lower.contains("floatingnav")
            val targetColor = if (isCard) SURFACE_DARK else BG_DARK
            when (val bg = view.background) {
                is ColorDrawable -> {
                    if (isNeutralLightColor(bg.color)) view.setBackgroundColor(targetColor)
                }
                is GradientDrawable -> {
                    val c = try { bg.color?.defaultColor } catch (_: Exception) { null }
                    val colors = try { bg.colors } catch (_: Exception) { null }
                    val isLightGrad = colors != null && colors.isNotEmpty() && colors.all { isNeutralLightColor(it) }
                    val isLightSolid = c != null && isNeutralLightColor(c)
                    if (isLightGrad || isLightSolid) {
                        val mutated = bg.mutate() as? GradientDrawable
                        if (mutated != null) {
                            if (isLightGrad) mutated.colors = intArrayOf(targetColor, targetColor)
                            else mutated.setColor(targetColor)
                            if (isCard) mutated.setStroke(
                                (view.resources.displayMetrics.density * 1f).toInt().coerceAtLeast(1),
                                BORDER_DARK
                            )
                        }
                    }
                }
            }
            if (view is MaterialCardView) {
                val bg = view.cardBackgroundColor.defaultColor
                if (bg != Color.TRANSPARENT && isNeutralLightColor(bg)) {
                    view.setCardBackgroundColor(SURFACE_DARK)
                    if (view.strokeWidth > 0) view.strokeColor = BORDER_DARK
                }
            }
        }

        if (view is TextView && !childOnAccent) {
            val c = view.currentTextColor
            val alpha = Color.alpha(c)
            if (alpha > 0 && !isSaturatedColor(c) && luminance(c) < 0.28) {
                view.setTextColor(if (alpha >= 220) TEXT_PRIMARY_DARK else TEXT_SECONDARY_DARK)
            }
            if (view is EditText && luminance(view.currentHintTextColor) < 0.35) {
                view.setHintTextColor(TEXT_SECONDARY_DARK)
            }
        }

        if (view is ImageView && !childOnAccent && !isThumbnailOrPhoto(idName)) {
            val tint = view.imageTintList?.defaultColor
            if (tint != null && !isSaturatedColor(tint) && luminance(tint) < 0.28) {
                view.imageTintList = ColorStateList.valueOf(ICON_DARK)
            }
        }

        hookRecyclerView(view)
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) applyDarkTree(view.getChildAt(i), childOnAccent)
        }
    }

    private fun hookRecyclerView(view: View) {
        if (view is RecyclerView && view.getTag(ATTACH_HOOK_TAG) != true) {
            view.setTag(ATTACH_HOOK_TAG, true)
            view.addOnChildAttachStateChangeListener(object : RecyclerView.OnChildAttachStateChangeListener {
                override fun onChildViewAttachedToWindow(child: View) {
                    when {
                        isAmoled(child.context) -> applyAmoledTree(child)
                        isLight(child.context) -> applyLightTree(child, onAccentSurface = false)
                        else -> applyDarkTree(child, onAccentSurface = false)
                    }
                }
                override fun onChildViewDetachedFromWindow(child: View) {}
            })
        }
    }

    private fun applyAccentToTree(view: View?, accent: Int, light: Boolean) {
        if (view == null) return
        when (view) {
            is FloatingActionButton -> view.backgroundTintList = ColorStateList.valueOf(accent)
            is SwipeRefreshLayout -> {
                view.setColorSchemeColors(accent, 0xFF00BFA5.toInt(), 0xFF7C4DFF.toInt())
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

        val isAccentContainer = view is FloatingActionButton || isColoredActionOrBadge(idName, view)
        val childOnAccent = onAccentSurface || isAccentContainer

        if (!isAccentContainer) {
            adaptBackground(view, idName, density)
        }

        if (view is TextView && !childOnAccent) {
            adaptTextColors(view)
        }

        if (view is ImageView && !childOnAccent && !isThumbnailOrPhoto(idName)) {
            adaptImageTint(view)
        }

        hookRecyclerView(view)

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
        val bgDraw = view.background
        if (bgDraw is GradientDrawable) {
            val cols = try { bgDraw.colors } catch (_: Exception) { null }
            if (cols != null && cols.any { Color.blue(it) > 190 && Color.red(it) < 85 }) return true
        }
        if (lower.contains("badge") ||
            lower.contains("iconcircle") ||
            lower.contains("iconbg") ||
            lower.contains("tileicon") ||
            lower.contains("cardicon") ||
            lower.contains("avatar") ||
            lower.contains("playbadge") ||
            lower.contains("hubtab") ||
            lower.contains("hubmode") ||
            lower.contains("hubtbpct") ||
            lower.contains("hubtbcopy") ||
            lower.contains("hublinkfetch") ||
            lower.contains("hublinkupload") ||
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
            lower.contains("preview") || lower.contains("cover") || lower.contains("lficon") ||
            lower.contains("ogicon") || lower.contains("aficon") || lower.contains("zipentryicon") ||
            lower.contains("fileicon")
    }

    private fun adaptBackground(view: View, idName: String, density: Float) {
        val lower = idName.lowercase()

        when (idName) {
            "mainRoot", "mainContentRoot" -> {
                view.setBackgroundColor(BG_LIGHT)
                return
            }
            "floatingNavBar" -> {
                view.background = roundedRect(0xFFF8FAFF.toInt(), 30f * density, BORDER_LIGHT, (density * 1f).toInt().coerceAtLeast(1))
                return
            }
            "homeStorageSummaryCard", "liveTransferCard", "lfPermBanner", "lfPasteBar", "aiGalleryBanner" -> {
                view.background = GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    intArrayOf(0xFFDCEEFF.toInt(), 0xFFEDE8FF.toInt(), 0xFFD9F7EF.toInt())
                ).apply {
                    cornerRadius = 22f * density
                    setStroke((density * 1f).toInt().coerceAtLeast(1), 0xFFC9DCF7.toInt())
                }
                return
            }
            "homeSearchBar", "searchBar" -> {
                view.background = roundedRect(SURFACE_TONAL_LIGHT, 22f * density, 0xFFCFE0F7.toInt(), (density * 1f).toInt().coerceAtLeast(1))
                return
            }
            "searchToggleBtn", "settingsBtn" -> {
                view.background = roundedRect(0xFFDDF2FF.toInt(), 20f * density)
                return
            }
            "albumHeaderRoot" -> {
                view.setBackgroundColor(Color.TRANSPARENT)
                return
            }
            "lfSelectionDock", "selectionBar", "lfScrollTopPill", "scrollTopPill" -> {
                view.background = roundedRect(SURFACE_LIGHT, 22f * density, BORDER_LIGHT, (density * 1f).toInt().coerceAtLeast(1))
                return
            }
            "homeSummaryPctBadge", "storageLivePill", "lfSelectAllBtn", "lfPasteCancelBtn",
            "albumSelectAllBtn", "albumDownloadAllBtn", "albumCollapseBtn" -> {
                view.background = roundedRect(0xFFDDF2FF.toInt(), 16f * density)
                return
            }
        }

        if (view is MaterialCardView) {
            val bg = view.cardBackgroundColor.defaultColor
            if (isDarkColor(bg) && bg != Color.TRANSPARENT) {
                view.setCardBackgroundColor(SURFACE_LIGHT)
                if (view.strokeWidth > 0) view.strokeColor = BORDER_LIGHT
            }
            return
        }

        val bg = view.background ?: return
        when (bg) {
            is ColorDrawable -> {
                val c = bg.color
                if (c in DARK_BG_COLORS || (Color.alpha(c) >= 180 && isDarkColorValue(c))) {
                    view.setBackgroundColor(
                        if (lower.contains("card") || lower.contains("row") || lower.contains("toolbar")) SURFACE_LIGHT
                        else BG_LIGHT
                    )
                }
            }
            is GradientDrawable -> {
                val c = try { bg.color?.defaultColor } catch (_: Exception) { null }
                val colors = try { bg.colors } catch (_: Exception) { null }
                val isDarkGrad = colors != null && colors.isNotEmpty() && colors.all { isDarkColorValue(it) }
                val isDarkSolid = c != null && isDarkColorValue(c)
                if (isDarkGrad || isDarkSolid) {
                    val mutated = bg.mutate() as? GradientDrawable
                    if (mutated != null) {
                        val target = when {
                            lower.contains("chip") || lower.contains("pill") || lower.contains("tab") || lower.contains("btn") ->
                                M3_LIGHT_CONTAINERS[(idName.hashCode() and 0x7FFFFFFF) % M3_LIGHT_CONTAINERS.size]
                            lower.contains("search") -> SURFACE_TONAL_LIGHT
                            lower.contains("card") || lower.contains("row") || lower.contains("panel") ||
                                lower.contains("banner") || lower.contains("storageact") || lower.contains("toolbar") ->
                                SURFACE_LIGHT
                            else -> BG_LIGHT
                        }
                        if (isDarkGrad) mutated.colors = intArrayOf(target, target)
                        else mutated.setColor(target)
                        if (target == SURFACE_LIGHT) {
                            mutated.setStroke((density * 1f).toInt().coerceAtLeast(1), BORDER_LIGHT)
                        }
                    }
                }
            }
            is RippleDrawable -> {
                for (i in 0 until bg.numberOfLayers) {
                    val layer = bg.getDrawable(i)
                    if (layer is GradientDrawable) {
                        val c = try { layer.color?.defaultColor } catch (_: Exception) { null }
                        val colors = try { layer.colors } catch (_: Exception) { null }
                        val isDarkGrad = colors != null && colors.isNotEmpty() && colors.all { isDarkColorValue(it) }
                        val isDarkSolid = c != null && isDarkColorValue(c)
                        if (isDarkGrad || isDarkSolid) {
                            val m = layer.mutate() as? GradientDrawable ?: continue
                            val tint = M3_LIGHT_CONTAINERS[(idName.hashCode() and 0x7FFFFFFF) % M3_LIGHT_CONTAINERS.size]
                            if (isDarkGrad) m.colors = intArrayOf(SURFACE_LIGHT, tint)
                            else m.setColor(SURFACE_LIGHT)
                            m.setStroke((density * 1f).toInt().coerceAtLeast(1), BORDER_LIGHT)
                        }
                    }
                }
            }
        }
    }

    private fun adaptTextColors(tv: TextView) {
        val c = tv.currentTextColor
        val alpha = Color.alpha(c)
        if (alpha == 0 || isSaturatedColor(c)) return

        val lum = luminance(c)
        if (lum > 0.72) {
            tv.setTextColor(if (alpha >= 225) TEXT_PRIMARY_LIGHT else TEXT_SECONDARY_LIGHT)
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

    private fun adaptImageTint(iv: ImageView) {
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
