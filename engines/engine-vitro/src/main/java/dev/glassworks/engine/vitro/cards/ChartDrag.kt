/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.ui.VitroCardContext
import kotlin.math.abs
import kotlin.math.hypot

/**
 * A finger that goes sideways along a chart takes the box with its values along, zoomed or not (`ha-chart-base.ts`
 * `_handleChartPointer`, from 2026.11 on, #4045): [at] is where it is, px on the chart, and [lost] that the touch was taken
 * away, which puts the box away too. When the finger lifts the box stays.
 *
 * [on] is asked as a finger lands: a chart of the last start's dashboard is made before Home Assistant has said its release.
 */
internal class ChartDrag(val on: () -> Boolean, val at: (Float, Float) -> Unit, val lost: () -> Unit) {
    companion object {
        /**
         * Whether a finger that has gone [dx] and [dy] is the chart's and not the page's. `touch-action: pan-y` leaves that to
         * the browser: Firefox scrolls for one within 60 degrees of straight up or down (`apz.axis_lock.direct_pan_angle`).
         */
        fun sideways(dx: Float, dy: Float): Boolean = dx > dy * 1.7320508f

        /** [chart]'s: [show] gets where the finger is, CSS px. Before 2026.11 it does nothing. */
        fun on(ctx: VitroCardContext, chart: ChartView, lost: () -> Unit = { ChartTips.close(chart) }, show: (Float, Float) -> Unit): ChartDrag =
            ChartDrag({ HaRelease.has(HaChange.CHART_DRAG_BOX, ctx.haConfig()) }, { x, y -> show(x / ctx.dp, y / ctx.dp) }, lost)
    }
}

/** [drag] on a [chart] that doesn't zoom: a second finger ends it. One that does has [ChartZoomTouch]. */
internal class SidewaysFinger(private val chart: View, private val drag: ChartDrag) {
    private enum class Way { OPEN, ALONG, OTHER }

    private val slop = ViewConfiguration.get(chart.context).scaledTouchSlop
    private var way = Way.OTHER
    private var took = false
    private var downX = 0f
    private var downY = 0f

    /** All of a touch, from the chart's touch listener. True once it's the drag's, for good: there's no tap at its end. */
    fun onTouch(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                way = if (drag.on()) Way.OPEN else Way.OTHER
                took = false
                downX = ev.x
                downY = ev.y
            }
            MotionEvent.ACTION_POINTER_DOWN -> lose()
            MotionEvent.ACTION_MOVE -> {
                if (way == Way.OPEN) decide(ev)
                if (way == Way.ALONG) drag.at(ev.x, ev.y)
            }
            MotionEvent.ACTION_CANCEL -> lose()
        }
        return took
    }

    private fun decide(ev: MotionEvent) {
        val dx = abs(ev.x - downX)
        val dy = abs(ev.y - downY)
        if (hypot(dx, dy) <= slop) return
        way = if (ChartDrag.sideways(dx, dy)) Way.ALONG else Way.OTHER
        if (way != Way.ALONG) return
        took = true
        chart.parent?.requestDisallowInterceptTouchEvent(true)
        // The press the chart has begun ends here.
        MotionEvent.obtain(ev).let { it.action = MotionEvent.ACTION_CANCEL; chart.onTouchEvent(it); it.recycle() }
    }

    private fun lose() {
        if (way == Way.ALONG) drag.lost()
        way = Way.OTHER
    }
}
