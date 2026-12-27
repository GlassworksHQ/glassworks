/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import java.util.WeakHashMap

/** Static flat PNGs can have walls much thinner than a display pixel. A thumbnail is for just one size.
 * Larger pictures keep the ordinary sharing and memory limits. */
internal object PlanPng {
    private const val MAX_PIXELS = 512 * 1024
    private const val MAX_SIDE = 1440
    private const val SCRATCH = 256 * 1024L
    private const val IDAT = 0x49444154
    private const val ACTL = 0x6163544C

    /** An APNG must have acTL before its first IDAT. If the header doesn't say, keep the normal decoder. */
    fun still(bytes: ByteArray, length: Int = bytes.size): Boolean {
        fun word(i: Int) = (bytes[i].toInt() shl 24) or ((bytes[i + 1].toInt() and 255) shl 16) or
            ((bytes[i + 2].toInt() and 255) shl 8) or (bytes[i + 3].toInt() and 255)
        var pos = 8
        val limit = minOf(length, PhotoTurn.HEAD_BYTES)
        while (pos <= limit - 8) {
            when (word(pos + 4)) {
                ACTL -> return false
                IDAT -> return true
            }
            val size = word(pos)
            if (size < 0 || size > limit - pos - 12) return false
            pos += size + 12
        }
        return false
    }

    private val plans = WeakHashMap<Bitmap, Boolean>()
    fun mark(bitmap: Bitmap, filtered: Boolean) = synchronized(plans) { plans[bitmap] = filtered }
    fun filtered(bitmap: Bitmap) = synchronized(plans) { plans[bitmap] }

    @Volatile private var waitUntil = 0L
    fun lowMemory() { waitUntil = SystemClock.uptimeMillis() + 10_000L }

    fun size(box: PictureBox?, w: Int, h: Int): Pair<Int, Int>? {
        if (box == null || !box.filterPng || box.small || w <= 0 || h <= 0) return null
        val target = box.drawn(w.toFloat() / h) ?: return null
        val (x, y) = target
        if (maxOf(x, y) > VitroCardContext.MAX_IMAGE_DIM || x > w / 2 || y > h / 2) return null
        return target
    }

    /** Called under ImageBody's large decode lock. No full-sized decode of a large original, even temporarily. */
    fun read(w: Int, h: Int, size: Pair<Int, Int>, decode: (BitmapFactory.Options) -> Bitmap?): Bitmap? {
        val (width, height) = size
        var sample = if (maxOf(w, h) > VitroCardContext.MAX_IMAGE_DIM) 2 else 1
        fun side(n: Int) = (n - 1) / sample + 1
        while (side(maxOf(w, h)) > MAX_SIDE || side(w).toLong() * side(h) > MAX_PIXELS) sample *= 2
        if (w / sample < width || h / sample < height) return null
        val peak = 4L * (side(w) * side(h) + width * height) + SCRATCH
        if (peak > ImageBody.largestRead || SystemClock.uptimeMillis() < waitUntil) return null
        val source = decode(BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }) ?: return null
        try {
            if (source.width < width || source.height < height || PictureColors.isSoft(source)) return null
            val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            var complete = false
            try {
                PlanFilter(source, width, height).draw(out)
                PictureColors.lookThrough(out)
                mark(out, true)
                complete = true
                return out
            } finally {
                if (!complete) out.recycle()
            }
        } finally {
            source.recycle()
        }
    }
}
