/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui.halo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.drawable.BitmapDrawable
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import dev.glassworks.edge.EdgeLights
import dev.glassworks.theme.Themes
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The audio halo's light (NOTES.md, "Halo (resting)"): a pool of the theme's two lights rising from the middle of the
 * bottom edge, a → b left to right, fading out before the corners. It's one baked bitmap (haze, glow and a hot core,
 * baked once per theme) stretched across 96 % of the width; per frame only its alpha, scale and translation change, so
 * RenderThread does the work, as with Spark's strips.
 *
 * - Playing, it breathes with the music's loudness ([level], smoothed: 600 ms attack, 1.8 s release): up to a third
 *   brighter and 18 % taller, never on a beat. A source with no level breathes on a slow fixed cycle.
 * - Paused, the pool draws in to the middle (18 % of the width instead of 48 %) and dims to .35.
 * - It ignites from the middle in 650 ms and goes out in 420 ms, and yields to a higher light ([yielded]: out in 200 ms,
 *   back in 400 ms).
 * - With animations off it's a still band at its resting strength, and it appears and leaves with a short fade.
 *
 * It lives in [EdgeLights], which says when it yields. Main thread.
 */
class HaloLight(context: Context) : FrameLayout(context), EdgeLights.Light {

    enum class State { OFF, PLAYING, PAUSED }

    override val view: View get() = this

    private val dp = resources.displayMetrics.density
    private val pool = strip()
    private val flare = strip()
    private val linear = LinearInterpolator()
    private val dec = DecelerateInterpolator(1.6f)
    private val widthEase = PathInterpolator(0.4f, 0f, 0.2f, 1f)

    var state: State = State.OFF
        private set

    /** The music's loudness now, 0 to 1, or null when the source gives none. Read on the main thread. */
    var level: () -> Float? = { null }

    /** Whether animations run: the system's animator scale, unless a test says. */
    var motion: () -> Boolean = { HaloLight.animatorsOn(context) }

    var now: () -> Long = SystemClock::uptimeMillis

    private var palette: Themes.Palette? = null
    /** The baked pool in the theme now, which the sheet's rim glow reuses; null until [look]. */
    var poolBitmap: Bitmap? = null
        private set
    private var envelope = 0f
    private var lastTick = 0L
    private var igniteUntil = 0L
    private val ticker = Runnable { tick() }

    /** How far the open sheet hides the pool, 0 to 1: the light gathers into the sheet's lit rim as it rises. */
    var gathered = 0f
        set(v) {
            val c = v.coerceIn(0f, 1f)
            if (c == field) return
            field = c
            pool.alpha = strength()
        }

    override var yielded: Boolean = false
        set(v) {
            if (v == field) return
            field = v
            // A fade still running from before the light went out would carry on over this one: it stops either way.
            animate().cancel()
            val target = if (v) 0f else 1f
            if (state == State.OFF) { alpha = target; return }
            if (motion()) animate().alpha(target).setDuration(if (v) YIELD_OUT_MS else YIELD_IN_MS).setInterpolator(dec).start()
            else alpha = target
            schedule()
        }

