/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The voice chimes, made here from tones: no recordings, so nothing to license beyond this file. 24 kHz, 16-bit,
 * mono, little-endian PCM, each made once ([prepare]) and kept.
 *
 * Both are an open E add9 chord (E4 B4 E5 F#5 G#5 B5) on soft mallets that swell in, hold for a moment and let go
 * into a small room, so they read as a glow rather than a beep or a notification ding:
 *
 * | Chime | What it is | Length |
 * |---|---|---|
 * | [wake] | the chord once | 1.1 s |
 * | [timer] | the chord, then a fourth higher (A add9) 0.42 s later; the timers pane repeats it | 1.8 s |
 *
 * What makes them sound made rather than generated, each learned from a version that didn't:
 * - Several notes at once over about an octave and a half; one or two plain sines sound like a beep.
 * - Overtones slightly sharp of whole multiples ([STRETCH]), as a real bar or tine has.
 * - A 60 ms swell, not a strike: struck notes read as a notification.
 * - No detune and no pitch slides: two copies a few hertz apart beat, and it wobbles.
 * - The tail is a room (decaying noise, highs dying first), not a fade or comb filters. Its lows don't outlast its
 *   mids, so the sound doesn't sink in pitch as it fades; every step goes up.
 * - Low-passed twice at [BRIGHTNESS] Hz: nothing shrill on a small speaker.
 */
object Chimes {
    const val RATE = 24_000

    /** The wake word was heard: the chord once. */
    val wake: ByteArray by lazy { makeWake() }

    /** A timer finished: the chord, then a fourth higher. A little louder than [wake]: it's an alert. */
    val timer: ByteArray by lazy { makeTimer() }

    /**
     * Makes both chimes now, on a background thread of their own. That takes a slow panel long enough to be
     * late for the sound, so the device does this at start while voice is on, and when it's turned on, and the
     * first wake word chimes on time.
     */
    fun prepare() {
        asked++
        Thread({ wake; timer }, "chimes").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
    }

    /** How often [prepare] was asked (tests). */
    @Volatile var asked = 0
        private set

    internal fun makeWake() = render(1.1, listOf(Strike(0.0, 1.0, 1.0)), peak = 0.20, fadeOut = 0.25, seed = 27)

    internal fun makeTimer() =
        render(1.8, listOf(Strike(0.0, 1.0, 0.8), Strike(0.42, 4.0 / 3, 1.0)), peak = 0.28, fadeOut = 0.30, seed = 29)

    /** E add9, open voicing: frequency (Hz) and level. */
    private val CHORD = listOf(329.6 to 0.55, 493.9 to 0.8, 659.3 to 1.0, 740.0 to 0.6, 830.6 to 0.7, 987.8 to 0.45)

    /** Overtones: multiple and level. */
    private val PARTIALS = listOf(1 to 1.0, 2 to 0.28, 3 to 0.08, 4 to 0.03)
    private const val STRETCH = 0.0004
    private const val ATTACK = 0.06
    private const val HOLD = 0.08
    private const val RELEASE = 0.06
    /** How far apart the chord's notes start, at most: a hand, not a strum. */
    private const val SPREAD = 0.008
    private const val BRIGHTNESS = 3200.0
    /** How many samples of a tone go on from one worked out exactly ([note]). */
    private const val EXACT_EVERY = 256
    /** The room's level against the dry sound, both at full scale. */
    private const val ROOM = 0.30

    /** The chord at [at] s, every note times [scale], at [gain]. */
    private class Strike(val at: Double, val scale: Double, val gain: Double)

    private fun render(seconds: Double, strikes: List<Strike>, peak: Double, fadeOut: Double, seed: Long): ByteArray {
        val rng = Random(seed)
        val n = (seconds * RATE).toInt()
        val dry = DoubleArray(n)
        val env = envelope()
        for (s in strikes) for ((f, level) in CHORD) {
            val start = ((s.at + rng.nextDouble() * SPREAD) * RATE).toInt()
            note(dry, start, f * s.scale, s.gain * level, env, rng)
        }
        lowpass(dry, BRIGHTNESS); lowpass(dry, BRIGHTNESS)
        val wet = convolve(dry, room(rng))
        val dryMax = maxAbs(dry); val wetMax = maxAbs(wet)
        val mix = DoubleArray(n) { dry[it] / dryMax + ROOM * wet[it] / wetMax }
        // A raised-cosine fade over the last [fadeOut] s, so the tail ends at silence.
        val fade = (fadeOut * RATE).toInt()
        for (i in 0 until fade) mix[n - fade + i] *= 0.5 * (1 + cos(PI * i / fade))
        val scale = peak / maxAbs(mix)
        val out = ByteArray(n * 2)
        for (i in 0 until n) {
            val v = (mix[i] * scale * 32767).toInt()
            out[2 * i] = v.toByte(); out[2 * i + 1] = (v shr 8).toByte()
        }
        return out
    }

    /**
     * A note's loudness, sample by sample: swell in, hold, let go, up to where it can't be heard. Every note has the same.
     */
    private fun envelope(): DoubleArray {
        val env = DoubleArray(RATE * 2)
        for (k in env.indices) {
            val t = k.toDouble() / RATE
            env[k] = when {
                t < ATTACK -> sin(PI / 2 * (t / ATTACK)).let { it * it }
                t < ATTACK + HOLD -> 1.0
                else -> exp(-(t - ATTACK - HOLD) / RELEASE)
            }
            if (env[k] < 1e-6 && t > ATTACK) return env.copyOf(k)
        }
        return env
    }

    /**
     * One mallet note into [into] from sample [start], as loud as [env]; higher overtones fade sooner. A fading tone turns and
     * shrinks by the same step every sample, so only each [EXACT_EVERY]th one is worked out with sin and exp, which are
     * most of the work on a slow panel. In between, multiplying goes on from there. The whole chime comes out
     * within a ten-millionth of a 16-bit step of one worked out throughout, so its bytes are the same.
     */
    private fun note(into: DoubleArray, start: Int, f: Double, gain: Double, env: DoubleArray, rng: Random) {
        val phases = DoubleArray(PARTIALS.size) { rng.nextDouble() * 2 * PI }
        val length = min(env.size, into.size - start)
        for ((p, partial) in PARTIALS.withIndex()) {
            val (m, level) = partial
            val turn = 2 * PI * (f * m * sqrt(1 + STRETCH * m * m))
            val fade = 0.25 / m.toDouble().pow(0.7)
            val shrink = exp(-1.0 / RATE / fade)
            val stepRe = shrink * cos(turn / RATE); val stepIm = shrink * sin(turn / RATE)
            var from = 0
            while (from < length) {
                val t = from.toDouble() / RATE
                val size = gain * level * exp(-t / fade)
                var re = size * cos(turn * t + phases[p]); var im = size * sin(turn * t + phases[p])
                val to = min(from + EXACT_EVERY, length)
                for (k in from until to) {
                    into[start + k] += env[k] * im
                    val next = re * stepRe - im * stepIm
                    im = re * stepIm + im * stepRe; re = next
                }
                from = to
            }
        }
    }

    /** The room: 1.2 s of noise after a 12 ms pre-delay, lows, mids and highs each dying at their own rate. */
    private fun room(rng: Random): DoubleArray {
        val n = (1.2 * RATE).toInt()
        val noise = DoubleArray(n) { rng.nextGaussian() }
        val low = noise.copyOf().also { lowpass(it, 700.0) }
        val belowHigh = noise.copyOf().also { lowpass(it, 2500.0) }
        val pre = (0.012 * RATE).toInt()
        val ir = DoubleArray(pre + n)
        for (i in 0 until n) {
            val t = i.toDouble() / RATE
            val high = noise[i] - belowHigh[i]
            val mid = noise[i] - low[i] - high
            val v = low[i] * exp(-t / 0.20) + mid * exp(-t / 0.28) + 0.5 * high * exp(-t / 0.12)
            ir[pre + i] = v * min(1.0, t / 0.02)
        }
        return ir
    }

    /** One-pole low-pass at [fc] Hz, in place. */
    private fun lowpass(x: DoubleArray, fc: Double) {
        val a = 1 - exp(-2 * PI * fc / RATE)
        var s = 0.0
        for (i in x.indices) { s += a * (x[i] - s); x[i] = s }
    }

    private fun maxAbs(x: DoubleArray): Double = x.maxOf { abs(it) }.coerceAtLeast(1e-12)

    /**
     * The first `x.size` samples of x convolved with [h], by FFT (direct would be ~10⁹ steps). Both are real, so one
     * transform takes both, h as the imaginary part, and their product comes from each frequency and its mirror.
     */
    private fun convolve(x: DoubleArray, h: DoubleArray): DoubleArray {
        var size = 1
        while (size < x.size + h.size) size = size shl 1
        val re = x.copyOf(size); val im = h.copyOf(size)
        val cos = DoubleArray(size / 2); val sin = DoubleArray(size / 2)
        fft(re, im, false, cos, sin)
        for (i in 0..size / 2) {
            val j = (size - i) and (size - 1)
            val a = re[i]; val b = im[i]; val c = re[j]; val d = im[j]
            // (Z[i]² - conj(Z[j])²) / 4i, and its conjugate at j: the result is real too.
            val r = (a * b + c * d) / 2; val q = (c * c - d * d - a * a + b * b) / 4
            re[i] = r; im[i] = q
            re[j] = r; im[j] = -q
        }
        fft(re, im, true, cos, sin)
        return DoubleArray(x.size) { re[it] / size }
    }

    /** In-place radix-2 FFT; [inverse] leaves the 1/n scaling to the caller. [cos] and [sin]: room for half as many turns as samples. */
    private fun fft(re: DoubleArray, im: DoubleArray, inverse: Boolean, cos: DoubleArray, sin: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) {
                re[i] = re[j].also { re[j] = re[i] }
                im[i] = im[j].also { im[j] = im[i] }
            }
        }
        var len = 2
        while (len <= n) {
            val ang = 2 * PI / len * if (inverse) 1 else -1
            val wr = cos(ang); val wi = sin(ang)
            val half = len / 2
            // Every group of this length turns the same way: worked out once.
            var cr = 1.0; var ci = 0.0
            for (k in 0 until half) {
                cos[k] = cr; sin[k] = ci
                val nr = cr * wr - ci * wi
                ci = cr * wi + ci * wr; cr = nr
            }
            var i = 0
            while (i < n) {
                for (k in 0 until half) {
                    val a = i + k; val b = a + half
                    val tr = re[b] * cos[k] - im[b] * sin[k]
                    val ti = re[b] * sin[k] + im[b] * cos[k]
                    re[b] = re[a] - tr; im[b] = im[a] - ti
                    re[a] += tr; im[a] += ti
                }
                i += len
            }
            len = len shl 1
        }
    }
}
