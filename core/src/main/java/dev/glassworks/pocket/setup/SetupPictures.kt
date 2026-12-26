/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket.setup

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import dev.glassworks.theme.Themes
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter
import dev.glassworks.ui.Motion
import dev.glassworks.ui.OverlayLook
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt

/** The boot animation's plate, isometric: a rounded [w] by [h], its corner [r], from the point [top] under [cx]. */
internal fun plate(cx: Float, top: Float, w: Float = 60f, h: Float = w, r: Float = 9f, into: Path = Path()): Path = into.apply {
    fun x(a: Float, b: Float) = cx + COS30 * (a - b)
    fun y(a: Float, b: Float) = top + (a + b) / 2
    fun to(a: Float, b: Float) = lineTo(x(a, b), y(a, b))
    fun curve(a: Float, b: Float, c: Float, d: Float, e: Float, f: Float) = cubicTo(x(a, b), y(a, b), x(c, d), y(c, d), x(e, f), y(e, f))
    val q = r * 0.4477f
    reset()
    moveTo(x(r, 0f), y(r, 0f)); to(w - r, 0f); curve(w - q, 0f, w, q, w, r)
    to(w, h - r); curve(w, h - q, w - q, h, w - r, h)
    to(r, h); curve(q, h, 0f, h - q, 0f, h - r)
    to(0f, r); curve(0f, q, q, 0f, r, 0f)
    close()
}

internal val COS30 = cos(Math.PI / 6).toFloat()

/** The night behind the setup, with one light in each of two corners: Glassworks' own, then the home's theme's. */
@SuppressLint("ViewConstructor")
internal class SetupSky(context: Context) : View(context) {
    private val dp = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { isDither = true }
    private var a = Glass.SKY
    private var b = Glass.VIOLET
    private var animator: ValueAnimator? = null

    val glow get() = a

    /** How much of its lights is there: without them it's the plain night Android's launch picture has too. */
    var lights = 1f
        set(v) { if (field != v) { field = v; invalidate() } }

    fun light(toA: Int, toB: Int) {
        if (a == toA && b == toB) return
        animator?.cancel()
        if (!Motion.animatorsOn(context) || !isLaidOut) { a = toA; b = toB; invalidate(); return }
        val fromA = a
        val fromB = b
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1_600
            addUpdateListener { val k = it.animatedFraction; a = Themes.mix(fromA, toA, k); b = Themes.mix(fromB, toB, k); invalidate() }
            start()
        }
    }

    override fun onDraw(c: Canvas) {
        c.drawColor(Glass.BG)
        val r = maxOf(330 * dp, minOf(width, height) * 0.85f)
        light(c, -0.06f * width, -0.04f * height, r, a, 0.34f * lights)
        light(c, 1.08f * width, 1.06f * height, r, b, 0.32f * lights)
    }

    private fun light(c: Canvas, x: Float, y: Float, r: Float, color: Int, alpha: Float) {
        paint.shader = RadialGradient(x, y, r, OverlayLook.withAlpha(color, alpha), OverlayLook.withAlpha(color, 0f), Shader.TileMode.CLAMP)
        c.drawCircle(x, y, r, paint)
    }

    override fun onDetachedFromWindow() {
        animator?.end()
        super.onDetachedFromWindow()
    }
}

