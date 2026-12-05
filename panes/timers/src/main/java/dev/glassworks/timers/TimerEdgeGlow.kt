/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.timers

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.provider.Settings
import android.view.Choreographer
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import dev.glassworks.edge.EdgeLights
import dev.glassworks.theme.Themes
import kotlin.math.exp
import kotlin.math.sin

/**
 * Edge-lit glass layer for timers (Direction B: Single-Edge Glow Beam) sharing Spark's [dev.glassworks.assist.EdgeGlow]
 * profile (1.8 dp core, 12 dp glow, 38 dp haze, baked strips scaled on RenderThread so the A133 stays smooth):
 *
 * - [Mode.BEAM]: a single luminous `a → b` progress beam along the docked edge (`anchor.beamEdge`), draining smoothly
 *   toward the docked corner (or center). Peaks at [AMBIENT_ALPHA] (0.7) while running and [PAUSED_ALPHA] (0.35) when
 *   all timers are paused.
 * - [Mode.HOT]: the last 10 seconds break out around all four edges in amber at full strength ([URGENT_ALPHA]), pulsing
 *   gently once a second (static under reduced motion).
 * - [Mode.DONE]: full-perimeter theme glow (`a` top-left to `b` bottom-right, Spark's diagonal mapping) with the
 *   bottom-deepening dim vignette drawn **behind** the strips so the glow stays vivid above it.
 *
 * Yields cleanly to Spark ([yielded]): fades out in [YIELD_OUT_MS] while the voice overlay runs and fades back in over
 * [YIELD_IN_MS] afterward. In the app it's one of the lights the shared [EdgeLights] layer hosts (11 dp, under the
 * pills), which says when it yields; on its own (a test) it stays in [dev.glassworks.TimerOverlay]. Allocates no
 * bitmaps until first shown. Main thread only.
 */
class TimerEdgeGlow(context: Context) : FrameLayout(context), EdgeLights.Light {

    override val view: View get() = this


    enum class Mode { OFF, BEAM, HOT, DONE }

    private val dp = resources.displayMetrics.density
    private val depth = (DEPTH_DP * dp).toInt().coerceAtLeast(1)
    private val dec = DecelerateInterpolator(1.6f)

    var look: TimerLook = TimerLook.DEFAULT
        set(v) {
            if (v.palette == field.palette) return
            field = v
            if (built) rebuild()
        }

    /** True while Spark (EdgeGlowOverlay) owns the screen perimeter: this layer yields completely. */
    override var yielded: Boolean = false
        set(v) {
            if (v == field) return
            field = v
            applyYield()
        }

    var mode: Mode = Mode.OFF
        private set
    private var anchor: Anchor = Anchor.DEFAULT
    private var fraction: Float = 1f
    private var paused: Boolean = false
    private var hotEndsAt: Long = 0L
    private var doneAt: Long = 0L
    private var pulseFadeStartMs: Long = 0L
    private var pulseFadeDurMs: Long = 0L
    private var pulseFadeFrom: Float = 0f

    private var built = false
    private var builtPalette: Themes.Palette? = null
    private var looping = false

    private val dim = object : View(context) { override fun hasOverlappingRendering() = false }
    private val beamLayer = layer()
    private val beamStrips = HashMap<Edge, ImageView>(4)
    private val beamTrack = BeamTrack(context)
    private val hotLayer = layer()
    private val hotStrips = ArrayList<ImageView>(4)
    private val doneLayer = layer()
    private val doneStrips = ArrayList<ImageView>(4)
    private val bevel = Bevel(context)

    private val frame = Choreographer.FrameCallback {
        looping = false
        animatePulse()
    }

    init {
        visibility = View.GONE
        clipChildren = false
        clipToPadding = false
        isClickable = false
        isFocusable = false
        outlineProvider = null
        addView(dim, LayoutParams(-1, -1))
        addView(beamLayer, LayoutParams(-1, -1))
        addView(hotLayer, LayoutParams(-1, -1))
        addView(doneLayer, LayoutParams(-1, -1))
        dim.alpha = 0f
        beamLayer.alpha = 0f
        hotLayer.alpha = 0f
        doneLayer.alpha = 0f
    }

