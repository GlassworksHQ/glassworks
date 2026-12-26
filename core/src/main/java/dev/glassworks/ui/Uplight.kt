/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.ColorDrawable
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import dev.glassworks.platform.AppWindow
import dev.glassworks.theme.Themes
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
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
 * Lamps behind the glass: one per cell, side by side or [stacked], each a slit of light at its cell's foot. One that's on
 * throws its light up the glass ([UplightMath]), a little past its cell's edges. The picture of the light is baked once per
 * size, off the main thread, and drawn faded and stretched; a lamp's slit shows without waiting for it. Main thread.
 */
class Uplight(context: Context) : View(context) {
    private inner class Lamp(var on: Boolean) {
        var level = if (on) 1f else 0f
        private var target = level
        private var animator: ValueAnimator? = null

        fun turn(to: Boolean, animate: Boolean) {
            if (to == on && (animate || animator == null)) return
            on = to
            move(if (to) 1f else 0f, if (!animate) 0L else if (to) RISE_MS else FALL_MS)
        }

        fun move(end: Float, ms: Long) {
            if (target == end && (ms > 0 || animator == null)) return
            target = end
            animator?.cancel()
            animator = null
            if (ms <= 0 || !Motion.animatorsOn(context) || !isAttachedToWindow) { level = end; invalidate(); return }
            animator = ValueAnimator.ofFloat(level, end).apply {
                duration = ms
                interpolator = DecelerateInterpolator(2f)
                addUpdateListener { level = it.animatedValue as Float; invalidate() }
                start()
            }
        }

        fun stop() { animator?.cancel(); animator = null; level = target }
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
        if (wash != null) return
        val here = swing
        if (!drift.play()) return
        from = here
        spot = (spot + 1) % SPOTS.size
    }

    /** The lamps' colors. New ones are baked while the old light stays. */
    var color = LampLight.GLASSWORKS
        set(v) { if (field != v) { field = v; invalidate() } }

    /** A light as baked: its size and its colors. */
    private data class Key(val w: Int, val h: Int, val color: LampLight, val wash: UplightMath.Wash?)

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

    private var tinted: LampLight? = null

