/* SPDX-License-Identifier: MIT
 *
 * Ported from clock-weather-card: pkissling/clock-weather-card, tag v3.1.0. Copyright (c) 2026 Patrick Kissling.
 * The licence text is in THIRD-PARTY-NOTICES.md and LICENSES/MIT.txt.
 * Changes: rewritten in Kotlin for Vitro's native views; the card's icon box, its forecast-aggregation.ts and the
 * forecast service's date check, beside ClockWeatherCard.kt. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.ui.Attention
import dev.glassworks.engine.vitro.ui.CssColumn
import dev.glassworks.engine.vitro.ui.LayerPool.CardLayers
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.OnScreenWatch
import dev.glassworks.engine.vitro.ui.SlowTicker
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.cssTypeface
import kotlin.math.min
import kotlin.math.roundToInt
import android.content.Context
import android.graphics.Canvas
import android.os.SystemClock
import android.view.View
import dev.glassworks.engine.vitro.data.ForecastDay
import kotlin.math.max

/**
 * One Meteocon in its box: the picture fills it, or, as the header's does, overflows it by [crop] (left, top, right,
 * bottom fractions). Every icon has the card's `filter: drop-shadow(0 0 1px rgb(0 0 0 / 0.35))` ("Meteocons clouds are
 * near-white and vanish on light backgrounds without an outline"): the picture's alpha, blurred by a 1 px radius
 * (σ 0.5 CSS px), in black at 35 %, under the picture.
 */