    /**
     * Updates the edge light's target state. Normal 1 s countdown ticks while staying in [Mode.BEAM] only adjust strip
     * scale in place without re-running the ignite fade.
     */
    fun update(
        nextMode: Mode,
        anchor: Anchor,
        fraction: Float,
        paused: Boolean,
        hotEndsAt: Long = 0L,
    ) {
        val prevMode = this.mode
        val modeChanged = nextMode != prevMode
        this.mode = nextMode
        this.anchor = anchor
        this.fraction = fraction.coerceIn(0f, 1f)
        this.paused = paused
        this.hotEndsAt = hotEndsAt

        if (nextMode == Mode.OFF) {
            stopLoop()
            if (prevMode != Mode.OFF) exit()
            return
        }

        ensureBuilt()
        if (visibility != View.VISIBLE) {
            visibility = View.VISIBLE
            alpha = if (yielded) 0f else 1f
        }
        if (modeChanged && nextMode == Mode.DONE) doneAt = SystemClock.uptimeMillis()

        syncBeamGeometry()
        if (modeChanged) transitionLayers(prevMode, nextMode)
        else if (nextMode == Mode.BEAM) {
            val targetAlpha = if (paused) PAUSED_ALPHA else AMBIENT_ALPHA
            beamLayer.animate().cancel()
            if (beamLayer.alpha != targetAlpha) {
                if (animatorsOn()) beamLayer.animate().alpha(targetAlpha).setDuration(300L).start()
                else beamLayer.alpha = targetAlpha
            }
        }
        beamTrack.invalidate()

        if ((nextMode == Mode.HOT || nextMode == Mode.DONE) && animatorsOn() && !yielded) startLoop()
        else {
            stopLoop()
            if (nextMode == Mode.HOT) {
                resetSwell(hotStrips)
                if (!animatorsOn()) hotLayer.alpha = URGENT_ALPHA
            }
            if (nextMode == Mode.DONE) {
                resetSwell(doneStrips)
                if (!animatorsOn()) doneLayer.alpha = URGENT_ALPHA
            }
        }
    }

    private fun transitionLayers(prev: Mode, next: Mode) {
        val fadeIn = if (prev == Mode.OFF) IGNITE_MS else SWITCH_MS
        val fadeOut = SWITCH_MS
        val beamTarget = if (next == Mode.BEAM) (if (paused) PAUSED_ALPHA else AMBIENT_ALPHA) else 0f
        val dimTarget = if (next == Mode.DONE) 1f else 0f

        fade(beamLayer, beamTarget, if (beamTarget > 0f) fadeIn else fadeOut)
        if (next == Mode.HOT) beginPulseFade(hotLayer, fadeIn) else fade(hotLayer, 0f, fadeOut)
        if (next == Mode.DONE) beginPulseFade(doneLayer, fadeIn) else fade(doneLayer, 0f, fadeOut)
        fade(dim, dimTarget, if (dimTarget > 0f) 400L else fadeOut)
        if (next != Mode.HOT) resetSwell(hotStrips)
        if (next != Mode.DONE) resetSwell(doneStrips)
    }

    /**
     * Hands fade-in of a pulsing layer ([hotLayer] or [doneLayer]) to [animatePulse] so the ignite/switch ramp isn't
     * overwritten by per-frame alpha updates. Under reduced motion or while yielded, sets the target alpha directly.
     */
    private fun beginPulseFade(layer: View, durMs: Long) {
        layer.animate().cancel()
        if (!animatorsOn() || yielded) {
            pulseFadeDurMs = 0L
            layer.alpha = URGENT_ALPHA
            return
        }
        pulseFadeFrom = layer.alpha
        pulseFadeStartMs = SystemClock.uptimeMillis()
        pulseFadeDurMs = durMs
    }

