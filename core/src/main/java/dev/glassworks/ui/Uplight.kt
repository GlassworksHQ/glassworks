/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.animation.ValueAnimator
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import dev.glassworks.platform.AppWindow
import dev.glassworks.theme.Themes
import java.lang.ref.WeakReference
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * The two colors of a lamp: [a] at its foot, [b] as the light climbs. A theme's lights ([of]), Glassworks' sky and violet by
 * default. Everything between them and the pale core is mixed from the two. Pure.
 */
data class LampLight(val a: Int, val b: Int, val gain: Float = 1f) {
    /** [a] towards white: 0 is the color itself. */
    fun paleA(k: Float) = Themes.mix(a, WHITE, k)
    fun paleB(k: Float) = Themes.mix(b, WHITE, k)

    /** [a] as small text on night. */
    val ink: Int get() = Themes.Palette(a, b, NIGHT).readable(paleA(0.35f), 4.5)

    companion object {
        private const val WHITE = 0xffffffff.toInt()
        private val NIGHT = Themes.GLASSWORKS.dark.ground
        val GLASSWORKS = LampLight(Themes.GLASSWORKS.dark.a, Themes.GLASSWORKS.dark.b)
        /** Soft neutral white light for overlays on white or gray homes, and before the home has sent its colors. */
        val NEUTRAL = LampLight(0xffd8dce4.toInt(), 0xff949aa6.toInt(), gain = 0.72f)

        /**
         * A picked theme's lights. The panel's own screens are always night, so a light variant gives its dark one's, and a
         * color too dark to glow there (Home Assistant's or a custom one) is lifted until it does.
         */
        fun of(theme: Themes.Theme): LampLight = of(theme.dark.a, theme.dark.b)

        /** Two colors as lights that glow at night. */
        fun of(a: Int, b: Int): LampLight {
            val night = Themes.Palette(a, b, NIGHT)
            return LampLight(night.readable(night.a), night.readable(night.b))
        }

        /** Whether [c] has enough chroma to carry a hue (grays have none). */
        private fun hasHue(c: Int): Boolean {
            val r = (c shr 16) and 0xff; val g = (c shr 8) and 0xff; val b = c and 0xff
            val high = maxOf(r, g, b)
            return high > 0 && (high - minOf(r, g, b)).toFloat() / high >= 0.12f
        }

        /**
         * Keeps two overlay lights from mixing into mud when their hues are more than 70° apart (like Home Assistant's
         * default blue and orange): derives the second light from [a], and ensures it reaches 3:1 against [ground] on
         * light grounds. Close hues, equal hues, and grays stay as they are, and so does [b] next to an [a] too dark to
         * glow: the light is all [b]'s then, with nothing to mix into mud.
         */
        internal fun harmonizeSecond(a: Int, b: Int, ground: Int): Int {
            if (!hasHue(a) || !hasHue(b)) return b
            if (!SetupLight.glows(a) && SetupLight.glows(b)) return b
            val gap = abs(UplightMath.hue(a) - UplightMath.hue(b)).let { min(it, 360f - it) }
            if (gap <= 70f) return b
            val derived = UplightMath.deepened(Themes.mix(a, SetupLight.middle(a, b), 0.45f), 1.45)
            return if (Themes.Palette(a, derived, ground).darkGround) derived else OverlayLook.readableOn(derived, ground, 3.0)
        }

        /** Harmonizes Home Assistant's overlay palette once so every overlay and the Appearance lamp share the same two lights. */
        fun harmonizeOverlay(palette: Themes.Palette): Themes.Palette {
            val b = harmonizeSecond(palette.a, palette.b, palette.ground)
            return if (b == palette.b) palette else Themes.Palette(palette.a, b, palette.ground)
        }

        /**
         * An overlay's lamp for [palette]: uses the home's colors when either can glow ([SetupLight.fromColors]),
         * shares [harmonizeSecond] to guard against opposite-hue mud (blue + orange), and turns white or gray homes
         * into [NEUTRAL] instead of sky and violet. Setup itself keeps [SetupLight.of].
         */
        fun forOverlay(palette: Themes.Palette): LampLight {
            val sl = SetupLight.fromColors(palette.a, palette.b) ?: return NEUTRAL
            fun lit(c: Int): Int {
                val glows = UplightMath.asLight(c) ?: return c
                return if (glows == c) c else Themes.mix(glows, c, 0.55f)
            }
            val first = OverlayLook.readableOn(lit(sl.a), palette.ground, 3.0)
            val secondRaw = OverlayLook.readableOn(lit(sl.b), palette.ground, 3.0)
            return LampLight(first, harmonizeSecond(first, secondRaw, palette.ground))
        }
    }
}