internal class MeteoconView(
    context: Context,
    /** One of the strip's or the list's: on a panel with little memory it stands, on the frame that shows all of it ([allMove]). */
    private val besideHeader: Boolean = false,
    private val paused: () -> Boolean = { false },
) : View(context) {
    private var svg: MeteoconSvg? = null
    private var key: String? = null
    private var drawn: Pair<String, Int>? = null
    private var picture: android.graphics.Bitmap? = null
    private var shadow: android.graphics.Bitmap? = null
    private val shadowPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.argb(89, 0, 0, 0) }
    private val shadowOffset = IntArray(2)

    /** The icon drawn: `type/name`, for tests. */
    val icon: String? get() = key

    /** Whether the icon moves (the card's `animated_icons`), rather than the still set's. */
    private var animated = false
    private var film: MeteoconFilm? = null
    private var filmKey: String? = null
    private var filmSize = 0

    /** How long the icon has moved, and since when it does now (0: it stands). It goes on from where it stood. */
    private var moved = 0L
    private var since = 0L

    /** Whether Android's animations are on, read as the icon starts and not on each frame. */
    private var animating = true
    private val onScreen = OnScreenWatch(this) { start() }

    /** Whether scroll/layout listeners are active on the window ViewTreeObserver (tests). */
    internal val watchingScroll: Boolean get() = onScreen.isAttached

    /** Whether another frame is on its way (tests). */
    internal var running = false
        private set

    /** Whether this icon is configured to animate and system animations are enabled. */
    internal val moves: Boolean get() = animated && animating

    fun set(type: String, name: String, animated: Boolean = false) {
        val k = "$type/$name"
        if (k == key && animated == this.animated) return
        key = k
        svg = MeteoconSvg.icon(type, name)
        this.animated = animated && svg?.moves == true
        // One made with nobody there, as the temperature changes, rests from its first frame.
        moved = if (Attention.away()) STILL_MS else 0L
        since = 0L
        start()
    }

    private fun stand() {
        if (since != 0L) moved += SystemClock.uptimeMillis() - since
        since = 0L
        running = false
        SlowTicker.drop(this)
    }

    private fun syncOnScreen() {
        if (isAttachedToWindow && isShown && moves && !paused()) onScreen.attach() else onScreen.detach()
    }

    /** Pauses ticking and detaches scroll listeners while the hosting card is hidden or paused. */
    internal fun pause() {
        stand()
        syncOnScreen()
    }

    /** Draws the icon and, if it moves, keeps drawing it; the card calls it when it's shown again. */
    fun start() {
        animating = AnimatorScale.animating(context) && (!besideHeader || allMove(context))
        syncOnScreen()
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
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
        if (!isAttachedToWindow) return
        if (!isShown) stand()
        syncOnScreen()
        if (!isShown || onScreen.isAttached) onScreen.follow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE && animated) start()
    }

    override fun onDraw(canvas: Canvas) {
        val s = svg ?: return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        // Header icon draws at 128/96 of its box width, offset -16/96; checking aspect ratio failed at 1x w150 where 41x41 rounded square (#4908).
        val header = !besideHeader
        val pw = if (header) w * 128f / 96f else w
        val ph = if (header) w * 128f / 96f else h
        val m = if (header) w * 16f / 96f else 0f
        // The picture drawn once per icon and size into a bitmap (with room for the shadow's blur around it), its
        // blurred alpha the shadow.
        val dp = resources.displayMetrics.density
        val pad = kotlin.math.ceil(3f * dp).toInt()
        // Bake any sub-pixel header crop offset (-m) into the off-screen vector canvas so the cached bitmap and its
        // shadow blit at exact integer coordinates instead of snapping up to 0.5 px under unfiltered drawBitmap.
        val left = -m - pad
        val top = -m - pad
        val drawLeft = kotlin.math.floor(left)
        val drawTop = kotlin.math.floor(top)
        val fracX = left - drawLeft
        val fracY = top - drawTop
        if (animated) {
            val size = (width shl 16) or height
            val k = key.orEmpty()
            val f = film?.takeIf { filmKey == k && filmSize == size } ?: s.film(pw, ph, blurRadius(0.5f * dp)).also { film = it; filmKey = k; filmSize = size }
            val saved = canvas.save()
            canvas.translate(-m, -m)
            val now = SystemClock.uptimeMillis()
            val ms = if (animating) moved + (if (since == 0L) 0L else now - since) else STILL_MS
            f.draw(canvas, ms)
            canvas.restoreToCount(saved)
            if (!animating || !isAttachedToWindow || paused() || !onScreen.showsAtDraw()) return stand()
            // With nobody there it rests, at the next moment every drop and flake shows.
            if (Attention.away() && (ms - STILL_MS).mod(TURN_MS) < 2 * SlowTicker.FRAME_MS) {
                Attention.onBack(this) { start() }
                return stand()
            }
            if (since == 0L) since = now
            running = true
            SlowTicker.next(this)
            return
        }
        val sizeKey = (width shl 16) or height
        if (drawn != (key.orEmpty() to sizeKey) || picture == null) {
            picture?.recycle(); shadow?.recycle()
            val bw = kotlin.math.ceil(pw + fracX).toInt() + 2 * pad + 1
            val bh = kotlin.math.ceil(ph + fracY).toInt() + 2 * pad + 1
            val bmp = android.graphics.Bitmap.createBitmap(bw, bh, android.graphics.Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            c.translate(pad + fracX, pad + fracY)
            s.draw(c, pw, ph)
            picture = bmp
            shadow = bmp.extractAlpha(android.graphics.Paint().apply { maskFilter = android.graphics.BlurMaskFilter(blurRadius(0.5f * dp), android.graphics.BlurMaskFilter.Blur.NORMAL) }, shadowOffset)
            drawn = key.orEmpty() to sizeKey
        }
        shadow?.let { canvas.drawBitmap(it, drawLeft + shadowOffset[0], drawTop + shadowOffset[1], shadowPaint) }
        picture?.let { canvas.drawBitmap(it, drawLeft, drawTop, null) }
    }

    companion object {
        /** The frame that stands when Android's animations are off, or nobody is there: every drop and flake of every icon shows in it. */
        const val STILL_MS = 1_100L

        /** Every icon is back where it began after 6 s: its parts take 1, 2, 3 or 6. */
        const val TURN_MS = 6_000L

        /** What this panel has the memory for; a test puts its own here. */
        internal var panel: (Context) -> CardLayers = CardLayers::forDevice

        /**
         * Whether the strip's and the list's icons move with the header's: not on a panel with 2 GB or less, where the
         * header's alone takes 7 to 11 % of the panel's CPU over a still page, and all of them 13 to 18 % (S1 and Shelly
         * XL, 2026-12-22).
         */
        fun allMove(context: Context): Boolean = panel(context) == CardLayers.ALL

        /** Skia's blur radius for a Gaussian of [sigma] px (it takes `sigma = radius * 0.57735 + 0.5`). */
        fun blurRadius(sigma: Float): Float = max(0.01f, (sigma - 0.5f) / 0.57735f)
    }
}

/** `DateTime.fromISO(datetime).isValid`: the service drops entries whose time doesn't parse. */
internal object EntityStoreIso {
    fun valid(iso: String): Boolean = dev.glassworks.engine.vitro.data.EntityStore.parseIsoEpochSeconds(iso) != null
}

