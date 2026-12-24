/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.View
import dev.glassworks.engine.vitro.theme.CssLength
import dev.glassworks.engine.vitro.ui.VitroCardContext

/**
 * A `border-radius` a theme sets: one to four lengths, from the top left clockwise. A percentage is of the box's width
 * across and of its height down, so its corners are only known once the box is.
 */
internal class CssCorners private constructor(private val at: CssLength.Box, private val emCss: Float) {
    private val all = arrayOf(at.top, at.right, at.bottom, at.left)

    /** The one length every corner has, CSS px; null with several, or a percentage. */
    val even: Float? = at.top.takeIf { !it.isPercent && all.all { c -> c == it } }?.toDp(emFontDp = emCss)

    /** The corners of a box of [w] by [h] px, as [Path.addRoundRect] takes them, made smaller together where they'd overlap. */
    fun radii(w: Float, h: Float, dp: Float): FloatArray {
        val out = FloatArray(8) { i ->
            val c = all[i / 2]
            if (c.isPercent) c.amount / 100f * (if (i % 2 == 0) w else h) else c.toDp(emFontDp = emCss) * dp
        }
        fun fit(room: Float, a: Int, b: Int) = (out[a] + out[b]).let { if (it > room) room / it else 1f }
        val scale = minOf(fit(w, 0, 2), fit(h, 3, 5), minOf(fit(w, 4, 6), fit(h, 7, 1)))
        if (scale < 1f) for (i in out.indices) out[i] *= scale
        return out
    }

    /**
     * `min(…, [css]px)` for a box [sizeCss] px wide and tall. HA's `min()` takes no list: with several values its whole
     * `border-radius` is invalid, and the box square.
     */
    fun atMost(css: Float, sizeCss: Float): CssCorners {
        val c = at.top.takeIf { all.all { c -> c == it } } ?: return of(0f)
        return of(minOf(css, if (c.isPercent) c.amount / 100f * sizeCss else c.toDp(emFontDp = emCss)))
    }

    /** A shape to fill with these corners. */
    fun shape(dp: Float): GradientDrawable {
        val r = even ?: return Shape(this, dp)
        return GradientDrawable().apply { cornerRadius = r * dp }
    }

    /** Its corners follow its size. */
    private class Shape(private val corners: CssCorners, private val dp: Float) : GradientDrawable() {
        override fun onBoundsChange(r: Rect) {
            super.onBoundsChange(r)
            cornerRadii = corners.radii(r.width().toFloat(), r.height().toFloat(), dp)
        }
    }

    /** These corners round [box], in [into]. */
    fun path(box: RectF, dp: Float, into: Path): Path = into.apply {
        rewind()
        addRoundRect(box, radii(box.width(), box.height(), dp), Path.Direction.CW)
    }

    private val scratch = Path()

    /** Fills a box of [w] by [h] px from the canvas's origin with [paint]. */
    fun draw(canvas: Canvas, w: Float, h: Float, dp: Float, paint: Paint) {
        val r = even?.times(dp)
        if (r != null) canvas.drawRoundRect(0f, 0f, w, h, r, r, paint) else canvas.drawPath(path(RectF(0f, 0f, w, h), dp, scratch), paint)
    }

    companion object {
        fun of(css: Float): CssCorners = CssLength.Value(css, "px").let { CssCorners(CssLength.Box(it, it, it, it), CssLength.HA_ROOT_FONT_PX) }

        /** [value] as corners, or null for one Vitro can't read (a `calc()` with a percentage, a second set after a `/`). */
        fun parse(value: String, emCss: Float): CssCorners? {
            if (value.startsWith("calc(", ignoreCase = true)) {
                val px = MdCascade.length("calc" + value.replace("calc(", "(", ignoreCase = true), emCss, emCss)
                return px?.takeIf { it.isFinite() && it >= 0f && '%' !in value }?.let(::of)
            }
            return CssLength.parseBox(value)?.let { CssCorners(it, emCss) }
        }
    }
}

/**
 * [cssVar] as corners, or null when nothing sets it. One that can't be read gives HA's own too, on purpose: in a browser
 * it makes the box square, which nobody who wrote a wrong value meant.
 */
internal fun VitroCardContext.cssVarCorners(name: String): CssCorners? =
    cssVar(name)?.let { CssCorners.parse(it, CssLength.HA_ROOT_FONT_PX * theme.fontScale) }

/** `--ha-card-features-border-radius`: the corners of a card feature's controls, HA's 12 px without one. */
internal fun VitroCardContext.featureCorners(): CssCorners = cssVarCorners("ha-card-features-border-radius") ?: FEATURE

private val FEATURE = CssCorners.of(12f)

/** [applyHaRipple] for a card feature's control, in its corners. */
internal fun View.featureRipple(ctx: VitroCardContext) = applyHaRipple(this, 12f * ctx.dp, ctx.theme.dark, ctx.featureCorners())

/** `--ha-tile-icon-border-radius`: the shape behind a tile's icon, and its picture; null for HA's circle. */
internal fun VitroCardContext.tileIconCorners(): CssCorners? = cssVarCorners("ha-tile-icon-border-radius")
