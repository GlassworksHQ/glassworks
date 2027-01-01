/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import dev.glassworks.theme.Themes
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * The light a lamp at the bottom of the glass throws up it: a pale core, [LampLight.a] at the lamp, [LampLight.b] as it
 * climbs, with the first leaning left and the second right as in the brand's 135° light. Computed in float and dithered
 * ([Dither]): on this dark ground 8 bits have too few steps for a plain gradient, which draws rings. Pure JVM.
 */
class UplightMath(private val light: LampLight = LampLight.GLASSWORKS, private val overlay: Boolean = false) {
    /** An ellipse centred at [cx] of the width, just under the bottom edge; radii as shares of the width and the height. */
    private class Glow(val cx: Float, val rx: Float, val ry: Float, vararg val stops: Stop)

    private fun between(k: Float) = Themes.mix(light.a, light.b, k)

    private val g = light.gain.coerceIn(0f, 1f)

    /**
     * Bottom layer first. For overlay pairs whose hues are > 70° apart, keep the first color dominant and clean in
     * its main dome, and tuck the second color smaller and narrower along the right edge with no mid-mix mud.
     * Close pairs, grays, and non-overlay lights draw unchanged.
     */
    private val glows = if (overlay && isFarPair(light)) {
        listOf(
            Glow(0.45f, 0.41f, 0.90f, Stop.rgb(0f, light.a, 0.74f * g), Stop.rgb(0.26f, light.a, 0.50f * g), Stop.rgb(0.54f, light.a, 0.24f * g),
                Stop.rgb(0.78f, light.a, 0.07f * g), Stop.rgb(1f, light.a, 0f)),
            Glow(0.68f, 0.25f, 0.64f, Stop.rgb(0f, light.b, 0.56f * g), Stop.rgb(0.28f, light.b, 0.34f * g), Stop.rgb(0.56f, light.b, 0.14f * g),
                Stop.rgb(0.80f, light.b, 0.04f * g), Stop.rgb(1f, light.b, 0f)),
            Glow(0.50f, 0.26f, 0.30f, Stop.rgb(0f, light.paleA(0.92f), 0.85f * g), Stop.rgb(0.30f, light.paleA(0.65f), 0.52f * g), Stop.rgb(0.62f, light.paleA(0.35f), 0.20f * g),
                Stop.rgb(1f, light.paleA(0.35f), 0f)),
        )
    } else {
        listOf(
            Glow(0.55f, 0.45f, 0.98f, Stop.rgb(0f, between(0.65f), 0.62f * g), Stop.rgb(0.28f, between(0.75f), 0.40f * g), Stop.rgb(0.54f, between(0.87f), 0.20f * g),
                Stop.rgb(0.78f, light.b, 0.07f * g), Stop.rgb(1f, light.b, 0f)),
            Glow(0.46f, 0.43f, 0.66f, Stop.rgb(0f, light.a, 0.74f * g), Stop.rgb(0.25f, light.a, 0.50f * g), Stop.rgb(0.52f, between(0.16f), 0.25f * g),
                Stop.rgb(0.77f, between(0.30f), 0.08f * g), Stop.rgb(1f, between(0.40f), 0f)),
            Glow(0.50f, 0.26f, 0.30f, Stop.rgb(0f, light.paleA(0.92f), 0.85f * g), Stop.rgb(0.30f, light.paleA(0.65f), 0.52f * g), Stop.rgb(0.62f, light.paleA(0.35f), 0.20f * g),
                Stop.rgb(1f, light.paleA(0.35f), 0f)),
        )
    }

    /** Each glow's premultiplied color by distance, so a pixel costs a lookup. */
    private val tables: List<FloatArray> = FloatArray(4).let { c ->
        glows.map { g ->
            FloatArray((STEPS + 1) * 4).also { t ->
                for (i in 0..STEPS) {
                    FloatImage.sample(g.stops.asList(), i / STEPS.toFloat(), false, c)
                    c.copyInto(t, i * 4)
                }
            }
        }
    }

