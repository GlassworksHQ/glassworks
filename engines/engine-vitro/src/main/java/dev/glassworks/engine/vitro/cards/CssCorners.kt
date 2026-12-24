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
import android.util.Log
import android.view.View
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.theme.CssLength
import dev.glassworks.engine.vitro.ui.VitroCardContext

/**
 * A `border-radius` a theme sets: one to four lengths, from the top left clockwise. A percentage is of the box's width
 * across and of its height down, so its corners are only known once the box is.
 */
internal class CssCorners private constructor(private val at: CssLength.Box, private val emCss: Float, private val most: Float = Float.MAX_VALUE) {
    private val all = arrayOf(at.top, at.right, at.bottom, at.left)

    /** The one length every corner has, CSS px; null with several, or a percentage. */
    val even: Float? = at.top.takeIf { !it.isPercent && all.all { c -> c == it } }?.toDp(emFontDp = emCss)?.coerceAtMost(most)

    /** [even], or NaN: for a view's drawing, which boxes no number. */
    private val one = even ?: Float.NaN

    /** The corners of a box of [w] by [h] px, as [Path.addRoundRect] takes them, made smaller together where they'd overlap. */
    fun radii(w: Float, h: Float, dp: Float): FloatArray {
        val out = FloatArray(8) { i ->
            val c = all[i / 2]
            minOf(most * dp, if (c.isPercent) c.amount / 100f * (if (i % 2 == 0) w else h) else c.toDp(emFontDp = emCss) * dp)
        }
        fun fit(room: Float, a: Int, b: Int) = (out[a] + out[b]).let { if (it > room) room / it else 1f }
        val scale = minOf(fit(w, 0, 2), fit(h, 3, 5), minOf(fit(w, 4, 6), fit(h, 7, 1)))
        if (scale < 1f) for (i in out.indices) out[i] *= scale
        return out
    }

    /**
     * `min(…, [css]px)`, as HA has it for parts of a control. `min()` takes no list: with several values the whole
     * `border-radius` is invalid, and the box square.
     */
    fun atMost(css: Float): CssCorners = if (all.all { it == at.top }) CssCorners(at, emCss, css) else of(0f)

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
        add(this, box, dp)
    }

    /** Adds [box] with these corners to [path]: called as sliders draw, so one length for all makes nothing new. */
    fun add(path: Path, box: RectF, dp: Float) {
        val r = one * dp
        if (!r.isNaN()) path.addRoundRect(box, r, r, Path.Direction.CW) else path.addRoundRect(box, radii(box.width(), box.height(), dp), Path.Direction.CW)
    }

    private val scratch by lazy(LazyThreadSafetyMode.NONE) { Path() }

    /** Fills [box] with [paint]. */
    fun draw(canvas: Canvas, box: RectF, dp: Float, paint: Paint) {
        val r = one * dp
        if (!r.isNaN()) canvas.drawRoundRect(box, r, r, paint) else canvas.drawPath(path(box, dp, scratch), paint)
    }

    companion object {
        fun of(css: Float): CssCorners = CssLength.Value(css, "px").let { CssCorners(CssLength.Box(it, it, it, it), CssLength.HA_ROOT_FONT_PX) }

        /**
         * [value] as corners. One the browser can't read makes the box square there and here; null for one that only Vitro
         * can't: a function other than a plain `calc()`, a second set after a `/`, a unit of the window.
         */
        fun parse(value: String, emCss: Float): CssCorners? {
            if (value.startsWith("calc(", ignoreCase = true)) {
                val px = MdCascade.length("calc" + value.replace("calc(", "(", ignoreCase = true), emCss, emCss)
                return px?.takeIf { it.isFinite() && '%' !in value }?.let { of(it.coerceAtLeast(0f)) }
            }
            CssLength.parseBox(value)?.let { return CssCorners(it, emCss) }
            return if ('(' in value || '/' in value || value.split(SPACE).let { it.size <= 4 && it.all(LENGTH::matches) }) null else of(0f)
        }

        private val SPACE = Regex("""\s+""")

        /** A length or a percentage in any unit CSS has, none of them negative. */
        private val LENGTH = Regex("""\+?(\d+\.?\d*|\.\d+)(e[+-]?\d+)?([a-z]+|%)|\+?0+(\.0+)?""", RegexOption.IGNORE_CASE)
    }
}

/** [cssVar] as corners, or null for HA's own: nothing sets it, or only a browser can read it, which the log says once. */
internal fun VitroCardContext.cssVarCorners(name: String): CssCorners? {
    val value = cssVar(name) ?: return null
    return CssCorners.parse(value, CssLength.HA_ROOT_FONT_PX * theme.fontScale).also { if (it == null) UnreadCss.note(name, value) }
}

/** A tile's picture without the icon's variable: `--ha-picture-border-radius`, 12 px, since 2026.11; round before. */
internal fun VitroCardContext.tilePictureCorners(): CssCorners =
    if (HaRelease.has(HaChange.STATE_BADGE_PICTURE_CORNERS, haConfig())) cssVarCorners("ha-picture-border-radius") ?: FEATURE else CssCorners.of(PILL)

private const val PILL = 9999f

/** The values of a theme's variables that a browser reads and Vitro doesn't, each told to the log once: which ones to add. */
internal object UnreadCss {
    private val told = HashSet<String>()

    /** Whether this is the first time. */
    @Synchronized
    fun note(name: String, value: String): Boolean =
        (told.size < MOST && told.add("$name: $value")).also { if (it) Log.i("Vitro", "theme: --$name isn't read: ${value.take(80)}") }

    private const val MOST = 50
}

/** `--ha-card-features-border-radius`: the corners of a card feature's controls, HA's 12 px without one. */
internal fun VitroCardContext.featureCorners(): CssCorners = cssVarCorners("ha-card-features-border-radius") ?: FEATURE

private val FEATURE = CssCorners.of(12f)

/** [applyHaRipple] for a card feature's control, in its corners. */
internal fun View.featureRipple(ctx: VitroCardContext) = applyHaRipple(this, 12f * ctx.dp, ctx.theme.dark, ctx.featureCorners())

/** `--ha-tile-icon-border-radius`: the shape behind a tile's icon, and its picture; null for HA's circle. */
internal fun VitroCardContext.tileIconCorners(): CssCorners? = cssVarCorners("ha-tile-icon-border-radius")
