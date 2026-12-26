/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.animation.DecelerateInterpolator
import dev.glassworks.theme.Themes
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The two colors of a lamp: [a] at its foot, [b] as the light climbs. A theme's lights ([of]), Glassworks' sky and violet by
 * default. Everything between them and the pale core is mixed from the two. Pure.
 */
data class LampLight(val a: Int, val b: Int) {
    /** [a] towards white: 0 is the color itself. */
    fun paleA(k: Float) = Themes.mix(a, WHITE, k)
    fun paleB(k: Float) = Themes.mix(b, WHITE, k)

    /** [a] as small text on night. */
    val ink: Int get() = Themes.Palette(a, b, NIGHT).readable(paleA(0.35f), 4.5)

    companion object {
        private const val WHITE = 0xffffffff.toInt()
        private val NIGHT = Themes.GLASSWORKS.dark.ground
        val GLASSWORKS = LampLight(Themes.GLASSWORKS.dark.a, Themes.GLASSWORKS.dark.b)

        /**
         * A picked theme's lights. The panel's own screens are always night, so a light variant gives its dark one's, and a
         * color too dark to glow there (Home Assistant's or a custom one) is lifted until it does.
         */
        fun of(theme: Themes.Theme): LampLight {
            val night = Themes.Palette(theme.dark.a, theme.dark.b, NIGHT)
            return LampLight(night.readable(night.a), night.readable(night.b))
        }
    }
}

/**
 * The light a lamp at the bottom of the glass throws up it: a pale core, [LampLight.a] at the lamp, [LampLight.b] as it
 * climbs, with the first leaning left and the second right as in the brand's 135° light. Computed in float and dithered,
 * like the backdrop ([dev.glassworks.setup.BackdropMath]): on this dark ground a plain gradient draws rings. Pure JVM.
 */
class UplightMath(private val light: LampLight = LampLight.GLASSWORKS) {
    /** An ellipse centred at [cx] of the width, just under the bottom edge; radii as shares of the width and the height. */
    private class Glow(val cx: Float, val rx: Float, val ry: Float, vararg val stops: Stop)

    private fun between(k: Float) = Themes.mix(light.a, light.b, k)

    /** Bottom layer first. */
    private val glows = listOf(
        Glow(0.55f, 0.45f, 0.98f, Stop.rgb(0f, between(0.65f), 0.62f), Stop.rgb(0.28f, between(0.75f), 0.40f), Stop.rgb(0.54f, between(0.87f), 0.20f),
            Stop.rgb(0.78f, light.b, 0.07f), Stop.rgb(1f, light.b, 0f)),
        Glow(0.46f, 0.43f, 0.66f, Stop.rgb(0f, light.a, 0.74f), Stop.rgb(0.25f, light.a, 0.50f), Stop.rgb(0.52f, between(0.16f), 0.25f),
            Stop.rgb(0.77f, between(0.30f), 0.08f), Stop.rgb(1f, between(0.40f), 0f)),
        Glow(0.50f, 0.26f, 0.30f, Stop.rgb(0f, light.paleA(0.92f), 0.85f), Stop.rgb(0.30f, light.paleA(0.65f), 0.52f), Stop.rgb(0.62f, light.paleA(0.35f), 0.20f),
            Stop.rgb(1f, light.paleA(0.35f), 0f)),
    )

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

    private companion object {
        const val CY = 1.02f
        const val STEPS = 256
    }
}

/**
 * Lamps behind the glass: one per cell, side by side or [stacked], each a slit of light at its cell's foot. One that's on
 * throws its light up the glass ([UplightMath]), a little past its cell's edges. The picture of the light is baked once per
 * size, off the main thread, and drawn faded and stretched; a lamp's slit shows without waiting for it. Main thread.
 */
class Uplight(context: Context) : View(context) {
    private inner class Lamp(var on: Boolean) {
        var level = if (on) 1f else 0f
        private var animator: ValueAnimator? = null

        fun turn(to: Boolean, animate: Boolean) {
            if (to == on && (animate || animator == null)) return
            on = to
            animator?.cancel()
            animator = null
            val end = if (to) 1f else 0f
            if (!animate || !Motion.animatorsOn(context) || !isAttachedToWindow) { level = end; invalidate(); return }
            animator = ValueAnimator.ofFloat(level, end).apply {
                duration = if (to) RISE_MS else FALL_MS
                interpolator = DecelerateInterpolator(2f)
                addUpdateListener { level = it.animatedValue as Float; invalidate() }
                start()
            }
        }

        fun stop() { animator?.cancel(); animator = null; level = if (on) 1f else 0f }
    }

    private var lamps: List<Lamp> = emptyList()
    private var stacked = false

    /** Where the cells begin: the lines between them, and the first of the stacked ones, stay under it. */
    var cellsTop = 0
        set(v) { if (field != v) { field = v; invalidate() } }

    private val drift = SlowBeat(this, GLIDE_MS, GLIDE_STEP_MS)

    /** The light may [glide]. */
    var drifting by drift::on

