/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.energy.EnergyDistribution
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.Attention
import dev.glassworks.engine.vitro.ui.CardSpill
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.OnScreenWatch
import dev.glassworks.engine.vitro.ui.SlowTicker
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Non-inherited SVG `stroke:` / dot `background-color:` colors for [EnergyFlowView] (`initial`/invalid -> transparent, #5642). */
internal data class FlowStrokes(
    val primaryText: Int,
    val lowCarbon: Int,
    val solar: Int,
    val gas: Int,
    val water: Int,
    val gridConsumption: Int,
    val gridReturn: Int,
    val batteryIn: Int,
    val batteryOut: Int,
)

/** Pre-resolved CSS colors for [EnergyFlowView] so dot animation frames do zero variable lookups (#5443). */
internal data class FlowPalette(
    val primaryText: Int,
    val secondaryText: Int,
    val primary: Int,
    val lowCarbon: Int,
    val solar: Int,
    val gas: Int,
    val water: Int,
    val gridConsumption: Int,
    val gridReturn: Int,
    val batteryIn: Int,
    val batteryOut: Int,
    val strokes: FlowStrokes = FlowStrokes(primaryText, lowCarbon, solar, gas, water, gridConsumption, gridReturn, batteryIn, batteryOut),
)

/**
 * The energy distribution card's `.card-content`: its circles and lines ([EnergyFlowStill]) and, over them, a dot along
 * each line with a flow ([EnergyFlowDots]). While the dots may move, what stands still is a layer of its own: a frame
 * then draws that one picture and the dots, not every line, ring and text under them again.
 */
internal class EnergyFlowView(private val ctx: VitroCardContext, paused: () -> Boolean) : FrameLayout(ctx.context) {
    private val still = EnergyFlowStill(ctx)
    private val dots = EnergyFlowDots(ctx, still, paused)

    internal val paletteResolves: Int get() = still.paletteResolves

    val exactHeightPx: Float get() = still.contentCss * ctx.dp

    /** The space over the first row, CSS px: `.card-content`'s padding, or none under a title. */
    var topCss: Float
        get() = still.topCss
        set(v) { still.topCss = v }

    /** The low-carbon circle is a link. */
    var onLowCarbon: () -> Unit
        get() = still.onLowCarbon
        set(v) { still.onLowCarbon = v }

    /** Three circles don't fit a narrow card: the last runs out of it, as nothing in HA's page cuts it. */
    private val spill = CardSpill(this)

    init {
        clipChildren = false
        // From the left on any page (`direction: ltr`), also when they're wider than the card.
        addView(still, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.LEFT))
        addView(dots, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.LEFT))
        ctx.onColors(this) { if (still.refreshPalette()) dots.refreshColors() }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        dots.measure(MeasureSpec.makeMeasureSpec(still.measuredWidth, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(still.measuredHeight, MeasureSpec.EXACTLY))
        if (still.measuredWidth > measuredWidth) spill.spill() else spill.unspill()
    }

    /** Shows [d] as [w] says it. */
    fun show(d: EnergyDistribution, w: EnergyFlowStill.Words) {
        still.show(d, w)
        dots.start()
    }

    /** [EnergyFlowStill.showCharge]. */
    fun showCharge(w: EnergyFlowStill.Words): Boolean = still.showCharge(w)

    /** Something changed whether the dots may run: the card waits or doesn't. [back]: its dashboard or the screen is back, so somebody is there. */
    fun follow(back: Boolean) {
        if (back) Attention.here()
        dots.start()
    }

    /** Whether a frame of the dots is asked for (tests: none is while they can't be seen). */
    internal val moving: Boolean get() = dots.running

    /** Whether what stands still is on its layer (tests). */
    internal val layered: Boolean get() = still.layerType == LAYER_TYPE_HARDWARE
}

/**
 * What stands still in the energy distribution: up to three rows of 80 px circles (solar, gas and water over the grid
 * and the home, over the batteries) and the lines between them.
 * Laid out as HA's flex rows are (`justify-content: space-between`, 500 px at most, in the middle; an empty place 84 px
 * wide that gives way), always left to right (`direction: ltr`), in CSS px from the card's inside edge. Measured in
 * Firefox at 1.5 on `energy-distribution-everything`.
 */