    private fun exit() {
        beamLayer.animate().cancel()
        hotLayer.animate().cancel()
        doneLayer.animate().cancel()
        dim.animate().cancel()
        if (!animatorsOn()) {
            beamLayer.alpha = 0f; hotLayer.alpha = 0f; doneLayer.alpha = 0f; dim.alpha = 0f
            visibility = View.GONE
            return
        }
        beamLayer.animate().alpha(0f).setDuration(EXIT_MS).start()
        hotLayer.animate().alpha(0f).setDuration(EXIT_MS).start()
        doneLayer.animate().alpha(0f).setDuration(EXIT_MS).start()
        dim.animate().alpha(0f).setDuration(EXIT_MS)
            .withEndAction { if (mode == Mode.OFF) visibility = View.GONE }
            .start()
    }

    private fun applyYield() {
        if (visibility != View.VISIBLE) return
        animate().cancel()
        val target = if (yielded) 0f else 1f
        val dur = if (yielded) YIELD_OUT_MS else YIELD_IN_MS
        if (animatorsOn()) animate().alpha(target).setDuration(dur).setInterpolator(dec).start()
        else alpha = target
        if (yielded) stopLoop()
        else if (mode == Mode.HOT || mode == Mode.DONE) {
            if (animatorsOn()) startLoop()
            else {
                if (mode == Mode.HOT) hotLayer.alpha = URGENT_ALPHA
                if (mode == Mode.DONE) doneLayer.alpha = URGENT_ALPHA
            }
        }
    }

    private fun fade(v: View, target: Float, durMs: Long) {
        v.animate().cancel()
        if (!animatorsOn()) { v.alpha = target; return }
        v.animate().alpha(target).setDuration(durMs).setInterpolator(dec).start()
    }

