package com.md.clouddrive

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.ImageButton
import android.widget.TextView

/**
 * Persistent Floating Mini Audio Player Bar Controller (v35.3):
 * - Floats sleekly above MainActivity's bottom nav whenever MusicQueueManager is active
 * - Live synced Play/Pause, Next, Close + Track Title & Queue Index
 */
class MiniAudioBarController(private val activity: Activity) {

    private val bar: View? = activity.findViewById(R.id.miniAudioBar)
    private val titleView: TextView? = activity.findViewById(R.id.miniAudioTitle)
    private val subView: TextView? = activity.findViewById(R.id.miniAudioSub)
    private val playBtn: ImageButton? = activity.findViewById(R.id.miniAudioPlayPause)
    private val nextBtn: ImageButton? = activity.findViewById(R.id.miniAudioNext)
    private val closeBtn: ImageButton? = activity.findViewById(R.id.miniAudioClose)

    private val listener: (MusicQueueManager.State) -> Unit = { state ->
        activity.runOnUiThread {
            if (!activity.isFinishing && !activity.isDestroyed) {
                render(state)
            }
        }
    }

    fun attach() {
        val root = bar ?: return
        applyThemeStyling(root)
        playBtn?.setOnClickListener {
            UiPolish.hapticTick(it)
            MusicQueueManager.togglePlayPause()
        }
        nextBtn?.setOnClickListener {
            UiPolish.hapticTick(it)
            MusicQueueManager.next()
        }
        closeBtn?.setOnClickListener {
            UiPolish.hapticTick(it)
            MusicQueueManager.stop()
        }
        MusicQueueManager.addListener(listener)
    }

    fun detach() {
        MusicQueueManager.removeListener(listener)
    }

    private fun applyThemeStyling(root: View) {
        val dp = activity.resources.displayMetrics.density
        val light = ThemeHelper.isLight(activity)
        val accent = ThemeHelper.accentColor(activity)
        root.background = GradientDrawable().apply {
            cornerRadius = 22 * dp
            setColor(if (light) 0xF5FFFFFF.toInt() else 0xEB111C2B.toInt())
        }
        titleView?.setTextColor(if (light) ThemeHelper.TEXT_PRIMARY_LIGHT else Color.WHITE)
        subView?.setTextColor(if (light) ThemeHelper.TEXT_SECONDARY_LIGHT else Color.parseColor("#94A3B8"))
        playBtn?.imageTintList = ColorStateList.valueOf(accent)
        val iconTint = ColorStateList.valueOf(if (light) ThemeHelper.ICON_LIGHT else Color.WHITE)
        nextBtn?.imageTintList = iconTint
        closeBtn?.imageTintList = ColorStateList.valueOf(if (light) ThemeHelper.TEXT_SECONDARY_LIGHT else Color.parseColor("#94A3B8"))
    }

    private fun render(state: MusicQueueManager.State) {
        val root = bar ?: return
        if (!state.active) {
            root.visibility = View.GONE
            return
        }
        root.visibility = View.VISIBLE
        titleView?.text = state.trackTitle.ifBlank { "Now Playing" }
        val idxStr = if (state.queueSize > 0) "${state.trackIndex + 1} / ${state.queueSize}" else ""
        subView?.text = if (state.playing) "Playing  •  $idxStr" else "Paused  •  $idxStr"
        playBtn?.setImageResource(if (state.playing) R.drawable.ic_pause else R.drawable.ic_play)
    }
}