    /** Where the light rests ([SPOTS]), and where the glide under way began. */
    private var spot = 0
    private var from = 0f
    private val swing: Float get() = SPOTS[spot].let { to -> drift.at?.let { from + (to - from) * eased(it) } ?: to }

    /** The light glides a few pixels to its next spot and rests there (the brand's "alive"); what stands still can burn in. */
    fun glide() {
        val here = swing
        if (!drift.play()) return
        from = here
        spot = (spot + 1) % SPOTS.size
    }

    /** The lamps' colors. New ones are baked while the old light stays. */
    var color = LampLight.GLASSWORKS
        set(v) { if (field != v) { field = v; tint(); invalidate() } }

    /** A light as baked: its size and its colors. */
    private data class Key(val w: Int, val h: Int, val color: LampLight)

    private var light: Bitmap? = null
    private var lightIs: Key? = null
    private var baking: Key? = null
    /** There was no memory for the light being baked: the slits alone, until [retry]. */
    private var failed = false

    private val dp = resources.displayMetrics.density
    private val smooth = Paint(Paint.FILTER_BITMAP_FLAG)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val lit = Paint(Paint.ANTI_ALIAS_FLAG)
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG)
    private val box = RectF()
    private val place = Matrix()
    private lateinit var haloA: RadialGradient
    private lateinit var haloB: RadialGradient
    private lateinit var line: LinearGradient

    private fun tint() {
        haloA = halo(color.a)
        haloB = halo(color.b)
        line = LinearGradient(0f, 0f, 1f, 0f, intArrayOf(color.paleA(0.65f), Color.WHITE, color.paleB(0.6f)), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
    }

    private fun halo(color: Int) = RadialGradient(0f, 0f, 1f,
        intArrayOf(Color.argb(120, Color.red(color), Color.green(color), Color.blue(color)), Color.argb(62, Color.red(color), Color.green(color), Color.blue(color)), Color.TRANSPARENT),
        floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        tint()
    }

    /** [on]: a lamp each, as it is now. */
    fun lamps(on: List<Boolean>, stacked: Boolean = false) {
        lamps.forEach { it.stop() }
        lamps = on.map { Lamp(it) }
        this.stacked = stacked
        drift.stop()
        spot = 0
        invalidate()
    }

    /** Each lamp's state, for the tests. */
    internal val on: List<Boolean> get() = lamps.map { it.on }

    fun turn(index: Int, on: Boolean, animate: Boolean = true) { lamps.getOrNull(index)?.turn(on, animate) }

    /** The panel woke: one more try for a light there was no memory for. */
    fun retry() {
        if (!failed) return
        failed = false
        baking = null
        invalidate()
    }

    /** Lets go of the picture: nothing shows it for now. */
    fun release() {
        lamps.forEach { it.stop() }
        light = null
        lightIs = null
        baking = null
        failed = false
    }

    // ------------------------------------------------------------------ the picture

    private fun cellWidth() = if (stacked) width.toFloat() else width / lamps.size.toFloat()
    private fun cellHeight() = if (stacked) (height - cellsTop) / lamps.size.toFloat() else height.toFloat()
    private fun lightWidth() = min(cellWidth() * SPILL, cellHeight() * (if (stacked) STACKED_WIDEST else WIDEST))
    private fun lightHeight() = if (stacked) cellHeight() * STACKED_HEIGHT else min(height * HEIGHT, lightWidth() * TALLEST)

    /** The light for the cells' size and the color now. While that is baked, the one before if it fits, or null. */
    private fun light(): Bitmap? {
        val fullW = lightWidth()
        val fullH = lightHeight()
        val scale = min(1f, sqrt(MOST_PIXELS / (fullW * fullH)))
        val w = (fullW * scale).toInt()
        val h = (fullH * scale).toInt()
        if (w < 2 || h < 2) return null
        val key = Key(w, h, color)
        if (lightIs == key) return light
        val before = light?.takeIf { it.width == w && it.height == h }
        if (baking == key) return before
        baking = key
        failed = false
        bakeOn(Runnable {
            val bmp = try {
                picture(w, h, UplightMath(key.color).bake(w, h))
            } catch (e: OutOfMemoryError) {
                Log.w("Glassworks", "no memory for the light of ${w}x$h", e) // the slits alone, then
                null
            }
            val done = Runnable {
                if (baking != key) return@Runnable
                if (bmp == null) { failed = true; return@Runnable }
                light = bmp; lightIs = key; baking = null
                invalidate()
            }
            if (Looper.myLooper() == main.looper) done.run() else main.post(done)
        })
        return if (lightIs == key) light else before // the first: baked in place
    }

    // ------------------------------------------------------------------ drawing

    override fun onDraw(c: Canvas) {
        if (lamps.isEmpty() || width == 0 || height == 0) return
        val bmp = if (lamps.any { it.level > 0f }) light() else light
        val swing = swing
        if (bmp != null) lamps.forEachIndexed { i, l -> if (l.level > 0f) light(c, i, l.level, bmp, swing) }
        if (!stacked) lines(c)
        lamps.forEachIndexed { i, l -> slit(c, i, l.level) }
    }

    private fun centre(i: Int) = if (stacked) width / 2f else cellWidth() * (i + 0.5f)
    private fun foot(i: Int) = if (stacked) cellsTop + cellHeight() * (i + 1) else height.toFloat()

    private fun light(c: Canvas, i: Int, level: Float, bmp: Bitmap, swing: Float) {
        val w = lightWidth()
        val h = lightHeight() * (0.5f + 0.5f * level) * (1f - 0.02f * abs(swing)) // never taller than in the middle: text lies over it
        val x = centre(i) + w * DRIFT * swing
        box.set(x - w / 2, foot(i) - h, x + w / 2, foot(i))
        smooth.alpha = (min(1f, level * 1.2f) * 255).toInt()
        c.drawBitmap(bmp, null, box, smooth)
    }

    private var hairline: LinearGradient? = null
    private var hairlineIs = 0 to 0

    /** Hairlines between the cells, fading out at both ends. */
    private fun lines(c: Canvas) {
        if (lamps.size < 2) return
        val top = cellsTop.toFloat()
        val span = cellsTop to height
        if (hairlineIs != span) { hairline = null; hairlineIs = span }
        paint.shader = hairline ?: LinearGradient(0f, top, 0f, height.toFloat(), intArrayOf(Color.TRANSPARENT, Glass.BD, Color.TRANSPARENT), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP).also { hairline = it }
        for (i in 1 until lamps.size) c.drawRect(cellWidth() * i, top, cellWidth() * i + dp.coerceAtLeast(1f), height.toFloat(), paint)
        paint.shader = null
    }

    private fun slit(c: Canvas, i: Int, level: Float) {
        val w = min(cellWidth() * SLIT, SLIT_MOST_DP * dp)
        val h = SLIT_DP * dp
        val x = centre(i)
        val y = foot(i) - (if (stacked) STACKED_FOOT_DP else FOOT_DP) * dp - h
        if (level > 0f) {
            glow(c, haloA, x - w * 0.14f, y + h / 2, w * 0.56f, level)
            glow(c, haloB, x + w * 0.14f, y + h / 2, w * 0.56f, level)
        }
        box.set(x - w / 2, y, x + w / 2, y + h)
        paint.color = TRACK
        c.drawRoundRect(box, h / 2, h / 2, paint)
        if (level <= 0f) return
        place.setScale(w, 1f)
        place.postTranslate(box.left, 0f)
        line.setLocalMatrix(place)
        lit.shader = line
        lit.alpha = (level * 255).toInt()
        c.drawRoundRect(box, h / 2, h / 2, lit)
    }

    private fun glow(c: Canvas, shader: RadialGradient, x: Float, y: Float, rx: Float, level: Float) {
        val ry = HALO_DP * dp
        place.setScale(rx, ry)
        place.postTranslate(x, y)
        shader.setLocalMatrix(place)
        halo.shader = shader
        halo.alpha = (level * 255).toInt()
        c.drawRect(x - rx, y - ry, x + rx, y + ry, halo)
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); drift.sync() }

    override fun onWindowVisibilityChanged(visibility: Int) { super.onWindowVisibilityChanged(visibility); drift.sync() }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        drift.stop()
        release()
    }

    companion object {
        /** Where the light is baked. The mock-ups bake it in place. */
        var bakeOn: (Runnable) -> Unit = { Thread(it, "glassworks-uplight").apply { isDaemon = true }.start() }

        /** The baked bytes as a bitmap. Android keeps them as red, green, blue, alpha; the mock-ups' renderer may not. */
        var picture: (Int, Int, ByteArray) -> Bitmap = { w, h, rgba ->
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(ByteBuffer.wrap(rgba)) }
        }

        private val main = Handler(Looper.getMainLooper())
        private const val RISE_MS = 950L
        private const val FALL_MS = 500L
        /** Fifteen steps a second: a step moves the light by about two pixels at most, and nothing in it has an edge (UplightViewTest). */
        internal const val GLIDE_MS = 2_000L
        internal const val GLIDE_STEP_MS = 66L
        /** How far the light glides either way, as a share of its width. */
        internal const val DRIFT = 0.016f
        /** The light's resting places, as shares of [DRIFT], one after the other. */
        internal val SPOTS = floatArrayOf(0f, 0.8f, -0.4f, 1f, -0.8f, 0.5f, -1f)
        internal fun eased(k: Float) = k * k * (3 - 2 * k)

        /** The light's size: past its cell's sides, and as shares of the screen's height. */
        private const val SPILL = 1.375f
        private const val WIDEST = 1.83f
        private const val TALLEST = 1.25f
        private const val HEIGHT = 0.85f
        private const val STACKED_WIDEST = 2.4f
        private const val STACKED_HEIGHT = 0.96f
        /** A larger light is baked at this size and stretched: it has no detail to lose. */
        private const val MOST_PIXELS = 420_000f

        private const val SLIT = 0.62f
        private const val SLIT_MOST_DP = 280f
        private const val SLIT_DP = 3.3f
        private const val FOOT_DP = 17f
        private const val STACKED_FOOT_DP = 12f
        private const val HALO_DP = 22f
        private val TRACK = Color.argb(43, 255, 255, 255)
    }
}
