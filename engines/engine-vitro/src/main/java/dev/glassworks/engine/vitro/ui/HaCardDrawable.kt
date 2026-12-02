/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import dev.glassworks.engine.vitro.cards.IslandSpill

/**
 * A card's surface painted as GeckoView paints HA's `ha-card` (frontend 20261125.1, `src/components/ha-card.ts`, its
 * `:host` rule): `background` with no `background-clip`, so the fill covers the whole border box, then the border over
 * it, both inside the one `border-radius`. A translucent border, as HA's default is (`--divider-color`, 12% of the text
 * color), so blends over the card's fill, the same on every one of its pixels.
 *
 * A plain [GradientDrawable] insets its fill by half the stroke and centres the stroke on that edge, so a 1 px border
 * lay half over the page and half over the fill: a dark card's ring came out at luma 47 where GeckoView's is 52
 * (`#1c1c1c` under 12% of `#e1e1e1`). This one is still a [GradientDrawable], so the surface's other code (its fill
 * from a cascade, a seamless square corner, an error card's dropped border) sets it as before; while it is one solid
 * fill, a solid border and a rectangle, it paints the CSS boxes itself:
 *
 * - The fill: the border box, with the outer radii.
 * - The border: the ring between the border box and the padding box, whose radii are the outer ones less the border
 *   width, never under 0 (CSS Backgrounds 3, §5.2 "Corner Shaping").
 * - Radii too large for a side are scaled down together (§5.5 "Overlapping Curves"), as GeckoView does.
 *
 * The border's width comes in whole device px ([CardSurface.borderPx], GeckoView's snapping) and the bounds are whole
 * px, so the straight edges stay crisp. Anything else (a gradient, a dashed or stateful border, an oval) draws as a
 * [GradientDrawable] draws it.
 *
 * Drawn again over an island's page ([IslandSpill.replay]), a card paints its border and not its fill: the island's own
 * ink lies over the spilled card in HA, and here the spill lies over the page, so an opaque fill would hide the ink HA
 * shows (a lock's name, over the tile that spilled under it).
 */
class HaCardDrawable : GradientDrawable() {
    private var fill = Color.TRANSPARENT
    private var solidFill = true
    private var strokeWidth = 0
    private var stroke = Color.TRANSPARENT
    private var solidStroke = true
    private var radius = 0f
    private var radii: FloatArray? = null
    private var rectangle = true

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val outer = Path()
    private val ring = Path()
    private val pathBounds = Rect()
    private var pathsDirty = true

    /** True while this paints the CSS boxes itself: a solid fill, a solid border and a rectangle. */
    private val css: Boolean get() = strokeWidth > 0 && solidFill && solidStroke && rectangle

    override fun setColor(argb: Int) {
        fill = argb
        solidFill = true
        super.setColor(argb)
    }

    override fun setColor(colors: ColorStateList?) {
        fill = colors?.defaultColor ?: Color.TRANSPARENT
        solidFill = colors == null || !colors.isStateful
        super.setColor(colors)
    }

    override fun setColors(colors: IntArray?) {
        solidFill = colors == null
        super.setColors(colors)
    }

    override fun setStroke(width: Int, color: Int) = setStroke(width, color, 0f, 0f)

    override fun setStroke(width: Int, colorStateList: ColorStateList?) = setStroke(width, colorStateList, 0f, 0f)

    override fun setStroke(width: Int, color: Int, dashWidth: Float, dashGap: Float) {
        recordStroke(width, color, dashWidth == 0f)
        super.setStroke(width, color, dashWidth, dashGap)
    }

    override fun setStroke(width: Int, colorStateList: ColorStateList?, dashWidth: Float, dashGap: Float) {
        recordStroke(width, colorStateList?.defaultColor ?: Color.TRANSPARENT,
            dashWidth == 0f && (colorStateList == null || !colorStateList.isStateful))
        super.setStroke(width, colorStateList, dashWidth, dashGap)
    }

    private fun recordStroke(width: Int, color: Int, solid: Boolean) {
        if (width != strokeWidth) pathsDirty = true
        strokeWidth = width
        stroke = color
        solidStroke = solid
    }

    override fun setCornerRadius(radius: Float) {
        this.radius = radius
        radii = null
        pathsDirty = true
        super.setCornerRadius(radius)
    }