internal class EnergyFlowStill(private val ctx: VitroCardContext) : ViewGroup(ctx.context) {
    /** Each circle's label and value, null for a circle the home doesn't have. */
    class Words(
        val lowCarbon: Pair<String, String>?, val solar: Pair<String, String>?, val gas: Pair<String, String>?, val water: Pair<String, String>?,
        val grid: Pair<String, String>?, val returned: String?, val home: Pair<String, String>,
        val battery: String?, val batteryIn: String, val batteryOut: String, val charge: String?, val batteryIcon: String,
    ) {
        /** What TalkBack reads for the battery's circle. */
        val batterySaid: String get() = listOfNotNull(battery, charge, "↓ $batteryIn", "↑ $batteryOut").joinToString(", ")
    }

    /** The space over the first row, CSS px: `.card-content`'s padding, or none under a title. */
    var topCss = 16f

    /** The low-carbon circle is a link. */
    var onLowCarbon: () -> Unit = {}

    /** One line in a circle: an icon before a text, either alone. [top] and [height] are in the circle, CSS px. */
    private class Part(
        val icon: MdiIconView?, val iconCss: Float, val text: TextView?, val top: Float, val textTop: Float, val lineCss: Float,
        val colorOf: (FlowPalette) -> Int,
    )

    /** A circle at ([left], [top]) (its 80 px box), its parts, its label and whether that's over it. */
    private class Circle(
        var color: Int, val colorOf: (FlowPalette) -> Int, val parts: List<Part>, val label: TextView?, val above: Boolean, val button: View,
    ) {
        var left = 0f
        var top = 0f
    }

    /** A line HA draws as an SVG path: [path] in CSS px of the view. */
    class Line(val name: String, var color: Int, val path: Path, internal val colorOf: (FlowPalette) -> Int)

    internal var paletteResolves = 0
        private set

    private fun resolvePalette(): FlowPalette {
        paletteResolves++
        return FlowPalette(
            primaryText = ctx.primaryInk,
            secondaryText = ctx.secondaryInk,
            primary = ctx.liveColor("primary-color"),
            lowCarbon = ctx.liveColor("energy-non-fossil-color"),
            solar = ctx.liveColor("energy-solar-color"),
            gas = ctx.liveColor("energy-gas-color"),
            water = ctx.liveColor("energy-water-color"),
            gridConsumption = ctx.liveColor("energy-grid-consumption-color"),
            gridReturn = ctx.liveColor("energy-grid-return-color"),
            batteryIn = ctx.liveColor("energy-battery-in-color"),
            batteryOut = ctx.liveColor("energy-battery-out-color"),
            strokes = FlowStrokes(
                primaryText = ctx.livePaint("primary-text-color"),
                lowCarbon = ctx.livePaint("energy-non-fossil-color"),
                solar = ctx.livePaint("energy-solar-color"),
                gas = ctx.livePaint("energy-gas-color"),
                water = ctx.livePaint("energy-water-color"),
                gridConsumption = ctx.livePaint("energy-grid-consumption-color"),
                gridReturn = ctx.livePaint("energy-grid-return-color"),
                batteryIn = ctx.livePaint("energy-battery-in-color"),
                batteryOut = ctx.livePaint("energy-battery-out-color"),
            ),
        )
    }

    var palette: FlowPalette = resolvePalette()
        private set

    var shown: EnergyDistribution? = null
        private set
    private var circles: Map<String, Circle> = emptyMap()
    var lines: List<Line> = emptyList()
        private set
    var contentCss = 0f
        private set

    /** The flows' box, CSS px: what goes past it is cut. */
    val flowBox = RectF()
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val oval = RectF()

    init {
        setWillNotDraw(false)
        clipChildren = false
    }

    /** Re-resolves CSS variables once on template change and repaints circles, labels, icons, and lines in place. */
    fun refreshPalette(): Boolean {
        val next = resolvePalette()
        if (next == palette) return false
        palette = next
        for (c in circles.values) {
            c.color = c.colorOf(next)
            c.label?.setTextColor(next.secondaryText)
            for (p in c.parts) {
                val ink = p.colorOf(next)
                p.icon?.tintColor = ink
                p.text?.setTextColor(ink)
            }
        }
        for (l in lines) l.color = l.colorOf(next)
        invalidate()
        return true
    }

