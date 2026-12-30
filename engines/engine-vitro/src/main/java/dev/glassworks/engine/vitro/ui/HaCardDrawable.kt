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
import android.os.SystemClock
import dev.glassworks.platform.Platform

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
 */
class HaCardDrawable : GradientDrawable {
    constructor() : super()

    /** A gradient fill ([GradientDrawable]'s own constructor), the surface a `card_mod` gradient restyles a card with. */
    constructor(orientation: Orientation, colors: IntArray?) : super(orientation, colors) {
        solidFill = colors == null
    }

    private var fill = Color.TRANSPARENT
    private var solidFill = true
    internal val solidColor: Int? get() = fill.takeIf { solidFill }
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

    /** The ring's two boxes and their radii ([buildPaths]), for [drawRing]; [ringInner] empty when the ring is solid. */
    private val ringOuter = RectF()
    private val ringInner = RectF()
    private var ringOuterRadii = FloatArray(8)
    private var ringInnerRadii = FloatArray(8)
    private val pathBounds = Rect()
    private var pathsDirty = true

    /**
     * A border whose sides differ ([setBorderSides]): widths in px and colors, left, top, right, bottom. Null for one
     * border all round ([setStroke]).
     */
    private var sideWidths: IntArray? = null
    private var sideColors: IntArray? = null
    private val sidePaths = Array(4) { Path() }
    private val sideClip = Path()

    /** True while this paints the CSS boxes itself: a solid fill, a solid border and a rectangle. */
    private val css: Boolean get() = strokeWidth > 0 && solidFill && solidStroke && rectangle

    /**
     * A border whose sides differ, as CSS draws `border-left: 4px solid …` beside HA's 1 px border: [widths] in whole
     * device px ([CardSurface.borderPx]) and [colors], each left, top, right, bottom. The ring lies between the border
     * box and the padding box, whose corner radii are the outer ones less the adjoining sides' widths, each axis on its
     * own (CSS Backgrounds 3, §5.2: a 12 px corner beside a 4 px left and a 1 px top border is 8 px across and 11 px
     * down inside). Where two sides of different colors meet, the color changes on the line from the border box's
     * corner to the padding box's (§5.4), an angle in proportion to the two widths. Any fill is drawn as before, under
     * it. Null [widths] goes back to one border all round; a [setStroke] does too.
     */
    fun setBorderSides(widths: IntArray?, colors: IntArray?) {
        if (widths == null || colors == null) {
            sideWidths = null
            sideColors = null
        } else {
            // GradientDrawable's own stroke off first: it comes back through [recordStroke], which drops any sides.
            super.setStroke(0, Color.TRANSPARENT)
            sideWidths = widths.copyOf(4)
            sideColors = colors.copyOf(4)
        }
        pathsDirty = true
        invalidateSelf()
    }

    /** The widths [setBorderSides] gave (left, top, right, bottom), or null for one border all round. */
    val borderSides: IntArray? get() = sideWidths?.copyOf()