/** Two rings that spread from under the plates while Glassworks looks for the home. */
@SuppressLint("ViewConstructor")
internal class SetupRings(context: Context) : View(context) {
    private val dp = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Glass.SKY }
    private var phase = 0f
    private var animator: ValueAnimator? = null

    var going = false
        set(v) { if (field != v) { field = v; visibility = if (v) VISIBLE else INVISIBLE; if (v) start() else stop() } }

    init { visibility = INVISIBLE }

    private fun start() {
        if (animator != null || !isAttachedToWindow || !Motion.animatorsOn(context)) return
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1_900
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { phase = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    private fun stop() { animator?.cancel(); animator = null }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); if (going) start() }
    override fun onDetachedFromWindow() { stop(); super.onDetachedFromWindow() }

    override fun onDraw(c: Canvas) {
        if (animator == null) return ring(c, 0.35f) // still, with animations off
        ring(c, phase)
        ring(c, (phase + 0.5f) % 1f)
    }

    private fun ring(c: Canvas, at: Float) {
        val out = 1f - (1f - at) * (1f - at)
        val k = 0.7f + 2.3f * out
        paint.alpha = (153 * (1f - out)).toInt()
        paint.strokeWidth = 1.5f * dp * k
        c.drawOval(width / 2f - 60 * dp * k, height / 2f - 30 * dp * k, width / 2f + 60 * dp * k, height / 2f + 30 * dp * k, paint)
    }

    companion object {
        /** Wide enough for a ring at its widest. */
        const val WIDTH_DP = 370
        const val HEIGHT_DP = 190
    }
}

/** What a choice is, in the brand's own plate: upright for a phone, wide for a wall. 58 dp. */
@SuppressLint("ViewConstructor")
internal class ModePicture(context: Context, wall: Boolean) : View(context) {
    private val u = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val under = if (wall) plate(18f, 19f, 42f, 20f, 6f) else plate(37f, 19f, 20f, 38f, 6f)
    private val over = if (wall) plate(18f, 10f, 42f, 20f, 6f) else plate(37f, 10f, 20f, 38f, 6f)
    private val tint = LinearGradient(8f, 10f, 50f, 42f, intArrayOf(Glass.SKY, Glass.INDIGO, Glass.VIOLET), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
    private val rim = LinearGradient(0f, 10f, 0f, 42f, intArrayOf(0xFFFFFFFF.toInt(), 0x59E0F2FE, 0x99C4B5FD.toInt()), null, Shader.TileMode.CLAMP)

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension((58 * u).toInt(), (58 * u).toInt())

    override fun onDraw(c: Canvas) {
        c.scale(u, u)
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2f
        paint.color = OverlayLook.withAlpha(Glass.TX, 0.3f)
        c.drawPath(under, paint)
        paint.color = 0xFFFFFFFF.toInt()
        paint.style = Paint.Style.FILL
        paint.shader = tint
        paint.alpha = 230
        c.drawPath(over, paint)
        paint.alpha = 255
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.5f
        paint.shader = rim
        c.drawPath(over, paint)
    }
}

/** One dashboard, small, in the row to swipe through. */
@SuppressLint("ViewConstructor")
internal class DashboardCard(context: Context, private val art: OutlineArt, private val wide: Float) : View(context) {
    private val dp = resources.displayMetrics.density
    private val clip = Path()
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    /** A wide one shows more, smaller: a phone's round corners would cut into it. */
    val radius get() = (if (width > height) 13f else 24f) * dp

    var chosen = false
        set(v) {
            if (field == v) return
            field = v
            isSelected = v
            val to = if (v) 1f else SMALL
            val fade = if (v) 1f else FADED
            animate().cancel()
            if (Motion.animatorsOn(context) && isLaidOut) animate().scaleX(to).scaleY(to).alpha(fade).setDuration(350).start()
            else { scaleX = to; scaleY = to; alpha = fade }
            invalidate()
        }

    init {
        scaleX = SMALL; scaleY = SMALL; alpha = FADED
        isFocusable = true
        outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(v: View, o: android.graphics.Outline) = o.setRoundRect(0, 0, v.width, v.height, radius)
        }
        elevation = 10 * dp
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        clip.reset()
        clip.addRoundRect(0f, 0f, w.toFloat(), h.toFloat(), radius, radius, Path.Direction.CW)
    }

    override fun onDraw(c: Canvas) {
        c.save()
        c.clipPath(clip)
        val k = width / wide
        c.scale(k, k)
        art.draw(c, wide, height / k)
        c.restore()
        val w = (if (chosen) 2.5f else 1f) * dp
        rim.strokeWidth = w
        rim.color = if (chosen) Glass.TX else OverlayLook.withAlpha(Glass.TX, 0.14f)
        c.drawRoundRect(w / 2, w / 2, width - w / 2, height - w / 2, radius, radius, rim)
    }

