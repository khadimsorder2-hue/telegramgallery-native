package com.md.clouddrive

import android.graphics.Rect
import android.view.View
import androidx.recyclerview.widget.RecyclerView

/** 2dp grid gap like Google Photos (edge-to-edge). */
class GridSpacing(private val gapDp: Int) : RecyclerView.ItemDecoration() {
    override fun getItemOffsets(outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
        val gap = (gapDp * view.context.resources.displayMetrics.density).toInt()
        outRect.set(gap, gap, gap, gap)
    }
}