    /** The light's premultiplied color (0..1) at the centre of pixel ([x], [y]) of a [w]×[h] picture, into [out]. */
    fun colorAt(x: Int, y: Int, w: Int, h: Int, out: FloatArray) {
        out.fill(0f)
        val py = (y + 0.5f) / h - CY
        for ((n, g) in glows.withIndex()) {
            val dx = ((x + 0.5f) / w - g.cx) / g.rx
            val dy = py / g.ry
            val d = sqrt(dx * dx + dy * dy)
            if (d >= 1f) continue
            val t = tables[n]
            val at = d * STEPS
            val i = at.toInt()
            val k = at - i
            val a = t[i * 4 + 3] + (t[i * 4 + 7] - t[i * 4 + 3]) * k
            for (c in 0..2) out[c] = t[i * 4 + c] + (t[i * 4 + 4 + c] - t[i * 4 + c]) * k + out[c] * (1f - a)
            out[3] = a + out[3] * (1f - a)
        }
    }

    /**
     * How far over the foot of the light, as a share of its height, text in [ink] reads at [least] to 1 all along [from]..[to]
     * (shares of its width), on night. The light only gets brighter towards its foot.
     */
    fun readsAbove(ink: Int, least: Double, from: Float, to: Float): Float {
        val most = (Themes.luminance(ink) + 0.05) / least - 0.05
        val c = FloatArray(4)
        fun reads(up: Float) = (0..ACROSS).all { i ->
            val x = ((from + (to - from) * i / ACROSS) * FINE).toInt()
            colorAt(x, ((1f - up) * FINE).toInt(), FINE, FINE, c)
            fun channel(n: Int) = linear[(night[n] * (1f - c[3]) + 255f * c[n]).roundToInt().coerceIn(0, 255)]
            0.2126 * channel(0) + 0.7152 * channel(1) + 0.0722 * channel(2) <= most
        }
        var dark = 1f
        var bright = 0f
        repeat(10) { ((dark + bright) / 2).let { if (reads(it)) dark = it else bright = it } }
        return dark
    }

    /** Premultiplied RGBA bytes for `Bitmap.copyPixelsFromBuffer`. A pixel without light is 0, and color never exceeds alpha. */
    fun bake(w: Int, h: Int, d: Dither = Dither()): ByteArray {
        val px = ByteArray(w * h * 4)
        val c = FloatArray(4)
        for (y in 0 until h) for (x in 0 until w) {
            colorAt(x, y, w, h, c)
            if (c[3] <= 0f) continue
            val o = (y * w + x) * 4
            val a = d.quantize(c[3] * 255f)
            for (n in 0..2) px[o + n] = min(d.quantize(c[n] * 255f), a).toByte()
            px[o + 3] = a.toByte()
        }
        return px
    }

    /** In px from the slit, positive down. An optional [tail] replaces the vertical radius below it. */
    data class Layer(val cx: Float, val cy: Float, val rx: Float, val ry: Float, val strength: Float, val color: Int,
                     val tail: Float? = null)

    /** How large and how bright at the bottom of the range. At the top both are 1. */
    data class Level(val size: Float, val alpha: Float) {
        fun scale(h: Float) = size + (1f - size) * h.coerceIn(0f, 1f)
        fun opacity(h: Float) = alpha + (1f - alpha) * h.coerceIn(0f, 1f)
    }

