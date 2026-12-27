/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.util.Log
import java.io.ByteArrayOutputStream
import kotlin.math.sqrt

/** A short-lived picture for the restart activity. Keep the S1 at native resolution and
 * leave most of the process's shared Binder buffer free for the rest of the launch. */
internal object OpeningPlate {
    private const val MAX_PIXELS = 1_048_576 // 4 MiB in ARGB_8888
    private const val MAX_BYTES = 192 * 1024
    private val qualities = intArrayOf(94, 82, 65, 45)

    fun encode(width: Int, height: Int, draw: (Canvas) -> Unit): ByteArray? {
        val start = SystemClock.elapsedRealtime()
        var scale = minOf(1.0, sqrt(MAX_PIXELS.toDouble() / width / height))
        while (true) {
            val w = (width * scale).toInt().coerceAtLeast(1)
            val h = (height * scale).toInt().coerceAtLeast(1)
            try {
                val still = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                try {
                    draw(Canvas(still).apply { scale(w.toFloat() / width, h.toFloat() / height) })
                    val bytes = ByteArrayOutputStream(MAX_BYTES)
                    for (quality in qualities) {
                        bytes.reset()
                        if (!still.compress(Bitmap.CompressFormat.JPEG, quality, bytes)) break
                        if (bytes.size() <= MAX_BYTES) {
                            val result = bytes.toByteArray()
                            Log.i("Glassworks.Open", "${w}x$h ${result.size} $quality ${SystemClock.elapsedRealtime() - start}ms")
                            return result
                        }
                    }
                } finally {
                    still.recycle()
                }
            } catch (_: OutOfMemoryError) {
                // A smaller draw may still fit.
            }
            if (w == 1 && h == 1) return null
            scale *= 0.7
        }
    }
}
