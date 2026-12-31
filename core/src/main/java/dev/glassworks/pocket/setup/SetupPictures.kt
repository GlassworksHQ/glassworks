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
import android.graphics.RectF
import android.graphics.Shader
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import dev.glassworks.dashboard.HomeLook
import dev.glassworks.dashboard.OutlineArt
import dev.glassworks.setup.SetupLamp
import dev.glassworks.setup.StageShape
import dev.glassworks.theme.Themes
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter
import dev.glassworks.ui.Motion
import dev.glassworks.ui.OverlayLook
import dev.glassworks.ui.PlateStack
import dev.glassworks.ui.SetupLight
import dev.glassworks.welcome.WelcomeMotion
import dev.glassworks.welcome.WelcomeScene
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

/** Pocket uses the same lamp as the wall setup. Its line follows the plates, above the words on a phone. */
@SuppressLint("ViewConstructor")
internal class SetupSky(context: Context) : FrameLayout(context) {
    private val dp = resources.displayMetrics.density
    val lamp = SetupLamp(context)
    private lateinit var shape: StageShape
    private var travel: ValueAnimator? = null
    private var target: StageShape.Lamp? = null
    private var length = 0f

    init {
        lamp.into(this)
        lamp.place(0f, 0f, shows = 0f)
    }

    /** The launch picture starts on plain night. The wash comes through before the lamp's line appears. */
    var lights: Float
        get() = lamp.lit
        set(v) = lamp.turn(v)

    /** True when the current scene needs to be placed again, without flying in from the old size. */
    fun room(beside: Boolean): Boolean {
        if (width <= 0 || height <= 0) return false
        val w = width / dp
        val h = height / dp
        val resized = ::shape.isInitialized
        if (resized && shape.width == w && shape.height == h && shape.over == !beside) return false
        travel?.cancel()
        travel = null
        shape = StageShape.pocket(w, h, resources.configuration.fontScale, beside)
        val end = shape.lampEnd
        length = end.width * dp
        lamp.place(end.x * dp, end.y * dp, length, shows = 0f)
        lamp.glass(width.toFloat(), height.toFloat(), shape)
        target = null
        return resized
    }

    /** The welcome leaves room under its mark, even when the first line wraps. */
    fun welcome(over: WelcomeScene, foot: Float, still: Boolean) {
        if (!::shape.isInitialized) return
        val end = shape.lampEnd
        val y = over.lampY(end.y * dp, foot)
        move(y?.let { end.copy(y = it / dp) }, if (still || y == null) 0L else 1_100L)
    }

    /** [bottom] and [limit] are the lower edge of the plates and the top of the words, in pixels. */
    fun under(x: Float, bottom: Float, limit: Float, foot: Float, level: Float, visible: Boolean, ms: Long) {
        if (!::shape.isInitialized) return
        // A bars update can already be taking it to the right spot when a turn settles the plates.
        if (ms == 0L) finishTravel()
        val line = shape.lamp
        val y = if (shape.over) minOf(bottom / dp + 38f, limit / dp - 18f) else minOf(line.y, foot / dp - 12f)
        val room = !shape.over || y >= bottom / dp + 12f
        if (visible && room) move(line.copy(x = x / dp, y = y), ms) else move(null, minOf(ms, 180L))
        if (lamp.level != level) lamp.level(level, if (ms > 0) 550L else 0L)
    }

    private fun move(to: StageShape.Lamp?, ms: Long) {
        if (to == target) return
        travel?.cancel()
        travel = null
        target = to
        val x = lamp.x
        val y = lamp.y
        val from = lamp.shows
        val show = if (to == null) 0f else 1f
        val a = if (to == null) x else to.x * dp
        val b = if (to == null) y else to.y * dp
        val start = length
        val end = if (to == null) start else to.width * dp
        fun place(t: Float, shows: Float) {
            length = start + (end - start) * t
            lamp.place(x + (a - x) * t, y + (b - y) * t, length, shows)
        }
        if (ms == 0L || !isAttachedToWindow || !lamp.awake || !Motion.animatorsOn(context)) return place(1f, show)
        // As on the panel, only the wash crosses the words. The line goes out here and comes on there.
        val crosses = shape.over && abs(y - b) > 90 * dp
        travel = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (crosses) 980L else ms
            interpolator = LinearInterpolator()
            addUpdateListener {
                val k = it.animatedFraction
                if (crosses) {
                    val time = k * duration
                    val away = 1f - WelcomeMotion.part(time, 0f, 170f)
                    val here = PlateStack.OUT.getInterpolation(WelcomeMotion.part(time, 500f, 980f))
                    place(PlateStack.IN_OUT.getInterpolation(WelcomeMotion.part(time, 0f, 600f)), from * away + show * here)
                } else {
                    place(PlateStack.SETTLE.getInterpolation(k).coerceAtMost(1f), from + (show - from) * WelcomeMotion.smooth(k))
                }
            }
            start()
        }
    }

    fun screen(on: Boolean) {
        lamp.awake = on
        if (on) lamp.retry() else finishTravel()
    }

    private fun finishTravel() {
        travel?.end()
        travel = null
    }

    override fun onDetachedFromWindow() {
        finishTravel()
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

    /** Where the page is: the rim goes around it, not over it. */
    val page = RectF()

    /** The page's corners, only as round as its menu and the first letters of its lines leave room for at this size. */
    val radius get() = minOf(CORNER * page.width() / wide, 24 * dp)
    private val rimWidth get() = (if (chosen) RIM else 1f) * dp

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
            invalidateOutline()
            invalidate()
        }

    init {
        scaleX = SMALL; scaleY = SMALL; alpha = FADED
        isFocusable = true
        outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(v: View, o: android.graphics.Outline) {
                val w = rimWidth
                o.setRoundRect((page.left - w).toInt(), (page.top - w).toInt(), (page.right + w).toInt(), (page.bottom + w).toInt(), radius + w)
            }
        }
        elevation = 10 * dp
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        page.set(RIM * dp, RIM * dp, w - RIM * dp, h - RIM * dp)
        clip.reset()
        clip.addRoundRect(page, radius, radius, Path.Direction.CW)
    }

    override fun onDraw(c: Canvas) {
        c.save()
        c.clipPath(clip)
        val k = page.width() / wide
        c.translate(page.left, page.top)
        c.scale(k, k)
        art.draw(c, wide, page.height() / k)
        c.restore()
        val w = rimWidth
        rim.strokeWidth = w
        rim.color = if (chosen) Glass.TX else OverlayLook.withAlpha(Glass.TX, 0.14f)
        c.drawRoundRect(page.left - w / 2, page.top - w / 2, page.right + w / 2, page.bottom + w / 2, radius + w / 2, radius + w / 2, rim)
    }

    companion object {
        private const val SMALL = 0.93f
        private const val FADED = 0.6f
        private const val RIM = 2.5f
        /** In dp of the page: a line starts 12 from its edge. */
        private const val CORNER = 22f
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
internal class DashboardLeaf(context: Context, private val art: OutlineArt, light: SetupLight = SetupLight.BRAND) : View(context) {
    private val dp = resources.displayMetrics.density
    private val clip = Path()
    private val matrix = Matrix()
    private val tint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glass = intArrayOf(SetupLight.fade(light.a, .95f), SetupLight.fade(light.middle, .85f), SetupLight.fade(light.b, .92f))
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
            tint.shader = LinearGradient(0f, 0f, wide, p.h, glass, floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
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