    /** Shows [d] as [w] says it. */
    fun show(d: EnergyDistribution, w: Words) {
        shown = d
        removeAllViews()
        val mainOf: (FlowPalette) -> Int = FlowPalette::primaryText
        val out = LinkedHashMap<String, Circle>()
        fun alone(
            name: String, words: Pair<String, String>?, icon: String, colorOf: (FlowPalette) -> Int, above: Boolean,
            iconColorOf: (FlowPalette) -> Int = mainOf, tap: Boolean = false, named: Boolean = true,
        ) {
            if (words == null) return
            // An icon (24 px and 2 under it) and a 12 px line, in the middle of the circle.
            val parts = listOf(part(icon, 24f, null, 21f, iconColorOf), part(null, 0f, words.second, 47f, mainOf))
            out[name] = circle(colorOf, parts, words.first.takeIf { named }, above, "${words.first}, ${words.second}", tap)
        }
        alone("lowCarbon", w.lowCarbon, "mdi:leaf", FlowPalette::lowCarbon, above = true, iconColorOf = FlowPalette::lowCarbon, tap = true)
        alone("solar", w.solar, "mdi:solar-power", FlowPalette::solar, above = true)
        alone("gas", w.gas, "mdi:fire", FlowPalette::gas, above = true)
        // Water goes under the home where gas has its place over it, and the home then has no label.
        val under = w.gas != null && w.water != null
        alone("water", w.water, "mdi:water", FlowPalette::water, above = !under)
        if (w.grid != null) {
            val boughtOf: (FlowPalette) -> Int = FlowPalette::gridConsumption
            val soldOf: (FlowPalette) -> Int = FlowPalette::gridReturn
            out["grid"] = if (w.returned == null) {
                circle(boughtOf, listOf(part("mdi:transmission-tower", 24f, null, 21f, mainOf), part(null, 0f, w.grid.second, 47f, boughtOf)), w.grid.first, false, "${w.grid.first}, ${w.grid.second}")
            } else {
                circle(boughtOf, listOf(part("mdi:transmission-tower", 24f, null, 13f, mainOf), part("mdi:arrow-left", 12f, w.returned, 39f, soldOf),
                    part("mdi:arrow-right", 12f, w.grid.second, 53f, boughtOf)), w.grid.first, false, "${w.grid.first}, ← ${w.returned}, → ${w.grid.second}")
            }
        }
        alone("home", w.home, "mdi:home", FlowPalette::primary, above = false, named = !under)
        if (w.battery != null) {
            out["battery"] = circle(FlowPalette::batteryOut, listOf(part(w.batteryIcon, 24f, w.charge, 13f, mainOf), part("mdi:arrow-down", 12f, w.batteryIn, 39f, FlowPalette::batteryIn),
                part("mdi:arrow-up", 12f, w.batteryOut, 53f, FlowPalette::batteryOut)), w.battery, false, w.batterySaid)
        }
        circles = out
        requestLayout()
        invalidate()
    }

    private fun part(icon: String?, iconCss: Float, words: String?, top: Float, colorOf: (FlowPalette) -> Int): Part {
        val color = colorOf(palette)
        val image = icon?.let { name -> MdiIconView(ctx.context).apply { setIcon(name, color) }.also { addView(it) } }
        val text = words?.let { s ->
            cssText(ctx, ctx.pageSize(PageSize.S), color).apply { text = s; maxLines = 1 }.also { addView(it) }
        }
        // A 24 px icon's words (the charge) are 1.2 times their size tall in the middle of its 26; the others 12, a hair under their row's top.
        val grown = ctx.pageSize(PageSize.S) / 12f
        return if (iconCss == 24f) Part(image, 24f, text, top, top + 5.8f - 7.2f * (grown * ctx.theme.fontScale - 1f), 14.4f * grown, colorOf) else Part(image, 12f, text, top, if (icon == null) top else top + 0.167f, ctx.fixedTextSize(12f), colorOf)
    }

