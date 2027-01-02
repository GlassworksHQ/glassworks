/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import android.view.animation.PathInterpolator
import dev.glassworks.engine.vitro.icons.IconSets
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.ui.Inter

/**
 * The content box of [ModernCircularGaugeCardView]: modern-circular-gauge 0.15.0's three layers over one another, each
 * an SVG whose viewBox is fitted into the box (`xMidYMid`, so a square of the box's shorter side, centered), one SVG unit
 * a hundredth of that square (the icon's, a twenty-fourth):
 *
 * - The ring (components/modern-circular-gauge-element.ts l. 119-161): a 270° arc of radius 47 (const.ts `RADIUS`),
 *   6 wide with round caps (`--gauge-stroke-width: 6px`), from the bottom left clockwise (the SVG turned by
 *   `360 - 270 / 2 - 90` degrees, l. 77), in `--primary-background-color`, and the value's share of it in the gauge's
 *   color, eased over a second (`.arc.current { transition: all 1s ease }`).
 * - The state (components/modern-circular-gauge-state.ts l. 97-131): the value at 24 units and its unit raised after it
 *   at a third of that, 0.6 opaque, centered and scaled down to fit 82 units (`stateMargin`, l. 76-95).
 * - The icon (components/modern-circular-gauge-icon.ts l. 103-122): the entity's icon in `--state-icon-color`, 18 %
 *   of the box under the state, or 30 % in the middle without it.
 *
 * Its height is the parent's when the card's slot fixes it, else its width ([onMeasure]). [shape] is the card's `gauge_type`:
 * the half gauge is the upper half of a circle whose middle is at the bottom of a box twice as wide as tall, with the state at
 * 20 units 10 above that and no icon but a warning's own; the full one is a whole circle from the bottom, or the top.
 */
internal class McgDialView(private val ctx: VitroCardContext, private val shape: Shape = Shape.STANDARD) : View(ctx.context) {
    /**
     * `gauge_type` (const.ts `GAUGE_TYPE_ANGLES`): how far the ring goes, degrees, where it starts (canvas degrees: element
     * l. 77's rotation), the state's size and height over the middle (card styles l. 1548-1550, card l. 428), and the box's
     * height for its width. FULL_TOP is `full` with `rotate_gauge`.
     */
    internal enum class Shape(val sweep: Float, val start: Float, val statePx: Float, val rise: Float, val tall: Float) {
        STANDARD(270f, 135f, 24f, 0f, 1f), HALF(180f, 180f, 20f, 10f, 0.5f), FULL(359.99f, 90f, 24f, 0f, 1f), FULL_TOP(359.99f, 270f, 24f, 0f, 1f);

        companion object {
            fun of(type: String?, rotated: Boolean): Shape = when (type) {
                "half" -> HALF
                "full" -> if (rotated) FULL_TOP else FULL
                else -> STANDARD
            }
        }
    }

    /** Where the value's arc starts and ends along the track, each 0..1, and whether it's drawn. */
    internal data class Arc(val start: Float, val end: Float, val visible: Boolean) {
        companion object {
            /** `valueToPercentage` (utils/gauge.ts l. 99-105): [value]'s share of min..max, clamped. */
            private fun pct(value: Double, min: Double, max: Double): Double =
                if (max == min) {
                    if (value > min) 1.0 else 0.0
                } else {
                    (value.coerceIn(minOf(min, max), maxOf(min, max)) - min) / (max - min)
                }

            /**
             * `currentDashArc` (utils/gauge.ts l. 111-117) as `strokeDashArc` draws it (l. 81-93): the dash starts at
             * the start's share of the track less half a unit, `stroke-dashoffset: -(start x track - 0.5)`. With the
             * arc from `min` that value is negative and its string ("--0.5") isn't a length, so the dash starts at the
             * track's start. Hidden at or under a `min` of 0 or more (element l. 157).
             */
            fun of(value: Double, min: Double, max: Double, startFromZero: Boolean, shape: Shape = Shape.STANDARD): Arc {
                val (from, to) = if (startFromZero) (if (value > 0) 0.0 to value else value to 0.0) else min to value
                val start = pct(from, min, max).toFloat()
                val end = pct(to, min, max).toFloat()
                val track = (RADIUS * 2 * Math.PI * shape.sweep / 360).toFloat()
                val length = maxOf((end - start) * track, 0f)
                val offset = start * track - 0.5f
                val dashStart = if (offset >= 0f) offset else 0f
                val visible = !(value <= min && min >= 0)
                return Arc(dashStart / track, (dashStart + length) / track, visible)
            }
        }
    }

