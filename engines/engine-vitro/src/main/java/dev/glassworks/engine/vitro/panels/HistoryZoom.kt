/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ChartView
import dev.glassworks.engine.vitro.cards.ChartZoom
import dev.glassworks.engine.vitro.cards.ChartZoomTouch
import dev.glassworks.engine.vitro.cards.ZoomedWords
import dev.glassworks.engine.vitro.cards.ChartTapWords
import dev.glassworks.engine.vitro.cards.ChartTaps
import dev.glassworks.engine.vitro.cards.ChartTips
import dev.glassworks.engine.vitro.cards.DialogShadow
import dev.glassworks.engine.vitro.cards.HaButton
import dev.glassworks.engine.vitro.cards.PageSize
import dev.glassworks.engine.vitro.cards.pageCssPx
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.BottomCover
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.ownPaddingBottom

/**
 * The zoom the History panel's charts share (`sync-charts`, #3783): their one window, the touches on them, and what floats
 * over [scroll] to change it: the zoom bar, or before 2026.11 a Reset zoom button.
 *
 * A gesture redraws the charts on screen, at most once a frame, from the points they have; the others once it ends. New
 * data that comes meanwhile waits for that too ([afterTouch]), as it makes new charts, and the finger would lose its own.
 * Once the page has taken the finger, to scroll, there's no chart to lose, and new data is drawn as it comes.
 */
@SuppressLint("ViewConstructor")
internal class HistoryZoom(private val ctx: VitroCardContext, private val scroll: View, private val wide: Boolean) : FrameLayout(ctx.context) {
    /** A chart, and how it's drawn for a window with the value labels' shared width. */
    private class Drawn(val chart: ChartView, val words: ZoomedWords, val draw: (ChartZoom, Float) -> Unit, var shown: Pair<ChartZoom, Float>)

    private val hasBar = HaRelease.has(HaChange.HISTORY_ZOOM_BAR, ctx.haConfig())
    private val barHides = HaRelease.has(HaChange.HISTORY_ZOOM_BAR_HIDES, ctx.haConfig())
    private val bar = if (hasBar) ChartZoomBar(ctx, ::change, ::reset, ::hold) else null
    private val button = if (hasBar) null else HaButton(ctx, accent = true).apply {
        setLabel(HaText.ui("ui.components.history_charts.zoom_reset"))
        // `size="l"`: `--ha-font-size-l`.
        (labelView as TextView).setTextSize(TypedValue.COMPLEX_UNIT_PX, ctx.pageCssPx(PageSize.L) * ctx.dp)
        setStartIcon("mdi:restart")
        setState(enabled = true, loading = false)
        setOnClickListener { reset() }
    }
    private val buttonShadow = floatingButtonShadow(ctx)
    private val charts = ArrayList<Drawn>()
    private var measureLabels: (ChartZoom) -> Float = { 0f }

    /** [labelWidth]'s last answer, and the window it's for. */
    private var measured: Pair<ChartZoom, Float>? = null

    /** Its own bottom margin, which the last chart scrolls out from under. */
    private val barBottom = if (wide) 40f else 8f
    /** The slider has a finger or the focus since, so its bar stays (`_zoomBarHeld`). */
    private var held = false

    /** The charts a finger is on, each until its own fingers are gone. */
    private val touched = HashSet<ChartView>()
    private val taps = ChartZoomTouch.Taps()

    /** The first of two taps shows a chart's values at once (#3790); the second zooms. */
    private val tips = ChartTaps(ctx)
    private var framed = false
    private var waiting: (() -> Unit)? = null

    /**
     * What waits for the fingers to go: new data's charts, else these at the window they ended on. Posted, as new charts
     * take the old ones off the page, which can't happen while the page still hands out the touch that ended.
     */
    private val afterTouches = Runnable {
        if (fingerDown) return@Runnable
        val render = waiting
        waiting = null
        if (render != null) render() else settle()
        bar?.slider?.keepFromBackSwipe()
    }