    private fun circle(colorOf: (FlowPalette) -> Int, parts: List<Part>, label: String?, above: Boolean, said: String, tap: Boolean = false): Circle {
        for (p in parts) listOfNotNull(p.icon, p.text).forEach { it.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
        val name = label?.let { s ->
            cssText(ctx, ctx.pageSize(PageSize.S), palette.secondaryText, exactEllipsis = true).apply {
                (this as? GeckoCutText)?.pageParagraph = true
                text = s
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }.also { addView(it) }
        }
        // The whole circle in one for TalkBack, its label first.
        val button = View(ctx.context).apply {
            contentDescription = said
            if (tap) {
                VitroAccess.role(this, A11yRole.BUTTON)
                setGuardedClickListener { onLowCarbon() }
            }
        }.also { addView(it) }
        return Circle(colorOf(palette), colorOf, parts, name, above, button)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val dp = ctx.dp
        val w = MeasureSpec.getSize(widthMeasureSpec)
        place(w / dp)
        val any = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        fun exact(css: Float) = MeasureSpec.makeMeasureSpec((css * dp).roundToInt(), MeasureSpec.EXACTLY)
        for (c in circles.values) {
            for (p in c.parts) {
                p.icon?.measure(exact(p.iconCss), exact(p.iconCss))
                p.text?.measure(any, any)
            }
            c.label?.measure(MeasureSpec.makeMeasureSpec((SIZE * dp).roundToInt(), MeasureSpec.AT_MOST), any)
            c.button.measure(exact(SIZE), exact(SIZE))
        }
        val h = (contentCss * dp).roundToInt()
        // As wide as its circles reach, so its layer has all of them.
        val reach = circles.values.maxOfOrNull { ceil((it.left + SIZE) * dp).toInt() } ?: 0
        setMeasuredDimension(max(w, reach), h)
    }

    /** A flex row's places: each [name]d circle's left edge, from the row's items in order (a null name is a spacer). */
    private class Item(val name: String?, val before: Float, val after: Float)

    /** Puts every circle and line where HA's page has them in a card [w] CSS px wide inside its border. */
    private fun place(w: Float) {
        val row = min(ROW, w - 32f)
        val left = (w - row) / 2f
        val gasAndWater = "gas" in circles && "water" in circles
        val spacer = Item(null, 0f, 0f)
        fun lay(top: Float, items: List<Item>) {
            val base = FloatArray(items.size) { i -> items[i].let { if (it.name == null) SPACER else it.before + SIZE + it.after } }
            // Only an empty place shrinks: a circle keeps its width.
            val least = FloatArray(items.size) { i -> if (items[i].name == null) 0f else base[i] }
            val widths = CssFlex.shrink(base, FloatArray(items.size) { 1f }, least, row)
            val gap = if (items.size > 1) max(0f, row - widths.sum()) / (items.size - 1) else 0f
            var x = left
            items.forEachIndexed { i, item ->
                item.name?.let { circles.getValue(it) }?.let { it.left = x + item.before; it.top = top }
                x += widths[i] + gap
            }
        }
        var y = topCss
        val upper = listOf("lowCarbon", "solar", "gas", "water").any { it in circles && !(it == "water" && gasAndWater) }
        if (upper) {
            val last = if ("gas" in circles) "gas" else if ("water" in circles) "water" else null
            lay(y + 20f, listOfNotNull(
                if ("lowCarbon" in circles) Item("lowCarbon", 0f, 4f) else spacer,
                if ("solar" in circles) Item("solar", 4f, 4f) else spacer.takeIf { last != null },
                if (last != null) Item(last, 4f, 0f) else spacer,
            ))
            y += 130f
        }
        lay(y, listOf(if ("grid" in circles) Item("grid", 0f, 0f) else spacer, Item("home", 0f, 0f)))
        y += 100f
        val lower = "battery" in circles || gasAndWater
        if (lower) {
            lay(y + 10f, listOf(spacer, if ("battery" in circles) Item("battery", 0f, 0f) else spacer, if (gasAndWater) Item("water", 4f, 0f) else spacer))
            y += 110f
        }
        contentCss = y + 16f
        lines = lines(w, y, lower, gasAndWater)
    }

    /** `.lines` and the short ones beside the outer circles, as their SVGs draw them. */
    private fun lines(w: Float, bottom: Float, lower: Boolean, gasAndWater: Boolean): List<Line> {
        val d = shown ?: return emptyList()
        val p = palette
        val out = ArrayList<Line>()
        fun straight(name: String, colorOf: (FlowPalette) -> Int, circle: Circle, up: Boolean) {
            val x = circle.left + SIZE / 2f
            val y = if (up) circle.top else circle.top + SIZE
            out += Line(name, colorOf(p), Path().apply { moveTo(x, y); lineTo(x, if (up) y - 30f else y + 30f) }, colorOf)
        }
        circles["lowCarbon"]?.let { straight("lowCarbon", { it.strokes.lowCarbon }, it, up = false) }
        circles["gas"]?.let { straight("gas", { it.strokes.gas }, it, up = false) }
        circles["water"]?.let { straight("water", { it.strokes.water }, it, up = gasAndWater) }
        // The SVG's 100 x 100 box covers the flows' (`preserveAspectRatio="xMidYMid slice"`) and is cut at it.
        val width = min(340f, max(0f, w - 32f - 160f))
        val end = if (lower) bottom - 100f else bottom
        flowBox.set((w - width) / 2f, end - (if (lower) 140f else 130f), (w + width) / 2f, end)
        val scale = max(flowBox.width(), flowBox.height()) / 100f
        val m = Matrix().apply {
            setScale(scale, scale)
            postTranslate(flowBox.centerX() - 50f * scale, flowBox.centerY() - 50f * scale)
        }
        fun line(name: String, colorOf: (FlowPalette) -> Int, draw: Path.() -> Unit) { out += Line(name, colorOf(p), Path().apply { draw(); transform(m) }, colorOf) }
        val b = d.hasBattery
        if (d.hasReturn && d.hasSolar) line("return", { it.strokes.gridReturn }) {
            moveTo(if (b) 45f else 47f, 0f); rLineTo(0f, 15f)
            if (b) rCubicTo(0f, 35f, -10f, 30f, -30f, 30f) else rCubicTo(0f, 40f, -10f, 35f, -30f, 35f)
            rLineTo(-20f, 0f)
        }
        if (d.hasSolar) line("solar", { it.strokes.solar }) {
            moveTo(if (b) 55f else 53f, 0f); rLineTo(0f, 15f)
            if (b) rCubicTo(0f, 35f, 10f, 30f, 30f, 30f) else rCubicTo(0f, 40f, 10f, 35f, 30f, 35f)
            rLineTo(20f, 0f)
        }
        if (b) {
            line("battery-house", { it.strokes.batteryOut }) { moveTo(55f, 100f); rLineTo(0f, -15f); rCubicTo(0f, -35f, 10f, -30f, 30f, -30f); rLineTo(20f, 0f) }
            if (d.hasGrid) {
                // Two classes on one path: the later rule's color (`battery-to-grid`) over the other's, the text's for neither.
                val colorOf: (FlowPalette) -> Int = if (EnergyDistribution.flows(d.batteryToGrid)) { { it.strokes.gridReturn } }
                    else if (EnergyDistribution.flows(d.gridToBattery)) { { it.strokes.gridConsumption } } else { { it.strokes.primaryText } }
                line("battery-grid", colorOf) { moveTo(45f, 100f); rLineTo(0f, -15f); rCubicTo(0f, -35f, -10f, -30f, -30f, -30f); rLineTo(-20f, 0f) }
            }
            if (d.hasSolar) line("battery-solar", { it.strokes.batteryIn }) { moveTo(50f, 0f); lineTo(50f, 100f) }
        }
        if (d.hasGrid) line("grid", { it.strokes.gridConsumption }) { val y = if (b) 50f else if (d.hasSolar) 56f else 53f; moveTo(0f, y); lineTo(100f, y) }
        return out
    }

    fun inFlowBox(name: String) = name != "lowCarbon" && name != "gas" && name != "water"

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val dp = ctx.dp
        fun put(v: View, x: Float, y: Float) {
            val left = (x * dp).roundToInt()
            val top = (y * dp).roundToInt()
            v.layout(left, top, left + v.measuredWidth, top + v.measuredHeight)
        }
        fun words(v: TextView, x: Float, lineTop: Float, lineCss: Float) {
            val exact = x * dp
            val top = CalendarCardView.moreLinkTop(v, lineTop * dp, lineCss * ctx.theme.fontScale * dp)
            v.layout(exact.roundToInt(), top, exact.roundToInt() + v.measuredWidth, top + v.measuredHeight)
            v.translationX = exact - exact.roundToInt()
        }
        for (c in circles.values) {
            val middle = c.left + SIZE / 2f
            for (p in c.parts) {
                val textCss = p.text?.let { CssFlex.width(it) / dp } ?: 0f
                val iconCss = if (p.icon != null) p.iconCss else 0f
                val x = middle - (iconCss + textCss) / 2f
                p.icon?.let { put(it, x, c.top + p.top) }
                p.text?.let { words(it, x + iconCss, c.top + p.textTop, p.lineCss) }
            }
            c.label?.let { words(it, middle - min(SIZE, CssFlex.width(it) / dp) / 2f, if (c.above) c.top - 20f else c.top + SIZE, 1.6f * ctx.pageSize(PageSize.S)) }
            put(c.button, c.left, c.top)
        }
    }