    private val track = HaStateColor.property(ctx, "primary-background-color") ?: ctx.theme.backgroundColor
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ctx.theme.primaryTextColor }
    private val unitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ctx.theme.primaryTextColor }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val oval = RectF()

    private var warning = false
    private var arc = Arc(0f, 0f, false)
    private var shownStart = 0f
    private var shownEnd = 0f
    private var animator: ValueAnimator? = null

    /** How many sweeps the arc has started (for tests: an update that leaves the arc starts none). */
    internal var sweepsStarted = 0
        private set

    /** The arc as drawn now, partway through a sweep or at its value (for tests). */
    internal val shownArc: Arc get() = Arc(shownStart, shownEnd, arc.visible)
    private var gaugeColor = 0
    private var text: String? = null
    private var unit = ""
    private var icon: Path? = null
    private var iconCenter = false

    /** What the ring last laid its text out for: the box's square and the texts. */
    private var laidSquare = -1f
    private var laidText: String? = null
    private var laidUnit: String? = null
    private var unitWidth = 0f
    private var textScale = 1f
    private var mainWidth = 0f
    private var spaceWidth = 0f
    private var unitMiddle = 0f
    private var mainXHalf = 0f

    /** A gauge with a numeric state: the arc, its color, the state and unit (null text: `show_state: false`), the icon. */
    fun show(fraction: Arc, color: Int, text: String?, unit: String, icon: String?, iconCenter: Boolean, iconColor: Int) {
        // Back from a warning: upstream's `render` (card/modern-circular-gauge.ts l. 279-330) swaps its whole template
        // for `_renderWarning`'s (l. 452-503) and back, so Lit replaces the gauge element, and the one that returns draws
        // its arc's first `stroke-dasharray`, which starts no transition: the ring shows its value at once, with no sweep,
        // and none cut short by the warning stays half drawn.
        val fromWarning = warning
        warning = false
        gaugeColor = color
        setTexts(text, unit)
        setIcon(icon, iconCenter, iconColor)
        val wasShown = arc.visible && !fromWarning
        val unchanged = fraction == arc && !fromWarning
        arc = fraction
        // The arc's dash only moves when its value does: Lit sets the same `stroke-dasharray` again for an update that
        // leaves it (another attribute, the unit), which starts no new transition, so a sweep under way runs on.
        if (!unchanged) animateTo(fraction, animate = wasShown)
        invalidate()
    }

    /**
     * `_renderWarning` (card/modern-circular-gauge.ts l. 452-503): the bare track (the element's `error` render, l.
     * 87-96), [text] as the state ("Unavailable", "NaN", or none), and the icon in `--state-unavailable-color`, under
     * the text, or in the middle without one.
     */
    fun showWarning(text: String, icon: String?, iconColor: Int) {
        warning = true
        animator?.cancel()
        setTexts(text.ifEmpty { null }, "")
        setIcon(icon, text.isEmpty(), iconColor)
        invalidate()
    }

    private fun setTexts(text: String?, unit: String) {
        this.text = text
        this.unit = unit
        // What HA's page has as text (two runs: the value and the unit), for TalkBack and the parity harness.
        val described = listOfNotNull(text, unit.takeIf { it.isNotEmpty() && text != null }).joinToString(" ")
        if (contentDescription?.toString().orEmpty() != described) contentDescription = described.ifEmpty { null }
    }

    private fun setIcon(name: String?, center: Boolean, color: Int) {
        icon = name?.let { MdiIcons.pathFor(it) }
        if (icon?.isEmpty == true) IconSets.await(this, name.orEmpty())
        iconCenter = center
        iconPaint.color = color
    }

    private fun animateTo(target: Arc, animate: Boolean) {
        animator?.cancel()
        val fromStart = shownStart
        val fromEnd = shownEnd
        if (!animate || !isAttachedToWindow || HaMotion.settling) {
            shownStart = target.start
            shownEnd = target.end
            return
        }
        sweepsStarted++
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = SWEEP_MS
            // CSS's `ease`.
            interpolator = PathInterpolator(0.25f, 0.1f, 0.25f, 1f)
            addUpdateListener {
                val t = it.animatedValue as Float
                shownStart = fromStart + (target.start - fromStart) * t
                shownEnd = fromEnd + (target.end - fromEnd) * t
                invalidate()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        shownStart = arc.start
        shownEnd = arc.end
        super.onDetachedFromWindow()
    }

    /** As wide as the box, and as tall as the card's fixed slot leaves, or else square (masonry). */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(heightMeasureSpec) else Math.round(w * shape.tall)
        setMeasuredDimension(w, h)
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        val square = minOf(width, height).toFloat()
        // The ring's box, 100 units wide and as tall as its shape, fitted into this one (`xMidYMid`).
        val across = minOf(width.toFloat(), height / shape.tall)
        val k = across / 100f
        val cx = width / 2f
        val cy = height / 2f + if (shape == Shape.HALF) across / 4f else 0f
        val r = RADIUS * k
        oval.set(cx - r, cy - r, cx + r, cy + r)
        arcPaint.strokeWidth = STROKE * k
        arcPaint.color = track
        canvas.drawArc(oval, shape.start, shape.sweep, false, arcPaint)
        if (!warning && arc.visible) {
            arcPaint.color = gaugeColor
            val sweep = (shownEnd - shownStart) * shape.sweep
            if (sweep > 0.001f) {
                canvas.drawArc(oval, shape.start + shownStart * shape.sweep, sweep, false, arcPaint)
            } else {
                // A dash of no length still draws its two round caps: a dot.
                val a = Math.toRadians((shape.start + shownStart * shape.sweep).toDouble())
                arcPaint.style = Paint.Style.FILL
                canvas.drawCircle(cx + r * Math.cos(a).toFloat(), cy + r * Math.sin(a).toFloat(), STROKE * k / 2f, arcPaint)
                arcPaint.style = Paint.Style.STROKE
            }
        }
        drawState(canvas, cx, cy - shape.rise * k, k, across)
        // `_renderIcon` (card l. 505-509) and `_renderWarning` (l. 489): a half gauge has only a warning's, in the middle.
        if (shape != Shape.HALF || warning && iconCenter) drawIcon(canvas, cx, height / 2f, square)
    }

    /**
     * `<text x="0" y="0" class="value">${state} <tspan class="unit" dx="-4" dy="-0.8em">${unit}</tspan></text>`, centered
     * (`text-anchor: middle`) on `dominant-baseline: middle`: each run's middle, half its font's x-height over its
     * baseline, on the box's center, the unit's then raised 0.8 of its size. The whitespace between them collapses to one
     * space of the value's font, which the unit's `dx` pulls 4 units back. Wider than 82 units, the whole text is scaled
     * about the center to fit (`_scaleText`).
     */
    private fun drawState(canvas: Canvas, cx: Float, cy: Float, k: Float, square: Float) {
        val t = text ?: return
        if (laidSquare != square || laidText != t || laidUnit != unit) {
            laidSquare = square
            laidText = t
            laidUnit = unit
            textScale = 1f
            layoutText(t, k, 1f)
            val total = totalWidth(k)
            // `_scaleText` (state l. 76-95): half of how far it's off the middle comes off its room.
            val room = (STATE_MARGIN - shape.rise / 2f) * k
            if (total > room) {
                textScale = room / total
                layoutText(t, k, textScale)
            }
        }
        val s = textScale
        val total = totalWidth(k * s)
        val x0 = cx - total / 2f
        canvas.drawText(t, x0, cy + mainXHalf, valuePaint)
        if (unit.isNotEmpty()) {
            val ux = x0 + mainWidth + spaceWidth - DX * k * s
            canvas.drawText(unit, ux, cy + unitMiddle - 0.8f * UNIT_EM * shape.statePx * k * s, unitPaint)
        }
    }

    /** The paints at [k] units per px and the fit's scale [s], and what they measure. */
    private fun layoutText(t: String, k: Float, s: Float) {
        val size = shape.statePx * k * s
        valuePaint.textSize = size
        valuePaint.cssTypeface = VitroFonts.typeface(context, Inter.REGULAR, size / ctx.dp)
        mainWidth = valuePaint.measureText(t)
        spaceWidth = valuePaint.measureText(" ")
        mainXHalf = GeckoMiddleIcon.xHeight(valuePaint) / 2f
        unitPaint.textSize = size * UNIT_EM
        unitPaint.cssTypeface = VitroFonts.typeface(context, Inter.REGULAR, size * UNIT_EM / ctx.dp)
        unitPaint.alpha = (0.6f * 255).toInt()
        // GeckoView centers the raised `<tspan>` by its whole ascent and descent, not by its x-height as the value: measured on
        // its page at eight sizes, from 13 to 37 px, within a tenth of a px (#4455). The source doesn't say so.
        val fm = unitPaint.fontMetrics
        val (up, down) = CssLineBoxSpan.geckoAscentDescent(-fm.ascent, fm.descent, unitPaint.textSize)
        unitMiddle = (up - down) / 2f
        unitWidth = if (unit.isEmpty()) 0f else unitPaint.measureText(unit)
    }

    /** The text's advance at [ku] px per unit (the fit's scale in it): the value, and the space and unit after it. */
    private fun totalWidth(ku: Float): Float =
        if (unit.isEmpty()) mainWidth else mainWidth + spaceWidth - DX * ku + unitWidth

    /**
     * modern-circular-gauge-icon's group (l. 116-121): `translate(0 12) translate(0 position) translate(12 12)
     * scale(size) translate(-12 -12)` in a 24-unit square fitted into the box, `ICONPOSITIONS` and `ICONSIZES` 2 (under
     * the state) or 3 (in the middle).
     */
    private fun drawIcon(canvas: Canvas, cx: Float, cy: Float, square: Float) {
        val path = icon ?: return
        val u = square / 24f
        val position = if (iconCenter) -12f else -5.52f
        val scale = if (iconCenter) 0.3f else 0.18f
        val size = 24f * scale * u
        val centerY = cy - square / 2f + (24f + position) * u
        canvas.save()
        canvas.translate(cx - size / 2f, centerY - size / 2f)
        canvas.scale(size / 24f, size / 24f)
        canvas.drawPath(path, iconPaint)
        canvas.restore()
    }

    companion object {
        const val RADIUS = 47f
        const val STROKE = 6f
        /** `.unit { font-size: .33em }`. */
        const val UNIT_EM = 0.33f
        /** The unit's `dx="-4"`. */
        const val DX = 4f
        /** `stateMargin`: `(RADIUS - 6) * 2` (`_calcStateMargin`, l. 620-641). */
        const val STATE_MARGIN = 82f
        const val SWEEP_MS = 1_000L
    }
}
