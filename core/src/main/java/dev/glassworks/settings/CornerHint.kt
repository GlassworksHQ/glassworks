/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.animation.ValueAnimator
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.KioskPrefs
import dev.glassworks.theme.Themes
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Glass.Companion.MU
import dev.glassworks.ui.Glass.Companion.TX
import dev.glassworks.ui.Inter
import dev.glassworks.ui.Motion
import dev.glassworks.ui.OverlayLook
import dev.glassworks.ui.SetupLight

/**
 * Teaches the settings gesture once. After setup finishes on a screen that takes a tap, a ring pulses over the
 * top-left corner ([SettingsMenu.CORNER_DP]) and a card beside it says that tapping there five times opens settings.
 * It can be tried right there: a dot fills for each tap ([tapped]). It steps aside while a dialog is open. It stays until Got it, or until the gesture opens the
 * menu, and then never comes back ([due]).
 *
 * A frame without touch (the Mirror) never shows it, since nobody can tap there. Only Got it takes a touch: the rest
 * goes through to the dashboard, taps in the corner included, so the gesture works with the hint up. Main thread only.
 */
class CornerHint(context: Context) : FrameLayout(context) {
    private val g = Glass(context)
    private fun px(v: Float) = g.px(v)

    /** Got it was tapped. */
    var onDismiss: (() -> Unit)? = null

    /** The overlays' theme now: reads [KioskPrefs.overlayPick] by default; a test can supply its own. */
    var theme: () -> Themes.Pick = { KioskPrefs(context).overlayPick }