    companion object {
        private const val SMALL = 0.93f
        private const val FADED = 0.6f
    }
}

/** A row that always rests with one card in its middle, and says which ([onChosen]). */
@SuppressLint("ViewConstructor")
internal class CardRow(context: Context, private val cards: List<DashboardCard>, private val cardW: Int, private val cardH: Int, private val onChosen: (Int) -> Unit) :
    HorizontalScrollView(context) {
    private val gap = (14 * resources.displayMetrics.density).toInt()
    private val row = LinearLayout(context).apply { clipToPadding = false; clipChildren = false }
    private val step get() = cardW + gap
    private var flung = false
    var chosen = -1
        private set

    init {
        isHorizontalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
        layoutDirection = LAYOUT_DIRECTION_LTR
        clipChildren = false
        clipToPadding = false
        for ((i, card) in cards.withIndex()) {
            row.addView(card, LinearLayout.LayoutParams(cardW, cardH).apply { if (i > 0) leftMargin = gap })
            card.setOnClickListener { settleOn(i) }
            card.setOnFocusChangeListener { _, has -> if (has) settleOn(i) }
        }
        addView(row, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
    }

    override fun onMeasure(w: Int, h: Int) {
        val side = ((MeasureSpec.getSize(w) - cardW) / 2).coerceAtLeast(0)
        val v = (18 * resources.displayMetrics.density).toInt()
        row.setPadding(side, v, side, v)
        super.onMeasure(w, MeasureSpec.makeMeasureSpec(cardH + 2 * v, MeasureSpec.EXACTLY))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (changed) scrollTo(chosen.coerceAtLeast(0) * step, 0)
    }

    fun choose(i: Int) {
        if (i == chosen || i !in cards.indices) return
        chosen = i
        cards.forEachIndexed { j, card -> card.chosen = i == j }
        onChosen(i)
    }

    /** Where card [i] is within this view, for the way it opens. */
    fun card(i: Int): DashboardCard = cards[i]

    private fun settleOn(i: Int) {
        val at = i.coerceIn(cards.indices)
        choose(at)
        if (Motion.animatorsOn(context)) smoothScrollTo(at * step, 0) else scrollTo(at * step, 0)
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        if (dragging) choose((l / step.toFloat()).roundToInt().coerceIn(cards.indices))
    }

    private var dragging = false

    /** The card in the middle as the finger went down. */
    private var before = 0

    /** One card on for a flick, however far or fast, and the nearest for a slow drag. */
    override fun fling(velocityX: Int) {
        flung = true
        settleOn(if (abs(velocityX) < 400 * resources.displayMetrics.density) (scrollX / step.toFloat()).roundToInt() else if (velocityX > 0) before + 1 else before - 1)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) before = chosen
        return super.onInterceptTouchEvent(ev)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        dragging = ev.actionMasked == MotionEvent.ACTION_MOVE || (dragging && ev.actionMasked != MotionEvent.ACTION_UP && ev.actionMasked != MotionEvent.ACTION_CANCEL)
        flung = false
        val taken = super.onTouchEvent(ev)
        if ((ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) && !flung) settleOn((scrollX / step.toFloat()).roundToInt())
        return taken
    }

    override fun getAccessibilityClassName(): CharSequence = "android.widget.ListView"
}

/**
 * The chosen dashboard on its way from its card to the whole screen: it lies down as the top plate of the stack, and
 * unfolds from there. Everything it draws is [OutlineArt], through one matrix.
 */
@SuppressLint("ViewConstructor")
internal class DashboardLeaf(context: Context, private val art: OutlineArt) : View(context) {
    private val dp = resources.displayMetrics.density
    private val clip = Path()
    private val matrix = Matrix()
    private val tint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    /** Where it is: an affine map from the page's own dp, [h] of them high, with corners of [rx] by [ry] and [glass] over it. */
    class Place(val m: FloatArray, val h: Float, val rx: Float, val ry: Float, val glass: Float) {
        fun to(o: Place, k: Float) = Place(FloatArray(6) { m[it] + (o.m[it] - m[it]) * k }, h + (o.h - h) * k, rx + (o.rx - rx) * k, ry + (o.ry - ry) * k, glass + (o.glass - glass) * k)
    }

