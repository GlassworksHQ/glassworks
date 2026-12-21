/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.PausableTimer
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject

/** Has every trend graph in this view read the tile's exact top ([TrendGraphFeatureView.readOriginY]), as the tile lays out. */
internal fun View.readTrendGraphOrigins(card: View = this) {
    if (this is TrendGraphFeatureView) readOriginY(card) else if (this is android.view.ViewGroup) for (i in 0 until childCount) getChildAt(i).readTrendGraphOrigins(card)
}

/**
 * HA's tile `trend-graph` feature (`hui-trend-graph-card-feature.ts`, frontend 20261125.1): a numeric sensor's history
 * over `hours_to_show` (24) from `history/stream`, drawn as `hui-graph-base` draws it, in the feature's 42 px, its
 * bottom corners rounded 8 px. The line is `--feature-color` at 80 % opacity, 2 px wide, over a 10 % fill that closes on
 * the graph's zero (`yAxisOrigin`: the bottom while every value is positive).
 *
 * - **Before the history** (or with HA's `history` integration not loaded, when it never asks): the current state as a
 *   flat line, HA's loading state, drawn as a still frame of its shimmer.
 * - **The history:** `detail` (default true) samples one point per 5 px (at least 10, and one per hour), else one mean
 *   per hour; the x axis is the whole window up to now, so a quiet sensor draws a flat line to the right edge. Empty,
 *   it's the current state alone (`limitedHistoryFromStateObj`).
 * - **Nothing numeric to plot:** HA's "No state history found.", centred; a refused stream: its message.
 *
 * Recomputed every minute, so the window keeps moving. Only for a sensor with a unit or a state class
 * (`supportsTrendGraphCardFeature`): any other entity draws nothing, but the feature keeps its 42 px (the view is
 * [View.INVISIBLE]): its host is `height: var(--feature-height)` whatever it renders, so HA's tile keeps the room.
 */
internal class TrendGraphFeatureView(private val ctx: VitroCardContext, config: JSONObject, private val entityId: String) : View(ctx.context) {
    /**
     * `hours_to_show ?? 24`: only an absent or null value is the default. A quoted number (`"6"`, which the compat rule
     * lets through as a number) is that number, as HA's arithmetic (`hourToShow * HOUR`) coerces it.
     */
    private val hoursToShow: Double = when (val v = if (config.isNull("hours_to_show")) null else config.opt("hours_to_show")) {
        null -> DEFAULT_HOURS
        is Number -> v.toDouble()
        is String -> HaGraph.jsNumber(v).takeIf { it.isFinite() } ?: DEFAULT_HOURS
        else -> DEFAULT_HOURS
    }

    /** `detail !== false`: anything but `false` is high detail. */
    private val detail: Boolean = config.opt("detail") != false