    init {
        visibility = GONE
        isClickable = false
        isFocusable = false
        clipChildren = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(pool, LayoutParams(0, (POOL_DP * dp).toInt(), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        addView(flare, LayoutParams((FLARE_W_DP * dp).toInt(), (FLARE_H_DP * dp).toInt(), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        flare.alpha = 0f
        flare.translationY = FLARE_H_DP * dp / 2f
    }

    /** The theme's lights: bakes the pool again when the palette changes. */
    fun look(p: Themes.Palette) {
        if (p == palette) return
        palette = p
        val light = !p.darkGround
        val ha = if (light) p.readable(p.a, 3.0) else p.a
        val hb = if (light) p.readable(p.b, 3.0) else p.b
        val hot = if (light) p.readable(Themes.mix(p.a, p.b, 0.5f), 3.0) else Color.WHITE
        val baked = bakePool(ha, hb, light)
        poolBitmap = baked
        pool.setImageBitmap(baked)
        flare.setImageBitmap(bakeFlare(hot))
        val mode = if (light) null else PorterDuffXfermode(PorterDuff.Mode.ADD)
        (pool.drawable as? BitmapDrawable)?.paint?.xfermode = mode
        (flare.drawable as? BitmapDrawable)?.paint?.xfermode = mode
    }

    /** What plays: lights up, changes shape, or goes out. */
    fun show(next: State) {
        if (next == state) return
        val before = state
        state = next
        val anim = motion()
        pool.animate().cancel()
        when {
            next == State.OFF -> {
                removeCallbacks(ticker)
                if (!anim) { visibility = GONE; pool.alpha = 0f; return }
                pool.animate().alpha(0f).scaleX(START_SCALE).setDuration(EXIT_MS).setInterpolator(dec)
                    .withEndAction { if (state == State.OFF) visibility = GONE }.start()
                return
            }
            before == State.OFF -> ignite(anim)
            else -> {
                // Pause or play: the pool's width eases over 600 ms; the strength follows the envelope.
                val sx = widthFor(next)
                if (anim) pool.animate().scaleX(sx).scaleY(heightFor(next)).alpha(strength()).setDuration(WIDTH_MS).setInterpolator(widthEase).start()
                else { pool.scaleX = sx; pool.scaleY = heightFor(next); pool.alpha = strength() }
            }
        }
        schedule()
    }

    private fun ignite(anim: Boolean) {
        visibility = VISIBLE
        animate().cancel() // a yield's fade from before it went out would overwrite this
        alpha = if (yielded) 0f else 1f
        envelope = 0f
        lastTick = now()
        pool.pivotY = pool.height.toFloat().takeIf { it > 0f } ?: (POOL_DP * dp)
        if (!anim) {
            // No sweep and no flare: it simply appears.
            pool.scaleX = widthFor(state); pool.scaleY = heightFor(state); pool.alpha = strength()
            return
        }
        igniteUntil = now() + IGNITE_MS
        pool.scaleX = START_SCALE; pool.scaleY = heightFor(state); pool.alpha = 0f
        // It spreads both ways from the middle, overshooting in strength (×2.1 → ×1).
        pool.animate().scaleX(widthFor(state)).setDuration(IGNITE_MS).setInterpolator(widthEase).start()
        pool.animate().alpha((strength() * 2.1f).coerceAtMost(1f)).setDuration(IGNITE_MS / 4).setInterpolator(linear)
            .withEndAction { pool.animate().alpha(strength()).setDuration(IGNITE_MS * 3 / 4).setInterpolator(dec).start() }.start()
        flare.animate().cancel()
        flare.alpha = 0f
        flare.animate().alpha(1f).setDuration(IGNITE_MS / 4).setInterpolator(linear)
            .withEndAction { flare.animate().alpha(0f).setDuration(IGNITE_MS * 3 / 4).setInterpolator(dec).start() }.start()
    }

    private fun widthFor(s: State) = if (s == State.PAUSED) PAUSED_WIDTH / RESTING_WIDTH else 1f
    private fun heightFor(s: State) = if (s == State.PAUSED) 0.9f else 1f + SWELL * envelope

    /** The pool's alpha: .7 of full strength times k, less what the sheet gathered. */
    private fun strength(): Float {
        val k = when (state) {
            State.OFF -> 0f
            State.PAUSED -> PAUSED_K
            State.PLAYING -> if (motion()) 0.72f + 0.28f * envelope else STILL_K
        }
        return HAL * k * (1f - gathered)
    }

    /** The breathing: a few times a second, the pool eases to where the envelope is (RenderThread interpolates). */
    private fun tick() {
        removeCallbacks(ticker)
        val t = now()
        val dt = (t - lastTick).coerceIn(0, 1_000)
        lastTick = t
        val raw = level()?.coerceIn(0f, 1f) ?: cycle(t)
        val tau = if (raw > envelope) ATTACK_MS else RELEASE_MS
        envelope += (raw - envelope) * (1f - exp(-dt / tau.toFloat()))
        if (t >= igniteUntil) {
            pool.animate().alpha(strength()).scaleY(heightFor(state)).setDuration(TICK_MS).setInterpolator(linear).start()
        }
        // Burn-in: the pool's middle wanders ±24 dp over 10 minutes, too slowly to see.
        pool.translationX = drift(t)
        schedule()
    }

    private fun schedule() {
        removeCallbacks(ticker)
        if (state == State.PLAYING && !yielded && motion() && isAttachedToWindow) postDelayed(ticker, TICK_MS)
    }

    /** The fixed slow cycle for a source that gives no level: 0.1 to 0.6 over 8 s. */
    private fun cycle(t: Long): Float = 0.35f + 0.25f * sin((t % CYCLE_MS) / CYCLE_MS.toFloat() * 2f * PI.toFloat())

    private fun drift(t: Long): Float = DRIFT_DP * dp * sin((t % DRIFT_MS) / DRIFT_MS.toFloat() * 2f * PI.toFloat())

    // The pool's width follows ours, set before the children measure: a layout request from onSizeChanged lands
    // during layout and is dropped, which left the pool 0 px wide on a panel until something else laid it out.
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val pw = (MeasureSpec.getSize(widthMeasureSpec) * RESTING_WIDTH * 2f).toInt()
        pool.layoutParams.width = pw
        pool.pivotX = pw / 2f
        pool.pivotY = POOL_DP * dp
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        lastTick = now()
        schedule()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(ticker)
        super.onDetachedFromWindow()
    }

    override fun hasOverlappingRendering() = false

    private fun strip() = object : ImageView(context) { override fun hasOverlappingRendering() = false }.apply {
        scaleType = ImageView.ScaleType.FIT_XY
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** The flare a start ignites with: an ellipse of the hot colour, half of it below the edge. */
    private fun bakeFlare(hot: Int): Bitmap {
        val w = 96; val h = 48
        val px = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val u = (x - w / 2f) / (w / 2f); val v = (y - h / 2f) / (h / 2f)
            val r = sqrt(u * u + v * v)
            val a = (1f - r).coerceIn(0f, 1f).let { it * it }
            px[y * w + x] = Color.argb((255 * a).toInt(), Color.red(hot), Color.green(hot), Color.blue(hot))
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }

    companion object {
        /** The pool's height (its haze), dp; the bitmap is baked at this height and scaled. */
        const val POOL_DP = 96f
        /** The ellipse's radius each way, as a part of the screen's width. */
        const val RESTING_WIDTH = 0.48f
        const val PAUSED_WIDTH = 0.18f
        /** Ambient lights peak at .7 (edge-light rules). */
        const val HAL = 0.7f
        const val PAUSED_K = 0.35f
        /** Playing with animations off: a still band. */
        const val STILL_K = 0.86f
        const val SWELL = 0.18f
        const val START_SCALE = 2f / 48f
        const val FLARE_W_DP = 440f
        const val FLARE_H_DP = 220f

        const val IGNITE_MS = 650L
        const val EXIT_MS = 420L
        const val WIDTH_MS = 600L
        const val YIELD_OUT_MS = 200L
        const val YIELD_IN_MS = 400L
        const val ATTACK_MS = 600L
        const val RELEASE_MS = 1_800L
        const val TICK_MS = 120L
        const val CYCLE_MS = 8_000L
        const val DRIFT_DP = 24f
        const val DRIFT_MS = 600_000L

        /**
         * Whether animations run: the system's animator duration scale (Developer options, and 0 with Remove
         * animations), read from the setting, since ValueAnimator.areAnimatorsEnabled is API 26 and the legacy build
         * runs on API 23.
         */
        fun animatorsOn(context: Context): Boolean = runCatching {
            android.provider.Settings.Global.getFloat(context.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
        }.getOrDefault(true)

        private const val BW = 384
        private const val BH = 192

        /**
         * The pool, baked: across the bitmap's width the ellipse spans 2 × 48 % of the screen, and its height is
         * [POOL_DP] from the edge (the bottom row) up. Haze (96 dp, peak .8), glow (28 dp, 41 % of the width) and a
         * 2 dp core (38 %), composed over one another; on dark the core whitens toward white-hot.
         */
        fun bakePool(ha: Int, hb: Int, light: Boolean): Bitmap {
            val px = IntArray(BW * BH)
            val hca = if (light) ha else Themes.mix(ha, Color.WHITE, 0.55f)
            val hcb = if (light) hb else Themes.mix(hb, Color.WHITE, 0.55f)
            for (y in 0 until BH) {
                val up = (BH - 1 - y) / (BH - 1f) * POOL_DP // dp above the edge
                for (x in 0 until BW) {
                    val t = x / (BW - 1f)
                    val u = (t - 0.5f) * 2f // -1..1 across the haze's ellipse
                    val haze = 0.8f * falloff(sqrt(u * u + (up / 96f) * (up / 96f)), HAZE)
                    val ug = u * RESTING_WIDTH / 0.41f
                    val glow = falloff(sqrt(ug * ug + (up / 28f) * (up / 28f)), GLOW)
                    val uc = u * RESTING_WIDTH / 0.38f
                    val core = if (uc * uc >= 1f) 0f else (1f - uc * uc) * exp(-(up / 1.2f) * (up / 1.2f))
                    val c = Themes.mix(ha, hb, t)
                    val cc = Themes.mix(hca, hcb, t)
                    // Over-compose haze, then glow, then the core, premultiplied.
                    var r = 0f; var g = 0f; var b = 0f; var a = 0f
                    fun over(col: Int, al: Float) {
                        r = Color.red(col) * al + r * (1 - al); g = Color.green(col) * al + g * (1 - al)
                        b = Color.blue(col) * al + b * (1 - al); a = al + a * (1 - al)
                    }
                    over(c, haze); over(c, glow); over(cc, core)
                    px[y * BW + x] = if (a <= 0.002f) 0 else Color.argb((255 * a).toInt().coerceIn(0, 255),
                        (r / a).toInt().coerceIn(0, 255), (g / a).toInt().coerceIn(0, 255), (b / a).toInt().coerceIn(0, 255))
                }
            }
            return Bitmap.createBitmap(px, BW, BH, Bitmap.Config.ARGB_8888)
        }

        private val HAZE = floatArrayOf(0f, 1f, 0.2f, 0.76f, 0.45f, 0.44f, 0.72f, 0.16f, 1f, 0f)
        private val GLOW = floatArrayOf(0f, 1f, 0.3f, 0.7f, 0.65f, 0.25f, 1f, 0f)

        /** Piecewise-linear falloff along [r] (0 at the middle, 1 at the rim) through (position, value) pairs. */
        fun falloff(r: Float, stops: FloatArray): Float {
            if (r >= 1f) return 0f
            var i = 0
            while (i + 3 < stops.size && r > stops[i + 2]) i += 2
            val r0 = stops[i]; val v0 = stops[i + 1]; val r1 = stops[i + 2]; val v1 = stops[i + 3]
            return v0 + (v1 - v0) * ((r - r0) / (r1 - r0)).coerceIn(0f, 1f)
        }
    }
}
