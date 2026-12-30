/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * A photo in 16 bits a pixel without the bands (#4039). Android's decoder cuts each channel to 5 or 6 bits, up to 8 of 255 darker,
 * and a sky comes out in stripes. Here it's read at 32 bits and brought down with a fixed 8 x 8 pattern (Bayer's), so neighbors
 * average to the color it has. The same picture gives the same bytes each time, on every Android. Never on the main thread.
 */
internal object PictureColors {
    /** The pattern's thresholds, 0 until 255 evenly, by `(y and 7) * 8 + (x and 7)`. */
    private val PATTERN = IntArray(64).also { t ->
        for (y in 0 until 8) for (x in 0 until 8) {
            var v = 0
            for (bit in 0 until 3) v = v or ((((x xor y) shr bit) and 1) shl (5 - 2 * bit)) or (((y shr bit) and 1) shl (4 - 2 * bit))
            t[y * 8 + x] = (v * 255 + 127) / 64
        }
    }

    /** Half a step for all: each channel's nearest value. */
    private val NEAREST = IntArray(64) { 127 }

    /** How many rows are brought down at once. */
    private const val ROWS = 32

    /** Pixels looked at in [isSoft], at most, down and across each. */
    private const val LOOKS = 64

    /**
     * Whether [picture] has gradients the pattern is for. Not one that's three quarters or more a few flat colors, each a fiftieth of it or
     * more: a floor plan, on whose dark rooms the pattern would show. Unless those colors are a ramp, one step of 255 apart: a slow gradient.
     */
    fun isSoft(picture: Bitmap): Boolean {
        val down = min(LOOKS, picture.height)
        val across = min(LOOKS, picture.width)
        val row = IntArray(picture.width)
        val counts = HashMap<Int, Int>()
        for (j in 0 until down) {
            picture.getPixels(row, 0, picture.width, 0, (j.toLong() * picture.height / down).toInt(), picture.width, 1)
            for (i in 0 until across) row[(i.toLong() * picture.width / across).toInt()].let { counts[it] = (counts[it] ?: 0) + 1 }
        }
        val all = down * across
        val main = counts.filterValues { it * 50 >= all }
        if (main.values.sum() * 4 < all * 3) return true
        val ordered = main.keys.sortedBy { (it shr 16 and 0xFF) + (it shr 8 and 0xFF) + (it and 0xFF) }
        return ordered.size > 1 && ordered.zipWithNext().count { (a, b) -> step(a, b) == 1 } * 2 >= ordered.size - 1
    }

    private fun step(a: Int, b: Int): Int = maxOf(
        abs((a shr 16 and 0xFF) - (b shr 16 and 0xFF)), abs((a shr 8 and 0xFF) - (b shr 8 and 0xFF)), abs((a and 0xFF) - (b and 0xFF)),
    )

    /**
     * [picture] in 16 bits a pixel, and itself let go; as it is when some of it is see-through, as Android's decoder leaves those, or when it's
     * flat: 16 bits tint a floor plan's dark rooms. A flat one gives its colors up only for want of room ([BigPictures]).
     */
    fun lighter(picture: Bitmap, soft: Boolean = isSoft(picture)): Bitmap {
        if (!canDim(picture) || !soft) return picture
        val out = try {
            made(picture.width, picture.height) { put(picture, picture.height, it, 0, soft, IntArray(picture.width * min(ROWS, picture.height))); true }
        } catch (_: OutOfMemoryError) {
            null
        } ?: return picture
        picture.recycle()
        return out
    }

    /** Whether [picture] is in full color and can do without. */
    fun canDim(picture: Bitmap): Boolean = picture.config == Bitmap.Config.ARGB_8888 && !picture.hasAlpha()

    /** A copy of [picture] in 16 bits a pixel, for want of room: with the pattern if it has gradients, else each color the nearest there is. */
    fun dimmed(picture: Bitmap): Bitmap? = made(picture.width, picture.height) {
        put(picture, picture.height, it, 0, isSoft(picture), IntArray(picture.width * min(ROWS, picture.height)))
        true
    }

    /** Has [picture], drawn from an SVG, say that nothing in it is see-through, if that's so: only then can it do without its full color. */
    fun lookThrough(picture: Bitmap) {
        val row = IntArray(picture.width)
        for (y in 0 until picture.height) {
            picture.getPixels(row, 0, picture.width, 0, y, picture.width, 1)
            if (row.any { it ushr 24 != 0xFF }) return
        }
        picture.setHasAlpha(false)
    }

    /** A picture, in 16 bits a pixel or in [full] color, that [fill] fills: null, and freed at once, when it can't, or when memory runs out on the way. */
    private inline fun made(w: Int, h: Int, full: Boolean = false, fill: (Bitmap) -> Boolean): Bitmap? {
        val out = Bitmap.createBitmap(w, h, if (full) Bitmap.Config.ARGB_8888 else Bitmap.Config.RGB_565).also { it.setHasAlpha(false) }
        var done = false
        try { done = fill(out) } finally { if (!done) out.recycle() }
        return out.takeIf { done }
    }

    /** What [use] makes of this one, which is freed after, whatever happens. */
    private inline fun <T> Bitmap.once(use: (Bitmap) -> T): T = try { use(this) } finally { recycle() }

