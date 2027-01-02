/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.util.Size
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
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
    val cross = g.cross(g.colors.tx, null, close)
    private val glass = GradientDrawable()
    // A horizontal scroller normally gives its child unlimited width. Only a fixed-width
    // shard gets more than the viewport. Ordinary text still wraps at the card edge.
    val across: HorizontalScrollView = object : HorizontalScrollView(context) {
        // HorizontalScrollView otherwise intercepts the first move even with no overflow.
        override fun onInterceptTouchEvent(event: MotionEvent) =
            (canScrollHorizontally(-1) || canScrollHorizontally(1)) && super.onInterceptTouchEvent(event)

        override fun measureChildWithMargins(child: View, width: Int, used: Int, height: Int, taken: Int) {
            val fixed = fixedWidth(child)
            child.measure(MeasureSpec.makeMeasureSpec(maxOf(MeasureSpec.getSize(width), fixed), MeasureSpec.EXACTLY), height)
        }
    }

    /** A flexible wrapper can still contain a legacy fixed-width row. */
    private fun fixedWidth(view: View): Int {
        if (view.visibility == GONE) return 0
        val params = view.layoutParams
        var width = params.width.coerceAtLeast(0)
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                val child = fixedWidth(view.getChildAt(i))
                if (child > 0) width = maxOf(width, child + view.paddingLeft + view.paddingRight)
            }
        }
        if (width > 0 && params is ViewGroup.MarginLayoutParams) width += params.leftMargin + params.rightMargin
        return width
    }

    private val down = ScrollView(context).apply { addView(across, -1, -2) }

    init {
        orientation = VERTICAL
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

    private var announce = false

    private var message: TextView? = null

    fun contentChanged(textMessage: TextView?) {
        message = textMessage
        across.scrollTo(0, 0)
        down.scrollTo(0, 0)
        announce = true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        announce = true
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (!announce || !isShown) return
        announce = false
        if (context.getSystemService(AccessibilityManager::class.java)?.isEnabled != true) return
        val words = StringBuilder(source.text)
        fun collect(v: View) {
            if (v.visibility != VISIBLE || v.importantForAccessibility == IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS) return
            // Custom bodies and content descriptions can contain passwords and pairing codes.
            if (v is TextView && (v === message || PanelShardTheme.isTitle(v))) {
                if (v.text.isNotBlank()) words.append(", ").append(v.text)
            } else if (v is ViewGroup) for (i in 0 until v.childCount) collect(v.getChildAt(i))
        }
        collect(down)
        @Suppress("DEPRECATION")
        announceForAccessibility(words)
    }

    fun applyLook(look: OverlayLook) {
        glass.setColor(look.glass)
        glass.setStroke(1, OverlayLook.withAlpha(look.glassInk, 0.22f))
        source.setTextColor(look.glassMu)
        cross.setTextColor(look.glassMu)
    }

    /** The room it takes with the screen to itself, its margin included (px), once it was placed. */
    var natural: Size? = null
        private set

    override fun keepsGesture(e: MotionEvent) =
        e.y >= down.top && e.y < down.bottom && (across.canScrollHorizontally(-1) || across.canScrollHorizontally(1))

    fun reposition(w: Int, h: Int, column: RectF?, dock: RectF?, live: RectF?) {
        val fromX = x
        val fromY = y
        val visible = isShown
        place(w, h, column, dock, live)
        val lp = layoutParams as FrameLayout.LayoutParams
        val moved = lp.leftMargin != left || lp.topMargin != top
        layout(lp.leftMargin, lp.topMargin, lp.leftMargin + measuredWidth, lp.topMargin + measuredHeight)
        if (moved && visible && isShown && !dragging) motion.glide(this, fromX, fromY)
    }

    /**
     * In the top corner where the notifications' cards are, under those or beside them. Where there's too little room it scrolls. Only
     * with none at all does it wait out of sight, and keeps its original deadline.
     */
    fun place(w: Int, h: Int, column: RectF?, dock: RectF?, live: RectF?) {
        val square = w <= g.px(520f) && h <= g.px(520f)
        val margin = g.px(if (square) 12f else 16f)
        val side = g.px(if (square) 14f else 18f)
        val gap = g.px(8f)
        val width = minOf(w - 2 * margin, if (square) w else g.px(360f)).coerceAtLeast(1)
        glass.cornerRadius = g.px(if (square) 18f else 22f).toFloat()
        val hasCross = cross.visibility == VISIBLE
        setPadding(side, g.px(if (hasCross) 3f else 14f), side, g.px(if (square) 12f else 16f))
        source.setPadding(0, 0, 0, if (hasCross) 0 else gap)
        fun fit(room: Int) = measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(room.coerceAtLeast(1), MeasureSpec.AT_MOST))
        fit(h - 2 * margin)
        natural = Size(width + margin, measuredHeight + margin)
        val lp = layoutParams as FrameLayout.LayoutParams
        fun tryAt(x: Int, start: Int, shrink: Boolean = false): Boolean {
            if (x < margin) return false
            var y = start
            var bestTop = start
            var room = 0
            fun consider(end: Int) {
                if (room < measuredHeight && end - y > room) {
                    room = end - y
                    bestTop = y
                }
            }
            fun avoid(r: RectF?) {
                if (r == null || r.right + gap <= x || r.left >= x + width + gap) return
                consider(minOf(h - margin, r.top.toInt() - gap))
                y = maxOf(y, ceil(r.bottom).toInt() + gap)
            }
            // Prefer the first space that fits. Otherwise scroll in the largest free stretch.
            if (live != null && dock != null && live.top < dock.top) {
                avoid(live)
                avoid(dock)
            } else {
                avoid(dock)
                avoid(live)
            }
            consider(h - margin)
            if (room < measuredHeight) {
                if (!shrink || room < g.px(112f)) return false
                fit(room)
            }
            lp.leftMargin = x
            lp.topMargin = bestTop
            return true
        }
        val right = w - margin - width
        val fits = if (column == null) tryAt(right, margin, shrink = true) else {
            val under = ceil(column.bottom).toInt() + gap
            tryAt(right, under) || tryAt(column.left.toInt() - gap - width, margin) || tryAt(right, under, shrink = true)
        }
        visibility = if (fits) VISIBLE else INVISIBLE
    }
}
