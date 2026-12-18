/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Bitmap
import android.view.View

/**
 * The picture a picture card shows across [view]'s width (hui-image's img), loaded so an SVG is drawn at that width in
 * device px, as GeckoView draws the img's vectors (#2207), not a 720 px bitmap stretched to it. The width is handed over
 * after each layout that changes it, posted; the draw runs on the SVG thread ([VitroCardContext.loadImage]). One load at
 * a time per picture: a width that changes meanwhile is loaded when it lands, the latest only; a new picture starts at
 * once, and the old one's, when it ends, doesn't land. The bitmap of the width it leaves goes from the cache once the new
 * one is shown; a draw that fails keeps what's shown, and isn't tried again at that width. One that fails with nothing of
 * the picture shown yet is tried once at 720, as every other picture is drawn: that refuses the URL if it fails too (its
 * view to HA's frontend), and shows if it doesn't (#2969 review). A bitmap picture is loaded
 * once, at once, as any other (it doesn't depend on the width); a picture served as an SVG under another name is drawn
 * at 720 first, then at the width.
 */
internal class SizedPicture(private val ctx: VitroCardContext, private val view: View, private val show: (Bitmap) -> Unit) {
    private var url: String? = null
    private var generation = 0
    private var loaded = -1
    /** The width the last load of the [loaded] picture asked for, drawn or not. */
    private var tried = 0
    /** The width the shown SVG was drawn at (0 for one drawn as any other picture), and its URL. */
    private var drawnWidth = 0
    private var drawnUrl: String? = null
    /** The picture ([generation]) drawn at 720 after its draw at the width failed with nothing of it shown, or -1. */
    private var unsized = -1

    /** The picture ([generation]) a load is in flight for, or -1. */
    private var busy = -1

    init {
        view.addOnLayoutChangeListener { _, l, _, r, _, oldL, _, oldR, _ -> if (r - l != oldR - oldL) view.post(::follow) }
    }

    /** Shows [newUrl], or nothing: only the newest picture lands. */
    fun load(newUrl: String?) {
        url = newUrl
        generation++
        follow()
    }

    private fun follow() {
        val u = url ?: return
        val svg = ctx.svgByName(u)
        val sized = svg && unsized != generation
        val width = if (sized) view.width else 0
        // An SVG waits for its width: the layout that gives it follows.
        if (sized && width <= 0) return
        if (loaded == generation && (!svg || tried == width)) return
        if (busy == generation) return
        val g = generation
        busy = g
        ctx.loadImage(u, view, dropped = { if (busy == g) busy = -1 }, svgWidthPx = width) { bmp ->
            if (busy == g) busy = -1
            if (g == generation) {
                loaded = g
                tried = width
                if (bmp != null) {
                    show(bmp)
                    if (drawnUrl == u && drawnWidth > 0 && drawnWidth != width) ctx.dropSvgSize(u, drawnWidth)
                    drawnWidth = width
                    drawnUrl = u
                } else if (width > 0 && drawnUrl != u) {
                    unsized = g
                }
            }
            // A width (or a picture) that came while this one loaded: the latest.
            follow()
        }
    }
}
