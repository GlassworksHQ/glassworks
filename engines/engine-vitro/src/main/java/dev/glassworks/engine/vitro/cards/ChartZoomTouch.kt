/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Which touches on [chart] zoom it (#3783): two fingers pinch, and two taps show a part of it or all of it again. With
 * [pans] (Home Assistant before 2026.11) one finger moves a zoomed chart along its time, and with [drag] (since then) the
 * box with the values.
 *
 * The page the chart is in keeps every other touch. A finger that goes up or down scrolls it, zoomed or not: the chart
 * holds a touch back from the page only once a second finger is on it, or, with [pans] or [drag], once the first has clearly
 * gone sideways. A second finger that lands while the page scrolls changes nothing, as the page has the touch by then. And
 * once held, a touch is held until every finger is up, so the finger a pinch leaves behind moves neither the chart nor,
 * with a jump, the page; with [drag] the first of the two has the box again. It gives back only what it held itself: another finger may hold the page for something else.
 *
 * [plot] is the plot's left edge and width on the chart, px. [onZoom] gets each new window, and [onEnd] is told when the
 * fingers are done with it. [pansNow] and the drag's `on` are asked as a finger lands: the chart may be there before Home
 * Assistant has said its release.
 */
internal class ChartZoomTouch(
    private val chart: View,
    private val pansNow: () -> Boolean,
    private val plot: () -> Pair<Float, Float>,
    private val zoom: () -> ChartZoom,
    private val onZoom: (ChartZoom) -> Unit,
    private val onEnd: () -> Unit = {},
    private val taps: Taps = Taps(),
    private val place: Int = 0,
    private val drag: ChartDrag? = null,
    /** The least a pinch leaves, percent. */
    private val least: () -> Double = { 0.0 },
    /** A tap that isn't the second of two, at once. */
    private val onTap: (Float, Float) -> Unit = { _, _ -> },
) {
    private enum class Mode { NONE, MAYBE, PINCH, PAN, DRAG, SPENT }

    private val slop = ViewConfiguration.get(chart.context).scaledTouchSlop
    private var mode = Mode.NONE

    /** One finger moves a zoomed chart, and [along]: it takes the box. As this touch found them. */
    private var pans = false
    private var along: ChartDrag? = null

    /** This touch has shown the box, which goes if the touch is taken away, whatever its fingers do by then. */
    private var boxed = false

    /** The finger that came first (`isPrimary`). */
    private var first = 0
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var distance = 0f

    /** This touch has asked the page to leave it alone. */
    private var held = false

    /**
     * The last tap: when it was let go (`_lastTapTime`), or 0, and on which chart, by its [place] on the page. Kept by who
     * makes the charts, as new data makes new ones, and may between two taps.
     */
    class Taps {
        internal var at = 0L
        internal var place = 0
        fun clear() { at = 0 }
    }

    /** This touch went down soon enough after a tap to be its second. */
    private var second = false

    /** All of a touch on [chart], from its touch listener. */
    fun onTouch(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                mode = Mode.MAYBE
                held = false
                pans = pansNow()
                along = drag?.takeIf { it.on() }
                boxed = false
                first = ev.getPointerId(0)
                downX = ev.x
                downY = ev.y
                // A zoomed chart's until the finger's way is known: what's around it (a swipe-card, a sheet) would take it first.
                if (pans && zoom().isZoomed) hold()
                second = taps.at != 0L && taps.place == place && ev.eventTime - taps.at < DOUBLE_TAP_MS
                taps.clear()
            }
            MotionEvent.ACTION_POINTER_DOWN -> if (mode == Mode.MAYBE || mode == Mode.PAN || mode == Mode.DRAG) {
                mode = Mode.PINCH
                hold()
                distance = spread(ev)
            } else if (mode == Mode.PINCH) mode = Mode.SPENT
            MotionEvent.ACTION_MOVE -> move(ev)
            MotionEvent.ACTION_POINTER_UP -> if (mode == Mode.PINCH) mode = if (along != null && ev.getPointerId(ev.actionIndex) != first) Mode.DRAG else Mode.SPENT
            MotionEvent.ACTION_UP -> {
                if (mode == Mode.MAYBE && ev.eventTime - ev.downTime < maxOf(PRESS_MS, ViewConfiguration.getLongPressTimeout().toLong())) tap(ev)
                end()
            }
            MotionEvent.ACTION_CANCEL -> {
                if (boxed) along?.lost?.invoke()
                end()
            }
        }
        return true
    }

    private fun move(ev: MotionEvent) {
        when (mode) {
            Mode.MAYBE -> {
                val dx = abs(ev.x - downX)
                val dy = abs(ev.y - downY)
                along?.takeIf { hypot(dx, dy) > slop && ChartDrag.sideways(dx, dy) }?.let {
                    mode = Mode.DRAG
                    hold()
                    return take(ev.x, ev.y)
                }
                if (dx <= slop && dy <= slop) return
                if (pans && zoom().isZoomed && dx > dy * SIDEWAYS) {
                    mode = Mode.PAN
                    hold()
                    lastX = ev.x
                } else {
                    mode = Mode.SPENT
                    if (held) chart.parent?.requestDisallowInterceptTouchEvent(false)
                    held = false
                }
            }
            Mode.PAN -> {
                val width = plot().second
                if (width > 0f) change(zoom().panned(((ev.x - lastX) / width).toDouble()))
                lastX = ev.x
            }
            Mode.DRAG -> ev.findPointerIndex(first).let { if (it >= 0) take(ev.getX(it), ev.getY(it)) }
            Mode.PINCH -> {
                val now = spread(ev)
                val (left, width) = plot()
                // Fingers on top of each other say nothing of a scale.
                if (now > slop && distance > slop && width > 0f) {
                    val middle = (ev.getX(0) + ev.getX(1)) / 2
                    change(zoom().pinched((now / distance).toDouble(), ((middle - left) / width).toDouble().coerceIn(0.0, 1.0), least()))
                }
                distance = now
            }
            Mode.NONE, Mode.SPENT -> Unit
        }
    }

    private fun take(x: Float, y: Float) {
        boxed = true
        along?.at?.invoke(x, y)
    }

    private fun tap(ev: MotionEvent) {
        if (second && chart.width > 0) return change(zoom().doubleTapped((ev.x / chart.width).toDouble(), within = !pans))
        taps.at = ev.eventTime
        taps.place = place
        onTap(ev.x, ev.y)
    }

    private fun change(next: ChartZoom) {
        if (next != zoom()) onZoom(next)
    }

    private fun hold() {
        held = true
        chart.parent?.requestDisallowInterceptTouchEvent(true)
    }

    private fun end() {
        if (mode == Mode.NONE) return
        mode = Mode.NONE
        onEnd()
    }

    private fun spread(ev: MotionEvent): Float =
        if (ev.pointerCount < 2) 0f else hypot(ev.getX(0) - ev.getX(1), ev.getY(0) - ev.getY(1))

    private companion object {
        /** `DOUBLE_TAP_TIME`, from the first tap's release. */
        const val DOUBLE_TAP_MS = 300L

        /**
         * A finger down this long presses, and doesn't tap: GeckoView's (`ui.click_hold_context_menus.delay`), which still clicks for a slow
         * tap that Android's own time, 400 on newer versions, takes for a press. Somebody who has set a longer one there (its accessibility
         * settings) keeps it.
         */
        const val PRESS_MS = 500L

        /** How much further sideways than up or down a finger goes before it's the chart's. */
        const val SIDEWAYS = 1.5f
    }
}
