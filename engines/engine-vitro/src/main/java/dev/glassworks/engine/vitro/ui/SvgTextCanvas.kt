/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import kotlin.math.abs
import kotlin.math.ceil

/**
 * Where AndroidSVG draws an SVG's texts, those with `text-anchor: middle` or `end` put where a browser has them. AndroidSVG places
 * one by [Paint.measureText], which rounds its width up to a whole number, and measures in the drawing's own units: in a floor plan
 * in mm a label 12.1 wide counted as 13, and sat 2.6 px too far left in a card 746 px wide (#2207).
 *
 * It isn't told how a text is anchored, so that's read from where it comes: at one of [starts] (the file's `x`s), or half its rounded
 * width, or all of it, before one. A text that fits none of these stays where it is.
 */
internal class SvgTextCanvas(bitmap: Bitmap, private val starts: Set<Float>) : Canvas(bitmap) {
    override fun drawText(text: String, x: Float, y: Float, paint: Paint) = super.drawText(text, x + moved(text, x, paint), y, paint)

    private fun moved(text: String, x: Float, paint: Paint): Float {
        if (at(x)) return 0f
        val exact = paint.getRunAdvance(text, 0, text.length, 0, text.length, false, text.length)
        val counted = ceil(exact)
        return when {
            at(x + counted / 2) -> (counted - exact) / 2
            at(x + counted) -> counted - exact
            else -> 0f
        }
    }

    private fun at(x: Float) = starts.any { abs(it - x) < NEAR }

    companion object {
        private const val NEAR = 1e-3f
        private const val MOST = 5_000
        private val X = Regex("""\sx\s*=\s*["']\s*([-+]?[0-9.]+(?:[eE][-+]?\d+)?)""")

        /** The `x`s of [markup]'s texts, 0 for one without. None for a drawing with no anchored text, or with more than [MOST]. */
        fun starts(markup: String): Set<Float> {
            if ("text-anchor" !in markup) return emptySet()
            val out = hashSetOf(0f)
            var at = markup.indexOf("<t")
            while (at >= 0 && out.size <= MOST) {
                val end = markup.indexOf('>', at).takeIf { it > 0 } ?: break
                X.find(markup.substring(at, end))?.let { it.groupValues[1].toFloatOrNull()?.let(out::add) }
                at = markup.indexOf("<t", end)
            }
            return if (out.size > MOST) emptySet() else out
        }
    }
}