    override fun setCornerRadii(radii: FloatArray?) {
        this.radii = radii?.copyOf()
        if (radii == null) radius = 0f
        pathsDirty = true
        super.setCornerRadii(radii)
    }

    override fun setShape(shape: Int) {
        rectangle = shape == RECTANGLE
        pathsDirty = true
        super.setShape(shape)
    }

    /**
     * The px the card's box stops short of its view's bottom edge: HA's `hui-card` host can be taller than the `ha-card`
     * in it (a block host in a grid cell taller than its card), and the surface is only the card's. 0 for a card that
     * fills its view.
     */
    var bottomInset = 0
        set(v) {
            if (field == v) return
            field = v
            if (!viewBounds.isEmpty) setBounds(viewBounds.left, viewBounds.top, viewBounds.right, viewBounds.bottom)
        }

    /** The bounds the view last gave, before [bottomInset] took its share. */
    private val viewBounds = Rect()

    override fun setBounds(left: Int, top: Int, right: Int, bottom: Int) {
        viewBounds.set(left, top, right, bottom)
        super.setBounds(left, top, right, (bottom - bottomInset).coerceAtLeast(top))
    }

    override fun onBoundsChange(r: Rect) {
        pathsDirty = true
        super.onBoundsChange(r)
    }

    override fun draw(canvas: Canvas) {
        val replayed = IslandSpill.replaying
        if (!css) {
            // A fill with no border of its own, or a gradient or an oval, has nothing but its fill to leave out.
            if (!replayed) super.draw(canvas)
            return
        }
        val b = bounds
        if (b.isEmpty) return
        if (pathsDirty || b != pathBounds) buildPaths(b)
        val a = alpha
        val filter = colorFilter
        if (Color.alpha(fill) > 0 && !replayed) {
            fillPaint.color = modulate(fill, a)
            fillPaint.colorFilter = filter
            canvas.drawPath(outer, fillPaint)
        }
        if (Color.alpha(stroke) > 0) {
            ringPaint.color = modulate(stroke, a)
            ringPaint.colorFilter = filter
            canvas.drawPath(ring, ringPaint)
        }
    }

    /**
     * A [GradientDrawable]'s outline is see-through (no shadow) when its stroke's alpha isn't its fill's, and HA's
     * default border is translucent: the outline is the fill's, as before, so a theme's `ha-card-box-shadow` still
     * casts.
     */
    override fun getOutline(outline: Outline) {
        super.getOutline(outline)
        if (css) outline.alpha = Color.alpha(fill) / 255f * (alpha / 255f)
    }

    private fun buildPaths(b: Rect) {
        pathBounds.set(b)
        pathsDirty = false
        val box = RectF(b)
        val outerRadii = cssRadii(box)
        val w = strokeWidth.toFloat()
        val inner = RectF(box.left + w, box.top + w, box.right - w, box.bottom - w)
        outer.reset()
        outer.addRoundRect(box, outerRadii, Path.Direction.CW)
        ring.reset()
        ring.fillType = Path.FillType.EVEN_ODD
        ring.addRoundRect(box, outerRadii, Path.Direction.CW)
        if (inner.width() > 0f && inner.height() > 0f) {
            ring.addRoundRect(inner, FloatArray(8) { (outerRadii[it] - w).coerceAtLeast(0f) }, Path.Direction.CW)
        }
    }

    /** The eight corner radii, x and y per corner, scaled down together where adjacent ones overlap (CSS §5.5). */
    private fun cssRadii(box: RectF): FloatArray {
        val r = radii?.takeIf { it.size >= 8 }?.copyOf(8) ?: FloatArray(8) { radius }
        for (i in r.indices) r[i] = r[i].coerceAtLeast(0f)
        // Corners: top-left (0, 1), top-right (2, 3), bottom-right (4, 5), bottom-left (6, 7).
        var f = 1f
        fun limit(side: Float, a: Float, b: Float) {
            val sum = a + b
            if (sum > side) f = minOf(f, side / sum)
        }
        limit(box.width(), r[0], r[2])
        limit(box.width(), r[6], r[4])
        limit(box.height(), r[1], r[7])
        limit(box.height(), r[3], r[5])
        if (f < 1f) for (i in r.indices) r[i] *= f
        return r
    }

    private fun modulate(color: Int, alpha: Int): Int =
        if (alpha >= 255) color else Color.argb(Color.alpha(color) * alpha / 255, Color.red(color), Color.green(color), Color.blue(color))
}