    private fun tint(color: LampLight) {
        if (tinted == color) return
        tinted = color
        haloA = halo(color.a, if (wash == null) 120 else 52)
        haloB = halo(color.b, if (wash == null) 120 else 48)
        line = LinearGradient(0f, 0f, 1f, 0f, intArrayOf(color.paleA(0.65f), Color.WHITE, color.paleB(0.6f)), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
    }

    private fun halo(color: Int, alpha: Int): RadialGradient {
        fun at(a: Int) = Color.argb(a, Color.red(color), Color.green(color), Color.blue(color))
        return RadialGradient(0f, 0f, 1f, intArrayOf(at(alpha), at((alpha * 62f / 120).roundToInt()), Color.TRANSPARENT),
            floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
    }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** [on]: a lamp each, as it is now. */
    fun lamps(on: List<Boolean>, stacked: Boolean = false) {
        if (wash != null) {
            release()
            wash = null
            color = LampLight.GLASSWORKS
        }
        lamps.forEach { it.stop() }
        lamps = on.map { Lamp(it) }
        this.stacked = stacked
        drift.stop()
        spot = 0
        invalidate()
    }

    /** Each lamp's state, for the tests. */
    internal val on: List<Boolean> get() = lamps.map { it.on }

    /** For a single [lamp], switch index 0 off and on without losing its [level]. */
    fun turn(index: Int, on: Boolean, animate: Boolean = true) {
        val lamp = lamps.getOrNull(index) ?: return
        if (wash != null && !on) {
            finishReveal()
            revealNext = 0L
            washLevel.stop()
        }
        lamp.turn(on, animate)
    }

    /**
     * One lamp on a view as large as the glass. All distances in px. A zero [slitWidth] leaves the slit to the caller.
     * [maxHeight] only limits a settings wash. Setup always covers the glass.
     * A reveal needs plain night (`Themes.GLASSWORKS.dark.ground`) as this view's background, with nothing
     * between it and the light. On any other background the picture changes immediately.
     */
    fun lamp(wash: UplightMath.Wash, x: Float, y: Float, slitWidth: Float, maxHeight: Float = wash.above, revealMs: Long = 0) {
        if (this.wash == null) {
            if (lamps.isNotEmpty()) release()
            drift.stop()
            spot = 0
            lamps = listOf(Lamp(true))
            washLevel.move(1f, 0)
            stacked = false
        }
        if (this.wash != wash) {
            finishReveal()
            baking = null
            failed = false
            this.wash = wash
            revealNext = if (lamps.single().on) revealMs else 0L
        }
        heightLimit = if (wash.limit == null) maxHeight else wash.above
        if (light == null) color = wash.color
        place(x, y, slitWidth)
        if (lamps.single().on && prepared?.wash == wash) light()
    }

    /** Move the slit and any reveal in progress without changing the picture. */
    fun place(x: Float, y: Float, slitWidth: Float) {
        lampX = x
        lampY = y
        this.slitWidth = slitWidth
        invalidate()
    }

    /** A drag sets the level directly. A step can take [durationMs] (550 in setup). */
    fun level(value: Float, durationMs: Long = 0) {
        if (wash != null) washLevel.move(value.coerceIn(0f, 1f), if (lamps.single().on) durationMs else 0L)
    }

    /** The colors for rings and rims, including while the home's colors spread across the glass. */
    val colorNow: LampLight get() = front?.let {
        LampLight(Themes.mix(it.from.a, color.a, it.progress), Themes.mix(it.from.b, color.b, it.progress))
    } ?: color

    private var wash: UplightMath.Wash? = null
    // The dimmer and the switch fade independently. Even at its lowest level the lamp is still lit.
    private val washLevel = Lamp(true)
    private var lampX = 0f
    private var lampY = 0f
    private var slitWidth = 0f
    private var heightLimit = 0f
    private var revealNext = 0L
    private var front: Front? = null

    private fun onNight(): Boolean {
        val ground = background as? ColorDrawable ?: return false
        return ground.color == Themes.GLASSWORKS.dark.ground && ground.colorFilter == null && backgroundTintList == null
    }

    /** Only the new picture goes through the soft round mask. The old one stays put until it is covered. */
    private inner class Front(val old: Bitmap, val from: LampLight, val next: Bitmap, ms: Long) {
        private val image = BitmapShader(next, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        private val colors = IntArray(9) { ((1f - Soft.smoothstep(it / 8f)) * 255).roundToInt() shl 24 }
        private val stops = FloatArray(colors.size)
        private val brush = Paint(Paint.FILTER_BITMAP_FLAG)
        private val night = Themes.GLASSWORKS.dark.ground
        private val veil = Paint().apply {
            // Keep the blend in floating point. The software canvas rounds a solid fill over night a step darker.
            shader = LinearGradient(0f, 0f, 1f, 0f, night, night, Shader.TileMode.CLAMP)
            colorFilter = ColorMatrixColorFilter(ColorMatrix())
        }
        // At the translucent rim the old picture still shows through even when the mask is full.
        // As the wave ends, fade the mix into the resting bitmap. Add only its light above night.
        private val rest = Paint(Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(ColorMatrix().apply {
                array[4] = -Color.red(night).toFloat()
                array[9] = -Color.green(night).toFloat()
                array[14] = -Color.blue(night).toFloat()
            })
            xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD)
        }
        private var settle = 0f
        var progress = 0f
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ms
            interpolator = LinearInterpolator()
            addUpdateListener {
                val t = it.animatedFraction
                progress = Soft.smoothstep(t)
                // Keep the last 5% on the filtered bitmap, at least one 30 Hz frame even on the 700 ms return.
                settle = Soft.smoothstep((t - .85f) / .10f)
                brush.alpha = (255 * Soft.smoothstep(t * 3.2f)).roundToInt()
                val radius = .34f + (1.80f - .34f) * progress
                // The soft edge stays .62 wide, even as the ellipse grows.
                for (i in stops.indices) stops[i] = (radius + .62f * (i / 8f - .5f)) / 2.2f
                val mask = RadialGradient(0f, 0f, 2.2f, colors, stops, Shader.TileMode.CLAMP)
                place.setScale(.80f * width, 1.15f * height)
                place.postTranslate(0f, .04f * height)
                mask.setLocalMatrix(place)
                brush.shader = ComposeShader(image, mask, PorterDuff.Mode.DST_IN)
                if (t >= 1f) front = null
                invalidate()
            }
        }

        fun draw(c: Canvas, alpha: Int) {
            if (progress == 0f) {
                c.drawBitmap(old, null, box, smooth)
                return
            }
            val save = c.save()
            c.clipRect(0, 0, width, height)
            smooth.alpha = 255
            val share = (alpha * settle).roundToInt()
            if (share == alpha) {
                c.drawBitmap(next, null, box, smooth)
            } else {
                c.drawBitmap(old, null, box, smooth)
                c.translate(lampX, lampY)
                box.offset(-lampX, -lampY)
                place.setScale(box.width() / old.width, box.height() / old.height)
                place.postTranslate(box.left, box.top)
                image.setLocalMatrix(place)
                c.drawRect(box, brush)
            }
            // On night, laying night back over the mix dims both pictures together without a layer.
            rest.alpha = if (share == alpha) 0 else share
            veil.alpha = 255 - alpha + rest.alpha
            if (veil.alpha > 0) c.drawRect(box, veil)
            if (rest.alpha > 0) c.drawBitmap(next, null, box, rest)
            c.restoreToCount(save)
        }
    }

    private fun finishReveal() {
        front?.animator?.cancel()
        front = null
    }

    private fun install(key: Key, bmp: Bitmap) {
        val old = light
        val before = lightIs?.wash
        light = bmp
        lightIs = key
        baking = null
        if (key.wash != null) {
            color = key.color
            if (revealNext > 0 && AppWindow.movingShaders && onNight() && before != null && before.limit != null && key.wash.limit != null &&
                old != null && old.width == bmp.width && old.height == bmp.height && isAttachedToWindow && Motion.animatorsOn(context)) {
                front = Front(old, before.color, bmp, revealNext)
                front?.animator?.start()
            }
            revealNext = 0L
        }
        invalidate()
    }

    private fun drawWash(c: Canvas, wash: UplightMath.Wash) {
        val lamp = lamps.single()
        val level = washLevel.level
        val bmp = if (lamp.on) light() else light?.takeIf { lamp.level > 0f && lightIs?.wash == wash }
        if (bmp != null) {
            val scale = wash.level.scale(level * lamp.level) * min(1f, heightLimit / wash.above)
            val half = wash.width * scale / 2
            box.set(lampX - half, lampY - wash.above * scale, lampX + half, lampY + wash.below * scale)
            smooth.alpha = (wash.level.opacity(level) * lamp.level * 255).roundToInt()
            if (front != null && !onNight()) finishReveal()
            front?.draw(c, smooth.alpha) ?: c.drawBitmap(bmp, null, box, smooth)
        }
        if (slitWidth > 0f) slit(c, slitWidth, lampX, lampY - SLIT_DP * dp / 2, lamp.level)
    }

    /** The panel woke: one more try for a light there was no memory for. */
    fun retry() {
        if (failed) {
            failed = false
            baking = null
            invalidate()
        }
        if (prepareFailed) {
            prepareFailed = false
            prepared?.let { bake(it) }
        }
    }

    /** Lets go of the picture: nothing shows it for now. */
    fun release() {
        finishReveal()
        revealNext = 0L
        lamps.forEach { it.stop() }
        washLevel.stop()
        tinted = null
        light = null
        lightIs = null
        baking = null
        prepared = null
        ready = null
        prepareFailed = false
        failed = false
    }

    // ------------------------------------------------------------------ the picture

    private fun cellWidth() = if (stacked) width.toFloat() else width / lamps.size.toFloat()
    private fun cellHeight() = if (stacked) (height - cellsTop) / lamps.size.toFloat() else height.toFloat()
    private fun lightWidth() = min(cellWidth() * SPILL, cellHeight() * (if (stacked) STACKED_WIDEST else WIDEST))
    private fun lightHeight() = if (stacked) cellHeight() * STACKED_HEIGHT else min(height * HEIGHT, lightWidth() * TALLEST)

    private var prepared: Key? = null
    private var ready: Bitmap? = null
    private var prepareFailed = false

    /** Keep one next picture off screen. If asked for while still baking, that same job finishes the change. */
    fun prepare(wash: UplightMath.Wash) {
        val key = key(wash) ?: return
        if (key == prepared || key == lightIs) return
        if (key == baking) {
            // An explicit request can retry the foreground light without waiting for the panel to wake.
            if (!failed) return
            failed = false
            baking = key
        } else {
            prepared = key
            prepareFailed = false
            ready = null
        }
        bake(key)
    }

    private fun key(wash: UplightMath.Wash?): Key? {
        val fullW = wash?.width ?: lightWidth()
        val fullH = wash?.height ?: lightHeight()
        val scale = min(1f, sqrt(MOST_PIXELS / (fullW * fullH)))
        val w = (fullW * scale).toInt()
        val h = (fullH * scale).toInt()
        if (w < 2 || h < 2) return null
        return Key(w, h, wash?.color ?: color, wash)
    }

    /** While a new picture is baking, keep the old one if it fits. */
    private fun light(): Bitmap? {
        val key = key(wash) ?: return null
        if (lightIs == key) return light
        val w = key.w
        val h = key.h
        val before = light?.takeIf { it.width == w && it.height == h }
        if (baking == key) return before
        failed = false
        if (prepared == key) {
            failed = prepareFailed
            prepareFailed = false
            baking = prepared
            prepared = null
            ready?.let { install(key, it) }
            ready = null
        } else {
            baking = key
            bake(key)
        }
        return if (lightIs == key) light else before
    }

    private fun bake(key: Key) {
        val (w, h, _, wash) = key
        bakeOn(Runnable {
            val bmp = try {
                picture(w, h, wash?.bake(w, h) ?: UplightMath(key.color).bake(w, h))
            } catch (e: OutOfMemoryError) {
                Log.w("Glassworks", "no memory for the light of ${w}x$h", e) // the slits alone, then
                null
            }
            val done = Runnable {
                if (prepared === key) {
                    ready = bmp
                    prepareFailed = bmp == null
                } else if (baking === key) {
                    if (bmp == null) failed = true else install(key, bmp)
                } else {
                    // Only this late picture was never handed to a frame or kept for the next wash.
                    bmp?.recycle()
                }
            }
            if (Looper.myLooper() == main.looper) done.run() else main.post(done)
        })
    }

    // ------------------------------------------------------------------ drawing

    override fun onDraw(c: Canvas) {
        if (lamps.isEmpty() || width == 0 || height == 0) return
        wash?.let { drawWash(c, it); return }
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
        slit(c, w, x, y, level)
    }

    private fun slit(c: Canvas, w: Float, x: Float, y: Float, level: Float) {
        val h = SLIT_DP * dp
        if (level > 0f) {
            tint(colorNow)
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