    override fun onDraw(canvas: Canvas) {
        val d = shown ?: return
        val dp = ctx.dp
        canvas.save()
        canvas.scale(dp, dp)
        stroke.strokeWidth = 1f
        for (line in lines) {
            stroke.color = line.color
            if (inFlowBox(line.name)) {
                canvas.save()
                canvas.clipRect(flowBox)
                canvas.drawPath(line.path, stroke)
                canvas.restore()
            } else canvas.drawPath(line.path, stroke)
        }
        // A 2 px border is drawn as whole device px.
        val border = CardSurface.borderPx(2f, dp) / dp
        for ((name, c) in circles) {
            if (name == "home" && ("solar" in d.ring || "lowCarbon" in d.ring)) {
                ring(canvas, c, d.ring)
                continue
            }
            stroke.strokeWidth = border
            stroke.color = c.color
            canvas.drawCircle(c.left + SIZE / 2f, c.top + SIZE / 2f, SIZE / 2f - border / 2f, stroke)
        }
        canvas.restore()
    }

    /**
     * The home's ring: 4 px round a radius of 38, each part ending where the one before it began, back from the right:
     * solar, the battery, low-carbon grid energy, and the rest of the grid's from the right on.
     */
    private fun ring(canvas: Canvas, c: Circle, parts: Map<String, Double>) {
        stroke.strokeWidth = 4f
        val x = c.left + SIZE / 2f
        val y = c.top + SIZE / 2f
        oval.set(x - 38f, y - 38f, x + 38f, y + 38f)
        fun degrees(length: Double) = (length / EnergyDistribution.CIRCUMFERENCE * 360).toFloat()
        var end = 360f
        val s = palette.strokes
        fun arc(key: String, color: Int) {
            val sweep = degrees(parts[key] ?: return)
            end -= sweep
            stroke.color = color
            if (sweep > 0f) canvas.drawArc(oval, end, sweep, false, stroke)
        }
        arc("solar", s.solar)
        arc("battery", s.batteryOut)
        arc("lowCarbon", s.lowCarbon)
        parts["grid"]?.let { stroke.color = s.gridConsumption; if (it > 0) canvas.drawArc(oval, 0f, degrees(it), false, stroke) }
    }

