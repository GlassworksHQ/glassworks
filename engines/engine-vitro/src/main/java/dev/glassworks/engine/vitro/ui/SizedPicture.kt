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
 * a time: a width that changes meanwhile is loaded when it lands, the latest only. The bitmap of the width it leaves
 * goes from the cache. A bitmap picture is loaded once, at once, as any other (it doesn't depend on the width); a
 * picture served as an SVG under another name is drawn at 720 first, then at the width.
 */
internal class SizedPicture(private val ctx: VitroCardContext, private val view: View, private val show: (Bitmap) -> Unit) {
    private var url: String? = null
    private var generation = 0
    private var loaded = -1
    /** The width the shown SVG was drawn at (0 for one drawn as any other picture), and its URL. */
    private var drawnWidth = 0
    private var drawnUrl: String? = null
    private var busy = false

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
        val width = if (svg) view.width else 0
        // An SVG waits for its width: the layout that gives it follows.
        if (svg && width <= 0) return
        if (loaded == generation && (!svg || drawnWidth == width)) return
        if (busy) return
        busy = true
        val g = generation
        ctx.loadImage(u, view, dropped = { busy = false }, svgWidthPx = width) { bmp ->
            busy = false
            if (g == generation) {
                if (bmp != null) show(bmp)
                if (drawnUrl == u && drawnWidth > 0 && drawnWidth != width) ctx.dropSvgSize(u, drawnWidth)
                drawnWidth = width
                drawnUrl = u
                loaded = g
            }
            // A width (or a picture) that came while this one loaded: the latest.
            follow()
        }
    }
}