    var zoom: ChartZoom = ChartZoom.WHOLE
        private set

    init {
        addView(scroll, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        bar?.let { addView(it, LayoutParams(MATCH_PARENT, ctx.px(56f), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)) }
        // Its place on the page is the right corner in either direction.
        button?.let { addView(it, LayoutParams(WRAP_CONTENT, ctx.px(48f), Gravity.BOTTOM or Gravity.RIGHT).apply { setMargins(0, 0, ctx.px(24f), ctx.px(24f)) }) }
        update()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Both stay over the safe area's bottom, which the panel pads [scroll] by.
        button?.let { (it.layoutParams as LayoutParams).bottomMargin = ctx.px(24f) + scroll.ownPaddingBottom }
        // `inset-inline`, `max-width: 600px`, `margin-inline: auto`.
        bar?.let {
            val lp = it.layoutParams as LayoutParams
            lp.width = minOf(MeasureSpec.getSize(widthMeasureSpec) - 2 * ctx.px(if (wide) 16f else 8f), ctx.px(600f))
            lp.bottomMargin = ctx.px(barBottom) + scroll.ownPaddingBottom
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private var covered: android.graphics.Rect? = null
    private var lifted = 0

    /** Whichever of the two there is moves up from under [area] ([BottomCover]). */
    fun cover(area: android.graphics.Rect?) {
        covered = area
        lift()
    }

    private fun lift() {
        val control = bar ?: button ?: return
        lifted = BottomCover.lift(control, covered, lifted)
        invalidate() // the shadow this draws under it
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        lift()
    }

    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        if (child === bar) {
            if (bar.keysOnly) return false
            bar.drawShadow(canvas)
        }
        if (child === button) buttonShadow.draw(canvas, child)
        return super.drawChild(canvas, child, drawingTime)
    }

    /** New charts are coming, [labels] the width their value labels need for a window. */
    fun begin(labels: (ChartZoom) -> Float) {
        tips.begin()
        charts.clear()
        measureLabels = labels
        measured = null
    }

    /** The width the value labels need for [z], from every line chart's value axis, so worked out once for a window. */
    private fun labelWidth(z: ChartZoom): Float =
        measured?.takeIf { it.first == z }?.second ?: measureLabels(z).also { measured = z to it }

    /** [chart] zooms with the others; [draw] gives it its scene, and [words] what a tap says for a window. [of]: which chart it is ([ChartTaps.add]). */
    @SuppressLint("ClickableViewAccessibility")
    fun add(chart: ChartView, of: String, words: (ChartZoom) -> ChartTapWords, draw: (ChartZoom, Float) -> Unit) {
        val now = zoom to labelWidth(zoom)
        draw(now.first, now.second)
        val zoomedWords = ZoomedWords({ zoom }, words)
        charts += Drawn(chart, zoomedWords, draw, now)
        tips.add(chart, of, zoomedWords, touches = false)
        val touch = ChartZoomTouch(chart, pansNow = { !hasBar }, plot = {
            val p = chart.builtScene?.plot
            if (p == null) 0f to 0f else p.left * ctx.dp to p.width() * ctx.dp
        }, zoom = { zoom }, onZoom = {
            // `_chartsZoomChanged`: the bar is let go of, whatever has the focus.
            held = false
            change(it)
        }, onEnd = { touched -= chart; ended() }, taps = taps, place = charts.size, drag = tips.finger(chart), onTap = { x, y -> tips.tap(chart, x / ctx.dp, y / ctx.dp) })
        chart.setOnTouchListener { _, ev ->
            // Only a finger that goes down: a chart taken off the page under one gets a cancel, even once it's gone.
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) touched += chart
            touch.onTouch(ev)
        }
    }

    /** The charts are all there: a box over one stays. */
    fun drawn() {
        update()
        tips.done()
    }

    /** The charts are there, or gone. */
    fun update() {
        val on = charts.isNotEmpty()
        val shown = on && (!barHides || zoom.isZoomed || held)
        bar?.visibility = if (on) VISIBLE else GONE
        if (bar != null && bar.keysOnly == shown) {
            bar.keysOnly = !shown
            invalidate()
        }
        bar?.show(zoom)
        button?.visibility = if (on && zoom.isZoomed) VISIBLE else GONE
        // Room to scroll the last chart out from under the bar.
        val under = if (bar != null && shown) ctx.px(56f + barBottom + 16f) else ctx.px(16f)
        (scroll as? android.widget.ScrollView)?.getChildAt(0)?.let { if (it.paddingBottom != under) it.setPadding(it.paddingLeft, it.paddingTop, it.paddingRight, under) }
    }

    /** Another range or selection: no charts, and all of the next ones shows. */
    fun clear() {
        tips.close()
        charts.clear()
        zoom = ChartZoom.WHOLE
        measured = null
        letGo()
        update()
    }

    /** No finger holds anything any more, whether or not it's still on the screen. */
    private fun letGo() {
        touched.clear()
        taps.clear()
        bar?.slider?.letGo()
        held = false
        waiting = null
        removeCallbacks(afterTouches)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        letGo()
        // A frame it asked for may never come.
        framed = false
    }

    private val fingerDown get() = touched.isNotEmpty() || bar?.slider?.pressed == true

    /** Now, or once no finger is on a chart or the bar; only the last asked for. */
    fun afterTouch(render: () -> Unit) {
        waiting = render.takeIf { fingerDown }
        if (waiting == null) render()
    }

    private fun change(next: ChartZoom) {
        if (zoom == next) return
        ChartTips.close()
        zoom = next
        update()
        if (framed) return
        framed = true
        postOnAnimation {
            framed = false
            for (d in charts) if (onScreen(d.chart)) draw(d, zoom to d.shown.second)
            if (!fingerDown) settle()
        }
    }

    /** Shows [start] to [end] percent of the charts, as the bar does (the parity cases); false without any. */
    internal fun show(start: Double, end: Double): Boolean {
        if (charts.isEmpty()) return false
        change(ChartZoom(start, end))
        return true
    }

    private fun reset() {
        held = false
        change(ChartZoom.WHOLE)
        update()
    }

    private fun hold(on: Boolean) {
        held = on
        update()
        if (!fingerDown) ended()
    }

    private fun ended() {
        if (fingerDown) return
        removeCallbacks(afterTouches)
        post(afterTouches)
    }

    /** Every chart at the window it ended on, their plots starting at one place again. */
    private fun settle() {
        if (charts.isEmpty()) return
        val now = zoom to labelWidth(zoom)
        for (d in charts) draw(d, now)
        bar?.slider?.keepFromBackSwipe()
    }

    /** Every chart again at the same window: the legend has hidden a line, or shown one. */
    fun redraw() {
        measured = null
        val now = zoom to labelWidth(zoom)
        for (d in charts) {
            d.words.reset()
            draw(d, now, anew = true)
        }
    }

    private fun draw(d: Drawn, now: Pair<ChartZoom, Float>, anew: Boolean = false) {
        if (d.shown == now && !anew) return
        d.shown = now
        d.draw(now.first, now.second)
    }

    private val at = IntArray(2)
    private fun onScreen(v: View): Boolean {
        if (!v.isShown) return false
        scroll.getLocationInWindow(at)
        val top = at[1]
        v.getLocationInWindow(at)
        return at[1] < top + scroll.height && at[1] + v.height > top
    }
}

/** `--ha-box-shadow-l` under a panel's floating 48 px `ha-button`, a pill: Reset zoom here, Add item over a to-do list. */
internal fun floatingButtonShadow(ctx: VitroCardContext) = DialogShadow(ctx.theme.dark, ctx.dp, ctx.px(48f) / 2f)