/** clock-weather-card's `mergeTwiceDaily` and `mergeHourly` (`src/utils/forecast-aggregation.ts`). */
internal object ForecastMerge {
    fun daily(entries: List<ForecastDay>, source: String, model: ClockWeatherCardModel): List<ForecastDay> {
        val days = LinkedHashMap<String, MutableList<ForecastDay>>()
        for (e in entries) {
            val sec = dev.glassworks.engine.vitro.data.EntityStore.parseIsoEpochSeconds(e.datetime) ?: continue
            val zone = if (source == "twice_daily") offsetZone(e.datetime) else model.timeZone
            // The day's start in its zone (twice-daily: noon in the provider's own offset, so a night stays with its day).
            val c = java.util.Calendar.getInstance(zone).apply {
                timeInMillis = (sec * 1000).toLong()
                set(java.util.Calendar.HOUR_OF_DAY, if (source == "twice_daily") 12 else 0)
                set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
            }
            val key = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.ROOT).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date(c.timeInMillis))
            days.getOrPut(key) { ArrayList() } += e
        }
        return days.map { (day, list) ->
            val daytime = list.filter { it.isDaytime != false }
            fun mostFrequent(xs: List<String>) = xs.groupingBy { it }.eachCount().let { counts -> xs.distinct().maxByOrNull { counts[it]!! * 10_000 - xs.indexOf(it) } }
            val temps = list.mapNotNull { it.temperature }
            val lows = list.mapNotNull { it.templow ?: it.temperature }
            val first = daytime.firstOrNull() ?: list.first()
            first.copy(
                datetime = day,
                temperature = temps.maxOrNull() ?: first.temperature,
                templow = if (list.size > 1) lows.minOrNull() else null,
                condition = mostFrequent(daytime.mapNotNull { it.condition }) ?: mostFrequent(list.mapNotNull { it.condition }) ?: first.condition,
                precipitationProbability = list.mapNotNull { it.precipitationProbability }.maxOrNull() ?: first.precipitationProbability,
                precipitation = list.mapNotNull { it.precipitation }.takeIf { it.isNotEmpty() }?.sum() ?: first.precipitation,
            )
        }
    }

    private fun offsetZone(iso: String): java.util.TimeZone {
        val m = Regex("([+-]\\d{2}):?(\\d{2})$").find(iso) ?: return java.util.TimeZone.getTimeZone("UTC")
        return java.util.TimeZone.getTimeZone("GMT${m.groupValues[1]}:${m.groupValues[2]}")
    }
}

/**
 * The card's boxes at their heights before rounding (device px), as Gecko lays them out: a 1 px divider at 1.5x is 1.5
 * px, a 0.8em line 16.8, a strip item 147.72. Vitro's views are whole px, so the list's rows began up to a px above
 * HA's, and its tracks and today's dot (which Gecko snaps where they fall) a device row off (the w150 device run's
 * daily strip). The card records each leaf's exact height as it builds it ([set]); a vertical LinearLayout sums its
 * children's (with their margins and its padding), a row takes its tallest ([maxOfChildren] names the card's own
 * such rows), anything else is its laid-out height. [top] is a view's exact top in [top]'s root.
 */
internal class ExactHeights(private val maxOfChildren: (View) -> Boolean) {
    private val leaves = java.util.WeakHashMap<View, Float>()

    private val mins = java.util.WeakHashMap<View, Float>()

    fun set(v: View, h: Float) { leaves[v] = h }

    private val lines = java.util.WeakHashMap<android.widget.TextView, Float>()

    /** A text that wraps, each line [linePx] before rounding. */
    fun setLines(v: android.widget.TextView, linePx: Float) { lines[v] = linePx }

    /** [v]'s least height before rounding (CSS `min-height`), where it has one. */
    fun setMin(v: View, h: Float) { mins[v] = h }