    /** True while [setBorderSides] paints the border: a rectangle, with some side wider than 0. */
    private val sided: Boolean get() = rectangle && sideWidths?.any { it > 0 } == true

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
        // One border all round takes the place of sides that differed (a seamless square, an error card's none).
        if (sideWidths != null) {
            sideWidths = null
            sideColors = null
            pathsDirty = true
        }
        if (width != strokeWidth) pathsDirty = true
        strokeWidth = width
        stroke = color
        solidStroke = solid
    }

    /** Counts the changes of the corners and the shape, which a shadow drawn elsewhere follows ([CardShadows]). */
    internal var shaped = 0
        private set

    internal var surfaceCorners: SurfaceCorners? = null
        set(value) {
            field = value
            if (value != null && !bounds.isEmpty) resolveCorners(value, bounds)
        }

    private fun resolveCorners(corners: SurfaceCorners, box: Rect) {
        val values = corners.radii(box)
        val even = values.uniformRadius()
        if (even != null) round(even) else setCornerRadii(values)
    }

    override fun setCornerRadius(radius: Float) {
        surfaceCorners = null
        round(radius)
    }

    private fun round(radius: Float) {
        if (radius != this.radius || radii != null) shaped++
        this.radius = radius
        radii = null
        pathsDirty = true
        super.setCornerRadius(radius)
    }

    override fun setCornerRadii(radii: FloatArray?) {
        if (!radii.contentEquals(this.radii)) shaped++
        this.radii = radii?.copyOf()
        if (radii == null) radius = 0f
        pathsDirty = true
        super.setCornerRadii(radii)
    }

    override fun setShape(shape: Int) {
        if (rectangle != (shape == RECTANGLE)) shaped++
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
            if (viewBounds.isEmpty) return
            setBounds(viewBounds.left, viewBounds.top, viewBounds.right, viewBounds.bottom)
            invalidateSelf()
        }

    /** The bounds the view last gave, before [bottomInset] took its share. */
    private val viewBounds = Rect()

    /**
     * A view that got another size gives its background the new bounds as it draws. It's being drawn at them already:
     * asking for a redraw then, as a drawable does, would draw the card and its layer again in the next frame (#4784).
     */
    private var resizing = false

    override fun setBounds(left: Int, top: Int, right: Int, bottom: Int) {
        viewBounds.set(left, top, right, bottom)
        resizing = true
        super.setBounds(left, top, right, (bottom - bottomInset).coerceAtLeast(top))
        resizing = false
    }

    override fun invalidateSelf() {
        if (!resizing) super.invalidateSelf()
    }

    override fun onBoundsChange(r: Rect) {
        pathsDirty = true
        super.onBoundsChange(r)
        surfaceCorners?.let { resolveCorners(it, r) }
    }

    /** The card's `box-shadow`, drawn here while nothing fills the card ([castShadow]). */
    internal var boxShadows: BoxShadows? = null
        set(v) {
            field = v
            invalidateSelf()
        }

    /** The `inset` layers of the card's `box-shadow`, drawn over its fill, under its border and inside it, under its content. */
    internal var insetShadows: BoxShadows? = null
        set(v) {
            field = v
            invalidateSelf()
        }

    /** When true, draw [boxShadows] even over an opaque fill (e.g. a sections view footer's `--ha-box-shadow-l`), where they show at all. */
    internal var drawOpaqueBoxShadows: Boolean = false

    /** Draws the fill without its border, kept for later: HA's error card (`border-width: 0`) stands in for the card. */
    internal var borderHidden = false
        set(v) {
            if (field == v) return
            field = v
            invalidateSelf()
        }

    private val again = Runnable { invalidateSelf() }

    /** The shadow was drawn for a size the card may be passing through: drawn once more when it hasn't changed for a while. */
    private fun shadowAgain() {
        unscheduleSelf(again)
        scheduleSelf(again, SystemClock.uptimeMillis() + BoxShadows.SETTLED_MS)
    }

    /** The fill is drawn behind the card, in its glass ([CardGlass]): not here too. */
    internal var fillElsewhere = false
        set(v) {
            if (field == v) return
            field = v
            invalidateSelf()
        }

    /** The card draws its own color over its glass: a neighbor's shadow lies between the two ([CardShadows]). */
    internal var fillsItself = false

    /** The see-through color a piece of glass takes over, or null for a surface that has none or has no known shape. */
    internal val glassFill: Int? get() = fill.takeIf { solidFill && rectangle && (radii == null || surfaceCorners != null) && Color.alpha(it) < 255 }
    internal val glassRadius: Float get() = radius

    /** Whether this draws [boxShadows], round its box: not where the panel can't show them, which would cost the card its layer for nothing. */
    internal val drawsShadow: Boolean get() = !shadowElsewhere && canCast && (surfaceCorners != null || Color.alpha(fill) == 0 || drawOpaqueBoxShadows)

    /** Nothing fills the card, so an elevation, which is as strong as the fill, would show nothing. */
    internal val seeThrough: Boolean get() = solidFill && rectangle && Color.alpha(fill) == 0

    /** What the card stands on draws its shadow ([CardShadows]): not this, nor Android. */
    internal var shadowElsewhere = false

    /** Whether [castAt] can draw the card's shadow on this panel. */
    internal val canCast: Boolean get() = (solidFill || surfaceCorners != null) && rectangle && boxShadows?.shows == true

    /** Draws the shadow of the card at [box] ([BoxShadows.draw]). */
    internal fun castAt(canvas: Canvas, box: RectF, only: RectF? = null, except: List<RectF> = emptyList(), alpha: Float = 1f, settle: () -> Unit) {
        val (w, h) = box.width().toInt() to box.height().toInt()
        if (bounds.width() != w || bounds.height() != h) setBounds(0, 0, w, h + bottomInset)
        if (pathsDirty || bounds != pathBounds) buildPaths(bounds)
        boxShadows?.draw(canvas, RectF(ringOuter).apply { offset(box.left, box.top) }, ringOuterRadii, only, except, alpha, settle = settle)
    }

    /** The radius of all four corners as drawn, px, or null when they differ. */
    internal val evenRadius: Float? get() = if (radii?.distinct()?.let { it.size > 1 } == true) null else minOf(radii?.firstOrNull() ?: radius, bounds.width() / 2f, bounds.height() / 2f)

    /** The border's inside edge in a child's coordinates, including unequal sides and any padding. */
    internal fun innerPath(into: Path, left: Int, top: Int): Path {
        if (pathsDirty || bounds != pathBounds) buildPaths(bounds)
        into.rewind()
        if (!ringInner.isEmpty) into.addRoundRect(ringInner, ringInnerRadii, Path.Direction.CW)
        into.offset(-left.toFloat(), -top.toFloat())
        return into
    }

    /** Keeps what [canvas] draws next inside the border box's corners. */
    internal fun clip(canvas: Canvas) {
        if (pathsDirty || bounds != pathBounds) buildPaths(bounds)
        canvas.clipPath(outer)
    }

    override fun draw(canvas: Canvas) {
        if (drawsShadow && !bounds.isEmpty) {
            if (pathsDirty || bounds != pathBounds) buildPaths(bounds)
            boxShadows?.draw(canvas, ringOuter, ringOuterRadii, settle = ::shadowAgain)
        }
        drawBox(canvas)
    }

    private fun drawInsets(canvas: Canvas) {
        val inset = insetShadows?.takeIf { rectangle && !bounds.isEmpty } ?: return
        if (pathsDirty || bounds != pathBounds) buildPaths(bounds)
        val (box, corners) = if (borderHidden) ringOuter to ringOuterRadii else ringInner to ringInnerRadii
        if (!box.isEmpty) inset.draw(canvas, box, corners, alpha = alpha / 255f, settle = ::shadowAgain)
    }

    private fun drawBox(canvas: Canvas) {
        if (sided && !borderHidden) {
            drawSided(canvas)
            return
        }
        if (!css) {
            if (!fillElsewhere) super.draw(canvas)
            drawInsets(canvas)
            return
        }
        val b = bounds
        if (b.isEmpty) return
        if (pathsDirty || b != pathBounds) buildPaths(b)
        // The border and the fill are two whole shapes there, one on the other: what's inside the border comes last.
        if (!Platform.hasDoubleRoundRect && drawRounds(canvas)) return drawInsets(canvas)
        val a = alpha
        val filter = colorFilter
        if (Color.alpha(fill) > 0 && !fillElsewhere) {
            fillPaint.color = modulate(fill, a)
            fillPaint.colorFilter = filter
            canvas.drawPath(outer, fillPaint)
        }
        drawInsets(canvas)
        if (Color.alpha(stroke) > 0 && !borderHidden) {
            ringPaint.color = modulate(stroke, a)
            ringPaint.colorFilter = filter
            drawRing(canvas)
        }
    }

    /**
     * Below Android 10, the plain case without a path: an opaque card with one radius all round is a round rect in the
     * border's color, and the fill as a smaller one on it. HWUI keeps each path as a mask in a cache of a few MB, and
     * tiles scrolling by overran it, so masks were made anew in every frame (#2800). Over an opaque fill a see-through
     * border is one mixed color. False, with nothing drawn, for a card this can't draw the same.
     */
    private fun drawRounds(canvas: Canvas): Boolean {
        if (Color.alpha(fill) < 255 || alpha < 255 || colorFilter != null) return false
        val radius = ringOuterRadii[0]
        if (ringOuterRadii.any { it != radius }) return false
        val bordered = Color.alpha(stroke) > 0 && !borderHidden
        if (bordered && ringInner.isEmpty) return false
        fillPaint.color = fill
        fillPaint.colorFilter = null
        if (!bordered) {
            canvas.drawRoundRect(ringOuter, radius, radius, fillPaint)
            return true
        }
        ringPaint.color = over(stroke, fill)
        ringPaint.colorFilter = null
        canvas.drawRoundRect(ringOuter, radius, radius, ringPaint)
        canvas.drawRoundRect(ringInner, ringInnerRadii[0], ringInnerRadii[0], fillPaint)
        return true
    }

    /**
     * The border ring in [ringPaint]. Android 10 on, two rounded rects Skia draws analytically; below it, and when the
     * border fills the box, the even-odd path, which Skia rasterizes into a coverage mask on the RenderThread (one per
     * card on a heavy dashboard).
     */
    private fun drawRing(canvas: Canvas) {
        if (Platform.hasDoubleRoundRect && !ringInner.isEmpty) {
            Api29.ring(canvas, ringOuter, ringOuterRadii, ringInner, ringInnerRadii, ringPaint)
        } else {
            canvas.drawPath(ring, ringPaint)
        }
    }

    private object Api29 {
        fun ring(canvas: Canvas, outer: RectF, outerRadii: FloatArray, inner: RectF, innerRadii: FloatArray, paint: Paint) =
            canvas.drawDoubleRoundRect(outer, outerRadii, inner, innerRadii, paint)
    }

    /**
     * A [GradientDrawable]'s outline is see-through (no shadow) when its stroke's alpha isn't its fill's, and HA's
     * default border is translucent: the outline is the fill's, as before, so a theme's `ha-card-box-shadow` still
     * casts.
     */
    override fun getOutline(outline: Outline) {
        super.getOutline(outline)
        if (css || sided && solidFill) outline.alpha = Color.alpha(fill) / 255f * (alpha / 255f)
    }

    /**
     * The fill (a solid one over the border box, else GradientDrawable's own, its stroke off), then each side of the
     * ring in its own color ([setBorderSides]). Sides of one color are one ring, with no seam where they meet.
     */
    private fun drawSided(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        if (pathsDirty || b != pathBounds) buildPaths(b)
        val a = alpha
        val filter = colorFilter
        if (!solidFill) {
            super.draw(canvas)
        } else if (Color.alpha(fill) > 0 && !fillElsewhere) {
            fillPaint.color = modulate(fill, a)
            fillPaint.colorFilter = filter
            canvas.drawPath(outer, fillPaint)
        }
        drawInsets(canvas)
        val colors = sideColors ?: return
        ringPaint.colorFilter = filter
        if (colors.all { it == colors[0] }) {
            if (Color.alpha(colors[0]) == 0) return
            ringPaint.color = modulate(colors[0], a)
            drawRing(canvas)
            return
        }
        for (i in 0 until 4) {
            if (Color.alpha(colors[i]) == 0 || sidePaths[i].isEmpty) continue
            ringPaint.color = modulate(colors[i], a)
            canvas.drawPath(sidePaths[i], ringPaint)
        }
    }

    private fun buildPaths(b: Rect) {
        pathBounds.set(b)
        pathsDirty = false
        val box = RectF(b)
        val outerRadii = cssRadii(box)
        // Left, top, right, bottom.
        val sides = sideWidths?.takeIf { sided }
        val w = sides?.map { it.toFloat() } ?: List(4) { strokeWidth.toFloat() }
        val inner = RectF(box.left + w[0], box.top + w[1], box.right - w[2], box.bottom - w[3])
        outer.reset()
        outer.addRoundRect(box, outerRadii, Path.Direction.CW)
        ring.reset()
        ring.fillType = Path.FillType.EVEN_ODD
        ring.addRoundRect(box, outerRadii, Path.Direction.CW)
        ringOuter.set(box)
        ringOuterRadii = outerRadii
        ringInner.setEmpty()
        if (inner.width() > 0f && inner.height() > 0f) {
            // Each corner's inner radii: across, less the side beside it; down, less the side above or below it.
            // Corners: top-left (0, 1), top-right (2, 3), bottom-right (4, 5), bottom-left (6, 7).
            val across = floatArrayOf(w[0], w[2], w[2], w[0])
            val down = floatArrayOf(w[1], w[1], w[3], w[3])
            val innerRadii = FloatArray(8) { i ->
                val corner = i / 2
                (outerRadii[i] - if (i % 2 == 0) across[corner] else down[corner]).coerceAtLeast(0f)
            }
            ring.addRoundRect(inner, innerRadii, Path.Direction.CW)
            ringInner.set(inner)
            ringInnerRadii = innerRadii
        }
        if (sides == null) return
        // Each side's share of the ring, cut on the line from each outer corner through the padding box's corner. The
        // ring reaches past that inner corner where the inner radii curve, so each line runs on into the box, as far as
        // the largest radius (and never past the box's middle): side by side the corners' areas then meet on it.
        val cx = box.centerX()
        val cy = box.centerY()
        val reach = outerRadii.max() + w.max() + 1f
        // Corners clockwise from the top-left: the outer corner, the inner one, and the far point on their line.
        val outerX = floatArrayOf(box.left, box.right, box.right, box.left)
        val outerY = floatArrayOf(box.top, box.top, box.bottom, box.bottom)
        val innerX = floatArrayOf(inner.left, inner.right, inner.right, inner.left)
        val innerY = floatArrayOf(inner.top, inner.top, inner.bottom, inner.bottom)
        val farX = FloatArray(4)
        val farY = FloatArray(4)
        for (c in 0 until 4) {
            var dx = innerX[c] - outerX[c]
            var dy = innerY[c] - outerY[c]
            val len = Math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
            if (len < 1e-3f) {
                // No border at this corner: either way along the diagonal.
                dx = cx - outerX[c]
                dy = cy - outerY[c]
            }
            val n = Math.hypot(dx.toDouble(), dy.toDouble()).toFloat().coerceAtLeast(1e-3f)
            var t = reach
            if (dx != 0f) t = minOf(t, ((cx - innerX[c]) / (dx / n)).coerceAtLeast(0f))
            if (dy != 0f) t = minOf(t, ((cy - innerY[c]) / (dy / n)).coerceAtLeast(0f))
            farX[c] = innerX[c] + dx / n * t
            farY[c] = innerY[c] + dy / n * t
        }
        // Left (corners 3 and 0), top (0, 1), right (1, 2), bottom (2, 3).
        val corners = arrayOf(intArrayOf(3, 0), intArrayOf(0, 1), intArrayOf(1, 2), intArrayOf(2, 3))
        for (i in 0 until 4) {
            val p = sidePaths[i]
            p.reset()
            if (w[i] <= 0f) continue
            val (a, b2) = corners[i].let { it[0] to it[1] }
            sideClip.reset()
            sideClip.moveTo(outerX[a], outerY[a])
            sideClip.lineTo(farX[a], farY[a])
            sideClip.lineTo(farX[b2], farY[b2])
            sideClip.lineTo(outerX[b2], outerY[b2])
            sideClip.close()
            p.op(ring, sideClip, Path.Op.INTERSECT)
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

    /** [top] painted on the opaque [under]. */
    private fun over(top: Int, under: Int): Int {
        val k = Color.alpha(top) / 255f
        fun mix(a: Int, b: Int) = Math.round(a * k + b * (1f - k))
        return Color.rgb(mix(Color.red(top), Color.red(under)), mix(Color.green(top), Color.green(under)), mix(Color.blue(top), Color.blue(under)))
    }

    private fun modulate(color: Int, alpha: Int): Int =
        if (alpha >= 255) color else Color.argb(Color.alpha(color) * alpha / 255, Color.red(color), Color.green(color), Color.blue(color))
}