    /** The first [count] rows of [from] into [to], from its row [top] on. */
    private fun put(from: Bitmap, count: Int, to: Bitmap, top: Int, soft: Boolean, rows: IntArray) {
        val w = to.width
        val pattern = if (soft) PATTERN else NEAREST
        var y = 0
        while (y < count) {
            val n = min(rows.size / w, count - y)
            from.getPixels(rows, 0, w, 0, y, w, n)
            var i = 0
            for (r in 0 until n) {
                val line = (top + y + r and 7) * 8
                for (x in 0 until w) {
                    val c = rows[i]
                    val t = pattern[line + (x and 7)]
                    val red = ((c shr 16 and 0xFF) * 31 + t) / 255
                    val green = ((c shr 8 and 0xFF) * 63 + t) / 255
                    val blue = ((c and 0xFF) * 31 + t) / 255
                    rows[i++] = -0x1000000 or ((red shl 3 or (red shr 2)) shl 16) or ((green shl 2 or (green shr 4)) shl 8) or (blue shl 3 or (blue shr 2))
                }
            }
            to.setPixels(rows, 0, w, 0, top + y, w, n)
            y += n
        }
    }

    /**
     * [picture] at [scale] times its size, in 16 bits, and itself let go: brought down as it's scaled, a strip at a time, so there's no second
     * copy of it at 32 bits. Null for one that's see-through in parts, or flat, which stays as it is; one there's no memory for is let go of too.
     */
    fun scaled(picture: Bitmap, scale: Float, exact: Pair<Int, Int>? = null): Bitmap? {
        if (!canDim(picture) || !isSoft(picture)) return null
        val w = exact?.first ?: max(1, (picture.width * scale).roundToInt())
        val h = exact?.second ?: max(1, (picture.height * scale).roundToInt())
        if (w == picture.width && h == picture.height) return lighter(picture, soft = true)
        val high = min(h, max(16, STRIP / w))
        return picture.once {
            made(w, h) { out ->
                Bitmap.createBitmap(w, high, Bitmap.Config.ARGB_8888).once { part ->
                    val rows = IntArray(w * min(ROWS, high))
                    val paint = Paint(Paint.FILTER_BITMAP_FLAG)
                    for (top in 0 until h step high) {
                        Canvas(part).drawBitmap(picture, Matrix().apply { setScale(w / picture.width.toFloat(), h / picture.height.toFloat()); postTranslate(0f, -top.toFloat()) }, paint)
                        put(part, min(high, h - top), out, top, true, rows)
                    }
                }
                true
            }
        }
    }

    /**
     * Whether a JPEG, whose first [length] bytes are [head], comes in passes over the whole picture (its frame is SOF2). Each strip of one
     * takes as long as all of it: a 12 MP photo took 3.4 s on an S1 in strips, and 0.9 s in one go (2026-12-26). One that doesn't say within [head] counts as one.
     */
    fun inPasses(head: ByteArray, length: Int = head.size): Boolean {
        fun at(i: Int) = head[i].toInt() and 0xFF
        var i = 2
        while (i + 3 < length) {
            if (at(i) != 0xFF) return true
            val marker = at(i + 1)
            when (marker) {
                0xFF -> { i++; continue }
                0x01, in 0xD0..0xD7 -> { i += 2; continue } // These have no length.
                0xC0, 0xC1 -> return false
                0xC2, 0xDA, 0xD9 -> return true
            }
            i += 2 + (at(i + 2) shl 8 or at(i + 3))
        }
        return true
    }

    /** How large a strip of the file is read at once in [inStrips], px: 2 MB. */
    private const val STRIP = 512 * 1024

    /** How many pictures were read in strips so far (tests). */
    @Volatile var stripped = 0
        private set

    /**
     * A JPEG of [width] x [height] px, read at one [sample]th and scaled to [long] px on its long side, in 16 bits, or in full color if
     * it's flat. Strip by strip: whole at 32 bits, a photo across a tablet would take 8 MB for a moment. Null when Android can't read a
     * part of it.
     */
    fun inStrips(regions: BitmapRegionDecoder, width: Int, height: Int, sample: Int, long: Int, exact: Pair<Int, Int>? = null): Bitmap? {
        val scale = min(1f, long.toFloat() / (max(width, height) / sample))
        val w = exact?.first ?: max(1, (width / sample * scale).roundToInt())
        val h = exact?.second ?: max(1, (height / sample * scale).roundToInt())
        // Read once more at an eighth to see what it's like: the whole picture gets the pattern or none of it does.
        val soft = regions.decodeRegion(Rect(0, 0, width, height), options(max(8, sample)))?.let { small -> small.once(::isSoft) } ?: return null
        val high = max(16, (STRIP / (width / sample) * scale).toInt()).coerceAtMost(h)
        val across = w / (width / sample).toFloat()
        val down = h / (height / sample).toFloat()
        // A JPEG's own blocks: a strip starts at one, so its rows are those of the whole picture.
        val block = 16 * sample
        return made(w, h, full = !soft) { out ->
            Bitmap.createBitmap(w, high, Bitmap.Config.ARGB_8888).once { part ->
                val rows = IntArray(w * min(ROWS, high))
                val paint = Paint(Paint.FILTER_BITMAP_FLAG)
                for (top in 0 until h step high) {
                    val n = min(high, h - top)
                    // Two rows more on each side, which the scaling looks at.
                    val from = (max(0, floor(top / down).toInt() - 2) * sample) / block * block
                    val to = min(height, (ceil((top + n) / down).toInt() + 2) * sample)
                    val strip = regions.decodeRegion(Rect(0, from, width, to), options(sample)) ?: return null
                    strip.once {
                        Canvas(part).drawBitmap(strip, Matrix().apply { setTranslate(0f, (from / sample).toFloat()); postScale(across, down); postTranslate(0f, -top.toFloat()) }, paint)
                    }
                    if (soft) put(part, n, out, top, true, rows) else Canvas(out).drawBitmap(part, Rect(0, 0, w, n), Rect(0, top, w, top + n), null)
                }
            }
            true
        }?.also { stripped++ }
    }

    private fun options(sample: Int) = BitmapFactory.Options().apply {
        inSampleSize = sample
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }
}