    /**
     * A single lamp, independent of its cell. [width], [above] and [below] bound the picture at full size, in px.
     * Layers go over one another, bottom first. With a luminance [limit] they add instead, on night.
     * With a [lamp] on it the room is drawn a little weaker ([Uplight]).
     */
    data class Wash(val width: Float, val above: Float, val below: Float, val layers: List<Layer>,
                    val color: LampLight, val level: Level, val limit: Double? = null,
                    /** The lamp itself, baked and shown together with its room: one change of colors for both. */
                    val lamp: UplightThrow? = null) {
        val height get() = above + below

        /** Premultiplied RGBA in 0..255, before the common gain and noise. */
        internal fun sample(x: Float, y: Float, out: FloatArray, right: Float = x, bottom: Float = y) {
            out.fill(0f)
            for (i in layers.indices) {
                val l = layers[i]
                // For a tile, take each layer at its closest point. Their sum bounds every pixel inside.
                val dx = (l.cx.coerceIn(x, right) - l.cx) / l.rx
                val py = l.cy.coerceIn(y, bottom)
                val ry = when {
                    l.tail == null || bottom <= 0f -> l.ry
                    y > 0f -> l.tail
                    else -> maxOf(l.ry, l.tail)
                }
                val dy = (py - l.cy) / ry
                val at = sqrt(dx * dx + dy * dy) * STEPS
                if (at >= STEPS) continue
                val j = at.toInt()
                val a = (falloff[j] + (at - j) * (falloff[j + 1] - falloff[j])) * l.strength
                val keep = if (limit == null) 1f - a else 1f
                for (c in 0..2) out[c] = (l.color shr (16 - 8 * c) and 255) * a + out[c] * keep
                out[3] = 255f * a + out[3] * keep
            }
            // Fade the outer 6% back to night, beyond the visible glass even at setup's lowest level.
            val side = Soft.smoothstep((.5f - abs(0f.coerceIn(x, right)) / width) / .06f)
            if (limit != null) {
                val end = if (y <= 0f) 1f else Soft.smoothstep((below - y) / min(below, .08f * above))
                val mask = side * end
                for (c in 0..2) out[c] = mask * 250f * (1f - exp(-out[c] / 250f))
                out[3] = mask * 255f
            } else {
                val end = if (y > 0f) fall(y / below) else 1f
                val top = Soft.smoothstep((above + y) / (.08f * above))
                val mask = side * top * end
                for (c in 0..3) out[c] *= mask
            }
        }

        private fun sample(x: Int, y: Int, w: Int, h: Int, out: FloatArray) =
            sample(((x + .5f) / w - .5f) * width, (y + .5f) / h * height - above, out)

        /** A coarse grid rules out all but the brightest tiles. Only those need a pixel-by-pixel check. */
        internal fun gain(w: Int, h: Int): Float {
            // Deliberately limit the actual peak on night, not the film’s estimate from the layer strengths.
            val top = limit ?: return 1f
            val pixel = FloatArray(4)
            fun channel(c: Int, k: Float): Double {
                val v = (night[c] + pixel[c] * k).coerceAtMost(255f)
                val i = v.toInt()
                return linear[i] + (v - i) * (linear[min(i + 1, 255)] - linear[i])
            }
            fun bright(k: Float) = .2126 * channel(0, k) + .7152 * channel(1, k) + .0722 * channel(2, k) > top
            var gain = 1f
            fun check(x: Int, y: Int) {
                sample(x, y, w, h, pixel)
                if (!bright(gain)) return
                var lo = 0f
                var hi = gain
                repeat(16) {
                    val mid = (lo + hi) / 2
                    if (bright(mid)) hi = mid else lo = mid
                }
                gain = lo
            }
            check(w / 2, (above / height * h).toInt().coerceAtMost(h - 1))
            val step = 8
            for (y in 0 until h step step) for (x in 0 until w step step) {
                val right = min(w, x + step)
                val bottom = min(h, y + step)
                sample((x.toFloat() / w - .5f) * width, y.toFloat() / h * height - above, pixel,
                    (right.toFloat() / w - .5f) * width, bottom.toFloat() / h * height - above)
                if (bright(gain)) for (j in y until bottom) for (i in x until right) check(i, j)
            }
            return gain
        }

        /** Premultiplied RGBA. An [even] one has no noise ([Grain]). */
        fun bake(w: Int, h: Int, even: Boolean = false): ByteArray {
            val gain = gain(w, h)
            val pixel = FloatArray(4)
            val px = ByteArray(w * h * 4)
            for (y in 0 until h) for (x in 0 until w) {
                sample(x, y, w, h, pixel)
                if (limit == null && pixel[3] <= 0f) continue
                val o = (y * w + x) * 4
                fun grain(c: Int) = if (even) 0f else Grain.at(x, y, c)
                val a = if (limit == null) (pixel[3] + grain(3)).roundToInt().coerceIn(0, 255) else 255
                for (c in 0..2) {
                    val base = if (limit == null) 0 else night[c]
                    px[o + c] = (base + gain * pixel[c] + grain(c)).roundToInt().coerceIn(0, a).toByte()
                }
                // Don't dim the entire picture to leave room for noise. Only at the very peak can
                // rounding and noise tip a pixel over the limit, by at most two steps per channel.
                if (limit != null) for (step in 1..2) {
                    val r = px[o].toInt() and 255
                    val g = px[o + 1].toInt() and 255
                    val b = px[o + 2].toInt() and 255
                    if (.2126 * linear[r] + .7152 * linear[g] + .0722 * linear[b] <= limit) break
                    for (c in 0..2) px[o + c] = (px[o + c] - 1).toByte()
                }
                // At low levels Android can round night over night a step darker. Let the ground
                // show through at the rim, removing its share from the premultiplied picture.
                var alpha = a
                if (limit != null && pixel[3] < 255f) {
                    // Dither the ground's share by one blue step, or the fade shows in vertical bands.
                    val spread = min(pixel[3], 255f / night[2])
                    alpha = (pixel[3] + spread * grain(3)).roundToInt().coerceIn(0, 255)
                    for (c in 0..2) {
                        val ground = (night[c] * (255 - alpha) + 127) / 255
                        px[o + c] = ((px[o + c].toInt() and 255) - ground).coerceIn(0, alpha).toByte()
                    }
                }
                px[o + 3] = alpha.toByte()
            }
            return px
        }
    }

