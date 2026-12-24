/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.platform.Platform
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * `ha-switch` as `ha-entity-toggle` sizes it (frontend 20261125.1, the webawesome switch): a 38 x 20 track with a
 * 1 px border and a 14 px thumb, `(38 - 20) / 2` px either side of center. Its colors are `ha-switch.ts`'s, each
 * `--ha-switch-*` variable first, then the `--ha-color-*` token it falls back to (a theme can set either), then HA's own
 * value for the mode:
 *
 * | Part | Off | On |
 * |---|---|---|
 * | Track | `fill-disabled-quiet-resting` (neutral 95 light, 10 dark) | `fill-primary-normal-resting` (primary 90, 10) |
 * | Border | `border-neutral-normal` (neutral 60, 50) | `border-primary-loud` (primary 40) |
 * | Thumb and its border | `on-neutral-normal` (neutral 40, 60) | `on-primary-normal` (primary 40, 60) |
 *
 * The thumb casts `--ha-box-shadow-s`. Before, the switch drew `--primary-color` for the thumb and border and an 18 %
 * wash of it for the track, which on the device run's toggle rows was a darker thumb on a lighter track than HA's.
 */
internal class HaSwitchView(
    private val ctx: VitroCardContext,
    private val endAlignedCard: View? = null,
    /** `ha-switch`'s own size, 48 x 24 with an 18 px thumb, where a card of its own has one; else an `ha-entity-toggle`'s. */
    private val full: Boolean = false,
) : View(ctx.context) {
    private var endTrimPx = 0f
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    /**
     * The track's 1 css px border, which Gecko floors to whole device px (1 at 1.5): a crisp 1 px ring, not the 1.5 px
     * one that blends into the next row (device run, d-masonry-home: web 158 and 187 solid, Vitro 158 and half of 159).
     * Painted as a filled ring: a stroke of 1 px is a hairline to Skia, which leaves a tenth of it in the next row.
     */
    private val borderPx = kotlin.math.floor(ctx.dp).coerceAtLeast(1f)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ring = android.graphics.Path()
    private val innerRect = RectF()
    private val thumb = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rect = RectF()
    private var on = false
    private var restX = 0f
    private var restY = 0f

    /**
     * How far right and down of its whole px its exact box starts, device px, where its row knows it. GeckoView puts the
     * track and the thumb each on the px nearest its own exact place, so the room between them can be a px more or less.
     */
    fun placedAt(restX: Float, restY: Float) {
        if (this.restX == restX && this.restY == restY) return
        this.restX = restX
        this.restY = restY
        invalidate()
    }

    /** 0 = off, 1 = on; animated between them as `ha-switch` slides its thumb. */
    private var progress = 0f
    private var animator: ValueAnimator? = null

    val isOn: Boolean get() = on

    init {
        // A switch is always a control: focusable from the start, so one built disabled (an unavailable entity) still
        // takes keyboard focus once it's enabled, when no layout pass runs VitroAccess's defaults again.
        isFocusable = true
    }

    /** ha-switch disabled (an unavailable entity): the control at `--ha-switch-disabled-opacity`, 0.3. */
    override fun setEnabled(enabled: Boolean) {
        if (enabled == isEnabled) return
        super.setEnabled(enabled)
        alpha = if (enabled) 1f else DISABLED_OPACITY
    }

    /** `ha-switch`: a switch for TalkBack, checked while on. */
    override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.Switch"
        info.isCheckable = true
        info.isChecked = on
    }

    /** Slides to [value] over 180 ms on screen; snaps on the first bind before the row is attached. */
    fun setOn(value: Boolean) {
        if (value == on) return
        on = value
        animator?.cancel()
        val from = progress
        val to = if (value) 1f else 0f
        animator = HaMotion.run(this, SLIDE_MS) { t ->
            progress = HaMotion.lerp(from, to, t)
            invalidate()
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        progress = if (on) 1f else 0f
        super.onDetachedFromWindow()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // ha-switch: a 38 x 20 track with a 1 px border and a 14 px thumb 3 px in (measured).
        setMeasuredDimension(ctx.px(if (full) 48f else 38f), ctx.px(if (full) 24f else 20f))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        // The Entities row and header end at the grid cell's logical end. Resolve the fraction
        // through full-width wrappers (e.g. auto-entities) at layout, never on a slide frame.
        val trim = endAlignedCard?.let { IslandGeometry.exactTrimCss(it, ctx.dp) * ctx.dp } ?: 0f
        if (endTrimPx != trim) {
            endTrimPx = trim
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val dark = ctx.theme.dark
        val p = progress
        val c = colors()
        fill.color = HaMotion.lerpColor(c.offTrack, c.onTrack, p)
        stroke.color = HaMotion.lerpColor(c.offBorder, c.onBorder, p)
        thumb.color = HaMotion.lerpColor(c.offThumb, c.onThumb, p)
        // `background-clip: border-box`: the fill runs under the border, which is the ring between the two rounded rects.
        rect.set(0f, 0f, w, h)
        val radius = h / 2f
        canvas.drawRoundRect(rect, radius, radius, fill)
        innerRect.set(borderPx, borderPx, w - borderPx, h - borderPx)
        // Android 10 on: Skia draws the ring analytically. An even-odd path is rasterized into a mask on the RenderThread
        // instead, and one made again at every draw is a new path to its mask cache each time.
        if (Platform.hasDoubleRoundRect) {
            Api29.ring(canvas, rect, radius, innerRect, radius - borderPx, stroke)
        } else {
            ring.rewind()
            ring.fillType = android.graphics.Path.FillType.EVEN_ODD
            ring.addRoundRect(rect, radius, radius, android.graphics.Path.Direction.CW)
            ring.addRoundRect(innerRect, radius - borderPx, radius - borderPx, android.graphics.Path.Direction.CW)
            canvas.drawPath(ring, stroke)
        }
        val thumbR = ctx.dp * if (full) 9f else 7f
        val room = (h - 2f * thumbR) / 2f
        val top = room + restY
        val snapped = p <= 0f || p >= 1f
        // Web Awesome's thumb runs to the inline end: the left in a right-to-left page ([pageRtl]).
        val rtl = pageRtl(this)
        val left = if (snapped && endAlignedCard != null) {
            // Web Awesome centers the 14 px thumb and translates it by ±9 px. Its nearest edge
            // is 3 px (on) or 21 px (off) from the row end. Anchor there before snapping: the
            // measured track can be narrower than 38 CSS px, and in RTL the end is on the left.
            val fromEnd = endTrimPx + (if (p >= 1f) 3f else 21f) * ctx.dp
            if (rtl) fromEnd else w - fromEnd - 2f * thumbR
        } else {
            HaMotion.lerp(room, w - room - 2f * thumbR, if (rtl) 1f - p else p) + restX
        }
        val cx = (if (snapped) floor(left + 0.5f) else left) + thumbR
        val cy = (if (snapped) floor(top + 0.5f) else top) + thumbR
        // `--ha-box-shadow-s`: `0 1px 2px` and `0 1px 3px` of black (0.4 and 0.5 dark, 0.08 and 0.12 light) under the
        // thumb, each a disc blurred by a Gaussian of half its blur length: at distance d from the disc's center the
        // shadow's alpha is `alpha x Phi((R - d) / sigma)` (the normal distribution's CDF). That is a radial gradient
        // with a stop every half sigma, which draws on every canvas (a blur mask filter isn't drawn by Android 8's
        // hardware canvas). Checked against the device run's strip (2026-12-02): below the thumb the track's green
        // channel 46 reads 22, 28 and 35 in the three rows under it, and the model gives 21, 28 and 35.
        // The stops depend on the layer and the theme only, so a slide's frames (each a new place for the thumb) make
        // only the gradient again, at its new center.
        if (stopsDark != dark) {
            stopsDark = dark
            val layers = if (dark) SHADOW_DARK else SHADOW_LIGHT
            for (i in layers.indices) {
                val (colors, positions) = shadowStops(thumbR, layers[i].first / 2f * ctx.dp, layers[i].second)
                stopColors[i] = colors
                stopPositions[i] = positions
                shadowKeys[i] = Float.NaN
            }
            stopsMade++
        }
        val layers = if (dark) SHADOW_DARK else SHADOW_LIGHT
        for (i in layers.indices) {
            val sigma = layers[i].first / 2f * ctx.dp
            val outer = thumbR + SHADOW_SIGMAS * sigma
            val key = cx * 31f + cy * 7f + (if (dark) 0.5f else 0f)
            if (shadowKeys[i] != key) {
                shadowKeys[i] = key
                shadows[i].shader = android.graphics.RadialGradient(
                    cx, cy + ctx.dp, outer, stopColors[i]!!, stopPositions[i], android.graphics.Shader.TileMode.CLAMP,
                )
            }
            canvas.drawCircle(cx, cy + ctx.dp, outer, shadows[i])
        }
        canvas.drawCircle(cx, cy, thumbR, thumb)
        // The thumb's own 1 px border, over its edge: the thumb's color unless a theme sets one of the two.
        val thumbBorder = HaMotion.lerpColor(c.offThumbBorder, c.onThumbBorder, p)
        if (thumbBorder != thumb.color) {
            thumbRing.color = thumbBorder
            thumbRing.strokeWidth = borderPx
            canvas.drawCircle(cx, cy, thumbR - borderPx / 2f, thumbRing)
        }
    }

    private val thumbRing = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    private val shadows = Array(2) { Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL } }
    private val shadowKeys = FloatArray(2) { Float.NaN }

    /** Each shadow layer's gradient stops ([shadowStops]) for the theme [stopsDark] says, made once per theme. */
    private val stopColors = arrayOfNulls<IntArray>(2)
    private val stopPositions = arrayOfNulls<FloatArray>(2)
    private var stopsDark: Boolean? = null

    /** How many times the shadow's stops were made (tests: once per theme, not per frame). */
    internal var stopsMade = 0
        private set

    private object Api29 {
        fun ring(canvas: Canvas, outer: RectF, r: Float, inner: RectF, ri: Float, paint: Paint) =
            canvas.drawDoubleRoundRect(outer, r, r, inner, ri, ri, paint)
    }

    private class Colors(
        val offTrack: Int, val offBorder: Int, val offThumb: Int,
        val onTrack: Int, val onBorder: Int, val onThumb: Int,
        val offThumbBorder: Int, val onThumbBorder: Int,
    )

    private var colorsFor: dev.glassworks.engine.vitro.theme.ResolvedTheme? = null
    private var colorsCache: Colors? = null

    /** The colors for the card's theme, read once per theme. */
    private fun colors(): Colors {
        val theme = ctx.theme
        colorsCache?.takeIf { colorsFor === theme }?.let { return it }
        fun pick(switchVar: String, token: String): Int = ctx.cssVarColor(switchVar) ?: theme.color(token)
        return Colors(
            offTrack = pick("ha-switch-background-color", "ha-color-fill-disabled-quiet-resting"),
            offBorder = pick("ha-switch-border-color", "ha-color-border-neutral-normal"),
            offThumb = pick("ha-switch-thumb-background-color", "ha-color-on-neutral-normal"),
            onTrack = pick("ha-switch-checked-background-color", "ha-color-fill-primary-normal-resting"),
            onBorder = pick("ha-switch-checked-border-color", "ha-color-border-primary-loud"),
            onThumb = pick("ha-switch-checked-thumb-background-color", "ha-color-on-primary-normal"),
            offThumbBorder = pick("ha-switch-thumb-border-color", "ha-color-on-neutral-normal"),
            onThumbBorder = pick("ha-switch-checked-thumb-border-color", "ha-color-on-primary-normal"),
        ).also { colorsCache = it; colorsFor = theme }
    }

    private companion object {
        val SHADOW_DARK = listOf(2f to 0.4f, 3f to 0.5f)
        val SHADOW_LIGHT = listOf(2f to 0.08f, 3f to 0.12f)
        const val SLIDE_MS = 180L
        const val DISABLED_OPACITY = 0.3f

        /** A blurred shadow is drawn out to this many standard deviations past the thumb's edge (the tail beyond is 0.1%). */
        const val SHADOW_SIGMAS = 3f

        /**
         * The radial gradient of a disc of radius [radius] blurred by a Gaussian of [sigma] (both px) at [alpha]: a stop
         * every half sigma from 3 sigma inside the edge to 3 sigma outside it, each `alpha x Phi((radius - d) / sigma)`.
         * The colors are black with that alpha, the positions shares of the gradient's outer radius
         * (`radius + SHADOW_SIGMAS x sigma`). Where the inside would reach the center, the first stop is the center.
         */
        internal fun shadowStops(radius: Float, sigma: Float, alpha: Float): Pair<IntArray, FloatArray> {
            val outer = radius + SHADOW_SIGMAS * sigma
            val colors = ArrayList<Int>()
            val positions = ArrayList<Float>()
            var t = -SHADOW_SIGMAS
            while (t <= SHADOW_SIGMAS + 1e-4f) {
                val d = radius + t * sigma
                if (d >= 0f) {
                    val share = (d / outer).coerceIn(0f, 1f)
                    // The first stop sits at the center when the blur reaches it, with the alpha it has there.
                    if (positions.isEmpty() && share > 0f) { colors += alphaBlack(alpha * normalCdf(-t)); positions += 0f }
                    colors += alphaBlack(alpha * normalCdf(-t))
                    positions += share
                }
                t += 0.5f
            }
            // The last stop is exactly the outer edge, fully clear.
            colors[colors.size - 1] = android.graphics.Color.TRANSPARENT
            positions[positions.size - 1] = 1f
            return colors.toIntArray() to positions.toFloatArray()
        }

        private fun alphaBlack(a: Float): Int = android.graphics.Color.argb((a * 255f).roundToInt().coerceIn(0, 255), 0, 0, 0)

        /** The standard normal distribution's CDF (Abramowitz and Stegun 7.1.26, error under 1.5e-7). */
        internal fun normalCdf(z: Float): Float {
            val x = abs(z) / 1.4142135f
            val t = 1f / (1f + 0.3275911f * x)
            val poly = ((((1.061405429f * t - 1.453152027f) * t) + 1.421413741f) * t - 0.284496736f) * t + 0.254829592f
            val erf = 1f - poly * t * kotlin.math.exp(-x * x)
            return if (z >= 0f) 0.5f * (1f + erf) else 0.5f * (1f - erf)
        }
    }
}

