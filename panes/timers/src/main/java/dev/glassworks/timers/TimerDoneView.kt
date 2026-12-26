/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.timers

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.Choreographer
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.TimerBoard
import dev.glassworks.setup.Backdrop
import dev.glassworks.ui.Bakery
import dev.glassworks.ui.Dither
import dev.glassworks.ui.Inter
import dev.glassworks.assist.Fader
import dev.glassworks.assist.MainTextFit
import dev.glassworks.assist.OrbArt
import dev.glassworks.assist.OrbBakes
import dev.glassworks.assist.OrbBakes.Companion.bitmap
import dev.glassworks.assist.Prebake
import dev.glassworks.assist.ThemedBackdrop
import dev.glassworks.assist.VoicePrefs
import dev.glassworks.theme.Themes
import kotlin.math.sin
import dev.glassworks.i18n.Catalog

private val T = Catalog("timers")

/**
 * "Timer done": adapts to the Assist look picked on the Appearance page:
 * - **Edge glow ([edgeGlow] true):** keeps the dashboard in view behind [TimerEdgeGlow]'s perimeter glow and dim
 *   vignette, showing a floating glass caption card matching `EdgeGlowOverlay`'s caption (`TIMER DONE · 7-minute timer`,
 *   name, still-running summary, and dismiss hint) with a luminous `a → b` accent bar at its base.
 * - **Orb ([edgeGlow] false):** the voice overlay's full-screen stage (90 % [ThemedBackdrop] scrim, glass orb with
 *   ripples, "TIMER DONE", name(s), length, and timers still running).
 *
 * A tap anywhere dismisses it ([TimerBoard.dismissFinished], which also stops the chimes); it also ends by itself
 * 60 s after the last finish. Main thread.
 */