    private var palette: Themes.Palette? = null
    private var kiosk: KioskPrefs? = null
    private val themeChanged = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key in KioskPrefs.THEME_KEYS) post { applyTheme() }
    }

    private val ring = Ring(context)

    private val gotIt = g.text(15f, Glass.BG, Inter.MEDIUM).apply {
        gravity = Gravity.CENTER
        minHeight = px(48f)
        isClickable = true
        isFocusable = true
        setOnClickListener { onDismiss?.invoke() }
    }

    private val heading = g.text(17f, TX, Inter.MEDIUM)
    private val detail = g.text(14.5f, MU).apply { setLineSpacing(0f, 1.2f) }
    private val dots = Dots(context)
    private val foot = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        addView(dots, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(13f) })
        addView(gotIt, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(9f) })
    }
    private val card = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        // Opaque night glass, as the notifications' cards: it reads the same on a light dashboard and a dark one.
        background = GradientDrawable().apply {
            cornerRadius = 20 * g.dp
            setColor(CARD)
            setStroke(px(1f).coerceAtLeast(1), Color.argb(36, 255, 255, 255))
        }
        elevation = 8 * g.dp
        setPadding(px(20f), px(18f), px(20f), px(13f))
        addView(heading)
        addView(detail, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(6f) })
        addView(foot, LinearLayout.LayoutParams(-1, -2))
    }

    /** On a small panel the card takes less of the dashboard: smaller words, and the dots beside Got it. Null until it's measured. */
    private var small: Boolean? = null

    private fun fit(small: Boolean) {
        if (this.small == small) return
        this.small = small
        heading.textSize = if (small) 15f else 17f
        detail.textSize = if (small) 13f else 14.5f
        card.setPadding(px(if (small) 16f else 20f), px(if (small) 12f else 18f), px(if (small) 10f else 20f), px(if (small) 3f else 13f))
        (detail.layoutParams as LinearLayout.LayoutParams).topMargin = px(if (small) 3f else 6f)
        foot.orientation = if (small) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        foot.gravity = if (small) Gravity.CENTER_VERTICAL else Gravity.NO_GRAVITY
        dots.layoutParams = (if (small) LinearLayout.LayoutParams(0, -2, 1f) else LinearLayout.LayoutParams(-2, -2)).apply { if (!small) topMargin = px(13f) }
        gotIt.layoutParams = LinearLayout.LayoutParams(-2, -2).apply { if (!small) topMargin = px(9f) }
    }

    init {
        // Above the dashboard and the panes' layers (16 dp at most), under the setup screen (20 dp) and the menu (24 dp).
        elevation = 19 * g.dp
        val corner = px(SettingsMenu.CORNER_DP)
        addView(ring, LayoutParams(corner, corner, Gravity.LEFT or Gravity.TOP))
        // Beside the corner, never on it, so it hides nothing the gesture needs. Physical left, as the gesture is.
        addView(card, LayoutParams(-2, -2, Gravity.LEFT or Gravity.TOP).apply {
            leftMargin = corner + px(4f)
            topMargin = px(16f)
            rightMargin = px(16f)
        })
        applyTheme()
        visibility = View.GONE
    }

    /** Takes the active overlay theme and restyles the hint card when it changes. */
    fun applyTheme() {
        val p = runCatching { theme() }.getOrDefault(Themes.DEFAULT).palette
        if (p == palette) return
        palette = p
        val look = OverlayLook(p)
        card.background = GradientDrawable().apply {
            cornerRadius = 20 * g.dp
            setColor(look.glass)
            setStroke(px(1f).coerceAtLeast(1), look.edge)
        }
        heading.setTextColor(look.glassInk)
        detail.setTextColor(look.colors.mu)
        gotIt.setTextColor(look.glass)
        // A finger has 48 dp; what's white of it is lower.
        gotIt.background = InsetDrawable(GradientDrawable().apply { cornerRadius = 999f; setColor(look.glassInk) }, 0, px(5f), 0, px(5f))
        // An inset is a background's padding too, so the button's own comes after it, every time.
        gotIt.setPadding(px(18f), px(15f), px(18f), px(15f))
        dots.theme(look)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        applyTheme()
        kiosk = runCatching { KioskPrefs(context) }.getOrNull()?.also { it.registerListener(themeChanged) }
    }

    override fun onDetachedFromWindow() {
        kiosk?.unregisterListener(themeChanged)
        kiosk = null
        super.onDetachedFromWindow()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val small = width < px(SMALL_DP)
        fit(small)
        // A long line wraps at a comfortable width on a wide screen, and within the screen on a phone.
        val most = px(if (small) CARD_SMALL_DP else CARD_MAX_DP)
        (card.layoutParams as LayoutParams).width = if (width - px(SettingsMenu.CORNER_DP) - px(20f) > most) most else -1
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    val isShowing: Boolean get() = visibility == View.VISIBLE

    /** The light setup ended in: the ring glows in it, and the dots are its first color, pale. */
    var light: SetupLight = SetupLight.BRAND
        set(v) { field = v; ring.color = v.a; dots.color = v.a }

    /** The corner was tapped, for the [n]th time in a row (0: somewhere else): a dot fills for each, and the ring says it felt it. */
    fun tapped(n: Int) {
        if (!isShowing) return
        dots.filled = n
        if (n > 0) ring.felt()
        // They count for so long from the first of them on.
        if (n <= 1) removeCallbacks(startOver)
        if (n == 1) postDelayed(startOver, SettingsMenu.CORNER_WINDOW_MS)
    }

    private val startOver = Runnable { dots.filled = 0 }

    /** How many of its dots are full (tests). */
    val filled: Int get() = dots.filled

    /** Shows it (the ring pulses a few times, then rests), or hides it. [softly]: it fades in. */
    fun show(on: Boolean, softly: Boolean = false) {
        if (on) {
            applyTheme()
            heading.text = TITLE
            detail.text = DETAIL
            gotIt.text = settingsText("settings.hint.dismiss")
        }
        if (on == isShowing) return
        visibility = if (on) View.VISIBLE else View.GONE
        removeCallbacks(startOver)
        dots.filled = 0
        animate().cancel()
        alpha = 1f
        if (on && softly && Motion.animatorsOn(context)) { alpha = 0f; animate().alpha(1f).setDuration(COMES_MS).start() }
        if (on) ring.pulse() else ring.stop()
    }

    /** One for each tap it takes. */
    private class Dots(context: Context) : View(context) {
        private val dp = resources.displayMetrics.density
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f * dp; color = Color.argb(85, 255, 255, 255) }
        private val full = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = pale(Glass.SKY) }

        private var lightGlass = false
        private var lightAccent = Glass.SKY

        var color = Glass.SKY
            set(v) { field = v; full.color = if (lightGlass) lightAccent else pale(v); invalidate() }

        fun theme(look: OverlayLook) {
            lightGlass = look.light
            lightAccent = look.glassAccent
            line.color = if (look.light) OverlayLook.withAlpha(look.glassInk, 0.35f) else Color.argb(85, 255, 255, 255)
            full.color = if (look.light) look.glassAccent else pale(color)
            invalidate()
        }

        private fun pale(c: Int) = SetupLight.mix(c, Color.WHITE, .55f)

        var filled = 0
            set(v) { if (field != v) { field = v; invalidate() } }

        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

        /** As wide as its dots, or as it's told: on a small panel it takes the row's rest, and Got it stands at its end. */
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
            setMeasuredDimension(resolveSize(((SIZE + (SettingsMenu.CORNER_TAPS - 1) * STEP) * dp).toInt(), widthMeasureSpec), (SIZE * dp).toInt())

        override fun onDraw(canvas: Canvas) {
            for (i in 0 until SettingsMenu.CORNER_TAPS) {
                val x = (SIZE / 2 + STEP * i) * dp
                val r = SIZE / 2 * dp
                if (i < filled) canvas.drawCircle(x, r, r, full)
                else canvas.drawCircle(x, r, r - line.strokeWidth / 2, line)
            }
        }

        private companion object {
            const val SIZE = 11f
            const val STEP = 20f
        }
    }

    /** The ring over the corner: a thin white line with a glow of the home's color, and a few pulses that grow out of it. */
    private class Ring(context: Context) : View(context) {
        private val dp = resources.displayMetrics.density
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f * dp; color = Color.argb(217, 255, 255, 255) }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val wave = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f * dp }
        private var phase = -1f
        private var anim: ValueAnimator? = null

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            glows()
        }

        var color = Glass.SKY
            set(v) { field = v; glows() }

        /** Brightest at the line, gone a little way in and out of it. */
        private fun glows() {
            if (width == 0) return
            val out = (RING_DP + GLOW_DP) * dp
            fun at(a: Int) = SetupLight.fade(color, a / 255f)
            haze.shader = RadialGradient(width / 2f, height / 2f, out, intArrayOf(at(18), at(28), at(120), at(0)), floatArrayOf(0f, .45f, RING_DP / (RING_DP + GLOW_DP), 1f), Shader.TileMode.CLAMP)
            fill.color = SetupLight.fade(color, 0f)
            wave.color = SetupLight.mix(color, Color.WHITE, .45f)
            invalidate()
        }

        private val haze = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val r = RING_DP * dp
            canvas.drawCircle(cx, cy, r + GLOW_DP * dp, haze)
            if (fill.alpha > 0) canvas.drawCircle(cx, cy, r, fill)
            canvas.drawCircle(cx, cy, r, stroke)
            if (phase >= 0f) {
                wave.alpha = (255 * (1f - phase)).toInt()
                canvas.drawCircle(cx, cy, r + (minOf(cx, cy) - r) * phase, wave)
            }
        }

        /** A few pulses, then the ring rests: nothing keeps drawing on the dashboard. */
        fun pulse() {
            stop()
            anim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 1_400
                repeatCount = PULSES - 1
                addUpdateListener { phase = it.animatedValue as Float; invalidate() }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) { phase = -1f; invalidate() }
                })
                start()
            }
        }

        private var glow: ValueAnimator? = null

        /** A finger was on it. */
        fun felt() {
            glow?.cancel()
            fun at(v: Float) { fill.alpha = (130 * v).toInt(); invalidate() }
            glow = ValueAnimator.ofFloat(1f, 0f).apply { duration = 380; addUpdateListener { at(it.animatedValue as Float) }; start() }
        }

        fun stop() {
            glow?.cancel()
            anim?.cancel()
            anim = null
            phase = -1f
        }
    }

    companion object {
        val TITLE: String get() = settingsText("settings.hint.title")
        val DETAIL: String get() = settingsText("settings.hint.detail")
        private const val CARD_MAX_DP = 320f

        /** A screen narrower than this is a small panel's or a phone's. */
        private const val SMALL_DP = 600f
        private const val CARD_SMALL_DP = 264f
        private const val RING_DP = 22f
        private const val GLOW_DP = 9f
        private const val PULSES = 4
        private val CARD = Color.parseColor("#14161e")

        /**
         * Whether the hint shows now. [touch]: the screen takes a tap. [armed]: setup finished and the hint hasn't been
         * dismissed (KioskPrefs.cornerHintArmed). [covered]: something sits over the dashboard (setup, the loading
         * screen, the menu, a test's dashboard), so it waits until that is gone.
         */
        fun due(touch: Boolean, armed: Boolean, covered: Boolean): Boolean = touch && armed && !covered

        /** Setup's last plate has just become the dashboard: for so long nothing comes over it. */
        const val DASHBOARD_ALONE_MS = 2_500L
        private const val COMES_MS = 300L

        /** What's left of that, [ms] after setup went (null: it wasn't there). */
        fun waits(ms: Long?): Long = if (ms == null) 0L else (DASHBOARD_ALONE_MS - ms).coerceAtLeast(0L)
    }
}
