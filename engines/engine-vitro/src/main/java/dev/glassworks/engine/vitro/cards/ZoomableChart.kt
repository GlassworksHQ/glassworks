/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.cardMoves
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.plainCardColor

/**
 * A chart that zooms by itself (`ha-chart-base` with `zoom-slider="auto"`, #3784): by two taps or a pinch, and then by the
 * slider under its time labels, or before 2026.11 with a button that shows all of it again and a finger along its time.
 * The plot gives up the slider's room, or the chart [grows] by it, as a timeline does.
 *
 * It keeps what draws it, not a copy of its data, and has no slider or button until it's zoomed. Drawing it again with new
 * data keeps its zoom and any finger on it. [onZoomed] is told each new window, and [onSettled] once the fingers are gone.
 */
@SuppressLint("ViewConstructor")
internal class ZoomableChart(
    private val ctx: VitroCardContext, private val grows: Boolean = false, zoom: ChartZoom = ChartZoom.WHOLE,
    private val onZoomed: (ChartZoom) -> Unit = {}, private val onSettled: () -> Unit = {},
    private val chartDp: Float = ctx.dp,
) : FrameLayout(ctx.context) {
    val chart = ChartView(ctx.context, chartDp)

    var zoom: ChartZoom = zoom
        private set

    /** Asked each time: the chart may be there before Home Assistant has said its release. */
    private val hasSlider get() = HaRelease.has(HaChange.HISTORY_ZOOM_BAR, ctx.haConfig())

    /** It draws bars: Home Assistant 2027.1 shows at least a quarter of them (`_hasBarSeries`). */
    var bars = false
        set(value) {
            field = value
            slider?.minRange = minRange
            zoom = zoom.widened(least)
        }
    private val least get() = if (bars && HaRelease.has(HaChange.CHART_BAR_ZOOM, ctx.haConfig())) ChartZoom.MIN_BARS else 0.0
    private val minRange get() = maxOf(least, ChartZoom.MIN_RANGE)
    private var naturalCss = 0f
    private var scene: ((ChartZoom, Float, Float) -> ChartScene)? = null
    private var slider: ChartZoomSlider? = null
    private var button: View? = null

    /** The slider has a finger or the focus, so it stays with all of the chart showing (`_zoomSliderHeld`). */
    private var held = false
    private var touched = false
    private var framed = false

    /** The plot has given up the slider's room, or the chart has grown by it. */
    private var roomy = false

    init {
        addView(chart, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        if (ctx.scope.colors != null) {
            var text = ctx.primaryInk
            var divider = ctx.livePaint("divider-color")
            ctx.onColors(this) {
                val nextText = ctx.primaryInk
                val nextDivider = ctx.livePaint("divider-color")
                if (text != nextText || divider != nextDivider) {
                    text = nextText
                    divider = nextDivider
                    if (scene == null) chart.redraw() else again()
                }
            }
        }
    }

    /** Its height without a slider, and its scene for a window, a width and a height, CSS px. */
    fun draw(heightCss: Float, scene: (ChartZoom, Float, Float) -> ChartScene) = drawn(heightCss, scene, null)

    /**
     * The same for a chart whose lines or bars can be drawn apart ([ChartPan]): while fingers move it, they're moved and
     * stretched. [aside]: they're made on the graph thread.
     */
    fun draw(heightCss: Float, aside: ChartAside? = null, scene: (ChartZoom, Float, Float, ChartPan?) -> ChartScene) =
        drawn(heightCss, { z, w, h -> scene(z, w, h, null) }, scene, aside)

    private var apart: ((ChartZoom, Float, Float, ChartPan?) -> ChartScene)? = null
    private var aside: ChartAside? = null
    private var stretch: ChartStretch? = null

    private fun drawn(
        heightCss: Float, scene: (ChartZoom, Float, Float) -> ChartScene, apart: ((ChartZoom, Float, Float, ChartPan?) -> ChartScene)?, aside: ChartAside? = null,
    ) {
        this.apart = apart
        this.aside = aside
        naturalCss = heightCss
        this.scene = scene
        overlay()
        chart.heightCss = naturalCss + if (roomy && grows) GROWTH else 0f
        redraw()
    }

    /** [ChartView.sizeInCard]: its height without a slider as [card] measures itself. */
    fun sizeInCard(card: View, heightCss: Float) {
        naturalCss = heightCss
        chart.sizeInCard(card, heightCss)
    }

    /** Draws it again: what its scene is made of has come. */
    fun again() = redraw()

    private var words: ((ChartZoom) -> ChartTapWords)? = null
    private val said = ZoomedWords({ zoom }) { z -> words!!(z) }
    private var listens = false

    /** A tap says [words] for the window that shows, at once; the second of two zooms instead. [of]: [ChartTaps.add]'s. */
    @SuppressLint("ClickableViewAccessibility")
    fun says(taps: ChartTaps, of: String, words: (ChartZoom) -> ChartTapWords) {
        this.words = words
        said.reset()
        taps.add(chart, of, said, touches = false)
        listen(taps.finger(chart)) { x, y -> taps.tap(chart, x, y) }
    }

    /** [onTap] is told of a tap, CSS px on the chart: at once, and the second of two zooms instead. [drag]: a finger along it. */
    @SuppressLint("ClickableViewAccessibility")
    fun listen(drag: ChartDrag?, onTap: (Float, Float) -> Unit) {
        // Once: a finger may be on it as it's drawn again.
        if (listens) return
        listens = true
        val touch = ChartZoomTouch(chart, pansNow = { !hasSlider }, plot = {
            val p = chart.builtScene?.plot
            if (p == null) 0f to 0f else p.left * chartDp to p.width() * chartDp
        }, zoom = { zoom }, onZoom = {
            held = false
            change(it)
        }, onEnd = { touched = false; settleLater() }, drag = drag, least = { least }, onTap = { x, y -> onTap(x / ctx.dp, y / ctx.dp) })
        chart.setOnTouchListener { _, ev ->
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) touched = true
            touch.onTouch(ev)
        }
    }

    /** Shows [start] to [end] percent, as the slider does (the parity cases). */
    internal fun show(start: Double, end: Double) = change(ChartZoom(start, end))

    private fun change(next: ChartZoom) {
        if (next == zoom) return overlay()
        ChartTips.close(chart)
        zoom = next
        unsettled = true
        onZoomed(next)
        // Its next frame draws it, once: what comes or goes over it doesn't.
        val waiting = framed
        framed = true
        overlay()
        if (waiting) return
        postOnAnimation {
            framed = false
            redraw()
            settleLater()
        }
    }

    /** What the plot gives up for the slider. */
    private val below: Float get() = if (roomy && !grows) ROOM else 0f

    /** What its scene is made for now, CSS px: [ChartView.sceneSize]. */
    fun sceneSize(): Pair<Float, Float>? = chart.sceneSize()?.let { (w, h) -> w to (h - below).coerceAtLeast(0f) }

    private fun redraw() {
        val z = zoom
        removeCallbacks(rest)
        if (apart != null && unsettled && (touched || slider?.pressed == true)) return move(z, anew = false)
        val later = aside
        val size = sceneSize()
        if (!moving || later == null || size == null) return whole()
        // The lines stay where the fingers left them until all of the chart is there.
        later.whole(z, size.first, size.second) { if (moving && z == zoom && later === aside && !touched) whole() }
    }

    /** All of it, with nothing apart. */
    private fun whole() {
        val draw = scene ?: return
        val z = zoom
        val below = below
        still()
        chart.setSizedScene { w, h -> draw(z, w, (h - below).coerceAtLeast(0f)) }
    }

    /** A frame with fingers on it: the lines there are, moved and stretched, or [anew] if they don't do any more. */
    private fun move(z: ChartZoom, anew: Boolean) {
        val parts = apart ?: return
        val below = below
        val over = stretch ?: ChartStretch(context, chartDp, chart::widestLayer).also {
            stretch = it
            addView(it, 1, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        if (!moving) { moving = true; cardMoves(this, true) }
        // Not laid out yet: it comes with the slider, in the first frame.
        if (over.height == 0) return chart.setSizedScene { w, h -> parts(z, w, (h - below).coerceAtLeast(0f), null) }
        var keep = !anew && over.does(z)
        if (!keep && aside != null) {
            make(over, z)
            // Meanwhile the ones there are. Before the first, the chart stays as it is.
            if (!over.shows) return
            keep = true
        }
        val pan = ChartPan(if (keep) null else over.around(z), if (keep) over.axis else null)
        chart.setSizedScene { w, h -> parts(z, w, (h - below).coerceAtLeast(0f), pan) }
        val now = chart.builtScene ?: return
        if (keep) over.place(now) else chart.stretch().let { (sx, sy) -> over.take(now, z, pan, sx, sy) }
        if (z != over.at) postDelayed(rest, REST_MS)
    }

    private var making = false

    /** The lines for [z] from the graph thread, one at a time: a window that's passed by then is left out. */
    private fun make(over: ChartStretch, z: ChartZoom) {
        val from = aside ?: return
        val (w, h) = sceneSize() ?: return
        if (making) return
        making = true
        val pan = ChartPan(over.around(z))
        val lines = from.lines(z, w, h, pan)
        GraphWork.run(ctx.main, { runCatching(lines) }) { made ->
            making = false
            if (!moving) return@run
            // New data has come since: its own lines, then.
            if (from !== aside) return@run move(zoom, anew = true)
            chart.stretch().let { (sx, sy) -> over.take(made.getOrNull() ?: return@run, z, pan, sx, sy) }
            // The fingers may be gone, and the rest of the chart on its way.
            removeCallbacks(rest)
            move(zoom, anew = false)
        }
    }

    private var moving = false

    /** The fingers rest: the lines as they should be, meanwhile. */
    private val rest = Runnable { if (moving) move(this@ZoomableChart.zoom, anew = true) }

    /** All in one again. */
    private fun still() {
        if (!moving) return
        moving = false
        stretch?.drop()
        cardMoves(this, false)
    }

    /** Its window has changed since [onSettled] was last told. */
    private var unsettled = false

    private val settle = Runnable {
        if (!unsettled || touched || slider?.pressed == true) return@Runnable
        unsettled = false
        slider?.keepFromBackSwipe()
        if (moving) redraw()
        onSettled()
    }

    private fun settleLater() {
        removeCallbacks(settle)
        post(settle)
    }

    /**
     * Before 2026.11 a view that comes back shows all of its charts: `_setupChart` makes them again and clears `_isZoomed`.
     * Since then it zooms the new ones as the old ones were. Vitro's stay as they are, only hidden.
     */
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (!hasSlider && !isShown && zoom.isZoomed) change(ChartZoom.WHOLE)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(settle)
        removeCallbacks(rest)
        still()
        // A frame it asked for may never come, nor the end of a touch.
        framed = false
        touched = false
        held = false
    }

    /** The slider or the button, there only while they have something to do. */
    private fun overlay() {
        val shows = hasSlider && (zoom.isZoomed || held)
        if (zoom.isZoomed && button == null) button = (if (hasSlider) smallReset() else resetButton()).also { addView(it) }
        button?.visibility = if (zoom.isZoomed) VISIBLE else GONE
        if (shows && slider == null) slider = ChartZoomSlider(ctx, ::change, { held = false; change(ChartZoom.WHOLE) }, ::hold).also {
            it.visibility = GONE
            it.minRange = minRange
            addView(it, LayoutParams(MATCH_PARENT, ctx.px(ChartZoomSlider.HEIGHT), Gravity.BOTTOM or Gravity.LEFT).apply { leftMargin = ctx.px(RESET + 4f); bottomMargin = ctx.px(BOTTOM) })
        }
        slider?.zoom = zoom
        if (roomy == shows) return
        roomy = shows
        slider?.let {
            it.reachable = shows
            it.visibility = if (shows) VISIBLE else GONE
        }
        // `zoom-slider-fade-in`; they go at once.
        if (shows) for (v in listOfNotNull(slider, button)) {
            v.alpha = 0f
            v.animate().alpha(1f).duration = FADE_MS
        }
        if (grows) chart.heightCss = naturalCss + if (shows) GROWTH else 0f
        if (!framed) redraw()
    }

    private fun hold(on: Boolean) {
        held = on
        overlay()
        if (!on) settleLater()
    }

    private fun reset(icon: Float, color: Int, size: LayoutParams) = FrameLayout(ctx.context).apply {
        addView(MdiIconView(ctx.context).also { it.setIcon("mdi:restart", color) }, size.also { it.width = ctx.px(icon); it.height = ctx.px(icon) })
        contentDescription = HaText.ui("ui.components.history_charts.zoom_reset")
        isFocusable = true
        setOnClickListener { held = false; change(ChartZoom.WHOLE) }
    }

    /** `.slider-reset`: 24 px at the slider's left on any page, the finger's room up to the slider and a little over it. */
    private fun smallReset() = reset(18f, ctx.secondaryInk, LayoutParams(0, 0, Gravity.BOTTOM or Gravity.LEFT).apply { leftMargin = ctx.px(3f); bottomMargin = ctx.px(BOTTOM + 3f) }).apply {
        ctx.onColors(this) { (getChildAt(0) as MdiIconView).tintColor = ctx.secondaryInk }
        layoutParams = LayoutParams(ctx.px(RESET + 4f), ctx.px(ROOM), Gravity.BOTTOM or Gravity.LEFT)
    }

    /** `.zoom-reset` before 2026.11: at the top of the chart's inline end, 32 px, or 22 on a timeline. */
    private fun resetButton(): View {
        val size = ctx.px(if (grows) 22f else 32f)
        return reset(if (grows) 16f else 24f, ctx.liveColor("primary-color"), LayoutParams(0, 0, Gravity.CENTER)).apply {
            fun paint() {
                (getChildAt(0) as MdiIconView).tintColor = ctx.liveColor("primary-color")
                background = GradientDrawable().apply {
                    cornerRadius = ctx.px(4f).toFloat()
                    setColor(ctx.localFill("card-background-color", ctx.theme.plainCardColor))
                    setStroke(ctx.px(1f).coerceAtLeast(1), ctx.shortBorderColor("divider-color"))
                }
            }
            paint()
            ctx.onColors(this) { paint() }
            val end = if (pageRtl()) Gravity.LEFT else Gravity.RIGHT
            layoutParams = LayoutParams(size, size, Gravity.TOP or end).apply { setMargins(ctx.px(4f), ctx.px(if (grows) 0f else 16f), ctx.px(4f), 0) }
        }
    }

    companion object {
        /** `ZOOM_SLIDER_BOTTOM` and `ZOOM_RESET_SIZE`. */
        private const val BOTTOM = 4f
        private const val RESET = 24f

        /** `ZOOM_SLIDER_SPACE`: what the plot gives up. */
        internal const val ROOM = BOTTOM + ChartZoomSlider.HEIGHT + 8f

        /** What a timeline grows by: the slider takes 10 px of the 30 under its rows, past the 20 its labels need. */
        internal const val GROWTH = ROOM - (HaTimelineChart.GRID_BOTTOM - 20f)
        private const val FADE_MS = 250L

        /** How long the fingers rest before the lines are drawn as they should be. */
        private const val REST_MS = 100L
    }
}

/**
 * How wide the value axis of each of a card's charts is (`_yWidth`, `state-history-chart-line`): it only grows, so a zoom
 * doesn't move the plots, and starts over when its labels get more or fewer decimals.
 */
internal class AxisWidths {
    private val widths = HashMap<String, Pair<Int, Float>>()

    fun of(kind: String, spec: LineChartSpec): Float {
        val (digits, now) = HaLineChart.yAxisWidth(spec)
        val width = widths[kind]?.takeIf { it.first == digits }?.let { maxOf(it.second, now) } ?: now
        widths[kind] = digits to width
        return width
    }

    fun clear() = widths.clear()
}

/** A chart's words for the window it shows, made once per zoom/scene and reused across scrub moves. */
internal class ZoomedWords(private val zoom: () -> ChartZoom, private val words: (ChartZoom) -> ChartTapWords) : ChartTapWords {
    private var cachedZoom: ChartZoom? = null
    private var cachedScene: ChartScene? = null
    private var cached: ChartTapWords? = null

    fun reset() {
        cachedZoom = null
        cachedScene = null
        cached = null
    }

    private fun current(scene: ChartScene): ChartTapWords {
        val z = zoom()
        val existing = cached
        if (existing != null && cachedZoom == z && cachedScene === scene) return existing
        return words(z).also { cachedZoom = z; cachedScene = scene; cached = it }
    }

    override fun at(scene: ChartScene, x: Float, y: Float) = current(scene).at(scene, x, y)
    override fun last(scene: ChartScene) = current(scene).last(scene)
    override fun entityAt(scene: ChartScene, x: Float, y: Float) = current(scene).entityAt(scene, x, y)
}