class TimerDoneView(
    context: Context,
    /** The orb's sphere and shine, shared with the critical alert's orb (#118). */
    private val orbs: OrbBakes = OrbBakes(),
) : FrameLayout(context) {

    /** After a tap dismissed it (the overlay refreshes the timers). */
    var onDismissed: (() -> Unit)? = null

    /** Fires when this stage starts showing (true) or finishes hiding (false). */
    var onShowingChanged: ((Boolean) -> Unit)? = null

    private val dp = resources.displayMetrics.density
    private var art = OrbArt(dp)
    private var pick: Themes.Pick? = null
    private var look: TimerLook = TimerLook.DEFAULT
    private var tx = TX; private var mu = MU; private var fa = FA
    private fun px(v: Float) = art.px(v)
    private val interp = PathInterpolator(0.65f, 0f, 0.35f, 1f)
    private val ease: (Float) -> Float = { interp.getInterpolation(it.coerceIn(0f, 1f)) }

    // ---------------------------------------------------------------- Orb stage views

    private val scrim = object : View(context) { override fun hasOverlappingRendering() = false }.apply { background = Backdrop() }
    private val stage = FrameLayout(context).apply { clipChildren = false; clipToPadding = false }
    private val glow = layer()
    private val rings = Array(2) { Ripple(context) }
    private val sphere = layer()
    private val clip = FrameLayout(context).apply {
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) = outline.setOval(0, 0, view.width, view.height)
        }
        clipToOutline = true
    }
    private val core = layer()
    private val shine = layer()
    private val label = text()
    private val main = text()
    private val sub = text()
    private val restHead = text()
    private val rest = text()
    private val restRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
    private val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
    private val hint = text()

    // ---------------------------------------------------------------- Edge glow caption card views

    private val edgeCard = EdgeDoneCard(context)
    private val edgeLabel = text()
    private val edgeMain = text()
    private val edgeRest = text()
    private val edgeHint = text()

    private val vis = Fader(450f, 550f)
    private var active = false
    private var shownAt = 0L
    private var looping = false
    private var baked = false
    private var lastTexts: TimerTexts.DoneTexts? = null
    private val frame = Choreographer.FrameCallback { looping = false; render(SystemClock.uptimeMillis()) }

    /**
     * Edge glow mode: floating caption card over [TimerEdgeGlow]'s perimeter glow instead of the full-screen orb
     * stage. Defaults to false when instantiated standalone; [dev.glassworks.TimerOverlay] sets it from `assistLook`.
     */
    var edgeGlow: Boolean = false
        set(v) {
            if (v == field) return
            field = v
            applyLookMode()
            prebake.check()
        }

    init {
        visibility = View.GONE
        clipChildren = false
        clipToPadding = false
        outlineProvider = null
        isClickable = false
        setOnClickListener { if (active) dismiss() }

        addView(scrim, LayoutParams(-1, -1))
        addView(stage, LayoutParams(px(OrbArt.GLOW_DP), px(OrbArt.GLOW_DP), Gravity.TOP or Gravity.CENTER_HORIZONTAL)
            .apply { topMargin = px(162f - OrbArt.GLOW_DP / 2) })
        fun centred(v: View, sideDp: Float, parent: FrameLayout) = parent.addView(v, LayoutParams(px(sideDp), px(sideDp), Gravity.CENTER))
        centred(glow, OrbArt.GLOW_DP, stage)
        for (r in rings) centred(r, OrbArt.SPHERE_DP, stage)
        centred(sphere, OrbArt.SPHERE_BACK_DP, stage)
        centred(clip, OrbArt.SPHERE_DP - 2, stage)
        centred(core, OrbArt.CORE_DP, clip)
        centred(shine, OrbArt.SPHERE_DP - 2, clip)

        styleLabel(label, AMBER)
        addView(label, LayoutParams(px(840f), -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = px(252f) })

        main.gravity = Gravity.CENTER_HORIZONTAL
        sub.gravity = Gravity.CENTER_HORIZONTAL
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
        sub.typeface = Inter.typeface(context, Inter.REGULAR, 17f)
        sub.setTextColor(MU)
        styleLabel(restHead, FA)
        restHead.text = T("timers.done.still_running")
        styleLabel(rest, MU)
        restRow.addView(restHead, LinearLayout.LayoutParams(-2, -2))
        restRow.addView(rest, LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(14f) })
        column.addView(main, LinearLayout.LayoutParams(px(820f), -2))
        column.addView(sub, LinearLayout.LayoutParams(px(820f), -2).apply { topMargin = px(11f) })
        column.addView(restRow, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(28f) })
        addView(column, LayoutParams(px(820f), -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = px(282f) })

        styleLabel(hint, FA)
        hint.gravity = Gravity.CENTER
        hint.text = TAP_HINT
        addView(hint, LayoutParams(-1, -2, Gravity.BOTTOM).apply { bottomMargin = px(22f) })

        // Edge glow floating caption card (hidden until edgeGlow = true).
        styleLabel(edgeLabel, AMBER)
        edgeMain.gravity = Gravity.CENTER_HORIZONTAL
        edgeMain.setTextColor(TX)
        edgeMain.letterSpacing = -0.02f
        edgeRest.typeface = Inter.typeface(context, Inter.MEDIUM, 11f)
        edgeRest.letterSpacing = 0.12f
        edgeRest.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        edgeRest.setTextColor(MU)
        edgeRest.gravity = Gravity.CENTER_HORIZONTAL
        edgeRest.isAllCaps = true
        edgeRest.maxLines = 2
        edgeRest.ellipsize = TextUtils.TruncateAt.END
        edgeRest.visibility = View.GONE
        styleLabel(edgeHint, FA)
        edgeHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        edgeHint.letterSpacing = 0.12f
        edgeHint.text = TAP_HINT
        edgeCard.addView(edgeLabel, LinearLayout.LayoutParams(-1, -2))
        edgeCard.addView(edgeMain, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(6f) })
        edgeCard.addView(edgeRest, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(10f) })
        edgeCard.addView(edgeHint, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8f) })
        edgeCard.visibility = View.GONE
        addView(edgeCard, LayoutParams(px(EDGE_CARD_MAX_DP), -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            .apply { bottomMargin = px(34f) })
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        prebake.attach()
    }

    /** After the backdrop and the voice orb (1.5 s): nothing needs this until a timer finishes (Orb mode only). */
    private val prebake = Prebake(afterMs = 4_000) { if (!edgeGlow) bake() }

    /** Prepares the orb ahead only while Voice is on ([assist] is its settings file): Assist sets every timer there is. */
    fun prepareWith(assist: SharedPreferences) = VoicePrefs(assist).let { prefs -> prebake.onlyWhile(assist) { prefs.enabled } }

    override fun onDetachedFromWindow() {
        prebake.detach()
        Choreographer.getInstance().removeFrameCallback(frame)
        looping = false
        super.onDetachedFromWindow()
    }

    val showing: Boolean get() = active

    /**
     * A touch screen: a tap dismisses it, and the hint says so. Without touch (the Mirror) nothing can be tapped, so
     * the hint says how it ends instead: by itself, [TimerBoard.DONE_HOLD_MS] after the last timer finished.
     */
    var touch = true
        set(v) {
            if (v != field) {
                field = v
                hint.text = if (v) TAP_HINT else SELF_HINT
                edgeHint.text = if (v) TAP_HINT else SELF_HINT
                isClickable = active && v
                lastTexts?.let(::applyEdgeTexts)
            }
        }

    /** The texts' column: [COLUMN_DP], or the screen less a [GUTTER_DP] each side (the Mirror, 540 dp wide). */
    private var columnPx = px(COLUMN_DP)
    private var edgeCardPx = px(EDGE_CARD_MAX_DP)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        if (w > 0) fit(w, h)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /** Sizes the texts to a screen [screenPx] wide, as the voice overlay does, and fits the name again. */
    private fun fit(screenPx: Int, screenHeightPx: Int) {
        val col = minOf(px(COLUMN_DP), screenPx - 2 * px(GUTTER_DP)).coerceAtLeast(1)
        if (col != columnPx) {
            columnPx = col
            label.layoutParams.width = minOf(px(COLUMN_DP + 20f), col)
            column.layoutParams.width = col
            main.layoutParams.width = col
            sub.layoutParams.width = col
            rest.maxWidth = (col - px(14f) - restHead.paint.measureText(restHead.text.toString().uppercase()).toInt()).coerceAtLeast(1)
            lastTexts?.let { styleMain(main, it.main, columnPx) }
        }
        val cardW = minOf(px(EDGE_CARD_MAX_DP), screenPx - 2 * px(GUTTER_DP)).coerceAtLeast(1)
        val portrait = screenHeightPx > screenPx
        val bottomMargin = px(if (portrait) 120f else 34f)
        val lp = edgeCard.layoutParams as LayoutParams
        if (cardW != edgeCardPx || lp.bottomMargin != bottomMargin) {
            edgeCardPx = cardW
            lp.width = cardW
            lp.bottomMargin = bottomMargin
            lastTexts?.let { styleMain(edgeMain, it.main, (cardW - px(60f)).coerceAtLeast(1)) }
        }
    }

    /** Shows, updates or hides from [TimerBoard.done]; call when timers change and once a second. */
    fun refresh(now: Long = SystemClock.elapsedRealtime()) {
        TimerBoard.expire(now)
        val done = TimerBoard.done
        if (done.isEmpty()) { hide(); return }
        val texts = TimerTexts.done(done, TimerBoard.timers, now)
        if (texts != lastTexts) apply(texts)
        show()
    }

    private fun apply(t: TimerTexts.DoneTexts) {
        lastTexts = t
        label.text = t.label
        styleMain(main, t.main, columnPx)
        main.text = t.main
        sub.text = t.sub
        sub.visibility = if (t.sub.isEmpty()) View.GONE else View.VISIBLE
        rest.text = t.rest
        // Again at each new text, so a new language shows at the next timer that finishes.
        restHead.text = T("timers.done.still_running")
        hint.text = if (touch) TAP_HINT else SELF_HINT
        restRow.visibility = if (t.rest.isEmpty()) View.GONE else View.VISIBLE
        applyEdgeTexts(t)
    }

    private fun applyEdgeTexts(t: TimerTexts.DoneTexts) {
        edgeLabel.text = if (t.sub.isEmpty()) t.label else "${t.label}  ·  ${t.sub}"
        styleMain(edgeMain, t.main, (edgeCardPx - px(60f)).coerceAtLeast(1))
        edgeMain.text = t.main
        edgeRest.text = if (t.rest.isEmpty()) "" else "${T("timers.done.still_running")}  ${t.rest}"
        edgeRest.visibility = if (t.rest.isEmpty()) View.GONE else View.VISIBLE
        edgeHint.text = if (touch) TAP_HINT else SELF_HINT
    }

    private fun applyLookMode() {
        val orbVis = if (edgeGlow) View.GONE else View.VISIBLE
        scrim.visibility = orbVis
        stage.visibility = orbVis
        label.visibility = orbVis
        column.visibility = orbVis
        hint.visibility = orbVis
        edgeCard.visibility = if (edgeGlow) View.VISIBLE else View.GONE
        if (!edgeGlow && active && !baked) bake()
        if (visibility == View.VISIBLE) render(SystemClock.uptimeMillis())
    }

    private fun dismiss() {
        TimerBoard.dismissFinished()
        hide()
        onDismissed?.invoke()
    }

    private fun show() {
        if (active) return
        active = true
        isClickable = touch
        val now = SystemClock.uptimeMillis()
        if (visibility != View.VISIBLE) {
            vis.snap(0f)
            shownAt = now
            visibility = View.VISIBLE
        }
        if (!edgeGlow && !baked) bake()
        vis.set(1f, now)
        onShowingChanged?.invoke(true)
        startLoop()
    }

    private fun hide() {
        if (!active) return
        active = false
        isClickable = false
        vis.set(0f, SystemClock.uptimeMillis())
        onShowingChanged?.invoke(false)
        startLoop()
    }

    private fun startLoop() {
        if (looping || visibility != View.VISIBLE) return
        looping = true
        Choreographer.getInstance().postFrameCallback(frame)
    }

    private fun render(now: Long) {
        val v = vis.update(now, ease)
        if (edgeGlow) {
            edgeCard.alpha = v
            edgeCard.translationY = (1f - v) * 14f * dp
            if (!active && v <= 0f) {
                visibility = View.GONE
                lastTexts = null
                return
            }
            // In edge glow mode we only need frames during fade-in / fade-out (TimerEdgeGlow handles perimeter pulse).
            if (active && v >= 1f) return
            startLoop()
            return
        }

        val t = (now - shownAt).toFloat()
        scrim.alpha = 0.9f * v
        val s = 0.82f + 0.18f * v
        stage.scaleX = s; stage.scaleY = s
        stage.translationY = (1f - v) * 10f * dp
        val pulse = 0.5f + 0.5f * sin(t / 1500f * 2f * Math.PI.toFloat()) // in step with the ripples
        glow.alpha = v * (0.8f + 0.2f * pulse); glow.scaleX = 1.08f + 0.06f * pulse; glow.scaleY = glow.scaleX
        core.alpha = v; core.scaleX = 1.02f + 0.08f * pulse; core.scaleY = core.scaleX
        sphere.alpha = v; shine.alpha = v
        for ((i, r) in rings.withIndex()) r.ripple(((t / RIPPLE_MS + i / 2f) % 1f), v * 0.6f)
        label.alpha = v; column.alpha = v; hint.alpha = v * 0.9f
        if (!active && v <= 0f) {
            visibility = View.GONE
            lastTexts = null
            return
        }
        startLoop()
    }

    /**
     * Takes [p]'s colors: the orb's light, the ripples, the scrim, the edge caption card, and the text. Glassworks dark
     * keeps the onboarding backdrop itself, as the voice overlay does. A new theme bakes the orb again (once it was baked).
     */
    fun theme(p: Themes.Pick) {
        if (pick?.id == p.id && pick?.palette == p.palette) return
        pick = p
        val palette = p.palette
        val light = !palette.darkGround
        look = TimerLook(palette)
        art = OrbArt(dp, palette, light)
        tx = palette.ink
        mu = Themes.mix(tx, palette.ground, 0.35f)
        fa = Themes.mix(tx, palette.ground, 0.58f)
        scrim.background = if (p.id == Themes.DEFAULT.id) Backdrop() else ThemedBackdrop(palette)
        rings[0].tint(palette.a); rings[1].tint(palette.b)
        val labelColor = palette.readable(palette.a, 4.5) // 11.5 sp: small text
        label.setTextColor(labelColor)
        main.setTextColor(tx); sub.setTextColor(mu); rest.setTextColor(mu)
        restHead.setTextColor(fa); hint.setTextColor(fa)

        edgeLabel.setTextColor(labelColor)
        edgeMain.setTextColor(tx)
        edgeRest.setTextColor(mu)
        edgeHint.setTextColor(mu)
        edgeCard.invalidate()

        if (baked) { baked = false; if (!edgeGlow && isAttachedToWindow) bake() }
    }

    private fun bake() {
        if (baked) return
        baked = true
        val art = art // this theme's, even if another is picked while it bakes (that one bakes after)
        val light = pick?.palette?.darkGround == false
        // The orb's light is the timer's own; a dark glass's sphere and shine are shared (OrbBakes), a light one's
        // (a light theme) are baked here.
        Bakery.bake("timer orb", {
            val d = Dither(0x51ED270B)
            listOf(art.glow(OrbArt.Tint.AMBER).bitmap(d), art.core(OrbArt.Tint.AMBER).bitmap(d)) +
                (if (light) listOf(art.sphere().bitmap(d), art.shine().bitmap(d)) else emptyList())
        }) { b ->
            // A bake for a theme that was replaced meanwhile: the newer one's bake (already asked for) wins.
            if (art === this.art) listOf(glow, core, sphere, shine).zip(b).forEach { (view, bmp) -> view.setImageBitmap(bmp) }
        }
        if (!light) orbs.layers(art) { l -> sphere.setImageBitmap(l.sphere); shine.setImageBitmap(l.shine) }
    }

    // ---------------------------------------------------------------- pieces

    private fun layer() = object : ImageView(context) { override fun hasOverlappingRendering() = false }
        .apply { scaleType = ImageView.ScaleType.FIT_XY }

    private fun text() = TextView(context).apply { includeFontPadding = false }

    private fun styleLabel(tv: TextView, color: Int) {
        tv.typeface = Inter.typeface(context, Inter.MEDIUM, 11.5f)
        tv.letterSpacing = 0.14f
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        tv.setTextColor(color)
        tv.gravity = Gravity.CENTER_HORIZONTAL
        tv.setSingleLine(true)
        tv.ellipsize = TextUtils.TruncateAt.END
        // Last: setSingleLine() replaces the transformation method, which is what all-caps is.
        tv.isAllCaps = true
    }

    /** As VoiceOverlay's main text: 36 sp light on up to 2 lines, then 30, then 26 on 3. */
    private fun styleMain(tv: TextView, text: String, width: Int) {
        tv.letterSpacing = -0.02f
        tv.setTextColor(tx)
        val paint = TextPaint(tv.paint)
        fun sizePx(sp: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, resources.displayMetrics)
        fun extra(p: TextPaint) = p.fontMetricsInt.let { 1.2f * p.textSize - (it.descent - it.ascent) }
        val fit = MainTextFit.choose { sp ->
            paint.textSize = sizePx(sp)
            paint.typeface = Inter.typeface(context, Inter.LIGHT, sp)
            StaticLayout.Builder.obtain(text, 0, text.length, paint, width.coerceAtLeast(1))
                .setAlignment(Layout.Alignment.ALIGN_CENTER).setIncludePad(false).setLineSpacing(extra(paint), 1f)
                .build().lineCount
        }
        tv.typeface = Inter.typeface(context, Inter.LIGHT, fit.sizeSp)
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, fit.sizeSp)
        tv.setLineSpacing(extra(tv.paint), 1f)
        tv.maxLines = fit.maxLines
        tv.ellipsize = TextUtils.TruncateAt.END
    }

    /** Floating Edge Glow caption card: theme ground at 86/90%, subtle a/b tint, diagonal rim, luminous bottom accent. */
    private inner class EdgeDoneCard(context: Context) : LinearLayout(context) {
        private val radius = 26 * dp
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp }
        private val box = RectF()
        private val bar = RectF()

        init {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setWillNotDraw(false)
            setPadding(px(30f), px(18f), px(30f), px(22f))
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) =
                    outline.setRoundRect(0, 0, view.width, view.height, radius)
            }
            elevation = 8 * dp
        }

        override fun onDraw(c: Canvas) {
            val l = look
            val w = width.toFloat(); val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            box.set(0.5f * dp, 0.5f * dp, w - 0.5f * dp, h - 0.5f * dp)

            // Ground-matched frosted surface (matching EdgeGlowOverlay's caption).
            fill.shader = null
            fill.color = l.caption
            c.drawRoundRect(box, radius, radius, fill)

            // Subtle ambient theme corner tints inside the card.
            fill.alpha = 255
            fill.shader = RadialGradient(
                w * 0.14f, 0f, w * 0.55f,
                intArrayOf(TimerLook.withAlpha(l.a, if (l.light) 0.12f else 0.13f), TimerLook.withAlpha(l.a, 0f)),
                floatArrayOf(0f, 1f), Shader.TileMode.CLAMP,
            )
            c.drawRoundRect(box, radius, radius, fill)
            fill.shader = RadialGradient(
                w * 0.86f, h, w * 0.55f,
                intArrayOf(TimerLook.withAlpha(l.b, if (l.light) 0.12f else 0.13f), TimerLook.withAlpha(l.b, 0f)),
                floatArrayOf(0f, 1f), Shader.TileMode.CLAMP,
            )
            c.drawRoundRect(box, radius, radius, fill)
            fill.shader = null

            // Diagonal a -> b rim.
            stroke.alpha = 255
            stroke.shader = LinearGradient(
                0f, 0f, w, h,
                intArrayOf(
                    TimerLook.withAlpha(l.glowA, if (l.light) 0.52f else 0.48f),
                    l.captionEdge,
                    TimerLook.withAlpha(l.glowB, if (l.light) 0.48f else 0.44f),
                ),
                floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP,
            )
            c.drawRoundRect(box, radius, radius, stroke)
            stroke.shader = null

            // Luminous a -> b accent bar along the bottom edge of the caption card.
            val inset = 28 * dp
            val barH = 3 * dp
            bar.set(inset, h - barH - 0.5f * dp, w - inset, h - 0.5f * dp)
            fill.shader = LinearGradient(bar.left, bar.top, bar.right, bar.top, l.glowA, l.glowB, Shader.TileMode.CLAMP)
            c.drawRoundRect(bar, barH / 2, barH / 2, fill)
            fill.shader = null
        }
    }

    /** A 1 dp ring around the sphere in one of the theme's lights: scale 1 → 1.85 while fading out. */
    private inner class Ripple(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp; color = AMBER }
        override fun hasOverlappingRendering() = false
        fun tint(c: Int) { paint.color = c or 0xff000000.toInt(); invalidate() }
        override fun onDraw(c: Canvas) = c.drawCircle(width / 2f, height / 2f, width / 2f - dp / 2, paint)
        fun ripple(p: Float, strength: Float) {
            val k = ease(p)
            alpha = (1f - k) * strength
            scaleX = 1f + 0.85f * k; scaleY = scaleX
        }
    }

    companion object {
        private const val RIPPLE_MS = 1500f
        const val COLUMN_DP = 820f
        /** Edge glow floating caption width cap, matching EdgeGlowOverlay. */
        const val EDGE_CARD_MAX_DP = 640f
        /** As the voice overlay's: room each side of the texts on a narrow screen. */
        const val GUTTER_DP = 32f
        val TAP_HINT: String get() = T("timers.done.tap_to_dismiss")
        /** [TimerBoard.DONE_HOLD_MS] in words: how it ends where nothing can be tapped. */
        val SELF_HINT: String get() = T("timers.done.closes_by_itself")
        private val TX = Color.parseColor("#f4f4f5")
        private val MU = Color.parseColor("#a1a1aa")
        private val FA = Color.parseColor("#63636b")
        private val AMBER = Color.parseColor("#fbbf24")
    }
}
