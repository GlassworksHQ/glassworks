/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter
import dev.glassworks.ui.OverlayLook
import dev.glassworks.ui.QuietCard
import dev.glassworks.ui.QuietMotion
import dev.glassworks.ui.dismissAction
import kotlin.math.ceil

/** A quiet card has its own header and scrolling viewport. Neither travels to the urgent stage. */
internal class ShardCard(
    private val g: Glass, name: String, motion: QuietMotion, touch: Boolean, close: () -> Unit,
) : QuietCard(g.context, motion) {
    private val source = g.text(14f, weight = Inter.MEDIUM).apply { text = name }
    val cross = g.text(22f, weight = Inter.LIGHT).apply {
        text = "×"
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
        minimumWidth = g.px(44f)
        minimumHeight = g.px(44f)
        setOnClickListener { close() }
    }
    private val glass = GradientDrawable()
    // A horizontal scroller normally gives its child unlimited width. Only a fixed-width
    // shard gets more than the viewport. Ordinary text still wraps at the card edge.
    val across: HorizontalScrollView = object : HorizontalScrollView(context) {
        // HorizontalScrollView otherwise intercepts the first move even with no overflow.
        override fun onInterceptTouchEvent(event: MotionEvent) =
            (canScrollHorizontally(-1) || canScrollHorizontally(1)) && super.onInterceptTouchEvent(event)

        override fun measureChildWithMargins(child: View, width: Int, used: Int, height: Int, taken: Int) {
            val fixed = (child as ViewGroup).getChildAt(0)?.layoutParams?.width ?: 0
            child.measure(MeasureSpec.makeMeasureSpec(maxOf(MeasureSpec.getSize(width), fixed), MeasureSpec.EXACTLY), height)
        }
    }
    private val down = ScrollView(context).apply { addView(across, -1, -2) }

    init {
        orientation = VERTICAL
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        background = glass
        isClickable = touch
        if (touch) {
            dismiss = close
            dismissAction(close)
        }
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(source, LayoutParams(0, -2, 1f))
            addView(cross)
        }, -1, -2)
        addView(down, LayoutParams(-1, -2, 1f))
    }

    fun applyLook(look: OverlayLook) {
        glass.setColor(look.glass)
        glass.setStroke(1, OverlayLook.withAlpha(look.glassInk, 0.22f))
        source.setTextColor(look.glassMu)
        cross.setTextColor(look.glassMu)
    }

    override fun keepsGesture(e: MotionEvent) =
        e.y >= down.top && e.y < down.bottom && (across.canScrollHorizontally(-1) || across.canScrollHorizontally(1))

    /** The higher layers never have to move for us. A covered card keeps its original deadline. */
    fun place(w: Int, h: Int, column: RectF?, dock: RectF?, live: RectF?) {
        val square = w <= g.px(520f) && h <= g.px(520f)
        val margin = g.px(if (square) 12f else 16f)
        val side = g.px(if (square) 14f else 18f)
        val gap = g.px(8f)
        val width = minOf(w - 2 * margin, if (square) w else g.px(380f)).coerceAtLeast(1)
        glass.cornerRadius = g.px(if (square) 18f else 22f).toFloat()
        val hasCross = cross.visibility == VISIBLE
        setPadding(side, g.px(if (hasCross) 3f else 14f), side, g.px(if (square) 12f else 16f))
        source.setPadding(0, 0, 0, if (hasCross) 0 else gap)
        fun fit(room: Int) = measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(room.coerceAtLeast(1), MeasureSpec.AT_MOST))
        fit(h - 2 * margin)
        val lp = layoutParams as FrameLayout.LayoutParams
        fun tryAt(x: Int, start: Int, shrink: Boolean = false): Boolean {
            if (x < margin) return false
            var y = start
            fun avoid(r: RectF?) {
                if (r != null && r.right + gap > x && r.left < x + width + gap && r.top < y + measuredHeight + gap) {
                    y = maxOf(y, ceil(r.bottom).toInt() + gap)
                }
            }
            // Work from the top down. Moving below the first obstacle can put the second in range.
            if (live != null && dock != null && live.top < dock.top) {
                avoid(live)
                avoid(dock)
            } else {
                avoid(dock)
                avoid(live)
            }
            val room = h - margin - y
            if (room < measuredHeight) {
                if (!shrink || room < g.px(112f)) return false
                fit(room)
            }
            lp.leftMargin = x
            lp.topMargin = y
            return true
        }
        val right = w - margin - width
        val fits = if (column == null) tryAt(right, margin, shrink = true)
        else tryAt(right, ceil(column.bottom).toInt() + gap) || tryAt(column.left.toInt() - gap - width, margin)
        visibility = if (fits) VISIBLE else INVISIBLE
    }
}
