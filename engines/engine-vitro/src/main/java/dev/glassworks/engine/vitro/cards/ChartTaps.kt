/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.view.MotionEvent
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext

/** What's under a tap on one chart. Everything is worked out as it's asked for: a chart nobody taps costs nothing. */
internal interface ChartTapWords {
    /** The box at [x] and [y] (CSS px) of [scene], or null for nothing there. */
    fun at(scene: ChartScene, x: Float, y: Float): Tapped?

    /** What TalkBack is told, whose tap is nowhere: the last there is. */
    fun last(scene: ChartScene): Tapped? = scene.plot?.let { at(scene, it.right, it.centerY()) }

    /** The entity whose name is there, which opens. */
    fun entityAt(scene: ChartScene, x: Float, y: Float): String? = null

    /** The box's words, the marks over the chart, and whether the box is level with the finger, or at the chart's top. */
    class Tapped(val tip: ChartTip, val marks: ChartScene, val level: Boolean)
}

/**
 * The taps on the charts of one card or page (#3790): each shows a box with what its chart says there, as Home Assistant's
 * do. New data draws the charts again, in new views or the old ones: [begin], [add] for each in its order, then [done],
 * and an open box stays, at its time, with what the new chart says.
 */
internal class ChartTaps(private val ctx: VitroCardContext) {
    private class Chart(val view: ChartView, val of: String, val words: ChartTapWords)

    /**
     * The open box's chart, by what it's [of]: data can bring one above it. With the time that was tapped and how far down,
     * or null for what TalkBack asked for, whose tap is nowhere.
     */
    private class Open(val of: String, val at: Pair<Double, Float>?)

    private val charts = ArrayList<Chart>()
    private var open: Open? = null

    /** The charts that listen: one that's drawn again in place keeps its listeners, and a touch that's on it. */
    private val listening = java.util.Collections.newSetFromMap(java.util.WeakHashMap<ChartView, Boolean>())

    fun begin() {
        // Kept already when the charts are drawn again before the box has followed.
        if (charts.any { ChartTips.isOver(it.view) }) ChartTips.keep() else if (!ChartTips.kept) open = null
        charts.clear()
    }

    /**
     * [chart] says [words] when it's tapped; with [touches] false, who has its touches calls [tap]. [of] is the same for the
     * chart that takes its place with new data: a timeline, or a unit's lines.
     */
    fun add(chart: ChartView, of: String, words: ChartTapWords, touches: Boolean = true) {
        charts += Chart(chart, of, words)
        if (!listening.add(chart)) return
        // The tooltip lives in a separate window. Repaint it at the same time and position.
        ctx.onColors(chart) {
            if (ChartTips.isOver(chart)) {
                val current = charts.firstOrNull { it.view === chart }
                val scene = chart.builtScene
                val point = open
                if (current != null && scene != null && point != null) show(current, scene, point, true)
            }
        }
        if (touches) return chart.onTapAt(finger(chart)) { x, y -> tap(chart, x, y) }
        chart.setOnClickListener { tap(chart, Float.NaN, Float.NaN) }
        VitroAccess.role(chart, A11yRole.IMAGE)
    }

    /** The charts are all there: an open box follows once they have their places. */
    fun done() {
        // One for however many redraws came before it: a second would find the box followed, and forget it.
        ctx.main.removeCallbacks(follow)
        if (open != null) ctx.main.post(follow)
    }

    fun close() {
        ctx.main.removeCallbacks(follow)
        // One kept for charts that didn't come.
        if (open != null && ChartTips.kept) ChartTips.close()
        open = null
        for (c in charts) ChartTips.close(c.view)
    }

    /** A tap on [chart] at [x] and [y], CSS px; NaN for TalkBack's. */
    fun tap(chart: ChartView, x: Float, y: Float) {
        val tapped = charts.firstOrNull { it.view === chart } ?: return
        val scene = chart.builtScene ?: return
        if (scene.plot == null) return
        open = null
        tapped.words.entityAt(scene, x, y)?.let { ChartTips.close(); return ctx.openMoreInfo(it) }
        val now = Open(tapped.of, if (x.isNaN()) null else scene.timeAt(x) to y)
        if (show(tapped, scene, now, false)) open = now else ChartTips.close()
    }