/**
 * Lamps behind the glass: one per cell, side by side or [stacked], each a slit of light at its cell's foot. One that's on
 * throws its light up the glass ([UplightMath]), a little past its cell's edges. The picture of the light is baked once per
 * size, off the main thread, and drawn faded and stretched; a lamp's slit shows without waiting for it, and a [sketch] of the
 * light comes ahead of it. Main thread.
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
            if (ms <= 0 || !awake || !Motion.animatorsOn(context) || !isAttachedToWindow) { level = end; invalidate(); return }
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

    /** Text that lies on the light: from [left] to [right] and down to [bottom] in this view, in [ink]. */
    data class Over(val left: Float, val right: Float, val bottom: Float, val ink: Int)

    /**
     * What a single one of the [lamps] has to leave readable: its light reaches only as far up as [OVER_CONTRAST] allows
     * there, so a pale theme's stays lower than a deep one's. Null: all the way up.
     */
    var over: Over? = null
        set(v) { if (field != v) { field = v; invalidate() } }

    private var reach = 1f
    private var reachOver: Over? = null
    private var reachColor: LampLight? = null
    private var reachW = 0f
    private var reachH = 0f
    private var reachFy = 0f
    private var reachStage = false

    /** The share of its height the light in [color] keeps, for [over]. The picture is only drawn lower, not baked again. */
    private fun reach(color: LampLight): Float {
        val text = over
        if (text == null || (!stageMode && (lamps.size != 1 || stacked))) return 1f
        val w = if (stageMode) stageWidth() else lightWidth()
        val h = if (stageMode) stageHeight() else lightHeight()
        val fy = if (stageMode) stageFullHeight().toFloat() else foot(0)
        if (reachOver != text || reachColor != color || reachW != w || reachH != h || reachFy != fy || reachStage != stageMode) {
            reachOver = text
            reachColor = color
            reachW = w
            reachH = h
            reachFy = fy
            reachStage = stageMode
            val cx = if (stageMode) stageFullWidth() / 2f else centre(0)
            fun share(x: Float) = (x - cx) / w + 0.5f
            val dark = UplightMath(color).readsAbove(text.ink, OVER_CONTRAST, share(text.left) - DRIFT, share(text.right) + DRIFT)
            reach = ((fy - text.bottom) / (h * dark)).coerceIn(LEAST_REACH, 1f)
        }
        return reach
    }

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
    internal data class Key(val w: Int, val h: Int, val color: LampLight, val wash: UplightMath.Wash?)

    /** The room, and what the lamp throws on it: baked together, so they change together. */
    internal class Baked(val key: Key, val room: Bitmap, val cast: Bitmap?) {
        val bytes: Int get() = room.allocationByteCount + (cast?.allocationByteCount ?: 0)
        fun fits(other: Key) = key.w == other.w && key.h == other.h
        fun recycle() { room.recycle(); cast?.recycle() }
    }

    /** Where the lights this one bakes are kept, for when it's back. Null: nowhere. */
    var store: UplightStore? = null

    private var light: Baked? = null
    /** The light being baked in very few pixels, which takes a slow panel no time: shown until the whole one is there. */
    private var sketch: Baked? = null
    private var baking: Key? = null
    /** There was no memory for the light being baked: the slits alone, until [retry]. */
    private var failed = false

    private val dp = resources.displayMetrics.density
    private val smooth = Paint(Paint.FILTER_BITMAP_FLAG)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val lit = Paint(Paint.ANTI_ALIAS_FLAG)
    private val addLit = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD) }
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG)
    private val addHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD) }
    private val box = RectF()
    private val place = Matrix()
    private var slitLook: SlitLook? = null
    private var barLook: BarLook? = null
    private val blackBar by lazy { BlackBar() }
    private val blackSlit by lazy { BlackSlit() }
    private var warming = false
    private var warmDue = false
    private var warm: Warm? = null
    private val warmNext = Runnable {
        if (!warming || front != null || !awake || !isAttachedToWindow || !AppWindow.movingShaders ||
            !Motion.animatorsOn(context) || warmedPrograms >= WARM_STEPS) {
            stopWarm()
            return@Runnable
        }
        warmDue = true
        invalidate()
    }

    /** True when this view or any ancestor is faded: fast opaque-night compositing and ADD line blending would leak through. */
    private fun translucent(): Boolean {
        if (alpha < 1f) return true
        var p = parent
        while (p is View) {
            if (p.alpha < 1f) return true
            p = p.parent
        }
        return false
    }

    override fun setAlpha(alpha: Float) {
        val was = this.alpha < 1f
        super.setAlpha(alpha)
        if (front != null && was != (this.alpha < 1f)) invalidate()
    }

    private class SlitLook(val light: LampLight, val forWash: Boolean) {
        val haloA = halo(light.a, ((if (forWash) 52 else 120) * light.gain).roundToInt())
        val haloB = halo(light.b, ((if (forWash) 48 else 120) * light.gain).roundToInt())
        val line = LinearGradient(0f, 0f, 1f, 0f, intArrayOf(light.paleA(0.65f), Color.WHITE, light.paleB(0.6f)), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
    }

    private class BarLook(val light: LampLight) {
        val hazeA: RadialGradient
        val hazeB: RadialGradient
        val line: LinearGradient

        init {
            fun clear(color: Int, k: Float) = (color and 0xffffff) or ((k * 255).roundToInt() shl 24)
            fun haze(color: Int, k: Float) = RadialGradient(0f, 0f, 1f, intArrayOf(clear(color, .44f * k), clear(color, .21f * k), clear(color, 0f)), floatArrayOf(0f, .45f, 1f), Shader.TileMode.CLAMP)
            hazeA = haze(light.a, 1f)
            hazeB = haze(light.b, .9f)
            val e = light.paleA(.70f)
            val g = light.paleB(.66f)
            line = LinearGradient(0f, 0f, 1f, 0f, intArrayOf(clear(e, 0f), clear(e, .7f), e, 0xfffafcff.toInt(), g, clear(g, .7f), clear(g, 0f)), floatArrayOf(0f, .07f, .16f, .45f, .84f, .93f, 1f), Shader.TileMode.CLAMP)
        }
    }

    /** Black equivalents of [BarLook] with the exact same alpha profile, for filter-free SRC_OVER + ADD crossfades. */
    private class BlackBar {
        private fun black(k: Float) = (k * 255).roundToInt() shl 24
        private fun haze(k: Float) = RadialGradient(0f, 0f, 1f, intArrayOf(black(.44f * k), black(.21f * k), 0), floatArrayOf(0f, .45f, 1f), Shader.TileMode.CLAMP)
        val hazeA = haze(1f)
        val hazeB = haze(.9f)
        val line = LinearGradient(0f, 0f, 1f, 0f, intArrayOf(0, black(.7f), Color.BLACK, Color.BLACK, Color.BLACK, black(.7f), 0), floatArrayOf(0f, .07f, .16f, .45f, .84f, .93f, 1f), Shader.TileMode.CLAMP)
    }

    /** Black equivalents of wash [SlitLook] with the same multi-stop gradient kinds, for filter-free crossfades. */
    private class BlackSlit {
        val haloA = halo(Color.BLACK, 52)
        val haloB = halo(Color.BLACK, 48)
        val line = LinearGradient(0f, 0f, 1f, 0f, intArrayOf(Color.BLACK, Color.BLACK, Color.BLACK), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
    }

    /**
     * Four transparent DST_OVER paints matching the four HWUI program keys a color spread needs beyond rest:
     * 0: masked room with night tint (Compose DST_IN + SRC_ATOP filter + modulate)
     * 1: masked cast (Compose DST_IN + modulate)
     * 2: modulated haze/halo (multi-stop Radial + modulate)
     * 3: modulated AA line (multi-stop Linear + vertex alpha + modulate)
     * Alpha = 1 passes HWUI's SkPaint::nothingToDraw() and sets modulate = true; DST_OVER multiplies any Android 8
     * gradient dither by (1 - dst.a) = 0 on opaque night, and transparent pixels change nothing on blank canvases too.
     */
    private class Warm(night: Int) {
        private val clear = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        private val compose = ComposeShader(
            BitmapShader(clear, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP),
            RadialGradient(0f, 0f, 1f, MASK_COLORS, MASK_STOPS, Shader.TileMode.CLAMP),
            PorterDuff.Mode.DST_IN,
        )
        private val behind = PorterDuffXfermode(PorterDuff.Mode.DST_OVER)
        val roomTint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
            shader = compose
            colorFilter = PorterDuffColorFilter((night and 0xffffff) or (128 shl 24), PorterDuff.Mode.SRC_ATOP)
            alpha = 1
            xfermode = behind
        }
        val mask = Paint(Paint.FILTER_BITMAP_FLAG).apply {
            shader = compose
            alpha = 1
            xfermode = behind
        }
        val haze = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            // Distinct 32-bit stops with alpha = 0 so Skia never collapses the gradient into a solid color shader.
            shader = RadialGradient(0f, 0f, 1f, intArrayOf(0x00000000, 0x00010101, 0x00020202), floatArrayOf(0f, .5f, 1f), Shader.TileMode.CLAMP)
            alpha = 1
            xfermode = behind
        }
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, 0f, 1f, 0f, intArrayOf(0x00000000, 0x00010101, 0x00020202), floatArrayOf(0f, .5f, 1f), Shader.TileMode.CLAMP)
            alpha = 1
            xfermode = behind
        }
    }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** [on]: a lamp each, as it is now. */
    fun lamps(on: List<Boolean>, stacked: Boolean = false) {
        if (wash != null || stageMode) {
            release()
            wash = null
            stageMode = false
            stageLightMode = false
            stageFullW = 0
            stageFullH = 0
            color = LampLight.GLASSWORKS
        }
        lamps.forEach { it.stop() }
        lamps = on.map { Lamp(it) }
        this.stacked = stacked
        drift.stop()
        spot = 0
        invalidate()
    }

    /**
     * Full-screen overlay stage mode ([OverlayStage]): one lamp centered on the bottom edge. On dark homes it reuses
     * the baked dithered [UplightMath] bitmap and slit; on light homes ([lightMode] true) it bakes nothing and draws
     * only a crisp 2 px accent line in [dayA]..[dayB] over [trackColor].
     */
    fun stage(
        color: LampLight,
        lightMode: Boolean = false,
        dayA: Int = color.a,
        dayB: Int = color.b,
        trackColor: Int = TRACK,
    ) {
        val wasStage = stageMode
        if (!wasStage && (wash != null || lamps.isNotEmpty())) release()
        wash = null
        drift.stop()
        spot = 0
        stacked = false
        stageMode = true
        if (lamps.size != 1) lamps = listOf(Lamp(true))
        if (lightMode && (light != null || sketch != null || baking != null)) release()
        val changed = !wasStage || this.color != color || stageLightMode != lightMode ||
            stageDayA != dayA || stageDayB != dayB || stageTrack != trackColor
        this.color = color
        stageLightMode = lightMode
        stageDayA = dayA
        stageDayB = dayB
        stageTrack = trackColor
        if (changed) invalidate()
    }

    /**
     * Updates the stage lamp's height, glow opacity, slit opacity, lit fraction, and bar opacity without allocations.
     * Invalidates only when a value actually changes.
     */
    fun stageState(
        scaleY: Float,
        glowAlpha: Float,
        slitAlpha: Float = 1f,
        slitFrac: Float = 1f,
        barAlpha: Float = 1f,
    ) {
        val sy = scaleY.coerceIn(0f, 1.25f)
        val ga = glowAlpha.coerceIn(0f, 1f)
        val sa = slitAlpha.coerceIn(0f, 1f)
        val sf = slitFrac.coerceIn(0f, 1f)
        val ba = barAlpha.coerceIn(0f, 1f)
        if (abs(sy - stageScaleY) < 1e-4f && abs(ga - stageGlowAlpha) < 1e-4f &&
            abs(sa - stageSlitAlpha) < 1e-4f && abs(sf - stageSlitFrac) < 1e-4f &&
            abs(ba - stageBarAlpha) < 1e-4f) return
        stageScaleY = sy
        stageGlowAlpha = ga
        stageSlitAlpha = sa
        stageSlitFrac = sf
        stageBarAlpha = ba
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
     */
    fun lamp(wash: UplightMath.Wash, x: Float, y: Float, slitWidth: Float, maxHeight: Float = wash.above, revealMs: Long = 0, line: Float = y) {
        if (stageMode) {
            release()
            stageMode = false
            stageLightMode = false
            stageFullW = 0
            stageFullH = 0
        }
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
            if (wash.lamp != null && prepared?.wash != wash) {
                prepared = null
                preparedSketch = null
                ready = null
                prepareFailed = false
            }
            baking = null
            failed = false
            this.wash = wash
            revealNext = if (lamps.single().on) revealMs else 0L
        }
        heightLimit = if (wash.limit == null) maxHeight else wash.above
        if (light == null) color = wash.color
        place(x, y, slitWidth, line)
        if (lamps.single().on && prepared?.wash == wash) light()
    }

    /** Move the slit and any reveal in progress without changing the picture. [line]: where the lamp's line is, if it stands over the foot of the room's light ([UplightMath.Wash.lamp]). */
    fun place(x: Float, y: Float, slitWidth: Float, line: Float = y) {
        lampX = x
        lampY = y
        lineY = line
        this.slitWidth = slitWidth
        invalidate()
    }

    /** A drag sets the level directly. A step can take [durationMs] (550 in setup). */
    fun level(value: Float, durationMs: Long = 0) {
        if (wash != null) washLevel.move(value.coerceIn(0f, 1f), if (lamps.single().on) durationMs else 0L)
    }

    /** How high the lamp stands now, 0 to 1. */
    internal val levelNow: Float get() = washLevel.level

    /** The colors for rings and rims, including while the home's colors spread across the glass. */
    val colorNow: LampLight get() = front?.let {
        LampLight(Themes.mix(it.from.a, color.a, it.progress), Themes.mix(it.from.b, color.b, it.progress),
            it.from.gain + (color.gain - it.from.gain) * it.progress)
    } ?: color

    private var wash: UplightMath.Wash? = null
    private var stageMode = false
    private var stageLightMode = false
    private var stageFullW = 0
    private var stageFullH = 0
    private var stageScaleY = 1f
    private var stageGlowAlpha = 1f
    private var stageSlitAlpha = 1f
    private var stageSlitFrac = 1f
    private var stageBarAlpha = 1f
    private var stageDayA = 0
    private var stageDayB = 0
    private var stageTrack = TRACK
    private var stageDayLine: LinearGradient? = null
    private var stageDayCachedA = 0
    private var stageDayCachedB = 0
    // The dimmer and the switch fade independently. Even at its lowest level the lamp is still lit.
    private val washLevel = Lamp(true)
    private var lampX = 0f
    private var lampY = 0f
    private var lineY = 0f
    private var slitWidth = 0f
    private var heightLimit = 0f
    private var revealNext = 0L
    private var front: Front? = null

    /** Only the new picture goes through the soft round mask. The old one stays put until it is covered. */
    private inner class Front(val baked: Baked, val was: UplightMath.Wash, next: Baked, ms: Long) {
        val old = baked.room
        val from = was.color
        // One mask gradient (and its inverse for goes), scaled by local matrix so HWUI's GradientCache never rebuilds a
        // gradient texture mid-move. Both goes and comes use DST_IN so they share one GPU program key.
        private val mask = RadialGradient(0f, 0f, 1f, MASK_COLORS, MASK_STOPS, Shader.TileMode.CLAMP)
        private val inverseMask = RadialGradient(0f, 0f, 1f, INVERSE_MASK_COLORS, MASK_STOPS, Shader.TileMode.CLAMP)
        private val maskMatrix = Matrix()
        private val image = BitmapShader(next.room, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        private val goes = baked.cast?.let { Cast(it, inverseMask) }
        private val comes = next.cast?.let { Cast(it, mask) }
        private val brush = Paint(Paint.FILTER_BITMAP_FLAG).apply { shader = ComposeShader(image, mask, PorterDuff.Mode.DST_IN) }
        private val fadedColors = IntArray(MASK_COLORS.size)
        private var fadedAlpha = -1
        private var goesFadedMask: RadialGradient? = null
        private var goesFaded: Paint? = null
        val barFrom = (was.lamp ?: next.key.wash?.lamp)?.light?.let { barLook?.takeIf { b -> b.light == it } ?: BarLook(it) }
        val barTo = next.key.wash?.lamp?.light?.let(::BarLook)
        val slitFrom = if (next.key.wash?.lamp == null) slitLook?.takeIf { it.light == from && it.forWash } ?: SlitLook(from, forWash = true) else null
        val slitTo = if (next.key.wash?.lamp == null) SlitLook(next.key.color, forWash = true) else null
        private var tintAlpha = -1
        private var tint: PorterDuffColorFilter? = null
        var progress = 0f
        private var fade = 0f
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ms
            interpolator = LinearInterpolator()
            addUpdateListener {
                val t = it.animatedFraction
                progress = Soft.smoothstep(t)
                fade = Soft.smoothstep(t * 3.2f)
                val fadeAlpha = (255 * fade).roundToInt()
                // Hold every masked paint at 254/255 at most so HWUI's modulate flag never flips mid-move.
                brush.alpha = fadeAlpha.coerceAtMost(MAX_MOVE_ALPHA)
                val p2 = progress * progress
                val scale = (.34f + (1.80f - .34f) * progress + MASK_TAIL * p2 * p2) / MASK_MID
                maskMatrix.setScale(.80f * width * scale, 1.15f * height * scale)
                maskMatrix.postTranslate(0f, .04f * height)
                mask.setLocalMatrix(maskMatrix)
                inverseMask.setLocalMatrix(maskMatrix)
                // Only during the short fade-in (first ~31%) does the old lamp cast need a faded inverse mask
                // (alpha = 1 - fade * mask, 1 outside) so pixels outside the mask stay untouched without a double dip.
                if (goes != null && progress > 0f && fadeAlpha in 1..254) {
                    if (fadedAlpha != fadeAlpha) {
                        fadedAlpha = fadeAlpha
                        for (i in MASK_COLORS.indices) {
                            fadedColors[i] = (255 - ((MASK_COLORS[i] ushr 24) * fadeAlpha + 127) / 255) shl 24
                        }
                        val faded = RadialGradient(0f, 0f, 1f, fadedColors, MASK_STOPS, Shader.TileMode.CLAMP)
                        goesFadedMask = faded
                        goesFaded = Paint(Paint.FILTER_BITMAP_FLAG).apply {
                            shader = ComposeShader(goes.image, faded, PorterDuff.Mode.DST_IN)
                        }
                    }
                    goesFadedMask?.setLocalMatrix(maskMatrix)
                } else {
                    fadedAlpha = -1
                    goesFadedMask = null
                    goesFaded = null
                }
                if (t >= 1f) {
                    barTo?.let { b -> barLook = b }
                    slitTo?.let { s -> slitLook = s }
                    front = null
                }
                invalidate()
            }
        }

        private fun nightTint(alpha: Int): PorterDuffColorFilter? {
            if (alpha >= 255) return null
            if (tintAlpha != alpha) {
                tintAlpha = alpha
                tint = PorterDuffColorFilter((NIGHT and 0xffffff) or ((255 - alpha) shl 24), PorterDuff.Mode.SRC_ATOP)
            }
            return tint
        }

        private fun drawNewRoom(c: Canvas, filter: PorterDuffColorFilter?) {
            val save = c.save()
            c.translate(lampX, lampY)
            box.offset(-lampX, -lampY)
            place.setScale(box.width() / old.width, box.height() / old.height)
            place.postTranslate(box.left, box.top)
            image.setLocalMatrix(place)
            brush.colorFilter = filter
            c.drawRect(box, brush)
            c.restoreToCount(save)
        }

        fun draw(c: Canvas, alpha: Int) {
            if (alpha <= 0) return
            if (translucent()) {
                val layer = if (alpha < 255) c.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), alpha) else -1
                smooth.alpha = 255
                c.drawBitmap(old, null, box, smooth)
                if (progress > 0f && brush.alpha > 0) drawNewRoom(c, null)
                if (layer != -1) c.restoreToCount(layer)
                return
            }
            // Draw directly onto opaque night without saveLayerAlpha: old at alpha over night, then new tinted toward
            // night by (1 - alpha) via SRC_ATOP so SRC_OVER blending matches saveLayerAlpha(alpha) with one FBO flush.
            smooth.alpha = alpha
            c.drawBitmap(old, null, box, smooth)
            if (progress > 0f && brush.alpha > 0) drawNewRoom(c, nightTint(alpha))
        }

        /** The lamps on them: the old one goes as the new one comes, behind the same front. */
        fun lamps(c: Canvas, t: UplightThrow, alpha: Float) {
            if (progress <= 0f || brush.alpha <= 0) { goes?.whole(c, t, alpha); return }
            val faded = goesFaded
            if (faded != null) goes?.draw(c, t, alpha, faded) else goes?.draw(c, t, alpha)
            comes?.draw(c, t, alpha * fade)
        }
    }

    /** What a lamp throws, seen through a [Front]'s mask. */
    private inner class Cast(private val bmp: Bitmap, mask: Shader) {
        val image = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        private val ink = Paint(Paint.FILTER_BITMAP_FLAG).apply { shader = ComposeShader(image, mask, PorterDuff.Mode.DST_IN) }

        fun draw(c: Canvas, t: UplightThrow, alpha: Float, brush: Paint = ink) {
            val a = (alpha * 255).roundToInt().coerceIn(0, MAX_MOVE_ALPHA)
            if (a <= 0) return
            throwBox(t)
            val save = c.save()
            c.translate(lampX, lampY)
            box.offset(-lampX, -lampY)
            place.setScale(box.width() / bmp.width, box.height() / bmp.height)
            place.postTranslate(box.left, box.top)
            image.setLocalMatrix(place)
            brush.alpha = a
            c.drawRect(box, brush)
            c.restoreToCount(save)
        }

        fun whole(c: Canvas, t: UplightThrow, alpha: Float) = cast(c, bmp, t, alpha)
    }

    /** Where the lamp's light is now: smaller while it's low, and flat and wide as it's [flat]. */
    private fun throwBox(t: UplightThrow) {
        val h = washLevel.level
        val k = .42f + .58f * h
        val wide = t.width / 2 * k * (1.15f - .15f * h) * (1f + (1f - flat) * .9f)
        val y = lineY
        box.set(lampX - wide, y - t.above * k * flat, lampX + wide, y + t.below * (if (t.under) k else 1f))
    }

    private fun cast(c: Canvas, bmp: Bitmap, t: UplightThrow, alpha: Float) {
        throwBox(t)
        smooth.alpha = (alpha * 255).roundToInt().coerceIn(0, 255)
        c.drawBitmap(bmp, null, box, smooth)
    }

    /** The room and the lamp's own light are a layer each, as large as the glass: what each costs is measured on its own (tools/perf/setup_moves.py). */
    enum class Draws { BOTH, ROOM, LAMP }
    var draws = Draws.BOTH
        set(v) { if (field != v) { field = v; invalidate() } }

    /** How many bytes of pictures it keeps now (tests): the room's and the lamp's, twice as many while one color becomes another, and what's [prepare]d. */
    internal val keeps: Int get() = listOfNotNull(light, sketch, preparedSketch, ready, front?.baked).distinct().sumOf { it.bytes }

    /** How much of the lamp's line and its own light there is: it goes out where it would pass the words. The room stays. */
    var lampShows = 1f
        set(v) { if (field != v) { field = v; invalidate() } }

    /** How high its light climbs, of what it could: under setup's last words it lies low, and wider. */
    var flat = 1f
        set(v) { if (field != v) { field = v; invalidate() } }

    /** False while the panel's screen is off: what was moving is there at once, and nothing moves until it's on again. */
    var awake = true
        set(v) {
            if (field == v) return
            field = v
            if (v) {
                // After screen off (possibly long enough for HWUI to drop its graphics context), re-arm early linking.
                warmedPrograms = 0
                return
            }
            stopWarm()
            finishReveal()
            revealNext = 0L // one still being baked comes without its way there
            lamps.forEach { it.stop() }
            washLevel.stop()
            invalidate()
        }

    /**
     * Links the four HWUI GPU programs a color spread needs beyond rest, at most one a frame, using transparent
     * DST_OVER draws that change no pixel. Called only by setup and Pocket once setup has opened and settled.
     */
    fun warmSpread() {
        registerTrim(context)
        if (warmedPrograms >= WARM_STEPS || warming || front != null) return
        if (!AppWindow.movingShaders || !awake || !isAttachedToWindow || !Motion.animatorsOn(context)) return
        warming = true
        warmDue = true
        invalidate()
    }

    /** Stops any in-flight early linking; a later [warmSpread] picks up at the remaining steps. */
    fun cancelWarm() = stopWarm()

    private fun stopWarm() {
        warming = false
        warmDue = false
        removeCallbacks(warmNext)
        warm = null
    }

    private fun drawWarm(c: Canvas) {
        if (!warming || !warmDue) return
        warmDue = false
        if (front != null || !awake || !isAttachedToWindow || !AppWindow.movingShaders || !Motion.animatorsOn(context)) {
            stopWarm()
            return
        }
        if (warmedPrograms >= WARM_STEPS) {
            stopWarm()
            return
        }
        if (width < 4 || height < 4 || translucent()) {
            postOnAnimation(warmNext)
            return
        }
        val w = warm ?: Warm(NIGHT).also { warm = it }
        when (warmedPrograms) {
            0 -> c.drawRect(0f, 0f, 1f, 1f, w.roomTint)
            1 -> c.drawRect(0f, 0f, 1f, 1f, w.mask)
            2 -> c.drawRect(0f, 0f, 1f, 1f, w.haze)
            3 -> {
                box.set(0f, 0f, 4f, 2f)
                c.drawRoundRect(box, 1f, 1f, w.line)
            }
        }
        warmedPrograms++
        if (warmedPrograms < WARM_STEPS) postOnAnimation(warmNext) else stopWarm()
    }

    private fun finishReveal() {
        front?.animator?.cancel()
        front = null
    }

    private fun install(bmp: Baked) {
        val key = bmp.key
        if (key.wash?.lamp != null) dev.glassworks.OpeningTime.mark("lampReady")
        val old = light
        val before = old?.key?.wash
        light = bmp
        sketch = null
        baking = null
        if (key.wash != null) {
            color = key.color
            if (revealNext > 0 && AppWindow.movingShaders && before != null && before.limit != null && key.wash.limit != null &&
                old.room.width == bmp.room.width && old.room.height == bmp.room.height && awake && isAttachedToWindow && Motion.animatorsOn(context)) {
                stopWarm()
                front = Front(old, before, bmp, revealNext)
                front?.animator?.start()
            }
            revealNext = 0L
        }
        invalidate()
    }

    private fun drawWash(c: Canvas, wash: UplightMath.Wash) {
        val lamp = lamps.single()
        val level = washLevel.level
        val bmp = if (lamp.on) light() else (light?.takeIf { it.key.wash == wash } ?: sketch?.takeIf { it.key.wash == wash })?.takeIf { lamp.level > 0f }
        if (bmp != null) {
            val scale = wash.level.scale(level * lamp.level) * min(1f, heightLimit / wash.above)
            val half = wash.width * scale / 2
            box.set(lampX - half, lampY - wash.above * scale, lampX + half, lampY + wash.below * scale)
            smooth.alpha = (wash.level.opacity(level) * lamp.level * (if (wash.lamp != null) ROOM else 1f) * 255).roundToInt()
            if (draws != Draws.LAMP) front?.draw(c, smooth.alpha) ?: c.drawBitmap(bmp.room, null, box, smooth)
            if (draws != Draws.ROOM) wash.lamp?.let { t ->
                val alpha = (.5f + .5f * level) * lamp.level * lampShows
                if (alpha > 0f) front?.lamps(c, t, alpha) ?: bmp.cast?.let { cast(c, it, t, alpha) }
            }
        }
        if (draws != Draws.ROOM) wash.lamp?.let { bar(c, it, lamp.level * lampShows * (.82f + .18f * level)) }
        if (slitWidth > 0f && wash.lamp == null) slit(c, slitWidth, lampX, lampY - SLIT_DP * dp / 2, lamp.level)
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
        stopWarm()
        finishReveal()
        revealNext = 0L
        lamps.forEach { it.stop() }
        washLevel.stop()
        slitLook = null
        barLook = null
        light = null
        sketch = null
        baking = null
        prepared = null
        preparedSketch = null
        ready = null
        prepareFailed = false
        failed = false
    }

    // ------------------------------------------------------------------ the picture

    /** Sets the whole stage's size in px so stage geometry stays independent of this view's cropped bounds. */
    fun stageSize(fullW: Int, fullH: Int) {
        if (stageFullW == fullW && stageFullH == fullH) return
        stageFullW = fullW
        stageFullH = fullH
        invalidate()
    }

    /** Width this view needs at the foot of a [fullW]x[fullH] stage (full width in dark mode; line width in light mode). */
    internal fun stageViewWidth(fullW: Int, fullH: Int): Int {
        if (fullW <= 0 || fullH <= 0) return -1
        if (!stageLightMode) return fullW
        val sw = min(fullW * STAGE_SLIT, STAGE_SLIT_MOST_DP * dp)
        val raw = ceil(sw + 4f * dp).toInt().coerceIn(1, fullW)
        return if (raw < fullW && ((fullW - raw) and 1) != 0) raw + 1 else raw
    }

    /** Height this view needs at the foot of a [fullW]x[fullH] stage for [maxScaleY] (dark) or just the bottom line (light). */
    internal fun stageViewHeight(fullW: Int, fullH: Int, maxScaleY: Float): Int {
        if (fullW <= 0 || fullH <= 0) return -1
        val raw = if (stageLightMode) {
            val sh = maxOf(2f, 2f * (dp / 1.5f))
            ceil(STAGE_FOOT_DP * dp + sh + 2f * dp).toInt()
        } else {
            val gw = min(fullW * SPILL, fullH * WIDEST)
            val gh = min(fullH * (if (fullH > fullW) STAGE_UPRIGHT_HEIGHT else HEIGHT), gw * TALLEST)
            val slitTop = STAGE_FOOT_DP * dp + SLIT_DP * dp / 2f + HALO_DP * dp + 2f
            ceil(maxOf(gh * maxScaleY + 1f, slitTop)).toInt()
        }
        return raw.coerceIn(1, fullH)
    }

    private fun stageFullWidth() = if (stageFullW > 0) stageFullW else width
    private fun stageFullHeight() = if (stageFullH > 0) stageFullH else height
    private fun cellWidth() = if (stacked) width.toFloat() else width / lamps.size.toFloat()
    private fun cellHeight() = if (stacked) (height - cellsTop) / lamps.size.toFloat() else height.toFloat()
    private fun lightWidth() = min(cellWidth() * SPILL, cellHeight() * (if (stacked) STACKED_WIDEST else WIDEST))
    private fun lightHeight() = if (stacked) cellHeight() * STACKED_HEIGHT else min(height * HEIGHT, lightWidth() * TALLEST)
    private fun stageWidth(): Float {
        val sw = stageFullWidth().toFloat()
        val sh = stageFullHeight().toFloat()
        return min(sw * SPILL, sh * WIDEST)
    }
    private fun stageHeight(): Float {
        val sw = stageFullWidth().toFloat()
        val sh = stageFullHeight().toFloat()
        return min(sh * (if (sh > sw) STAGE_UPRIGHT_HEIGHT else HEIGHT), stageWidth() * TALLEST)
    }

    private var prepared: Key? = null
    // A home can start baking before the brand's first light is finished. Its sketch must not replace the one on screen.
    private var preparedSketch: Baked? = null
    private var ready: Baked? = null
    private var prepareFailed = false

    /** Hold the restart picture only until the next draw has light. Another color may be preparing off screen. */
    internal val preparing: Boolean get() = when {
        light != null -> false
        baking != null -> !failed && sketch?.key != baking
        else -> prepared != null && preparedSketch == null && ready == null && !prepareFailed
    }

    /** Keep one next picture off screen. If asked for while still baking, that same job finishes the change. */
    fun prepare(wash: UplightMath.Wash) {
        val key = key(wash) ?: return
        if (key == prepared || key == light?.key) return
        // Another home before the last one has finished spreading. Make room before baking a third pair.
        if (wash.lamp != null && front != null) { finishReveal(); invalidate() }
        if (key == baking) {
            // An explicit request can retry the foreground light without waiting for the panel to wake.
            if (!failed) return
            failed = false
            baking = key
        } else {
            prepared = key
            preparedSketch = null
            prepareFailed = false
            ready = null
        }
        bake(key)
    }

    private fun key(wash: UplightMath.Wash?): Key? {
        val fullW = wash?.width ?: if (stageMode) stageWidth() else lightWidth()
        val fullH = wash?.height ?: if (stageMode) stageHeight() else lightHeight()
        val scale = min(1f, sqrt(MOST_PIXELS / (fullW * fullH)))
        val w = (fullW * scale).toInt()
        val h = (fullH * scale).toInt()
        if (w < 2 || h < 2) return null
        return Key(w, h, wash?.color ?: color, wash)
    }

    /** While a new picture is baking, keep the old one if it fits. Otherwise there's a [sketch] of the new one first. */
    private fun light(): Baked? {
        val key = key(wash) ?: return null
        if (light?.key == key) return light
        val before = light?.takeIf { it.fits(key) }
        if (baking == key) return before ?: sketch?.takeIf { it.key == key }
        failed = false
        val kept = store?.get(key)
        if (kept != null) {
            install(kept)
        } else if (prepared == key) {
            failed = prepareFailed
            prepareFailed = false
            baking = prepared
            prepared = null
            sketch = preparedSketch
            preparedSketch = null
            ready?.let(::install)
            ready = null
        } else {
            baking = key
            bake(key)
        }
        return light?.takeIf { it.key == key } ?: before ?: sketch?.takeIf { it.key == key }
    }

    private fun bake(key: Key) {
        if (key.wash?.lamp != null) dev.glassworks.OpeningTime.mark("lamp")
        val first = light?.fits(key) != true && sketch?.key != key && preparedSketch?.key != key
        val keep = store?.writer()
        bakeOn(Runnable {
            val began = SystemClock.elapsedRealtime()
            val rough = if (first) paint(key, SKETCH) else null
            if (rough != null) onMain { sketched(rough) }
            val sketched = SystemClock.elapsedRealtime()
            // No memory for a sketch: none for the light either.
            val bmp = if (first && rough == null) null else paint(key, 1)
            if (bmp != null) Log.i("Glassworks", "baked a light of ${key.w}x${key.h} in ${SystemClock.elapsedRealtime() - sketched} ms, its sketch in ${if (first) sketched - began else 0} ms")
            onMain { baked(key, bmp, bmp != null && keep?.invoke(bmp) == true) }
        })
    }

    private fun onMain(done: Runnable) { if (Looper.myLooper() == main.looper) done.run() else main.post(done) }

    private fun sketched(rough: Baked) {
        val key = rough.key
        when {
            light?.fits(key) == true -> rough.recycle()
            baking === key -> { sketch = rough; invalidate() }
            prepared === key -> preparedSketch = rough
            else -> rough.recycle()
        }
    }

    private fun baked(key: Key, bmp: Baked?, kept: Boolean) {
        if (prepared === key) {
            if (bmp != null) preparedSketch = null
            ready = bmp
            prepareFailed = bmp == null
        } else if (baking === key || kept && baking == key) {
            if (bmp == null) failed = true else install(bmp)
        } else if (!kept) {
            // Neither layer of this late light was handed to a frame or kept for the next wash.
            bmp?.recycle()
        }
    }

    /** The light at one [part]th of its width and height. Stretched that far noise would show as spots, so a sketch has none. */
    private fun paint(key: Key, part: Int): Baked? {
        val w = (key.w / part).coerceAtLeast(2)
        val h = (key.h / part).coerceAtLeast(2)
        val even = part > 1
        return try {
            Baked(key, picture(w, h, key.wash?.bake(w, h, even) ?: UplightMath(key.color).bake(w, h, Dither(amount = if (even) 0f else 1f))), key.wash?.lamp?.let { cast(it, part, even) })
        } catch (e: OutOfMemoryError) {
            Log.w("Glassworks", "no memory for the light of ${w}x$h", e) // the slits alone, then, or the sketch
            null
        }
    }

    private fun cast(t: UplightThrow, part: Int, even: Boolean): Bitmap {
        val high = t.above + t.below
        val k = min(1f, sqrt(MOST_CAST / (t.width * high))) / part
        val w = (t.width * k).toInt().coerceAtLeast(2)
        val h = (high * k).toInt().coerceAtLeast(2)
        return picture(w, h, t.bake(w, h, even))
    }

    // ------------------------------------------------------------------ drawing

    override fun onDraw(c: Canvas) {
        if (width == 0 || height == 0) return
        if (stageMode) { drawStage(c); return }
        if (lamps.isEmpty()) return
        drawWarm(c)
        wash?.let { drawWash(c, it); return }
        val bmp = if (lamps.any { it.level > 0f }) light() else light
        val swing = swing
        if (bmp != null) lamps.forEachIndexed { i, l -> if (l.level > 0f) light(c, i, l.level, bmp, swing) }
        if (!stacked) lines(c)
        lamps.forEachIndexed { i, l -> slit(c, i, l.level) }
    }

    private fun drawStage(c: Canvas) {
        val fullW = stageFullWidth()
        val fullH = stageFullHeight()
        val dx = (fullW - width) / 2f
        val dy = (fullH - height).toFloat()
        val saved = if (dx != 0f || dy != 0f) c.save().also { c.translate(-dx, -dy) } else -1
        try {
            val cx = fullW / 2f
            if (!stageLightMode && stageGlowAlpha > 0f && stageScaleY > 0f) {
                val bmp = light()
                if (bmp != null) {
                    val w = stageWidth()
                    val h = stageHeight() * reach(bmp.key.color) * stageScaleY
                    box.set(cx - w / 2f, fullH - h, cx + w / 2f, fullH.toFloat())
                    smooth.alpha = (stageGlowAlpha * 255f).roundToInt().coerceIn(0, 255)
                    c.drawBitmap(bmp.room, null, box, smooth)
                }
            }
            if (stageSlitAlpha <= 0f) return
            val sw = min(fullW * STAGE_SLIT, STAGE_SLIT_MOST_DP * dp)
            val sh = if (stageLightMode) maxOf(2f, 2f * (dp / 1.5f)) else SLIT_DP * dp
            val y = fullH - STAGE_FOOT_DP * dp - sh
            if (stageLightMode) {
                box.set(cx - sw / 2f, y, cx + sw / 2f, y + sh)
                paint.shader = null
                paint.color = stageTrack
                paint.alpha = ((Color.alpha(stageTrack) * stageSlitAlpha).roundToInt()).coerceIn(0, 255)
                c.drawRoundRect(box, sh / 2f, sh / 2f, paint)
                paint.alpha = 255
                val barAlpha = (stageSlitAlpha * stageBarAlpha * 255f).roundToInt().coerceIn(0, 255)
                if (barAlpha > 0 && stageSlitFrac > 0f) {
                    val bw = sw * stageSlitFrac
                    box.set(cx - bw / 2f, y, cx + bw / 2f, y + sh)
                    if (stageDayCachedA != stageDayA || stageDayCachedB != stageDayB || stageDayLine == null) {
                        stageDayCachedA = stageDayA
                        stageDayCachedB = stageDayB
                        stageDayLine = LinearGradient(0f, 0f, 1f, 0f, stageDayA, stageDayB, Shader.TileMode.CLAMP)
                    }
                    drawSlitLine(c, stageDayLine!!, bw, sh, barAlpha, lit)
                }
                return
            }
            val look = slitLook?.takeIf { it.light == color && !it.forWash }
                ?: SlitLook(color, forWash = false).also { slitLook = it }
            val haloAlpha = (stageSlitAlpha * stageBarAlpha * 255f).roundToInt().coerceIn(0, 255)
            if (stageBarAlpha > 0.2f && haloAlpha > 0) {
                glow(c, look.haloA, cx - sw * 0.14f, y + sh / 2f, sw * 0.56f, haloAlpha, halo)
                glow(c, look.haloB, cx + sw * 0.14f, y + sh / 2f, sw * 0.56f, haloAlpha, halo)
            }
            box.set(cx - sw / 2f, y, cx + sw / 2f, y + sh)
            paint.shader = null
            paint.color = stageTrack
            paint.alpha = ((Color.alpha(stageTrack) * stageSlitAlpha).roundToInt()).coerceIn(0, 255)
            c.drawRoundRect(box, sh / 2f, sh / 2f, paint)
            paint.alpha = 255
            if (haloAlpha > 0 && stageSlitFrac > 0f) {
                val bw = sw * stageSlitFrac
                box.set(cx - bw / 2f, y, cx + bw / 2f, y + sh)
                drawSlitLine(c, look.line, bw, sh, haloAlpha, lit)
            }
        } finally {
            if (saved != -1) c.restoreToCount(saved)
        }
    }

    private fun centre(i: Int) = if (stacked) width / 2f else cellWidth() * (i + 0.5f)
    private fun foot(i: Int) = if (stacked) cellsTop + cellHeight() * (i + 1) else height.toFloat()

    private fun light(c: Canvas, i: Int, level: Float, bmp: Baked, swing: Float) {
        val w = lightWidth()
        val h = lightHeight() * reach(bmp.key.color) * (0.5f + 0.5f * level) * (1f - 0.02f * abs(swing)) // never taller than in the middle: text lies over it
        val x = centre(i) + w * DRIFT * swing
        box.set(x - w / 2, foot(i) - h, x + w / 2, foot(i))
        smooth.alpha = (min(1f, level * 1.2f) * 255).toInt()
        c.drawBitmap(bmp.room, null, box, smooth)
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

    /** The lamp itself ([UplightThrow]): a lit line that's white in the middle and ends softly, and a little haze around it. */
    private fun bar(c: Canvas, t: UplightThrow, level: Float) {
        if (level <= 0f || slitWidth <= 0f) return
        val f = front
        val from = f?.barFrom
        val to = f?.barTo
        if (f != null && from != null && to != null) {
            val p = f.progress
            val baseAlpha = (level * 255).roundToInt().coerceIn(0, 255)
            val toAlpha = (baseAlpha * p).roundToInt().coerceIn(0, baseAlpha)
            val fromAlpha = baseAlpha - toAlpha
            when {
                baseAlpha <= 0 -> Unit
                toAlpha <= 0 -> drawBar(c, t, from, level)
                fromAlpha <= 0 -> drawBar(c, t, to, level)
                translucent() -> {
                    val mixed = LampLight(Themes.mix(from.light.a, to.light.a, p), Themes.mix(from.light.b, to.light.b, p),
                        from.light.gain + (to.light.gain - from.light.gain) * p)
                    val look = barLook?.takeIf { it.light == mixed } ?: BarLook(mixed).also { barLook = it }
                    drawBar(c, t, look, level)
                }
                else -> {
                    // Exact crossfade without a color filter: SRC_OVER black at baseAlpha keeps coverage identical,
                    // then ADD from at (1 - p) and to at p (both in 1..254, so modulate stays true).
                    val w = slitWidth
                    drawHaze(c, blackBar.hazeA, lampX - w * .14f, lineY, w * .56f, baseAlpha, halo)
                    drawHaze(c, from.hazeA, lampX - w * .14f, lineY, w * .56f, fromAlpha, addHalo)
                    drawHaze(c, to.hazeA, lampX - w * .14f, lineY, w * .56f, toAlpha, addHalo)
                    drawHaze(c, blackBar.hazeB, lampX + w * .14f, lineY, w * .56f, baseAlpha, halo)
                    drawHaze(c, from.hazeB, lampX + w * .14f, lineY, w * .56f, fromAlpha, addHalo)
                    drawHaze(c, to.hazeB, lampX + w * .14f, lineY, w * .56f, toAlpha, addHalo)
                    drawBarLine(c, t, blackBar.line, baseAlpha, lit)
                    drawBarLine(c, t, from.line, fromAlpha, addLit)
                    drawBarLine(c, t, to.line, toAlpha, addLit)
                }
            }
            return
        }
        val look = barLook?.takeIf { it.light == t.light } ?: BarLook(t.light).also { barLook = it }
        drawBar(c, t, look, level)
    }

    private fun drawBar(c: Canvas, t: UplightThrow, look: BarLook, level: Float) {
        val alpha = (level * 255).roundToInt()
        if (alpha <= 0) return
        val w = slitWidth
        drawHaze(c, look.hazeA, lampX - w * .14f, lineY, w * .56f, alpha, halo)
        drawHaze(c, look.hazeB, lampX + w * .14f, lineY, w * .56f, alpha, halo)
        drawBarLine(c, t, look.line, alpha, lit)
    }

    private fun drawHaze(c: Canvas, shader: RadialGradient, x: Float, y: Float, rx: Float, alpha: Int, target: Paint) {
        val ry = HAZE_DP * dp
        place.setScale(rx, ry)
        place.postTranslate(x, y)
        shader.setLocalMatrix(place)
        target.shader = shader
        target.alpha = alpha
        c.drawRect(x - rx, y - ry, x + rx, y + ry, target)
    }

    private fun drawBarLine(c: Canvas, t: UplightThrow, shader: LinearGradient, alpha: Int, target: Paint) {
        val w = slitWidth
        box.set(lampX - w / 2, lineY - t.thick / 2, lampX + w / 2, lineY + t.thick / 2)
        place.setScale(w, 1f)
        place.postTranslate(box.left, 0f)
        shader.setLocalMatrix(place)
        target.shader = shader
        target.alpha = alpha
        c.drawRoundRect(box, t.thick / 2, t.thick / 2, target)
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
        val f = front
        val from = f?.slitFrom
        val to = f?.slitTo
        val p = f?.progress ?: 0f
        val baseAlpha = (level * 255).toInt().coerceIn(0, 255)
        val toAlpha = if (f != null && from != null && to != null) (baseAlpha * p).roundToInt().coerceIn(0, baseAlpha) else 0
        val fromAlpha = baseAlpha - toAlpha
        val blending = f != null && from != null && to != null && toAlpha > 0 && fromAlpha > 0 && !translucent()
        val single = when {
            baseAlpha <= 0 || blending -> null
            f != null && from != null && to != null -> when {
                toAlpha <= 0 -> from
                fromAlpha <= 0 -> to
                else -> {
                    val mixed = LampLight(Themes.mix(from.light.a, to.light.a, p), Themes.mix(from.light.b, to.light.b, p),
                        from.light.gain + (to.light.gain - from.light.gain) * p)
                    slitLook?.takeIf { it.light == mixed && it.forWash } ?: SlitLook(mixed, forWash = true).also { slitLook = it }
                }
            }
            else -> slitLook?.takeIf { it.light == color && it.forWash == (wash != null) } ?: SlitLook(color, wash != null).also { slitLook = it }
        }
        if (baseAlpha > 0) {
            if (blending) {
                glow(c, blackSlit.haloA, x - w * 0.14f, y + h / 2, w * 0.56f, baseAlpha, halo)
                glow(c, from.haloA, x - w * 0.14f, y + h / 2, w * 0.56f, fromAlpha, addHalo)
                glow(c, to.haloA, x - w * 0.14f, y + h / 2, w * 0.56f, toAlpha, addHalo)
                glow(c, blackSlit.haloB, x + w * 0.14f, y + h / 2, w * 0.56f, baseAlpha, halo)
                glow(c, from.haloB, x + w * 0.14f, y + h / 2, w * 0.56f, fromAlpha, addHalo)
                glow(c, to.haloB, x + w * 0.14f, y + h / 2, w * 0.56f, toAlpha, addHalo)
            } else if (single != null) {
                glow(c, single.haloA, x - w * 0.14f, y + h / 2, w * 0.56f, baseAlpha, halo)
                glow(c, single.haloB, x + w * 0.14f, y + h / 2, w * 0.56f, baseAlpha, halo)
            }
        }
        box.set(x - w / 2, y, x + w / 2, y + h)
        paint.color = TRACK
        c.drawRoundRect(box, h / 2, h / 2, paint)
        if (baseAlpha <= 0) return
        if (blending) {
            drawSlitLine(c, blackSlit.line, w, h, baseAlpha, lit)
            drawSlitLine(c, from.line, w, h, fromAlpha, addLit)
            drawSlitLine(c, to.line, w, h, toAlpha, addLit)
        } else if (single != null) {
            drawSlitLine(c, single.line, w, h, baseAlpha, lit)
        }
    }

    private fun drawSlitLine(c: Canvas, shader: LinearGradient, w: Float, h: Float, alpha: Int, target: Paint) {
        place.setScale(w, 1f)
        place.postTranslate(box.left, 0f)
        shader.setLocalMatrix(place)
        target.shader = shader
        target.alpha = alpha
        c.drawRoundRect(box, h / 2, h / 2, target)
    }

    private fun glow(c: Canvas, shader: RadialGradient, x: Float, y: Float, rx: Float, alpha: Int, target: Paint) {
        val ry = HALO_DP * dp
        place.setScale(rx, ry)
        place.postTranslate(x, y)
        shader.setLocalMatrix(place)
        target.shader = shader
        target.alpha = alpha
        c.drawRect(x - rx, y - ry, x + rx, y + ry, target)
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

        private val NIGHT = Themes.GLASSWORKS.dark.ground
        private const val MAX_MOVE_ALPHA = 254
        internal const val WARM_STEPS = 4
        /** Process-wide count of spread GPU programs linked in the current graphics context. */
        internal var warmedPrograms = 0
        private var trimApp: WeakReference<Context>? = null

        private fun registerTrim(context: Context) {
            val app = context.applicationContext ?: return
            if (trimApp?.get() === app) return
            trimApp = WeakReference(app)
            app.registerComponentCallbacks(object : ComponentCallbacks2 {
                override fun onTrimMemory(level: Int) {
                    if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) warmedPrograms = 0
                }
                override fun onConfigurationChanged(newConfig: Configuration) {}
                @Deprecated("Deprecated in Java") override fun onLowMemory() { warmedPrograms = 0 }
            })
        }
        /**
         * Inner edge of [Front]'s single scaled mask gradient: wide enough that the early edge stays soft, with [MASK_TAIL]
         * nudging the late tail so the solid inner disc clears every corner before t = 1.
         */
        private const val MASK_INNER = .48f
        private const val MASK_MID = (MASK_INNER + 1f) / 2f
        private const val MASK_TAIL = .42f
        private val MASK_COLORS = IntArray(9) { i ->
            if (i == 0) 0xff000000.toInt() else ((1f - Soft.smoothstep((i - 1) / 7f)) * 255).roundToInt() shl 24
        }
        private val INVERSE_MASK_COLORS = IntArray(MASK_COLORS.size) { i ->
            (255 - (MASK_COLORS[i] ushr 24)) shl 24
        }
        private val MASK_STOPS = FloatArray(9) { i ->
            if (i == 0) 0f else MASK_INNER + (1f - MASK_INNER) * ((i - 1) / 7f)
        }

        private fun halo(color: Int, alpha: Int): RadialGradient {
            fun at(a: Int) = Color.argb(a, Color.red(color), Color.green(color), Color.blue(color))
            return RadialGradient(0f, 0f, 1f, intArrayOf(at(alpha), at((alpha * 62f / 120).roundToInt()), Color.TRANSPARENT),
                floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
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
        private const val STAGE_UPRIGHT_HEIGHT = 0.62f
        private const val STAGE_SLIT = 0.483f
        private const val STAGE_SLIT_MOST_DP = 262f
        private const val STAGE_FOOT_DP = 18f
        private const val STACKED_WIDEST = 2.4f
        private const val STACKED_HEIGHT = 0.96f
        /** How well text [over] a light reads, to 1: past the 4.5 it needs, which leaves room for the noise in the picture. */
        private const val OVER_CONTRAST = 6.0
        /** A light never gets lower than this share of its height. */
        private const val LEAST_REACH = 0.3f
        /** A larger light is baked at this size and stretched: it has no detail to lose. */
        internal const val MOST_PIXELS = 420_000f
        private const val MOST_CAST = 300_000f
        /** A [sketch] has one pixel for this many of the light's each way. */
        private const val SKETCH = 6

        /** So much of the room's light there is beside a lamp that one can see. */
        private const val ROOM = .70f
        private const val HAZE_DP = 17f

        private const val SLIT = 0.62f
        private const val SLIT_MOST_DP = 280f
        private const val SLIT_DP = 3.3f
        private const val FOOT_DP = 17f
        private const val STACKED_FOOT_DP = 12f
        private const val HALO_DP = 22f
        private val TRACK = Color.argb(43, 255, 255, 255)
    }
}
