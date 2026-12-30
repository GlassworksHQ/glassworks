/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import android.view.ViewOutlineProvider
import dev.glassworks.engine.vitro.ui.HaCardDrawable
import dev.glassworks.platform.Platform

/**
 * Keeps all that [view] draws inside round corners: `overflow: hidden` with a `border-radius`.
 *
 * On Android 6 to 8.1 that's the view's own outline, which the graphics chip cuts to. A clip path on the canvas is dear on a slow
 * one there: a view full of dimmers had 4 of 10 frames late with a path in each slider, and 1 in 12 with outlines (NSPanel Pro 120,
 * Android 8.1). The path is what's left where an outline can't do it: corners that differ, a software canvas, which knows no
 * outlines, and where [NestedOutline] says so.
 *
 * Android 9 and later draw another way (Skia), and take the path: the outline made nothing faster there and cost that dimmer view
 * 12 MB of graphics memory (Aqara S1 Plus, Android 10).
 *
 * Called from the view's `onDraw`, before anything is drawn. The outline cuts the whole view, whatever is saved or restored.
 */
internal class RoundClip(private val view: View) {
    private val path = Path()
    private val box = RectF()
    private val radii = FloatArray(8)
    private var radius = Float.NaN
    private var above = 0f
    private var pathW = -1
    private var pathH = -1
    private var pathR = Float.NaN
    private var pathFlatTop = false

    /** Null from Android 9 on, which takes the path: the graphics code that draws shapes' shadows is the new one. */
    private val nested = if (Platform.hasHardwareShapeShadows) null else NestedOutline(view)

    private val outline = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            if (!radius.isNaN()) outline.setRoundRect(0, -above.toInt(), view.width, view.height, radius)
        }
    }

    /** To [corners] of the visible box. An alert's [height] can be less than its host's. */
    fun clip(canvas: Canvas, corners: CssCorners, dp: Float, height: Int = view.height) {
        if (height == view.height) corners.even?.let { return clip(canvas, it * dp) }
        box.set(0f, 0f, view.width.toFloat(), height.toFloat())
        clip(canvas, corners.path(box, dp, path))
    }

    /** When the card's padding or unequal borders put the curve outside this view's own outline. */
    fun clipInside(canvas: Canvas, card: HaCardDrawable) = clip(canvas, card.innerPath(path, view.left, view.top))

    private fun clip(canvas: Canvas, shape: Path) {
        // Both unequal corners and the card's inner edge have just overwritten the shared path.
        pathR = Float.NaN
        off()
        canvas.clipPath(shape)
    }

    /**
     * To [corners], and fills the view with [paint]. Where that takes a path, the fill is a round shape of its own under it:
     * a path cuts in steps (seen on Android 6 and 10), which show on a strong color.
     */
    fun fill(canvas: Canvas, corners: CssCorners, dp: Float, paint: Paint) {
        val outlined = corners.even?.let { outlines(canvas, it * dp) } == true
        box.set(0f, 0f, view.width.toFloat(), view.height.toFloat())
        if (!outlined) corners.draw(canvas, box, dp, paint)
        clip(canvas, corners, dp)
        if (outlined) canvas.drawRect(box, paint)
    }

    /** To corners of [r] px, or as much as fits. */
    fun clip(canvas: Canvas, r: Float) = clip(canvas, r.coerceAtMost(minOf(view.width, view.height) / 2f), 0f)

    /** To corners of [r] px at the bottom, square ones at the top: there the outline goes on past the view, which ends by itself. */
    fun clipBottom(canvas: Canvas, r: Float) {
        canvas.clipRect(0f, 0f, view.width.toFloat(), view.height.toFloat())
        clip(canvas, r.coerceAtMost(minOf(view.width / 2f, view.height.toFloat())), kotlin.math.ceil(r))
    }

    private fun clip(canvas: Canvas, r: Float, above: Float) {
        if (outlines(canvas, if (above > 0f) 0f else r)) return byOutline(r, above)
        if (canvas.isHardwareAccelerated) off() // a software canvas is for a picture of the view, whose outline stays
        val w = view.width
        val h = view.height
        val flatTop = above > 0f
        if (w != pathW || h != pathH || r != pathR || flatTop != pathFlatTop) {
            box.set(0f, 0f, w.toFloat(), h.toFloat())
            path.rewind()
            if (flatTop) {
                for (i in radii.indices) radii[i] = if (i < 4) 0f else r
                path.addRoundRect(box, radii, Path.Direction.CW)
            } else {
                path.addRoundRect(box, r, r, Path.Direction.CW)
            }
            pathW = w
            pathH = h
            pathR = r
            pathFlatTop = flatTop
        }
        canvas.clipPath(path)
    }

    /** Whether the outline does it, for a view with corners of [r] px. */
    private fun outlines(canvas: Canvas, r: Float) = canvas.isHardwareAccelerated && nested?.meetsOne(r) == false

    /** No clip any more. */
    fun off() {
        if (view.outlineProvider === outline) byOutline(Float.NaN, 0f)
    }

    /** Only a real change is passed on: each one draws the view's parent again. */
    private fun byOutline(r: Float, above: Float) {
        if (view.outlineProvider !== outline) view.outlineProvider = outline
        if (r != radius && !(r.isNaN() && radius.isNaN()) || above != this.above) {
            radius = r
            this.above = above
            view.invalidateOutline()
        }
        // A view with an empty outline that clips to it isn't drawn at all.
        val clips = !r.isNaN()
        if (view.clipToOutline != clips) view.clipToOutline = clips
    }
}