    fun of(v: View): Float {
        if (v.visibility == View.GONE) return 0f
        leaves[v]?.let { return it }
        lines[v]?.let { return (v as android.widget.TextView).exactTextPx(it) }
        // Measured, not laid out: the grid the card is in reads its height before it lays it out.
        val g = v as? android.view.ViewGroup ?: return v.measuredHeight.toFloat()
        val kids = (0 until g.childCount).map { g.getChildAt(it) }.filter { it.visibility != View.GONE }
        val pads = (g.paddingTop + g.paddingBottom).toFloat()
        val own = when {
            g is android.widget.LinearLayout && g.orientation == android.widget.LinearLayout.VERTICAL -> ((g as? CssColumn)?.uncutPaddingsPx ?: pads) + kids.sumOf { outer(it).toDouble() }.toFloat()
            g is android.widget.LinearLayout || g is android.widget.HorizontalScrollView || maxOfChildren(g) -> pads + (kids.maxOfOrNull(::outer) ?: 0f)
            else -> return v.measuredHeight.toFloat()
        }
        // A `min-height` (an empty strip attribute row is its 1em): the exact one where recorded, else the view's.
        return max(own, mins[v] ?: g.minimumHeight.toFloat())
    }

    private fun outer(c: View): Float {
        val lp = c.layoutParams as? android.view.ViewGroup.MarginLayoutParams
        val css = lp as? CssColumn.RowParams
        val height = css?.heightPx?.takeUnless(Float::isNaN) ?: of(c)
        return height + (lp?.topMargin ?: 0) + (lp?.bottomMargin ?: 0) + (css?.run { lostAbovePx + lostBelowPx } ?: 0f)
    }

    /**
     * Moves [v] to the px nearest its exact top in [root]. A column rounds from its own top, which is rounded itself: a strip 7.5 px into a
     * section at 117.9 px was at 126, GeckoView's 125.4 px is drawn at 125.
     */
    fun settle(v: View, root: View) {
        if (v.visibility == View.GONE) return
        var now = 0
        var c = v
        while (c !== root) {
            now += c.top
            c = c.parent as? View ?: return
        }
        val by = dev.glassworks.engine.vitro.ui.ExactOrigin.roundHalfUp(top(v, root).toDouble()) - now
        // More than rounding does: a box this doesn't know.
        if (by in -2..2) v.offsetTopAndBottom(by)
    }

    /** [v]'s top before rounding in [root]: the exact heights of what's above it in each vertical column it's in. */
    fun top(v: View, root: View): Float {
        var y = 0f
        var c = v
        while (c !== root) {
            val p = c.parent as? android.view.ViewGroup ?: break
            y += if (p is android.widget.LinearLayout && p.orientation == android.widget.LinearLayout.VERTICAL) {
                var acc = (p as? CssColumn)?.uncutTopPx ?: p.paddingTop.toFloat()
                for (i in 0 until p.childCount) {
                    val k = p.getChildAt(i)
                    if (k === c) break
                    if (k.visibility != View.GONE) acc += outer(k)
                }
                acc + ((c.layoutParams as? android.view.ViewGroup.MarginLayoutParams)?.topMargin ?: 0) + ((c.layoutParams as? CssColumn.RowParams)?.lostAbovePx ?: 0f)
            } else c.top.toFloat()
            c = p
        }
        return y
    }
}

/**
 * An `ha-icon` of [name] at `--mdc-icon-size: 1em` in a 14 px line of [probe]'s font: blockified, its `ha-svg-icon` is an
 * inline box at `vertical-align: middle`, so its line is the 14 px strut (half-leading below zero) and the icon's
 * box, its middle half an x-height over the baseline: taller than 14 px (about 15 at Roboto's metrics). The box is
 * that line, the icon where it sits in it. The header's thermometer and calendar rows are that tall, as the
 * strip's sunrise arrow is; the device run's w150 header was 2 px short with 14 px rows.
 */
internal fun iconLine(ctx: VitroCardContext, probe: android.widget.TextView, name: String, exacts: ExactHeights): IconLine {
    val fm = probe.paint.fontMetrics
    val xHeight = xHeightPx(probe)
    val size = probe.textSize
    val iconTop = -(xHeight + size) / 2f
    fun heightAt(top: Float) = size + kotlin.math.abs(top - iconTop)
    // Android's header rows still need room for the actual font. The forecast below them
    // uses Gecko's running sum, which splits the leading around whole-pixel font metrics.
    val strutTop = fm.ascent - (size - (fm.descent - fm.ascent)) / 2f
    val lineH = heightAt(strutTop)
    return IconLine(ctx.context, lineH).apply {
        exacts.set(this, heightAt(-CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, size, size)))
        addView(ctx.inkedIcon(name),
            android.widget.FrameLayout.LayoutParams(size.roundToInt(), size.roundToInt()).apply { topMargin = (iconTop - min(strutTop, iconTop)).roundToInt() })
        // Its height rounded; in the header the rows' edges are rounded at their exact running sum (HeaderGrid).
        layoutParams = android.widget.LinearLayout.LayoutParams(size.roundToInt(), lineH.roundToInt())
    }
}