    private val dp = ctx.dp
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * dp
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val infoPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ctx.theme.primaryTextColor
        textSize = 14f * dp
        textAlign = Paint.Align.CENTER
    }

    /** `--feature-color`, the tile's: the line and the fill take it. */
    var color: Int = ctx.theme.accentColor
        set(v) {
            field = v
            linePaint.color = CardSurface.withAlpha(v, 0.8f)
            fillPaint.color = CardSurface.withAlpha(v, 0.1f)
            invalidate()
        }

    init {
        color = ctx.theme.accentColor
        // `pointer-events: none`: taps fall through to the tile.
        isClickable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private val since202612: Boolean get() = HaRelease.has(HaChange.GRAPH_DOWN_SAMPLING, ctx.haConfig())

    /**
     * The recorder's answer (`historyStates[entity]`): null until the stream's first. Kept as HA sent it; an empty one
     * stands for the current state ([requestBuild]), whenever that arrives.
     */
    private var history: List<HistoryState>? = null

    /**
     * A refusal that came before HA's components were known (a kept dashboard drawn before `get_config`): HA's own
     * graph never asks then, so it isn't final. Once the components are known, [recheck] asks again, or not at all.
     */
    private var refusedBlind = false
    private var stream: HaGraph.Stream? = null
    private var unsubscribe: (() -> Unit)? = null

    /** A refused stream's message (`_error`): shown in place of the graph from then on. */
    private var error: String? = null

    /** What the last build drew: the line and fill, or nothing to plot ([empty]). */
    private var line: Path? = null
    private var fill: Path? = null
    private var empty = false
    private var builtFor = -1
    private var buildToken = 0

    /** Whether the entity is a numeric sensor ([supports]): set by the tile on each state. */
    fun bind(s: EntityState?) {
        visibility = if (s != null && supports(s)) VISIBLE else INVISIBLE
        // Back after [reset] (its entity was missing): a fresh stream, as HA's fresh feature asks for one.
        if (s != null && unsubscribe == null && error == null && !refusedBlind && isAttachedToWindow) subscribe()
        recheck()
        // Before the history, or with an empty one: the current state's line follows the state.
        if (history.isNullOrEmpty()) requestBuild()
    }

    /** A refusal before the components were known ([refusedBlind]): asks again once they are (or never, without history). */
    private fun recheck() {
        if (!refusedBlind || ctx.haConfig().optJSONArray("components") == null) return
        refusedBlind = false
        if (isAttachedToWindow) subscribe()
    }

    /**
     * The tile's entity is missing (`hui-tile-card` renders a warning instead of its features, and new ones once it's
     * back): no stream, history or refusal kept from before. Its next state ([bind]) asks for a new stream.
     */
    fun reset() {
        unsubscribe?.invoke()
        unsubscribe = null
        stream = null
        history = null
        error = null
        refusedBlind = false
        buildToken++
        line = null
        fill = null
        empty = false
        builtFor = -1
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        redraw.schedule(60_000L)
        subscribe()
        requestBuild()
    }

    override fun onDetachedFromWindow() {
        redraw.cancel()
        unsubscribe?.invoke()
        unsubscribe = null
        stream = null
        super.onDetachedFromWindow()
    }

    /** Every minute (`setInterval(_calculateCoordinates, 60000)`): the window moves with the clock. */
    private val redraw: PausableTimer = PausableTimer(ctx.main) {
        recheck()
        requestBuild()
        redraw.schedule(60_000L)
    }

    /** The tile waits (culled, hidden, the screen off): so does the minute's redraw. */
    fun setPaused(paused: Boolean) = redraw.setPaused(paused)

    /**
     * `_subscribeHistory`: not with HA's `history` integration known not to be loaded (`get_config`'s `components`
     * without it), and not again after HA refused it. A config without the list (none read yet) doesn't stop it, as the
     * footer's graph never asks.
     */
    private fun subscribe() {
        if (unsubscribe != null || error != null) return
        val components = ctx.haConfig().optJSONArray("components")
        if (components != null && (0 until components.length()).none { components.opt(it) == "history" }) return
        val s = HaGraph.Stream(hoursToShow)
        stream = s
        val blind = components == null
        unsubscribe = ctx.subscribeWsFresh({
            HaGraph.historyStreamMessage(listOf(entityId), hoursToShow, ctx.now()) { ctx.store[it] != null }
        }, { ev, first ->
            ctx.main.post {
                if (stream !== s) return@post
                val now = ctx.now()
                GraphWork.run(ctx.main, {
                    if (first) s.restart()
                    s.process(ev, now)[entityId].orEmpty()
                }) { states ->
                    if (stream !== s) return@run
                    history = states
                    requestBuild()
                }
            }
        }, { err ->
            ctx.main.post {
                if (stream !== s) return@post
                stream = null
                unsubscribe = null
                // Before the components were known: not final ([refusedBlind]); the loading line stays meanwhile.
                if (blind) {
                    refusedBlind = true
                    return@post
                }
                // `this._error.message || this._error.code`.
                error = err?.text("message") ?: err?.text("code").orEmpty()
                buildToken++
                invalidate()
            }
        })
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != oldw || h != oldh) requestBuild()
    }

    private class Built(val width: Int, val line: Path?, val fill: Path?, val empty: Boolean)

    /** `_calculateCoordinates`, on the graph thread, for the size and history now. */
    private fun requestBuild() {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        val current = ctx.store[entityId]?.let { HistoryState(it.state, it.lastUpdated) }
        // `if (!history?.length) history = limitedHistoryFromStateObj(stateObj)`: an empty answer is the current state.
        val states = history?.let { if (it.isEmpty() && current != null) listOf(current) else it }
        // Before the history and without a state: nothing yet (`if (!stateObj) return`).
        if (states == null && current == null) return
        val token = ++buildToken
        val now = ctx.now().toDouble()
        val modern = since202612
        GraphWork.run(ctx.main, { build(states, current, w, h, now, modern) }) { built ->
            if (token != buildToken) return@run
            builtFor = built.width
            line = built.line
            fill = built.fill
            empty = built.empty
            invalidate()
        }
    }

    private fun build(states: List<HistoryState>?, current: HistoryState?, width: Int, height: Int, now: Double, modern: Boolean): Built {
        val wCss = width / dp.toDouble()
        val hCss = height / dp.toDouble()
        val coords = if (states == null) {
            // History not loaded yet: the loading state, from the current state alone, no window.
            HaGraph.graphCoords(listOfNotNull(current), wCss, hCss, 10.0, null, null, null, null, useMean = false, since202612 = modern)
        } else {
            // Sample to 1 point per hour for low detail or 1 point per 5 pixels for high detail.
            val maxDetails = if (detail) maxOf(10.0, wCss / 5, hoursToShow) else maxOf(10.0, hoursToShow)
            HaGraph.graphCoords(states, wCss, hCss, maxDetails, now - hoursToShow * HaGraph.HOUR_MS, now, null, null, !detail, modern)
        }
        if (coords.points.isEmpty()) return Built(width, null, null, empty = true)
        val p = HaGraph.smoothPath(coords.points, dp) ?: return Built(width, null, null, empty = false)
        val origin = (coords.yAxisOrigin * dp).toFloat()
        val f = Path()
        f.addPath(p)
        f.lineTo((coords.points.last()[0] * dp).toFloat(), origin)
        f.lineTo(0f, origin)
        f.close()
        return Built(width, p, f, empty = false)
    }

    /** Tests: the line's bounds as built (null: none), in device px. */
    internal fun lineBoundsForTests(): RectF? = line?.let { RectF().also { r -> it.computeBounds(r, true) } }

    /** Tests: whether the minute's redraw is posted (nothing is while the tile waits). */
    internal val redrawPostedForTests: Boolean get() = redraw.isPosted

    /** Tests: the refusal shown in place of the graph, if any. */
    internal val errorForTests: String? get() = error

    /** Tests: whether the history has arrived (else the loading line, from the state). */
    internal val hasHistoryForTests: Boolean get() = history != null

    private val clip = Path()
    private val clipRect = RectF()

    /**
     * How far GeckoView draws the path off where this view draws it at a whole card top, whole device px. GeckoView
     * snaps hui-graph-base's svg origin to the device grid from the tile's exact top ([ExactOrigin.ofY]), at the graph's
     * exact offset in the card ([exactTopIn]). At 1.5x that's a half px (120 - 1 - 12 - 42 = 65 CSS px, 97.5), so a tile
     * at 5799.7 draws it a px higher than one at a whole 5800 (#3298's device run, w498: GeckoView's line -1.0 px; a
     * sub-px translate moved Vitro's 0.3). A whole top draws what this view draws ([ExactOrigin.snap] at 0), so that
     * stays as it is. Read as the tile lays out ([readOriginY]); a new one redraws.
     */
    private var originShiftY = 0

    /** Reads [originShiftY] in [card], where the tile now sits, and redraws for a new one. Layout only, no allocation. */
    internal fun readOriginY(card: View) {
        val exact = exactTopIn(card)
        val shift = if (exact.isNaN()) 0 else ExactOrigin.ofY(card).let { f -> ExactOrigin.snap(f, exact) - ExactOrigin.snap(0f, exact) }
        if (shift == originShiftY) return
        originShiftY = shift
        invalidate()
    }

    /**
     * The graph's exact top in [card], device px, from CSS lengths, as GeckoView lays it out: `hui-card-features` sits at
     * the bottom of the card's content box, each feature its 42 px over a 12 px gap (the last over the 12 px padding),
     * so the graph is the card's exact height less its bottom border, its card_mod padding and a feature and its gap for
     * the graph and each shown row under it. At 2.625x, a 2-row tile's graph is at 65 CSS px, 170.625; the laid px
     * (`(42 x 2.625)` truncated to 110) put it at 170.875, and a tile at a .3 below a whole px drew it a px low (#3298
     * review). The card's height is its sections slot's CSS height ([HaGridLayout.LayoutParams.fixedExact]: its rows of
     * the theme's `--ha-section-grid-row-height` over `--ha-section-grid-row-gap`), never its laid px: 2 rows of 50 px
     * at 2.625x are 283.5, laid out at 284.
     *
     * NaN wherever that CSS height isn't known, and the graph is drawn where the view lays it out, as before #3298: a
     * tile at its content's height (`rows: auto`, a stack, a masonry or panel view), whose height HA sums from its
     * content (110 CSS px with one graph, 192.5 at 1.75x where the view is 192), or one card_mod sizes or moves itself.
     *
     * The border is the one the card draws: none for `border: none` or a card inside vertical-stack-in-card. As in
     * the device-verified 1.5x case, it's counted at its CSS width (the theme's 1 px, a card_mod width), and at its
     * device px when neither gives what's drawn (0 for none).
     *
     * NaN for a graph beside the info (`features_position: inline`): it's centred in the info row, whose exact height
     * this doesn't know, so it's drawn where the view lays it out.
     */
    private fun exactTopIn(card: View): Double {
        var row: View = this
        var column: View = this
        while (true) {
            val up = column.parent as? View ?: return Double.NaN
            if (up === card) break
            row = column
            column = up
        }
        val col = column as? android.view.ViewGroup ?: return Double.NaN
        val at = col.indexOfChild(row)
        // The column's first row is the info row: an inline graph.
        if (at <= 0) return Double.NaN
        var rows = 1
        for (i in at + 1 until col.childCount) if (col.getChildAt(i).visibility != GONE) rows++
        // NaN for a slot of the card's own height (`rows: auto`).
        val height = (card.layoutParams as? HaGridLayout.LayoutParams)?.fixedExact ?: return Double.NaN
        if (height.isNaN()) return Double.NaN
        val surface = card as? CardSurface
        val mod = surface?.activeCardMod
        // A card card_mod pins or sizes itself: `height` (`auto` too, its content's height, not the slot's), `min-height`.
        if (mod != null && (mod.positionFixed || mod.fixedHeight != null || mod.minHeight != null)) return Double.NaN
        val border = surface?.drawnBorderBottomPx ?: 0
        val modBorder = mod?.borderWidthDp
        val borderCss = when {
            modBorder != null && CardSurface.borderPx(modBorder, dp) == border -> modBorder
            CardSurface.borderPx(ctx.theme.cardBorderWidthDp, dp) == border -> ctx.theme.cardBorderWidthDp
            else -> border / dp
        }
        val pad = surface?.cssPaddingBottomPx ?: 0
        val modPad = mod?.paddingInsets?.bottom ?: mod?.paddingDp
        val padCss = if (modPad != null && ctx.px(modPad) == pad) modPad else pad / dp
        return height - (borderCss + padCss + rows * (FEATURE_HEIGHT_CSS + FEATURE_GAP_CSS)) * dp.toDouble()
    }

    /** Tests: the whole px the path is drawn off this view's top. */
    internal val originShiftForTests: Int get() = originShiftY

    override fun onDraw(canvas: Canvas) {
        error?.let {
            canvas.drawText(it, width / 2f, height / 2f - (infoPaint.ascent() + infoPaint.descent()) / 2f, infoPaint)
            return
        }
        if (builtFor != width) return
        if (empty) {
            // `.no-history-found`: the message centred in the feature.
            val text = HaText.ui("ui.components.history_charts.no_history_found")
            canvas.drawText(text, width / 2f, height / 2f - (infoPaint.ascent() + infoPaint.descent()) / 2f, infoPaint)
            return
        }
        val l = line ?: return
        // `border-bottom-left-radius: 8px; border-bottom-right-radius: 8px; overflow: hidden`.
        val r = 8f * dp
        clipRect.set(0f, 0f, width.toFloat(), height.toFloat())
        clip.reset()
        clip.addRoundRect(clipRect, floatArrayOf(0f, 0f, 0f, 0f, r, r, r, r), Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clip)
        canvas.translate(0f, originShiftY.toFloat())
        fill?.let { canvas.drawPath(it, fillPaint) }
        canvas.drawPath(l, linePaint)
        canvas.restore()
    }

    companion object {
        /** `DEFAULT_HOURS_TO_SHOW`. */
        const val DEFAULT_HOURS = 24.0

        /** `supportsTrendGraphCardFeatureFromState`: a sensor with a unit of measurement or a state class. */
        fun supports(s: EntityState): Boolean {
            if (s.entityId.substringBefore('.') != "sensor") return false
            fun truthy(v: Any?) = v != null && v != false && v != "" && v != JSONObject.NULL
            return truthy(s.attributes["unit_of_measurement"]) || truthy(s.attributes["state_class"])
        }
    }
}