    /**
     * Shows another charge and its icon in the battery's circle, in the views it has: a battery that reports every few
     * seconds builds nothing. False when there's no charge to change (none was shown, or none is now): [show] does it.
     */
    fun showCharge(w: Words): Boolean {
        val c = circles["battery"] ?: return false
        val text = c.parts[0].text ?: return false
        val charge = w.charge ?: return false
        c.parts[0].icon?.setIcon(w.batteryIcon, palette.primaryText)
        if (text.text.toString() != charge) {
            text.text = charge
            c.button.contentDescription = w.batterySaid
            requestLayout()
        }
        return true
    }

    companion object {
        /** A circle's box, an empty place's width and a row's most. */
        const val SIZE = 80f
        const val SPACER = 84f
        const val ROW = 500f
    }
}

/**
 * HA's `energy-flow-dots`: a dot along each line of [flow] with a flow, round and round at a steady speed, the faster the
 * more of the home's energy it is. They move some 15 times a second, not with every frame ([SlowTicker]), and only while the card runs,
 * any of it is on screen and somebody is there ([Attention]): otherwise they stand where they are. With the system's
 * animations off there are no dots, as with HA's `prefers-reduced-motion`.
 */
internal class EnergyFlowDots(private val ctx: VitroCardContext, private val flow: EnergyFlowStill, private val paused: () -> Boolean) : View(ctx.context) {
    /** [reverse]: from the line's end to its start. */
    private inner class Dot(val line: EnergyFlowStill.Line, val kind: String, var color: Int, val seconds: Double, val reverse: Boolean) {
        private val measure = PathMeasure(line.path, false)
        private val at = FloatArray(2)

        fun draw(canvas: Canvas, ms: Long) {
            val turn = (seconds * 1000).toLong().coerceAtLeast(1)
            val part = (ms % turn).toFloat() / turn
            measure.getPosTan(measure.length * (if (reverse) 1f - part else part), at, null)
            fill.color = color
            // A radius of 1 in the line's own units and 2 px more all round.
            val box = flow.inFlowBox(line.name)
            val radius = (if (box) max(flow.flowBox.width(), flow.flowBox.height()) / 100f else 1f) + 2f
            canvas.save()
            if (box) canvas.clipRect(flow.flowBox) else line.path.computeBounds(bounds, true).also {
                canvas.clipRect(bounds.left - EnergyFlowStill.SIZE / 2f, bounds.top, bounds.right + EnergyFlowStill.SIZE / 2f, bounds.bottom)
            }
            canvas.drawCircle(at[0], at[1], radius, fill)
            canvas.restore()
        }
    }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bounds = RectF()
    private var all: List<Dot> = emptyList()
    private var madeOf: List<EnergyFlowStill.Line>? = null
    private val onScreen = OnScreenWatch(this) { start() }