    private fun syncBeamGeometry() {
        val activeEdge = anchor.beamEdge
        val frac = fraction.coerceIn(MIN_BEAM_FRAC, 1f)
        for ((edge, strip) in beamStrips) {
            val active = edge == activeEdge
            strip.visibility = if (active) View.VISIBLE else View.GONE
            if (!active) continue
            val w = strip.width.toFloat().takeIf { it > 0f } ?: width.toFloat()
            val h = strip.height.toFloat().takeIf { it > 0f } ?: height.toFloat()
            when (edge) {
                Edge.TOP, Edge.BOTTOM -> {
                    strip.pivotX = when (anchor.h) {
                        -1 -> 0f
                        1 -> w
                        else -> w / 2f
                    }
                    strip.pivotY = if (edge == Edge.TOP) 0f else h
                    strip.scaleX = frac
                    strip.scaleY = 1f
                }
                Edge.LEFT, Edge.RIGHT -> {
                    strip.pivotX = if (edge == Edge.LEFT) 0f else w
                    strip.pivotY = h / 2f
                    strip.scaleX = 1f
                    strip.scaleY = frac
                }
            }
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (built && mode == Mode.BEAM) syncBeamGeometry()
    }

    override fun onDetachedFromWindow() {
        stopLoop()
        super.onDetachedFromWindow()
    }

    // ------------------------------------------------------------------ pulse loop (HOT & DONE only)

    private fun startLoop() {
        if (looping || visibility != View.VISIBLE) return
        looping = true
        Choreographer.getInstance().postFrameCallback(frame)
    }

    private fun stopLoop() {
        if (!looping) return
        Choreographer.getInstance().removeFrameCallback(frame)
        looping = false
    }

    private fun pulseEnvelope(nowUptime: Long): Float {
        if (pulseFadeDurMs <= 0L) return 1f
        val t = ((nowUptime - pulseFadeStartMs).toFloat() / pulseFadeDurMs).coerceIn(0f, 1f)
        if (t >= 1f) {
            pulseFadeDurMs = 0L
            return 1f
        }
        return dec.getInterpolation(t)
    }

    private fun animatePulse() {
        if (yielded || !animatorsOn()) return
        val uptime = SystemClock.uptimeMillis()
        val env = pulseEnvelope(uptime)
        when (mode) {
            Mode.HOT -> {
                val now = SystemClock.elapsedRealtime()
                val beat = 1f - ((hotEndsAt - now).mod(1000L)) / 1000f
                val k = 1f - beat
                val target = 0.78f + 0.22f * k
                hotLayer.alpha = pulseFadeFrom + (target - pulseFadeFrom) * env
                swell(hotStrips, 1f + 0.18f * k * env)
                startLoop()
            }
            Mode.DONE -> {
                val elapsed = (uptime - doneAt).toFloat()
                // Gentle breath in step with the 1.5 s chime rhythm (<= 1 cycle/s).
                val pulse = 0.5f + 0.5f * sin(elapsed / 1500f * 2f * Math.PI.toFloat())
                val target = 0.82f + 0.18f * pulse
                doneLayer.alpha = pulseFadeFrom + (target - pulseFadeFrom) * env
                swell(doneStrips, 1f + 0.10f * pulse * env)
                startLoop()
            }
            else -> Unit
        }
    }

    private fun swell(strips: List<ImageView>, k: Float) {
        for ((i, s) in strips.withIndex()) {
            when (i) {
                0 -> { s.pivotY = 0f; s.scaleY = k }
                1 -> { s.pivotY = s.height.toFloat(); s.scaleY = k }
                2 -> { s.pivotX = 0f; s.scaleX = k }
                else -> { s.pivotX = s.width.toFloat(); s.scaleX = k }
            }
        }
    }

    private fun resetSwell(strips: List<ImageView>) {
        for (s in strips) { s.scaleX = 1f; s.scaleY = 1f }
    }

    private fun animatorsOn(): Boolean = runCatching {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
    }.getOrDefault(true)

    // ------------------------------------------------------------------ baking (once per theme)

    private fun ensureBuilt() {
        if (built && builtPalette == look.palette) return
        rebuild()
    }

    private fun rebuild() {
        built = true
        builtPalette = look.palette
        val l = look

        // Dim behind strips for DONE (exact EdgeGlow.kt stops: dashboard stays in view).
        val g = l.palette.ground
        val stops = if (l.light) intArrayOf(26, 56, 140) else intArrayOf(41, 72, 153)
        dim.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            IntArray(3) { Color.argb(stops[it], Color.red(g), Color.green(g), Color.blue(g)) },
        )

        beamLayer.removeAllViews()
        beamStrips.clear()
        for (edge in Edge.entries) {
            val strip = makeStrip(edge, l.glowA, l.glowB, l.light, taperEnds = true)
            beamStrips[edge] = strip
            beamLayer.addView(strip, edgeParams(edge))
        }
        beamLayer.addView(beamTrack, LayoutParams(-1, -1))

        hotLayer.removeAllViews()
        hotStrips.clear()
        for (edge in PERIMETER_ORDER) {
            val strip = makeStrip(edge, l.glowAmber, l.glowAmber, l.light)
            hotStrips += strip
            hotLayer.addView(strip, edgeParams(edge))
        }

        doneLayer.removeAllViews()
        doneStrips.clear()
        // Spark's diagonal a -> b mapping around the full perimeter: seamless corners.
        val mid = Themes.mix(l.glowA, l.glowB, 0.5f)
        val diag = listOf(
            Edge.TOP to (l.glowA to mid),
            Edge.BOTTOM to (mid to l.glowB),
            Edge.LEFT to (l.glowA to mid),
            Edge.RIGHT to (mid to l.glowB),
        )
        for ((edge, colors) in diag) {
            val strip = makeStrip(edge, colors.first, colors.second, l.light)
            doneStrips += strip
            doneLayer.addView(strip, edgeParams(edge))
        }
        bevel.restyle(l)
        doneLayer.addView(bevel, LayoutParams(-1, -1))
        syncBeamGeometry()
    }