    /** What a finger that goes sideways along [chart] does: the box goes with it. */
    fun finger(chart: ChartView): ChartDrag = ChartDrag.on(ctx, chart, { lost(chart) }) { x, y ->
        val dragged = charts.firstOrNull { it.view === chart } ?: return@on
        val scene = chart.builtScene?.takeIf { it.plot != null } ?: return@on
        val now = Open(dragged.of, scene.timeAt(x) to y)
        // The same window goes along. Out of the plot there's none, until the finger is back.
        if (show(dragged, scene, now, true)) open = now else { open = null; ChartTips.close() }
    }

    /** The finger on [chart] was taken away: its box goes, also one that new data has kept and that hasn't followed yet. */
    private fun lost(chart: ChartView) {
        // Gone for another chart, which takes a finger away too: the box waits for that one.
        val of = charts.firstOrNull { it.view === chart }?.of ?: return
        if (ChartTips.kept && open?.of == of) ChartTips.close() else ChartTips.close(chart)
        if (open?.of == of) open = null
    }

    private val follow = Runnable {
        val o = open ?: return@Runnable
        if (!ChartTips.kept) {
            // The finger has moved on since and taken it along, or it was put away, by a tap somewhere else.
            if (charts.none { it.of == o.of && ChartTips.isOver(it.view) }) open = null
            return@Runnable
        }
        val chart = charts.firstOrNull { it.of == o.of }?.takeIf { it.view.isAttachedToWindow && it.view.isShown }
        val scene = chart?.view?.builtScene
        if (scene == null || !show(chart, scene, o, true)) { open = null; ChartTips.close() }
    }

    /** The box over [chart], or false when it has nothing to say there. */
    private fun show(chart: Chart, scene: ChartScene, o: Open, again: Boolean): Boolean {
        val plot = scene.plot ?: return false
        val x = o.at?.let { scene.xOf(it.first) } ?: plot.right
        val y = o.at?.second ?: plot.centerY()
        val said = (if (o.at == null) chart.words.last(scene) else chart.words.at(scene, x, y)) ?: return false
        ChartTips.show(ctx, chart.view, said.tip, x, y, said.marks, if (said.level) ChartTips.Place.LEVEL else ChartTips.Place.TOP, again)
        return true
    }
}

/** It has drawn something with a plot, which a tap can be on. */
internal val ChartView.plotted: Boolean get() = builtScene?.plot != null

/** How long after a finger's lift its click may come, on a busy panel. */
private const val CLICK_MS = 1_000L

/** Runs [onTap] with where in the chart (CSS px) a tap was: NaN for TalkBack's, which is nowhere. [drag]: a finger that goes sideways. */
@SuppressLint("ClickableViewAccessibility")
internal fun ChartView.onTapAt(drag: ChartDrag? = null, onTap: (Float, Float) -> Unit) {
    val along = drag?.let { SidewaysFinger(this, it) }
    val at = FloatArray(2)
    val dp = resources.displayMetrics.density
    var touched = false
    var up = 0L
    setOnTouchListener { _, e ->
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { at[0] = e.x; at[1] = e.y; touched = true }
            // Taken over by a scroll: the next click may be TalkBack's.
            MotionEvent.ACTION_CANCEL -> touched = false
            MotionEvent.ACTION_UP -> up = e.eventTime
        }
        val took = along?.onTouch(e) == true
        if (took) touched = false
        took
    }
    setOnClickListener {
        // A finger's click comes with its lift. One that lifted off the chart made none, and its place isn't TalkBack's.
        if (!touched || android.os.SystemClock.uptimeMillis() - up > CLICK_MS) at.fill(Float.NaN)
        touched = false
        onTap(at[0] / dp, at[1] / dp)
    }
    VitroAccess.role(this, A11yRole.IMAGE)
}