/**
 * `ha-switch`'s touch target (frontend 20261125.1): its label's `::before`, centred on the switch and at least 40 × 40
 * px (`--ha-switch-min-touch-size`), so a tap a few px off the 38 × 20 track still toggles it, as in HA, rather than
 * landing on the row under it (which opens More Info). Nothing is drawn there. A disabled switch has none
 * (`label.disabled::before { pointer-events: none }`).
 *
 * The parent of a switch calls [dispatch] from its `dispatchTouchEvent`: a touch that starts in a switch child's target
 * but outside the switch goes to the switch for the rest of the gesture, at the nearest place inside it while the
 * finger stays in the target (and where it is once it leaves, so the switch cancels its press as a finger that slides
 * off a label does). Null: the touch isn't the target's, and the parent dispatches it as usual.
 */
internal class SwitchTouchTarget {
    private var target: HaSwitchView? = null

    fun dispatch(parent: android.view.ViewGroup, ev: android.view.MotionEvent): Boolean? {
        val x = ev.x + parent.scrollX
        val y = ev.y + parent.scrollY
        if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) target = targetAt(parent, x, y)
        val t = target ?: return null
        val inside = t.inTarget(x, y)
        val lx = x - t.left
        val ly = y - t.top
        val copy = android.view.MotionEvent.obtain(ev)
        copy.setLocation(
            if (inside) lx.coerceIn(0f, (t.width - 1).toFloat()) else lx,
            if (inside) ly.coerceIn(0f, (t.height - 1).toFloat()) else ly,
        )
        val handled = try {
            t.dispatchTouchEvent(copy)
        } finally {
            copy.recycle()
        }
        if (ev.actionMasked == android.view.MotionEvent.ACTION_UP || ev.actionMasked == android.view.MotionEvent.ACTION_CANCEL) {
            target = null
        }
        return handled
    }

    private fun targetAt(parent: android.view.ViewGroup, x: Float, y: Float): HaSwitchView? {
        for (i in parent.childCount - 1 downTo 0) {
            val c = parent.getChildAt(i) as? HaSwitchView ?: continue
            if (c.visibility != View.VISIBLE || !c.isEnabled || !c.isClickable) continue
            // Inside the switch itself the parent's own dispatch already hands it the touch.
            val onSwitch = x >= c.left && x < c.right && y >= c.top && y < c.bottom
            if (!onSwitch && c.inTarget(x, y)) return c
        }
        return null
    }

    companion object {
        /** `--ha-switch-min-touch-size`. */
        const val MIN_TOUCH_DP = 40f
    }
}

/** Whether ([x], [y]) in the parent's coordinates is in the switch's touch target ([SwitchTouchTarget]). */
internal fun HaSwitchView.inTarget(x: Float, y: Float): Boolean {
    val min = SwitchTouchTarget.MIN_TOUCH_DP * resources.displayMetrics.density
    val halfW = maxOf(width.toFloat(), min) / 2f
    val halfH = maxOf(height.toFloat(), min) / 2f
    val cx = (left + right) / 2f
    val cy = (top + bottom) / 2f
    return x >= cx - halfW && x < cx + halfW && y >= cy - halfH && y < cy + halfH
}