    private enum class Shape(val climb: Float, val wide: Float, val roomWide: Float, val limit: Double) {
        WIDE(1f, 1f, 1f, .165),
        SQUARE(.98f, 1.12f, 1.5f, .09),
        UPRIGHT(.80f, 1.30f, 1.5f, .083),
        PHONE(.76f, 1.42f, 1.6f, .106),
    }

    companion object {
        private val night = IntArray(3) { Themes.GLASSWORKS.dark.ground shr (16 - it * 8) and 255 }
        private val linear = DoubleArray(256) { Themes.luminance(it * 0x010101) }
        private const val CY = 1.02f
        /** [readsAbove] looks at this many places along the text, on a grid this fine. */
        private const val ACROSS = 32
        private const val FINE = 10_000
        private const val STEPS = 256

        /** The film's cubic through the ten stops, with a common slope either side of each and level at both ends. */
        private val radius = floatArrayOf(0f, .10f, .22f, .34f, .46f, .58f, .70f, .82f, .92f, 1f)
        private val strength = floatArrayOf(1f, .94f, .78f, .57f, .37f, .21f, .10f, .035f, .008f, 0f)
        internal fun fall(r: Float): Float {
            if (r >= 1f) return 0f
            fun slope(i: Int) = if (i == 0 || i == radius.lastIndex) 0f else
                (strength[i + 1] - strength[i - 1]) / (radius[i + 1] - radius[i - 1])
            var i = 0
            while (r > radius[i + 1]) i++
            val h = radius[i + 1] - radius[i]
            val t = (r - radius[i]) / h
            val s = 1f - t
            return strength[i] * s * s * (1 + 2 * t) + strength[i + 1] * t * t * (1 + 2 * s) +
                h * s * t * (s * slope(i) - t * slope(i + 1))
        }

        private val falloff = FloatArray(STEPS + 1) { fall(it.toFloat() / STEPS) }
        internal val falloffTable: FloatArray get() = falloff

        /** Keep the brightest channel where it is and pull the others towards black. */
        internal fun deepened(color: Int, power: Double): Int {
            val high = maxOf(color shr 16 and 255, color shr 8 and 255, color and 255)
            if (high == 0) return 0xff000000.toInt()
            fun channel(shift: Int) = (high * ((color shr shift and 255).toDouble() / high).pow(power)).roundToInt() shl shift
            return 0xff000000.toInt() or channel(16) or channel(8) or channel(0)
        }

        /** Pale colors need more saturation as light. Keep the hue and the brightest channel. Gray has no hue. */
        internal fun asLight(color: Int): Int? {
            val r = color shr 16 and 255
            val g = color shr 8 and 255
            val b = color and 255
            val high = maxOf(r, g, b)
            val span = high - minOf(r, g, b)
            val saturation = span.toDouble() / high.coerceAtLeast(1)
            if (saturation < .06) return null
            if (saturation >= .55) return color
            val scale = .55 * (saturation / .55).pow(.09) / saturation
            fun lift(v: Int) = (high - (high - v) * scale).roundToInt()
            return 0xff000000.toInt() or (lift(r) shl 16) or (lift(g) shl 8) or lift(b)
        }

        internal fun hue(color: Int): Float {
            val r = color shr 16 and 255
            val g = color shr 8 and 255
            val b = color and 255
            val high = maxOf(r, g, b)
            val span = (high - minOf(r, g, b)).coerceAtLeast(1).toFloat()
            return 60f * when (high) {
                r -> (g - b) / span + 6
                g -> (b - r) / span + 2
                else -> (r - g) / span + 4
            } % 360f
        }

        private fun hasHue(color: Int): Boolean {
            val r = color shr 16 and 255; val g = color shr 8 and 255; val b = color and 255
            val high = maxOf(r, g, b)
            return high > 0 && (high - minOf(r, g, b)).toFloat() / high >= 0.12f
        }

        internal fun isFarPair(light: LampLight): Boolean {
            if (!hasHue(light.a) || !hasHue(light.b)) return false
            val gap = abs(hue(light.a) - hue(light.b))
            return min(gap, 360f - gap) > 70f
        }

        /** The five layers in shares of the glass, before placing them around the lamp. */
        private fun setupLayers(home: LampLight?, middle: Int): List<Layer> {
            if (home == null) return listOf(
                Layer(0f, .07f, .40f, .44f, .36f, 0xff88ceff.toInt()),
                Layer(0f, .05f, .66f, 1.06f, .47f, 0xff2288d8.toInt()),
                Layer(.60f, .06f, .86f, 1.26f, .38f, 0xff7658ec.toInt()),
                Layer(-.86f, .06f, .72f, 1.10f, .26f, 0xff4660e2.toInt()),
                Layer(.12f, .10f, 1.50f, 1.90f, .17f, 0xff4262ce.toInt()),
            )
            val gap = abs(hue(home.a) - hue(home.b))
            val far = min(gap, 360f - gap) > 70f
            val accent = deepened(home.b, 1.5)
            return listOf(
                Layer(0f, .07f, .40f, .44f, .33f, home.paleA(.16f)),
                Layer(0f, .05f, .64f, 1.06f, .44f, deepened(home.a, 1.7)),
                Layer(if (far) .76f else .60f, .06f, if (far) .70f else .86f, 1.26f, .38f, accent),
                Layer(-.86f, .06f, .72f, 1.10f, .24f, accent),
                Layer(.08f, .10f, 1.50f, 1.90f, .14f, deepened(Themes.mix(home.a, asLight(middle) ?: home.a, .6f), 1.4)),
            )
        }

        /**
         * [width] and [height] are the glass, in px. Set [underStack] from the layout when the system
         * bars leave a square panel wider than it is tall and the lamp still stands under the stack.
         */
        fun setup(width: Float, height: Float, limit: Double? = null, home: LampLight? = null,
                  middle: Int = home?.let { Themes.mix(it.a, it.b, .5f) } ?: 0, underStack: Boolean = height >= width): Wash {
            val shape = when {
                !underStack -> Shape.WIDE
                width < height * .56f -> Shape.PHONE
                width < height * .85f -> Shape.UPRIGHT
                else -> Shape.SQUARE
            }
            val primary = home?.a?.let { asLight(it) }
            val colors = if (primary == null) null else LampLight(primary, asLight(home.b) ?: primary)
            val tails = floatArrayOf(.30f, .50f, .50f, .50f, .74f)
            val layers = setupLayers(colors, middle).mapIndexed { i, l ->
                val wide = if (i == tails.lastIndex) shape.roomWide else shape.wide
                l.copy(cx = l.cx * width * (if (underStack) .9f else 1f), cy = if (underStack) 0f else l.cy * height,
                    rx = l.rx * wide * width, ry = l.ry * shape.climb * height, tail = if (underStack) tails[i] * height else null)
            }
            return Wash(width * 2.1f, height * 1.3f, height * (if (underStack) .9f else .1f), layers, colors ?: LampLight.GLASSWORKS,
                Level(.86f, .82f), limit ?: shape.limit)
        }
    }
}
