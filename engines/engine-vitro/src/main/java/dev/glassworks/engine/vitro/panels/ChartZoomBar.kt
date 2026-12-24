/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.ChartZoom
import dev.glassworks.engine.vitro.cards.ChartZoom.Part
import dev.glassworks.engine.vitro.cards.DialogShadow
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MirrorFrameLayout
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.platform.Platform
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The History panel's zoom bar (`.zoom-bar` in `ha-panel-history.ts`, frontend 20261125.5 and the same in 20261028.8,
 * #3783): Reset zoom and [ChartZoomSlider] on a floating card. [onHold] is told whether the slider has a finger or the
 * focus, each time either comes or goes.
 */
@SuppressLint("ViewConstructor")
internal class ChartZoomBar(
    ctx: VitroCardContext, onZoom: (ChartZoom) -> Unit, private val onReset: () -> Unit, onHold: (Boolean) -> Unit,
    // The button is on the page's inline start.
) : MirrorFrameLayout(ctx.context) {
    private val theme = ctx.theme
    private val icon = MdiIconView(ctx.context)
    private val reset = FrameLayout(ctx.context).apply {
        addView(icon, LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
        contentDescription = HaText.ui("ui.components.history_charts.zoom_reset")
        isFocusable = true
        setOnClickListener { onReset() }
    }
    internal val slider = ChartZoomSlider(ctx, onZoom, onReset, onHold)
    private val radius = ctx.px(theme.cardBorderRadiusDp).toFloat()
    private val shadow = DialogShadow(theme.dark, ctx.dp, radius, theme.cardBackgroundColor)

    init {
        val border = ctx.px(theme.cardBorderWidthDp)
        background = GradientDrawable().apply {
            cornerRadius = radius
            setColor(theme.cardBackgroundColor)
            if (border > 0) setStroke(border, theme.cardBorderColor)
        }
        setPadding(ctx.px(16f) + border, 0, ctx.px(16f) + border, 0)
        // The button first, 8 px before the slider, which the page's direction doesn't turn: its time runs left to right.
        addView(reset, LayoutParams(ctx.px(48f), ctx.px(48f), Gravity.START or Gravity.CENTER_VERTICAL))
        addView(slider, LayoutParams(LayoutParams.MATCH_PARENT, ctx.px(ChartZoomSlider.HEIGHT), Gravity.CENTER_VERTICAL).apply { marginStart = ctx.px(56f) })
        // The bar takes its own touches, not the charts under it.
        isClickable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        show(ChartZoom.WHOLE)
    }

    fun show(zoom: ChartZoom) {
        slider.zoom = zoom
        reset.isEnabled = zoom.isZoomed
        icon.setIcon("mdi:restart", if (zoom.isZoomed) theme.primaryTextColor else theme.disabledTextColor)
    }

    /**
     * Not to be seen or touched, but there for the keyboard and TalkBack, whose zooming starts here (`.keyboard-only`).
     * The view it floats in leaves it undrawn.
     */
    var keysOnly = false
        set(value) {
            field = value
            slider.reachable = !value
        }

    /** Once it has a finger, it hears of all of it, hidden meanwhile or not. */
    override fun dispatchTouchEvent(ev: MotionEvent) = !(keysOnly && ev.actionMasked == MotionEvent.ACTION_DOWN) && super.dispatchTouchEvent(ev)
    override fun dispatchHoverEvent(ev: MotionEvent) = !keysOnly && super.dispatchHoverEvent(ev)

    /** Its shadow, drawn by the view it floats in. */
    fun drawShadow(canvas: Canvas) {
        if (visibility == VISIBLE) shadow.draw(canvas, this)
    }
}

/**
 * `ha-chart-zoom-slider`: a 24 px track, and on it the visible part as a pill with a 20 px handle at each end. A handle
 * moves its end, the pill moves the part, a press beside it centers the part there, and two taps show all of it again.
 */
@SuppressLint("ViewConstructor")
internal class ChartZoomSlider(
    private val ctx: VitroCardContext, private val onZoom: (ChartZoom) -> Unit, private val onReset: () -> Unit, private val onHold: (Boolean) -> Unit,
) : ViewGroup(ctx.context) {
    var zoom: ChartZoom = ChartZoom.WHOLE
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
        }

    private val range = PartView(Part.RANGE, HaText.ui("ui.components.history_charts.zoom_range"))
    private val first = PartView(Part.START, HaText.ui("ui.components.history_charts.zoom_start"))
    private val last = PartView(Part.END, HaText.ui("ui.components.history_charts.zoom_end"))
    private val slop = ViewConfiguration.get(ctx.context).scaledTouchSlop

    /** What the finger holds, where it went down, and the window then. */
    private var held: Part? = null

    /** A finger is on it. */
    val pressed: Boolean get() = held != null
    private val hasFocusInside get() = listOf(range, first, last).any { it.isFocused || it.isAccessibilityFocused }

    /** `_holdZoomBar` and `_releaseZoomBar`: held by a finger, or while one of its parts has the focus. */
    private fun tellHold() = onHold(pressed || hasFocusInside)

    /** The finger that holds it. Another one on the slider does nothing (`isPrimary`). */
    private var finger = 0
    private var pressX = 0f
    private var from = ChartZoom.WHOLE
    private var moved = false
    private var tapped = 0L

    init {
        background = pill(ctx.theme.color("ha-color-fill-neutral-quiet-resting"))
        range.background = pill(ctx.theme.color("ha-color-on-neutral-normal"))
        for (v in listOf(range, first, last)) addView(v)
        layoutDirection = LAYOUT_DIRECTION_LTR
    }

    private fun pill(color: Int) = GradientDrawable().apply {
        cornerRadius = ctx.px(HEIGHT) / 2f
        setColor(color)
    }

    /** Percent of the whole axis per px of the track. */
    private fun perPx() = 100.0 / (width - ctx.dp * RANGE_MIN).coerceAtLeast(1f)
    private fun at(percent: Double) = (width - ctx.dp * RANGE_MIN) * percent / 100

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), ctx.px(HEIGHT))
        val thumb = MeasureSpec.makeMeasureSpec(ctx.px(THUMB), MeasureSpec.EXACTLY)
        first.measure(thumb, thumb)
        last.measure(thumb, thumb)
        range.measure(MeasureSpec.makeMeasureSpec(measuredWidth, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(measuredHeight, MeasureSpec.EXACTLY))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val inset = ctx.px(INSET)
        val thumb = ctx.px(THUMB)
        val left = rangeLeft()
        val right = rangeRight()
        range.layout(left, 0, right, b - t)
        first.layout(left + inset, inset, left + inset + thumb, inset + thumb)
        last.layout(right - inset - thumb, inset, right - inset, inset + thumb)
        if (changed) keepFromBackSwipe()
    }

    /** Whether a finger can reach it: its bar shows. */
    var reachable = true
        set(value) { if (field != value) { field = value; keepFromBackSwipe() } }

    /**
     * A handle near the screen's side is the finger's, not Android's Back swipe's, as a SeekBar's thumb is. Android works
     * out its own areas again each time, so it's told once a gesture is over, not at each step of one.
     */
    fun keepFromBackSwipe() {
        if (!Platform.hasGestureExclusion) return
        val at = if (reachable && width > 0) zoom else null
        if (at == kept?.first && width == kept?.second) return
        kept = at to width
        val reach = ctx.px(REACH)
        val inset = ctx.px(INSET)
        val thumb = ctx.px(THUMB)
        fun around(left: Int) = Rect(left - reach, 0, left + thumb + reach, height)
        Api29.exclude(this, if (at == null) emptyList() else listOf(around(rangeLeft() + inset), around(rangeRight() - inset - thumb)))
    }

    /** The window and the width [keepFromBackSwipe] last told Android of. */
    private var kept: Pair<ChartZoom?, Int>? = null
    private fun rangeLeft() = at(zoom.start).roundToInt()
    private fun rangeRight() = (at(zoom.end) + ctx.dp * RANGE_MIN).roundToInt()

    private object Api29 {
        @android.annotation.TargetApi(29)
        fun exclude(view: View, rects: List<Rect>) { view.systemGestureExclusionRects = rects }
    }

    override fun onInterceptTouchEvent(ev: MotionEvent) = true

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> press(ev)
            MotionEvent.ACTION_MOVE -> held?.let { part ->
                val i = ev.findPointerIndex(finger)
                if (i < 0) return true
                val by = ev.getX(i) - pressX
                if (abs(by) > slop) moved = true
                change(from.moved(part, by * perPx()))
            }
            MotionEvent.ACTION_POINTER_UP -> if (ev.getPointerId(ev.actionIndex) == finger) release(ev.eventTime)
            MotionEvent.ACTION_UP -> release(ev.eventTime)
            MotionEvent.ACTION_CANCEL -> release(0)
        }
        return true
    }

    /** Its finger is gone, [at] that time, or 0 when it was taken away. */
    private fun release(at: Long) {
        if (held == null) return
        tapped = if (moved) 0 else at
        held = null
        tellHold()
    }

    /** What its finger holds is gone: the charts are, or the slider itself. The rest of that touch does nothing. */
    fun letGo() {
        held = null
        tapped = 0
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        letGo()
    }

    private fun press(ev: MotionEvent) {
        parent?.requestDisallowInterceptTouchEvent(true)
        finger = ev.getPointerId(0)
        pressX = ev.x
        moved = false
        if (tapped != 0L && ev.eventTime - tapped < DOUBLE_PRESS_MS) {
            tapped = 0
            // `_handleTrackPointerDown`: the press ends here and holds nothing, so a bar that hides goes at once.
            return onReset()
        }
        // A finger is wider than a handle: the nearer one within reach, else the pill they're on.
        val reach = ctx.px(REACH)
        val toFirst = abs(ev.x - (first.left + first.right) / 2f)
        val toLast = abs(ev.x - (last.left + last.right) / 2f)
        held = when {
            minOf(toFirst, toLast) <= reach -> if (toFirst <= toLast) Part.START else Part.END
            else -> Part.RANGE
        }
        if (held == Part.RANGE && (ev.x < range.left || ev.x > range.right)) change(zoom.centeredOn((ev.x - ctx.dp * RANGE_MIN / 2) * perPx()))
        from = zoom
        tellHold()
    }

    /** `formatNumber(value / 100, locale, {style: "percent", maximumFractionDigits: 1})`. */
    private fun percent(v: Double) = HaLocale.current.let { HaFormat.formatNumber(v, it, HaFormat.NumberOptions(0, 1)) + HaFormat.blankBeforePercent(it) + "%" }

    private fun change(next: ChartZoom) {
        if (next == zoom) return
        zoom = next
        onZoom(next)
    }

    /** One of its three parts, for TalkBack and keys a slider of its own (`role="slider"`). */
    private inner class PartView(private val part: Part, name: String) : View(ctx.context) {
        private val value get() = if (part == Part.END) zoom.end else zoom.start
        private val least get() = if (part == Part.END) minOf(zoom.start + ChartZoom.MIN_RANGE, zoom.end) else 0.0
        private val most get() = when (part) {
            Part.START -> maxOf(zoom.end - ChartZoom.MIN_RANGE, zoom.start)
            Part.END -> 100.0
            Part.RANGE -> 100 - zoom.end + zoom.start
        }

        /**
         * `_handleKeyDown`: by a tenth of what shows, however little; an end moved out by a ninth, which undoes a tenth of
         * the part before. False at its end.
         */
        private fun step(up: Boolean): Boolean {
            val span = zoom.end - zoom.start
            val by = if (part != Part.RANGE && (part == Part.START) != up) span / 9 else span / 10
            return shift(if (up) by else -by)
        }

        private fun shift(by: Double): Boolean {
            val next = zoom.moved(part, by)
            if (next == zoom) return false
            change(next)
            return true
        }

        private val grip = if (part == Part.RANGE) null else MdiIconView(ctx.context).apply { setIcon("mdi:drag-vertical-variant", Color.WHITE) }

        init {
            contentDescription = name
            isFocusable = true
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            grip?.measure(MeasureSpec.makeMeasureSpec(r - l, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(b - t, MeasureSpec.EXACTLY))
            grip?.layout(0, 0, r - l, b - t)
        }

        override fun onDraw(canvas: Canvas) {
            grip?.draw(canvas)
        }

        override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
            super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
            tellHold()
        }

        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            info.className = "android.widget.SeekBar"
            info.rangeInfo = AccessibilityNodeInfo.RangeInfo.obtain(AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_FLOAT, least.toFloat(), most.toFloat(), value.toFloat())
            if (value < most) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
            if (value > least) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
            if (Platform.hasSetProgressAction) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS)
            if (Platform.hasStateDescription) VitroAccess.Api30.setStateDescription(info, if (part == Part.RANGE) percent(zoom.start) + " – " + percent(zoom.end) else percent(value))
        }

        override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean = when {
            action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> step(up = true)
            action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> step(up = false)
            Platform.hasSetProgressAction && action == android.R.id.accessibilityActionSetProgress -> {
                val to = arguments?.getFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, Float.NaN) ?: Float.NaN
                !to.isNaN() && shift(to - value)
            }
            else -> super.performAccessibilityAction(action, arguments)
        }

        /** TalkBack's focus came or went. When it goes to another view, this event is all the one it leaves hears of it. */
        override fun sendAccessibilityEventUnchecked(event: AccessibilityEvent) {
            super.sendAccessibilityEventUnchecked(event)
            if (event.eventType == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED || event.eventType == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED) tellHold()
        }

        /** At an end, the key goes on to move the focus. */
        override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_RIGHT -> step(up = true)
            KeyEvent.KEYCODE_DPAD_LEFT -> step(up = false)
            KeyEvent.KEYCODE_MOVE_HOME -> shift(-100.0)
            KeyEvent.KEYCODE_MOVE_END -> shift(100.0)
            else -> false
        } || super.onKeyDown(keyCode, event)
    }

    companion object {
        const val HEIGHT = 24f
        private const val THUMB = 20f
        private const val INSET = (HEIGHT - THUMB) / 2

        /** `RANGE_MIN_WIDTH`: room to grab the part between its handles, however small it gets. */
        const val RANGE_MIN = 2 * (INSET + THUMB) + HEIGHT

        /** How far from a handle's middle a finger still takes it. Half the pill's least middle is left for the part. */
        private const val REACH = 16f
        private const val DOUBLE_PRESS_MS = 300L
    }
}
