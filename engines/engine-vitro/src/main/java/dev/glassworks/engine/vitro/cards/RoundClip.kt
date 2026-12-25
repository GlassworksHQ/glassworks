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
import dev.glassworks.platform.Platform

/**
 * Keeps all that [view] draws inside round corners: `overflow: hidden` with a `border-radius`.
 *
 * That's the view's own outline, which the graphics chip cuts to. A clip path on the canvas looks the same and is dear on a
 * slow one: a view full of dimmers had 4 of 10 frames late with a path in each slider, and 1 in 16 without (NSPanel Pro 120,
 * Android 8.1). A path is what's left for corners that differ, which an outline can't have before Android 13, for a
 * software canvas, which knows no outlines, and where [NestedOutline] says so.
 *
 * Called from the view's `onDraw`, before anything is drawn. The outline cuts the whole view, whatever is saved or restored:
 * draw a plain rect up to the edge, since a shape as round as the clip would have its edge thinned twice.
 */
internal class RoundClip(private val view: View) {
    private val path = Path()
    private val box = RectF()
    private val radii = FloatArray(8)
    private var radius = Float.NaN
    private var above = 0f

    /** Null from Android 9 on: the change of the graphics code that draws shapes' shadows also adds round clips up. */
    private val nested = if (Platform.hasHardwareShapeShadows) null else NestedOutline(view)

    private val outline = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            if (!radius.isNaN()) outline.setRoundRect(0, -above.toInt(), view.width, view.height, radius)
        }
    }

    /** To [corners]. */
    fun clip(canvas: Canvas, corners: CssCorners, dp: Float) {
        corners.even?.let { return clip(canvas, it * dp) }
        off()
        box.set(0f, 0f, view.width.toFloat(), view.height.toFloat())
        canvas.clipPath(corners.path(box, dp, path))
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
        box.set(0f, 0f, view.width.toFloat(), view.height.toFloat())
        for (i in radii.indices) radii[i] = if (above > 0f && i < 4) 0f else r
        path.rewind()
        path.addRoundRect(box, radii, Path.Direction.CW)
        canvas.clipPath(path)
    }

    /** Whether the outline does it, for a view with corners of [r] px. */
    private fun outlines(canvas: Canvas, r: Float) = canvas.isHardwareAccelerated && nested?.meetsOne(r) != true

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