    /** How long the dots have moved, and since when they do now (0: they stand). They go on from where they stood. */
    private var moved = 0L
    private var since = 0L

    /** Whether animations are on, read as the dots start and not on each frame. */
    private var animating = false
    var running = false
        private set

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun start() {
        animating = AnimatorScale.animating(ctx.context)
        flow.setLayerType(if (animating) LAYER_TYPE_HARDWARE else LAYER_TYPE_NONE, null)
        madeOf = null
        invalidate()
    }

    private fun stand() {
        if (since != 0L) moved += SystemClock.uptimeMillis() - since
        since = 0L
        running = false
        SlowTicker.drop(this)
    }

    private fun dotColor(kind: String, p: FlowPalette): Int = when (kind) {
        "gas" -> p.strokes.gas
        "water" -> p.strokes.water
        "solar" -> p.strokes.solar
        "grid-consumption" -> p.strokes.gridConsumption
        "grid-return" -> p.strokes.gridReturn
        "battery-in" -> p.strokes.batteryIn
        else -> p.strokes.batteryOut
    }

    fun refreshColors() {
        val p = flow.palette
        for (dot in all) dot.color = dotColor(dot.kind, p)
        invalidate()
    }

    private fun make() {
        val lines = flow.lines
        if (madeOf === lines) return
        madeOf = lines
        val p = flow.palette
        val byName = lines.associateBy { it.name }
        all = flow.shown?.dots().orEmpty().mapNotNull { dot -> byName[dot.path]?.let { Dot(it, dot.color, dotColor(dot.color, p), dot.seconds, dot.reverse) } }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        onScreen.attach()
        Attention.here()
        start()
    }

    override fun onDetachedFromWindow() {
        onScreen.detach()
        Attention.forget(this)
        stand()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (isAttachedToWindow) onScreen.follow()
    }

    // The screen on, or the dashboard back in front: somebody is there.
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) {
            Attention.here()
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        if (!animating) return stand()
        make()
        if (all.isEmpty()) return stand()
        canvas.save()
        canvas.scale(ctx.dp, ctx.dp)
        val ms = moved + if (since == 0L) 0L else now - since
        for (dot in all) dot.draw(canvas, ms)
        canvas.restore()
        if (!isAttachedToWindow || paused() || !onScreen.showsAtDraw()) return stand()
        if (Attention.away()) {
            Attention.onBack(this) { start() }
            return stand()
        }
        if (since == 0L) since = now
        running = true
        SlowTicker.next(this)
    }
}
