package com.md.clouddrive

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.annotation.SuppressLint
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.widget.ImageButton
import android.widget.ImageView
import com.google.android.material.card.MaterialCardView
import com.google.android.material.floatingactionbutton.FloatingActionButton

/**
 * Material 3 Expressive Motion & Interactive Icon Engine (v37.7).
 * Adds tactile spring press feedback, icon pop/tilt animations, subtle haptics,
 * and silky emphasized transitions across every screen with zero external dependencies.
 */
object MotionHelper {

    val M3_DECEL = PathInterpolator(0.05f, 0.7f, 0.1f, 1.0f)
    val M3_ACCEL = PathInterpolator(0.3f, 0.0f, 0.8f, 0.15f)
    val SPRING_POP = OvershootInterpolator(2.3f)
    val SPRING_SOFT = OvershootInterpolator(1.35f)

    private val TOUCH_HOOK_TAG = "tc_motion_touch_hook".hashCode()
    private val STAGGER_TAG = "tc_motion_stagger_done".hashCode()

    /**
     * Lively spring pop + micro-tilt for active icons (nav bar, toolbar icons, toggles).
     */
    fun popIcon(view: View?, tiltDegrees: Float = -8f, haptic: Boolean = false) {
        if (view == null) return
        if (haptic) {
            try { view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) } catch (_: Exception) {}
        }
        view.animate().cancel()
        view.scaleX = 0.78f
        view.scaleY = 0.78f
        view.rotation = tiltDegrees
        view.animate()
            .scaleX(1.0f)
            .scaleY(1.0f)
            .rotation(0f)
            .setDuration(320L)
            .setInterpolator(SPRING_POP)
            .start()
    }

    /**
     * Smooth 360-degree spin for refresh / sync icons.
     */
    fun spinIcon(view: View?) {
        if (view == null) return
        view.animate().cancel()
        view.rotation = 0f
        view.animate()
            .rotation(360f)
            .setDuration(480L)
            .setInterpolator(M3_DECEL)
            .withEndAction { view.rotation = 0f }
            .start()
    }

    /**
     * Gentle breathing pulse for live badges or active sync icons.
     */
    fun pulseOnce(view: View?) {
        if (view == null) return
        val sx = ObjectAnimator.ofFloat(view, View.SCALE_X, 1f, 1.12f, 1f)
        val sy = ObjectAnimator.ofFloat(view, View.SCALE_Y, 1f, 1.12f, 1f)
        AnimatorSet().apply {
            playTogether(sx, sy)
            duration = 360L
            interpolator = SPRING_SOFT
            start()
        }
    }

    /**
     * Staggered fade + lift entrance for top-level container children (runs once per view).
     */
    fun staggerChildren(group: ViewGroup?, maxItems: Int = 8) {
        if (group == null || group.getTag(STAGGER_TAG) == true) return
        group.setTag(STAGGER_TAG, true)
        val density = group.resources.displayMetrics.density
        val count = minOf(group.childCount, maxItems)
        for (i in 0 until count) {
            val child = group.getChildAt(i)
            if (child.visibility != View.VISIBLE) continue
            child.alpha = 0f
            child.translationY = 14f * density
            child.animate()
                .alpha(1f)
                .translationY(0f)
                .setStartDelay(i * 28L)
                .setDuration(260L)
                .setInterpolator(M3_DECEL)
                .start()
        }
    }

    /**
     * Automatically attaches non-destructive spring press feedback to interactive icons,
     * FABs, pills, chips, and clickable cards across an entire view tree.
     * Always returns false from OnTouchListener so existing clicks/ripples continue untouched.
     */
    fun attachInteractiveTree(view: View?) {
        if (view == null) return
        if (isInteractiveTarget(view) && view.getTag(TOUCH_HOOK_TAG) != true) {
            view.setTag(TOUCH_HOOK_TAG, true)
            val isIconLike = view is ImageButton || view is ImageView || view is FloatingActionButton ||
                isSmallIconBadge(view)
            val pressScale = if (isIconLike) 0.88f else 0.965f
            attachSpringTouch(view, pressScale, isIconLike)
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                attachInteractiveTree(view.getChildAt(i))
            }
        }
    }

    private fun isInteractiveTarget(v: View): Boolean {
        if (v is androidx.recyclerview.widget.RecyclerView ||
            v is android.widget.ScrollView ||
            v is androidx.core.widget.NestedScrollView ||
            v is androidx.swiperefreshlayout.widget.SwipeRefreshLayout ||
            v is android.widget.EditText) return false
        if (v is FloatingActionButton) return true
        if (v is ImageButton && v.isClickable) return true
        if (!v.isClickable) return false
        if (v is MaterialCardView) return true
        if (v is ImageView) return true
        val id = if (v.id != View.NO_ID) {
            try { v.resources.getResourceEntryName(v.id).lowercase() } catch (_: Exception) { "" }
        } else ""
        return id.contains("btn") || id.contains("pill") || id.contains("tab") ||
            id.contains("chip") || id.contains("nav") || id.contains("card") ||
            id.contains("quick") || id.contains("badge") || id.contains("icon") ||
            id.contains("refresh") || id.contains("sync") || id.contains("toggle")
    }

    private fun isSmallIconBadge(v: View): Boolean {
        val id = if (v.id != View.NO_ID) {
            try { v.resources.getResourceEntryName(v.id).lowercase() } catch (_: Exception) { "" }
        } else ""
        return id.contains("icon") || id.contains("badge") || id.contains("refresh") ||
            id.contains("settingsbtn") || id.contains("searchtoggle")
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachSpringTouch(view: View, pressScale: Float, tiltOnRelease: Boolean) {
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate().cancel()
                    v.animate()
                        .scaleX(pressScale)
                        .scaleY(pressScale)
                        .setDuration(95L)
                        .setInterpolator(M3_DECEL)
                        .start()
                }
                MotionEvent.ACTION_UP -> {
                    v.animate().cancel()
                    if (tiltOnRelease) {
                        v.rotation = -4f
                    }
                    v.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .rotation(0f)
                        .setDuration(260L)
                        .setInterpolator(if (tiltOnRelease) SPRING_POP else SPRING_SOFT)
                        .start()
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.animate().cancel()
                    v.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .rotation(0f)
                        .setDuration(180L)
                        .setInterpolator(M3_DECEL)
                        .start()
                }
            }
            false
        }
    }
}