    private fun makeStrip(edge: Edge, startColor: Int, endColor: Int, light: Boolean, taperEnds: Boolean = false): ImageView {
        val horizontal = edge == Edge.TOP || edge == Edge.BOTTOM
        val len = 256
        val bw = if (horizontal) len else depth
        val bh = if (horizontal) depth else len
        val px = IntArray(bw * bh)
        val hotK = if (light) 0f else 1f
        for (x in 0 until len) {
            val t = x / (len - 1f)
            // Softly dissolve both ends of a single-edge countdown beam so scaling leaves no hard vertical cutoff.
            val endFade = if (taperEnds) {
                val u = (minOf(t, 1f - t) / BEAM_END_TAPER).coerceIn(0f, 1f)
                u * u * (3f - 2f * u)
            } else 1f
            val c0 = if (startColor == endColor) startColor else Themes.mix(startColor, endColor, t)
            for (i in 0 until depth) {
                val (rawAl, hot) = profile(i / dp, hotK)
                val al = rawAl * endFade
                val c = Color.argb(
                    (255 * al).toInt(),
                    whiten(Color.red(c0), hot),
                    whiten(Color.green(c0), hot),
                    whiten(Color.blue(c0), hot),
                )
                if (horizontal) {
                    val row = if (edge == Edge.BOTTOM) depth - 1 - i else i
                    px[row * bw + x] = c
                } else {
                    val col = if (edge == Edge.RIGHT) depth - 1 - i else i
                    px[x * bw + col] = c
                }
            }
        }
        val bmp = Bitmap.createBitmap(px, bw, bh, Bitmap.Config.ARGB_8888)
        return object : ImageView(context) { override fun hasOverlappingRendering() = false }.apply {
            setImageBitmap(bmp)
            scaleType = ImageView.ScaleType.FIT_XY
            if (!light) (drawable as? BitmapDrawable)?.paint?.xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD)
        }
    }

    private fun edgeParams(edge: Edge): LayoutParams = when (edge) {
        Edge.TOP -> LayoutParams(-1, depth, Gravity.TOP)
        Edge.BOTTOM -> LayoutParams(-1, depth, Gravity.BOTTOM)
        Edge.LEFT -> LayoutParams(depth, -1, Gravity.LEFT)
        Edge.RIGHT -> LayoutParams(depth, -1, Gravity.RIGHT)
    }

    private fun layer() = object : FrameLayout(context) { override fun hasOverlappingRendering() = false }
        .apply { clipChildren = false }

    private fun whiten(ch: Int, k: Float) = (ch + (255 - ch) * k).toInt().coerceIn(0, 255)

    /** Subtle 3 dp track and luminous bezel progress filament along the active docked edge. */
    private inner class BeamTrack(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rect = RectF()

        override fun hasOverlappingRendering() = false

        override fun onDraw(c: Canvas) {
            if (mode != Mode.BEAM || width <= 0 || height <= 0) return
            val l = look
            val edge = anchor.beamEdge
            val inset = 12 * dp
            val thick = 3f * dp
            val margin = 2f * dp
            val frac = fraction.coerceIn(0f, 1f)
            val horizontal = edge == Edge.TOP || edge == Edge.BOTTOM
            val w = width.toFloat(); val h = height.toFloat()

            if (horizontal) {
                val y = if (edge == Edge.BOTTOM) h - margin - thick else margin
                val trackLen = (w - 2 * inset).coerceAtLeast(1f)
                rect.set(inset, y, inset + trackLen, y + thick)
                paint.shader = null
                paint.color = l.track
                c.drawRoundRect(rect, thick / 2, thick / 2, paint)

                if (frac > 0f) {
                    val fillLen = (trackLen * frac).coerceAtLeast(thick)
                    val left = when (anchor.h) {
                        -1 -> inset
                        1 -> inset + trackLen - fillLen
                        else -> inset + (trackLen - fillLen) / 2f
                    }
                    rect.set(left, y, left + fillLen, y + thick)
                    paint.shader = LinearGradient(rect.left, y, rect.right, y, l.glowA, l.glowB, Shader.TileMode.CLAMP)
                    paint.alpha = if (paused) 128 else 245
                    c.drawRoundRect(rect, thick / 2, thick / 2, paint)
                    paint.shader = null
                    paint.alpha = 255
                }
            } else {
                val x = if (edge == Edge.RIGHT) w - margin - thick else margin
                val trackLen = (h - 2 * inset).coerceAtLeast(1f)
                rect.set(x, inset, x + thick, inset + trackLen)
                paint.shader = null
                paint.color = l.track
                c.drawRoundRect(rect, thick / 2, thick / 2, paint)

                if (frac > 0f) {
                    val fillLen = (trackLen * frac).coerceAtLeast(thick)
                    val top = inset + (trackLen - fillLen) / 2f
                    rect.set(x, top, x + thick, top + fillLen)
                    paint.shader = LinearGradient(x, rect.top, x, rect.bottom, l.glowA, l.glowB, Shader.TileMode.CLAMP)
                    paint.alpha = if (paused) 128 else 245
                    c.drawRoundRect(rect, thick / 2, thick / 2, paint)
                    paint.shader = null
                    paint.alpha = 255
                }
            }
        }
    }

    /** Crisp 1 dp glass bevel inset 7 dp during Timer Done, matching EdgeGlow.kt. */
    private inner class Bevel(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp }
        private var start = look.glowA
        private var end = look.glowB

        fun restyle(l: TimerLook) {
            start = l.glowA; end = l.glowB
            alpha = if (l.light) 0.30f else 0.20f
            if (width > 0 && height > 0) paint.shader = LinearGradient(0f, 0f, width.toFloat(), height.toFloat(), start, end, Shader.TileMode.CLAMP)
            invalidate()
        }

        override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
            if (w > 0 && h > 0) paint.shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), start, end, Shader.TileMode.CLAMP)
        }

        override fun onDraw(c: Canvas) {
            val i = 7 * dp
            c.drawRoundRect(i, i, width - i, height - i, 10 * dp, 10 * dp, paint)
        }

        override fun hasOverlappingRendering() = false
    }

    companion object {
        const val DEPTH_DP = 88f
        /** Ambient timer countdown peak alpha (0.7 of Spark's full strength, per shared edge-light rules). */
        const val AMBIENT_ALPHA = 0.70f
        /** Dimmed edge light when all timers are paused (keeps remaining length readable, no motion). */
        const val PAUSED_ALPHA = 0.35f
        /** Urgent status light (last 10 s amber, Timer Done) matches Spark's full strength. */
        const val URGENT_ALPHA = 1.0f
        /** Minimum visible strip scale so a nearly-done beam stays anchored to the edge. */
        const val MIN_BEAM_FRAC = 0.04f
        /** Smoothstep end taper fraction on single-edge countdown beams so the draining tip dissolves cleanly. */
        private const val BEAM_END_TAPER = 0.14f

        const val IGNITE_MS = 650L
        const val EXIT_MS = 420L
        const val SWITCH_MS = 240L
        const val YIELD_OUT_MS = 200L
        const val YIELD_IN_MS = 400L

        private val PERIMETER_ORDER = listOf(Edge.TOP, Edge.BOTTOM, Edge.LEFT, Edge.RIGHT)

        /** Shared EdgeGlow.profile: 1.8 dp core, 12 dp glow, 38 dp haze. Pure. */
        fun profile(yDp: Float, hotK: Float): Pair<Float, Float> {
            val core = exp(-(yDp / 1.8f) * (yDp / 1.8f))
            val glow = 0.5f * exp(-(yDp / 12f) * (yDp / 12f))
            val haze = 0.26f * exp(-(yDp / 38f) * (yDp / 38f))
            return (core + glow + haze).coerceAtMost(1f) to core * 0.6f * hotK
        }
    }
}