    var place: Place? = null
        set(v) { field = v; invalidate() }

    init {
        isClickable = true // a tap on the picture isn't one on what's behind it
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    var arrive = 1f

    private val wide get() = width / dp

    /** In a card at [x], [y], [w] by [h] px, with its corners. */
    fun inCard(x: Float, y: Float, w: Float, h: Float, radius: Float): Place {
        val k = w / wide
        return Place(floatArrayOf(k, 0f, 0f, k, x, y), h / k, radius / k, radius / k, 0f)
    }

    /** As the plate whose top corner is at [cx], [top] px, [side] px along each edge. */
    fun asPlate(cx: Float, top: Float, side: Float): Place {
        val h = height / dp
        return Place(floatArrayOf(COS30 * side / wide, side / 2 / wide, -COS30 * side / h, side / 2 / h, cx, top), h, 0.15f * wide, 0.15f * h, 0.92f)
    }

    fun open() = Place(floatArrayOf(dp, 0f, 0f, dp, 0f, 0f), height / dp, 0f, 0f, 0f)

    override fun onDraw(c: Canvas) {
        val p = place ?: open()
        matrix.setValues(floatArrayOf(p.m[0], p.m[2], p.m[4], p.m[1], p.m[3], p.m[5], 0f, 0f, 1f))
        c.save()
        c.concat(matrix)
        clip.reset()
        clip.addRoundRect(0f, 0f, wide, p.h, p.rx, p.ry, Path.Direction.CW)
        if (p.rx > 0f) c.clipPath(clip)
        art.draw(c, wide, p.h, arrive)
        if (p.glass > 0f) {
            tint.shader = LinearGradient(0f, 0f, wide, p.h, intArrayOf(0xF238BDF8.toInt(), 0xD9818CF8.toInt(), 0xEBA78BFA.toInt()), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
            tint.alpha = (255 * p.glass).toInt()
            c.drawPath(clip, tint)
            tint.shader = RadialGradient(wide * 0.3f, p.h * 0.15f, wide * 0.8f, 0x73FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP)
            c.drawPath(clip, tint)
            rim.color = OverlayLook.withAlpha(0xFFFFFFFF.toInt(), 0.5f * p.glass)
            rim.strokeWidth = 14f
            c.drawPath(clip, rim)
        }
        c.restore()
    }
}

/** The letter for someone's face, in their theme's colors. */
@SuppressLint("ViewConstructor")
internal class SetupFace(context: Context, name: String, private val look: HomeLook) : View(context) {
    private val dp = resources.displayMetrics.density
    private val letter = name.take(1).uppercase()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension((62 * dp).toInt(), (62 * dp).toInt())

    override fun onDraw(c: Canvas) {
        val r = width / 2f
        val top = Themes.mix(look.primary, 0xFFFFFFFF.toInt(), 0.55f)
        paint.shader = LinearGradient(width * 0.2f, 0f, width * 0.8f, height.toFloat(), top, look.primary, Shader.TileMode.CLAMP)
        c.drawCircle(r, r, r, paint)
        paint.shader = null
        paint.color = Themes.Palette(0, 0, Themes.mix(top, look.primary, 0.5f)).ink
        paint.typeface = Inter.typeface(context, Inter.MEDIUM, 25f)
        paint.textSize = 25 * dp
        paint.textAlign = Paint.Align.CENTER
        c.drawText(letter, r, r - (paint.ascent() + paint.descent()) / 2, paint)
    }
}

/** Lets what's in it draw past its edges: the plates float, and the cards cast a shadow. */
internal fun ViewGroup.unclipped() = apply { clipChildren = false; clipToPadding = false }

internal fun FrameLayout.fill() = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
