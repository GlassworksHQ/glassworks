/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * The box a card shows a picture in, px, for the loader to read the picture at the size it's drawn at (#4153): at no more than
 * [VitroCardContext.MAX_IMAGE_DIM], and halved until it fits that, a 1920 px photo came in at 480 px and was stretched to three
 * times that across a tablet. [height] 0: the picture's own shape makes it. [fills]: the picture covers the box (`cover`), else it
 * lies whole in it (`contain`). [most]: the screen's long side, which no picture's own long side goes past. [across]: [width] to a
 * fraction of a px, where the card knows it: an SVG's height comes from that. [small]: one that's drawn small ([SmallPicture]), read at the
 * half, quarter, … that's just no smaller, in full color, and cached as the usual ones are. [jpegHeight] is the view's
 * current height for a JPEG that fills its own shape, null for other boxes.
 */
data class PictureBox(
    val width: Int, val height: Int, val fills: Boolean, val most: Int, val across: Float = width.toFloat(), val small: Boolean = false,
    val filterPng: Boolean = false, val maxPixels: Int = 0, val oversample: Boolean = false, val jpegHeight: Int? = null,
) {
    /** A natural-height JPEG shown pixel for pixel. Keep the old sample and caps, skip the second scale from the 64 px bucket. */
    fun jpegSize(w: Int, h: Int): Pair<Int, Int>? {
        if (jpegHeight == null || height != 0 || width !in 1 until w || h <= 0 || small || maxPixels > 0) return null
        // Layout can move the bottom edge one pixel. A different shape belongs to the last photo or placeholder.
        val own = (across / (w.toFloat() / h)).roundToInt().coerceAtLeast(1)
        val high = if (jpegHeight > 0 && abs(jpegHeight - own) <= 1) jpegHeight else own
        val side = max(width, high)
        val source = max(w, h)
        val usual = source / ImageBody.sampleOf(source, VitroCardContext.MAX_IMAGE_DIM)
        return if (side > usual && side <= longSide(w, h)) width to high else null
    }

    /** For a [small] one: the part of its size a picture [w] x [h] px is read at, 1 for whole. */
    fun part(w: Int, h: Int): Int {
        val across = width.toDouble() / w
        val scale = if (fills || height <= 0) max(across, height.toDouble() / h) else min(across, height.toDouble() / h)
        // Tiled backgrounds need a sample above an exact fit. Android skips pixels before
        // the final filtered half, which otherwise turns fine alternating lines solid.
        val limit = ceil(2 * max(w, h) * scale).toInt() - if (oversample) 0 else 1
        return ImageBody.sampleOf(max(w, h), limit.coerceIn(1, VitroCardContext.MAX_IMAGE_DIM))
    }

    /**
     * The long side a picture [w] x [h] px is read at: as it's drawn, up to the next [STEP] so cards of nearly the same size share
     * one, and never larger than the picture itself. 0 for a box without a size.
     */
    fun longSide(w: Int, h: Int): Int {
        if (width <= 0 || w <= 0 || h <= 0) return 0
        val across = width.toDouble() / w
        val scale = when {
            height <= 0 -> across
            fills -> max(across, height.toDouble() / h)
            else -> min(across, height.toDouble() / h)
        }
        val drawn = ceil(max(w, h) * scale / STEP - 1e-6).toInt() * STEP
        var side = min(max(drawn, STEP), min(max(w, h), most))
        if (maxPixels > 0) {
            val byArea = (floor(sqrt(maxPixels.toDouble() * max(w, h) / min(w, h))).toInt() / STEP * STEP).coerceAtLeast(STEP)
            side = min(side, byArea)
        }
        return side
    }

    /**
     * The width and height, px, an SVG [ratio] times as wide as high is drawn at: exactly those it's shown at, as a browser does, so
     * no line or letter in it is scaled afterwards (#2207). A box of its own shape is filled to the px; one of another is covered, or
     * holds it. Null for a box without a size.
     */
    fun drawn(ratio: Float): Pair<Int, Int>? {
        if (width <= 0 || !(ratio > 0f) || ratio.isInfinite()) return null
        val own = across / ratio
        val (w, h) = when {
            height <= 0 || abs(own - height) < 1f -> width.toFloat() to (if (height > 0) height.toFloat() else own)
            (own > height) == fills -> width.toFloat() to own
            else -> height * ratio to height.toFloat()
        }
        var fit = min(1f, most / max(w, h))
        var capped = false
        if (maxPixels > 0) {
            val area = (w * fit).toDouble() * (h * fit)
            if (area > maxPixels) {
                fit *= sqrt(maxPixels / area).toFloat()
                capped = true
            }
        }
        if (!capped) return max(1, (w * fit).roundToInt()) to max(1, (h * fit).roundToInt())
        val cw = max(1, floor((w * fit).toDouble()).toInt())
        val ch = max(1, floor((h * fit).toDouble()).toInt())
        return if (cw.toLong() * ch <= maxPixels) cw to ch else cw to max(1, (maxPixels / cw).coerceAtMost(ch))
    }

    companion object {
        const val STEP = 64
    }
}

/**
 * One address asked for by cards of several sizes at once: until its picture's own size is known nobody can tell whether they need
 * the same copy, and a photo would be fetched once for each. The first one goes, the others wait for it and then ask again, most of
 * them finding theirs in the cache. [url] is what [VitroImageCache.boxKey] knows it by, [name] what a report of open loads calls it.
 */
internal class ShapeFirst(private val ctx: VitroCardContext, private val url: String, address: String, private val name: String = url) {
    private val key = InFlight.Key(VitroImageCache.generation, "$address#shape")

    /** True when another card's load of it is on its way: [again] runs once that's over, or [none] when it brought nothing. */
    fun waits(again: (ByteArray?) -> Unit, none: (LoadedPicture) -> Unit, full: Boolean = false): Boolean {
        if (VitroImageCache.knowsShape(url)) return false
        val load = ImageLoads.start("image", name)
        var first = false
        first = VitroCardContext.IMAGES_IN_FLIGHT.join(key) { got ->
            ctx.main.post {
                if (!first) {
                    if (key.generation != VitroImageCache.generation) none(LoadedPicture(null))
                    else if (got?.bitmap != null || got?.stopped == true || got?.failedDepth == !full) again(got.body)
                    else none(got ?: LoadedPicture(null))
                }
                ImageLoads.end(load)
            }
        }
        return !first
    }

    /** This load is over, with [end]. */
    fun over(end: LoadedPicture) = VitroCardContext.IMAGES_IN_FLIGHT.finish(key).forEach { it(end) }
}
