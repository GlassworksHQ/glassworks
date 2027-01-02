/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import android.content.Context
import android.os.Build
import android.text.TextUtils
import android.util.TypedValue
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * The same view fits the full stage and an older host's card. On a wide panel the video and controls share a row.
 * Otherwise measure the controls first and give the picture what remains above them. Keep both children attached
 * across camera and size changes: even moving the TextureView between parents would lose the decoder's surface.
 *
 * [pinned] (Answer and Decline, or Hang up) and [action] (Open door) are always on the screen. Everything else, [column]
 * with [loose] (Mute mic, Start video) at its end, scrolls above them when large text or a small panel leaves it no room,
 * with a scroll bar and a faded edge to say so. With room for it all, Hang up stands in one row with [loose].
 */
class CallLayout internal constructor(
    ctx: Context, private val picture: CallPicture?, private val column: LinearLayout, private val name: TextView,
    private val pinned: CallButtons, private val loose: CallButtons?, private val action: TextView?,
    /** Buttons like [action], on no screen, with each thing it may say: it's as high as the higher, so nothing moves when it changes. */
    private val actionSays: List<TextView>, private val rowGap: Int,
) : ViewGroup(ctx) {
    private val density = resources.displayMetrics.density
    private fun dp(n: Int) = (density * n).toInt()
    private val scroll = ScrollView(ctx).apply {
        addView(column, -1, -2)
        // Both show only while there's more to scroll to.
        isScrollbarFadingEnabled = false
        isVerticalFadingEdgeEnabled = true
        setFadingEdgeLength(dp(20))
    }
    private var side = false
    private val gap get() = dp(if (side) 32 else 12)

    /** [pinned] stands at the end of [loose]'s row, not under it. */
    private var oneRow = false

    /** The text size each of the pinned buttons had before [squeeze] made it smaller, and what it was made for. */
    private val usual = HashMap<TextView, Float>()
    private var squeezedFor: List<Int>? = null
    private val actionPad = action?.paddingTop ?: 0

    /** Back was pressed in the event that's being handled now. */
    private var backNow = false

    /** Whether the card left the screen by Back: a person's, and not the panel's doing ([IntercomCards]). */
    internal var closedByBack = false
        private set

    init {
        layoutParams = FrameLayout.LayoutParams(-1, -1)
        if (picture != null) addView(picture)
        addView(scroll)
        addView(pinned)
        action?.let {
            // A label of the owner's own can be any length. TalkBack reads all of it.
            for (b in actionSays + it) { b.maxLines = ACTION_LINES; b.ellipsize = TextUtils.TruncateAt.END }
            addView(it)
        }
        if (Build.VERSION.SDK_INT >= 28) WatchBack.on(this)
    }

    /** The panel closes the card, if it does, before the key's event is done: before what's posted here. */
    private fun backPressed() {
        backNow = true
        post { backNow = false }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        closedByBack = false
    }

    override fun onDetachedFromWindow() {
        closedByBack = backNow
        super.onDetachedFromWindow()
    }

    /** Its own class: Android 8 doesn't have what it names. There, Back only brings the card back. */
    @android.annotation.TargetApi(28)
    private object WatchBack {
        fun on(view: CallLayout) = view.addOnUnhandledKeyEventListener { _, event ->
            if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP && !event.isCanceled) view.backPressed()
            false
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val video = picture?.takeIf { it.visibility == VISIBLE }
        side = video != null && w >= dp(720) && w > h
        val width = when {
            side -> minOf(dp(460), (w - gap) / 2)
            video != null -> minOf(dp(480), w)
            else -> minOf(dp(520), w)
        }
        val compact = h < dp(340) || (video != null && !side && h < dp(520))
        val sp = when {
            compact -> 30f
            side -> 42f
            w < dp(480) -> 40f
            else -> 48f
        }
        // Fit the caller without clipping the name or letting an unusually long one crowd out the controls.
        val size = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, resources.displayMetrics)
        val natural = name.paint.measureText(name.text, 0, name.length()) / name.textSize
        val fit = if (natural > 0f) minOf(size, maxOf(dp(24).toFloat(), width * 0.96f / natural)) else size
        if (kotlin.math.abs(name.textSize - fit) > 0.5f) name.setTextSize(TypedValue.COMPLEX_UNIT_PX, fit)
        val reserve = if (video != null && !side) minOf(h / 4, dp(96)) + gap else 0
        val body = controls(width, (h - reserve).coerceAtLeast(0), if (reserve == 0) h else h - gap - dp(LEAST_PICTURE_DP))
        val height = when {
            video == null -> body
            side -> {
                // Leave at least 16 dp per side inside the stage's own 16 dp insets.
                video.measure(atMost(minOf(dp(360), w - width - gap - dp(32))), atMost(h))
                maxOf(body, video.measuredHeight)
            }
            else -> {
                video.measure(atMost(minOf(dp(560), w)), atMost(h - body - gap))
                body + gap + video.measuredHeight
            }
        }
        setMeasuredDimension(w, resolveSize(height, heightMeasureSpec))
    }

    /**
     * Measures the controls for [width] and at most [max], and returns their height. Where that leaves hardly anything for
     * what scrolls, the picture gives it some of its own room: up to [limit].
     */
    private fun controls(width: Int, max: Int, limit: Int): Int {
        squeeze(width, (max * PINNED_MOST).toInt())
        val each = loose?.inOneRow(width, pinned.views)
        oneRow = each != null
        var whole = 0
        if (each != null) {
            measurePinned(each, width)
            whole = natural(width)
            // No room for everything: what's pinned needs a row of its own, under what scrolls.
            oneRow = whole + below() <= max
        }
        if (!oneRow) {
            measurePinned(width, width)
            whole = natural(width)
        }
        val room = maxOf(max - below(), minOf(dp(LEAST_SCROLL_DP), limit - below()))
        scroll.measure(exactly(width), atMost(minOf(whole, room)))
        return scroll.measuredHeight + below()
    }

    /** [action] is as wide as the controls, also while [pinned] has only a part of its row. */
    private fun measurePinned(pinnedWidth: Int, width: Int) {
        pinned.measure(exactly(pinnedWidth), MeasureSpec.UNSPECIFIED)
        if (action == null) return
        actionSays.forEach { it.measure(exactly(width), MeasureSpec.UNSPECIFIED) }
        action.measure(exactly(width), exactly(actionSays.maxOf { it.measuredHeight }))
    }

    /** What scrolls, at its full height. */
    private fun natural(width: Int): Int {
        if (loose != null) {
            val beside = if (oneRow) pinned.views.size else 0
            if (loose.beside != beside) {
                loose.beside = beside
                // Measured again right here, so no layout has to be asked for: each pass may come by both ways.
                column.forceLayout()
                scroll.forceLayout()
            }
        }
        scroll.measure(exactly(width), MeasureSpec.UNSPECIFIED)
        return scroll.measuredHeight
    }

    /** The height of what stands under what scrolls. */
    private fun below(): Int = (if (oneRow) 0 else pinnedGap + pinned.measuredHeight) + if (action == null) 0 else rowGap + action.measuredHeight

    private val pinnedGap get() = if (loose == null) 0 else rowGap

    /**
     * Makes the pinned buttons' text smaller when they'd take more than [most] of the height: a small panel with very
     * large text and a long label. Done once for each size, as a new text size asks for another layout, and never because
     * the action says something else for a moment: a button mustn't move under a finger.
     */
    private fun squeeze(width: Int, most: Int) {
        val doors = actionSays + listOfNotNull(action)
        val buttons = pinned.views.filterIsInstance<TextView>() + doors
        val now = listOf(width, most)
        if (now == squeezedFor) return
        squeezedFor = now
        var part = 1f
        while (true) {
            for (b in buttons) {
                // The text stops getting smaller where it would be hard to read, and only the room around it still does.
                val whole = usual.getOrPut(b) { b.textSize }
                val size = maxOf(whole * part, minOf(whole, dp(SMALLEST_DP).toFloat()))
                if (kotlin.math.abs(b.textSize - size) > 0.5f) b.setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
            }
            pinned.squeeze = part
            for (b in doors) b.setPadding(b.paddingLeft, (actionPad * part).toInt(), b.paddingRight, (actionPad * part).toInt())
            oneRow = false
            measurePinned(width, width)
            if (below() <= most || part < SMALLEST_PART) return
            part *= 0.9f
        }
    }

    private fun exactly(size: Int) = MeasureSpec.makeMeasureSpec(size.coerceAtLeast(0), MeasureSpec.EXACTLY)
    private fun atMost(size: Int) = MeasureSpec.makeMeasureSpec(size.coerceAtLeast(0), MeasureSpec.AT_MOST)

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val video = picture?.takeIf { it.visibility == VISIBLE }
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        val tall = scroll.measuredHeight + below()
        if (side && video != null) {
            val x = (width - video.measuredWidth - gap - scroll.measuredWidth) / 2
            val y = (height - video.measuredHeight) / 2
            if (rtl) {
                placeControls(x, (height - tall) / 2, rtl)
                video.place(x + scroll.measuredWidth + gap, y)
            } else {
                video.place(x, y)
                placeControls(x + video.measuredWidth + gap, (height - tall) / 2, rtl)
            }
        } else {
            video?.place((width - video.measuredWidth) / 2, 0)
            placeControls((width - scroll.measuredWidth) / 2, height - tall, rtl)
        }
    }

    private fun placeControls(x: Int, y: Int, rtl: Boolean) {
        scroll.place(x, y)
        var end = y + scroll.measuredHeight
        if (oneRow) {
            pinned.place(if (rtl) x else x + scroll.measuredWidth - pinned.measuredWidth, end - pinned.measuredHeight)
        } else {
            pinned.place(x, end + pinnedGap)
            end += pinnedGap + pinned.measuredHeight
        }
        action?.place(x, end + rowGap)
    }

    private fun View.place(x: Int, y: Int) = layout(x, y, x + measuredWidth, y + measuredHeight)

    private companion object {
        /** The most of the height the pinned buttons may take. */
        const val PINNED_MOST = 0.7f
        const val SMALLEST_DP = 14
        const val SMALLEST_PART = 0.3f
        const val LEAST_SCROLL_DP = 48
        const val LEAST_PICTURE_DP = 24
        const val ACTION_LINES = 2
    }
}
