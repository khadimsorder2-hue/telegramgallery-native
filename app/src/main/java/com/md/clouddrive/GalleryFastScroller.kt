package com.md.clouddrive

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * Native Google-Photos-style right-edge fast scroller with floating Date Pill Bubble.
 * Zero third-party dependencies, ultra-low memory footprint.
 */
class GalleryFastScroller @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private lateinit var thumb: View
    private lateinit var bubble: TextView
    private val handler = Handler(Looper.getMainLooper())
    private var recyclerView: RecyclerView? = null
    private var dateLabelProvider: ((position: Int) -> String?)? = null
    private var isDragging = false
    private val dp = resources.displayMetrics.density

    private val hideRunnable by lazy {
        Runnable {
            if (!isDragging) {
                thumb.animate().alpha(0f).setDuration(220).start()
                bubble.animate().alpha(0f).setDuration(220).start()
            }
        }
    }

    init {
        thumb = View(context).apply {
            background = ContextCompat.getDrawable(context, R.drawable.bg_scrubber_thumb)
            alpha = 0f
        }
        val thumbLp = LayoutParams((8 * dp).toInt(), (48 * dp).toInt()).apply {
            gravity = Gravity.TOP or Gravity.END
            marginEnd = (4 * dp).toInt()
        }
        addView(thumb, thumbLp)

        bubble = TextView(context).apply {
            background = ContextCompat.getDrawable(context, R.drawable.bg_date_bubble)
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 12f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding((14 * dp).toInt(), (7 * dp).toInt(), (14 * dp).toInt(), (7 * dp).toInt())
            alpha = 0f
            elevation = 6 * dp
        }
        val bubbleLp = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.TOP or Gravity.END
            marginEnd = (22 * dp).toInt()
        }
        addView(bubble, bubbleLp)
    }

    fun attach(rv: RecyclerView, labelAtPosition: (Int) -> String?) {
        this.recyclerView = rv
        this.dateLabelProvider = labelAtPosition
        rv.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (dy == 0 || isDragging) return
                updateFromRecycler()
            }
        })
    }

    private fun updateFromRecycler() {
        val rv = recyclerView ?: return
        val total = rv.adapter?.itemCount ?: 0
        if (total < 15) return
        val range = (rv.computeVerticalScrollRange() - rv.computeVerticalScrollExtent()).coerceAtLeast(1)
        val offset = rv.computeVerticalScrollOffset().coerceIn(0, range)
        val ratio = offset.toFloat() / range.toFloat()

        val trackH = (height - thumb.height - (16 * dp)).coerceAtLeast(1f)
        val y = (8 * dp) + ratio * trackH
        thumb.translationY = y
        bubble.translationY = (y + (thumb.height - bubble.height) / 2f).coerceIn(8 * dp, (height - bubble.height - 8 * dp).coerceAtLeast(8 * dp))

        val firstPos = (rv.layoutManager as? LinearLayoutManager)?.findFirstVisibleItemPosition() ?: 0
        val label = dateLabelProvider?.invoke(firstPos.coerceAtLeast(0))
        if (!label.isNullOrEmpty()) {
            bubble.text = label
            showControls(showBubble = true)
        } else {
            showControls(showBubble = false)
        }
    }

    private fun showControls(showBubble: Boolean) {
        handler.removeCallbacks(hideRunnable)
        thumb.animate().cancel()
        thumb.alpha = 1f
        if (showBubble) {
            bubble.animate().cancel()
            bubble.alpha = 1f
        }
        handler.postDelayed(hideRunnable, 1400L)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val rv = recyclerView ?: return false
        val total = rv.adapter?.itemCount ?: 0
        if (total < 15) return false

        val touchStripWidth = 36 * dp
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (event.x < width - touchStripWidth) return false
                isDragging = true
                parent?.requestDisallowInterceptTouchEvent(true)
                scrubTo(event.y, rv, total)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!isDragging) return false
                scrubTo(event.y, rv, total)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!isDragging) return false
                isDragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                handler.removeCallbacks(hideRunnable)
                handler.postDelayed(hideRunnable, 900L)
                return true
            }
        }
        return false
    }

    private fun scrubTo(rawY: Float, rv: RecyclerView, total: Int) {
        val pad = 8 * dp
        val trackH = (height - thumb.height - 2 * pad).coerceAtLeast(1f)
        val clampedY = (rawY - thumb.height / 2f).coerceIn(pad, pad + trackH)
        val ratio = ((clampedY - pad) / trackH).coerceIn(0f, 1f)

        thumb.translationY = clampedY
        bubble.translationY = (clampedY + (thumb.height - bubble.height) / 2f)
            .coerceIn(pad, (height - bubble.height - pad).coerceAtLeast(pad))

        val targetPos = (ratio * (total - 1)).toInt().coerceIn(0, total - 1)
        rv.scrollToPosition(targetPos)

        val label = dateLabelProvider?.invoke(targetPos)
        if (!label.isNullOrEmpty()) {
            bubble.text = label
            showControls(showBubble = true)
        } else {
            showControls(showBubble = false)
        }
    }
}