/** [view] in the card's text color as a template on the card changes it, unless it has its [own]. */
internal fun VitroCardContext.inked(view: android.widget.TextView, own: Int? = null): android.widget.TextView =
    view.also { if (own == null) onColors(it) { it.setTextColor(primaryInk) } }

/** The same for an icon. */
internal fun VitroCardContext.inkedIcon(name: String, own: Int? = null): MdiIconView = MdiIconView(context).apply {
    setIcon(name, own ?: primaryInk)
    if (own == null) onColors(this) { tintColor = primaryInk }
}

/** `background-color: var(--divider-color)`, the card's own if it has one. */
internal fun VitroCardContext.lineInk(line: android.view.View) {
    fun paint() = line.setBackgroundColor(localFill("divider-color", theme.dividerColor))
    paint()
    onColors(line, ::paint)
}

internal class IconLine(context: android.content.Context, val lineHeight: Float) : android.widget.FrameLayout(context)

/** The header's segments, `overflow: hidden` on `padding-block: 0.2em`: how far past the line their letters show, em. */
internal const val HEADER_INK = 0.2f

/** Pauses or restarts all animated Meteocons inside a [ClockWeatherCardView] when card pause state flips. */
internal fun syncClockWeatherIcons(v: View, paused: Boolean) {
    if (v is MeteoconView) {
        if (paused) v.pause() else v.start()
    } else if (v is android.view.ViewGroup) {
        for (i in 0 until v.childCount) syncClockWeatherIcons(v.getChildAt(i), paused)
    }
}

/** Wraps the header details column with vertical ink headroom so hardware-layering it never clips descenders. */
internal class HeaderDetailsBox(context: Context, val padY: Int, val inner: View) : android.view.ViewGroup(context) {
    init {
        clipChildren = false
        clipToPadding = false
        addView(inner)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        inner.layout(0, padY, inner.measuredWidth, padY + inner.measuredHeight)
    }
}

/**
 * The forecast list's box. A layer cuts all that shows past the box's edges, so the list goes without one while something
 * does ([showsPast]). [changed] runs when that may have changed.
 */
internal class ListSection(context: Context, private val changed: () -> Unit) : CssColumn(context) {
    /** The highs run on past a narrow card, as [ListGrid] last laid them out. Kept while the card is off the page. */
    var runsPast = false
        set(value) { if (field != value) { field = value; changed() } }

    /** The texts have a shadow, which reaches past the box (card_mod's `text-shadow`). */
    var castsPast = false
        set(value) { if (field != value) { field = value; changed() } }

    val showsPast: Boolean get() = runsPast || castsPast
}

/**
 * Isolates static forecast sections and header text onto hardware layers while only the header Meteocon animates so
 * 15 fps header icon ticks do not force full-card display-list redraws on panels without partial updates.
 */
internal fun syncClockWeatherSectionLayers(
    card: View,
    active: Boolean,
    strip: View,
    stripAnimated: Boolean,
    list: ListSection,
    listAnimated: Boolean,
    headerDetails: View? = null,
) {
    fun set(v: View?, want: Boolean) {
        val type = if (want) View.LAYER_TYPE_HARDWARE else View.LAYER_TYPE_NONE
        if (v != null && v.layerType != type) v.setLayerType(type, null)
    }
    val allMove = MeteoconView.allMove(card.context)
    set(headerDetails, active)
    set(strip, active && (!stripAnimated || !allMove))
    set(list, active && !list.showsPast && (!listAnimated || !allMove))
}

/**
 * A run the card never cuts (`.label`, `.temperature-low`, the list's temperatures: no `overflow` or `text-overflow` of
 * their own): one line, its own width, never ellipsized. The card's other texts are cut where GeckoView would cut them,
 * which dropped the "C" of a strip's "12°C" on the device (its advances there are wider than Android's by a fraction of
 * a pixel).
 */
internal fun wholeText(ctx: VitroCardContext, size: Float, color: Int, weight: Int): android.widget.TextView =
    dev.glassworks.engine.vitro.ui.InkText(ctx.context).apply {
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, size * ctx.theme.fontScale)
        setTextColor(color)
        cssTypeface = dev.glassworks.engine.vitro.ui.VitroFonts.typeface(ctx.context, weight, size)
        includeFontPadding = false
        maxLines = 1
        setHorizontallyScrolling(true)
    }
