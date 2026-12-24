/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * How loud the audio a source plays is, for the audio halo's breathing: the audio thread [feed]s it the 16-bit PCM it
 * writes, and the halo [take]s the level a few times a second. The level is the RMS of everything fed since the last
 * take, on a dB scale from [FLOOR_DB] (0) to [CEIL_DB] (1). The halo smooths it over seconds; this only measures.
 *
 * Thread-safe: one thread feeds, another takes. Allocates nothing.
 */
class Loudness {
    private val lock = Any()
    private var sum = 0.0
    private var count = 0L
    @Volatile private var fed = false

    /** [samples] interleaved signed 16-bit samples from [buf]. */
    fun feed(buf: ShortArray, samples: Int) {
        var s = 0.0
        val n = samples.coerceIn(0, buf.size)
        for (i in 0 until n) { val v = buf[i].toDouble(); s += v * v }
        add(s, n)
    }

    /** 16-bit little-endian PCM from [buf]'s position to its limit; the buffer's position doesn't move. */
    fun feed(buf: ByteBuffer) {
        val b = buf.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        var s = 0.0
        var n = 0
        while (b.remaining() >= 2) { val v = b.short.toDouble(); s += v * v; n++ }
        add(s, n)
    }

    private fun add(s: Double, n: Int) {
        if (n <= 0) return
        synchronized(lock) { sum += s; count += n }
        fed = true
    }

    /** The level since the last take, 0 to 1; 0 when nothing came since (silence), null when nothing ever came. */
    fun take(): Float? {
        if (!fed) return null
        val (s, n) = synchronized(lock) { (sum to count).also { sum = 0.0; count = 0 } }
        if (n == 0L) return 0f
        return level(sqrt(s / n) / 32768.0)
    }

    companion object {
        const val FLOOR_DB = -48.0
        const val CEIL_DB = -12.0

        /** An RMS amplitude (0 to 1) on the halo's scale. */
        fun level(rms: Double): Float {
            if (rms <= 0.0) return 0f
            val db = 20 * log10(rms)
            return ((db - FLOOR_DB) / (CEIL_DB - FLOOR_DB)).coerceIn(0.0, 1.0).toFloat()
        }
    }
}
