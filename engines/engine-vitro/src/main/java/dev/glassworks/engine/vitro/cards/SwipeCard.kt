/* SPDX-License-Identifier: MIT
 *
 * Ported from swipe-card (bramkragten/swipe-card, tag v5.0.0, MIT) with Swiper 6's pagination (MIT, Copyright (c)
 * Vladimir Kharlampidi). The licence text is in THIRD-PARTY-NOTICES.md and LICENSES/MIT.txt.
 * Changes: rewritten in Kotlin for Vitro's native views. */

package dev.glassworks.engine.vitro.cards

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.primaryMetrics
import dev.glassworks.engine.vitro.compat.VitroSupport
import dev.glassworks.engine.vitro.ui.guardedRunnable
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.runGuarded

/**
 * `custom:swipe-card`: its cards side by side in a Swiper pager, one page (or `slidesPerView`) at a time. The pager is as
 * tall as its tallest card, each card keeps its own height at the top, and the pagination (bullets or `1 / 3`) floats
 * over the bottom, as Swiper 6 draws them. Swipe and `autoplay` change the page; `reset_after` goes back to the
 * first one. Only the parameters [dev.glassworks.engine.vitro.compat.VitroSupport.SWIPE_CARD_PARAMETERS] lists reach
 * here natively.
 */
class SwipeCardView(private val ctx: VitroCardContext, private val config: CardConfig, build: CardBuilder) : ViewGroup(ctx.context) {
    private val params: JSONObject = config.raw.optJSONObject("parameters") ?: JSONObject()
    private val slides: List<View> = config.childCards.map(build)
    private val perView: Float = (params.opt("slidesPerView") as? Number)?.toFloat()?.takeIf { it > 0f } ?: 1f
    private val space: Float = (params.opt("spaceBetween") as? Number)?.toFloat() ?: 0f
    private val centered = params.optBoolean("centeredSlides", false)
    private val loop = params.optBoolean("loop", false)
    private val speedMs = (params.opt("speed") as? Number)?.toLong() ?: 300L
    private val pagination: String? = if (params.has("pagination")) {
        (params.opt("pagination") as? JSONObject)?.optString("type", "bullets")?.ifEmpty { "bullets" } ?: "bullets"
    } else null
    private val clickable = (params.opt("pagination") as? JSONObject)?.optBoolean("clickable", false) == true
    private val initial: Int = (config.raw.opt("start_card") as? Number)?.toInt()?.minus(1)
        ?: (params.opt("initialSlide") as? Number)?.toInt() ?: 0
    private val autoplayMs: Long? = when (val a = params.opt("autoplay")) {
        is JSONObject -> (a.opt("delay") as? Number)?.toLong() ?: 3000L
        true -> 3000L
        else -> null
    }
    // A zero delay disables reset, including a number entered as text.
    private val resetAfterMs = when (val seconds = config.raw.opt("reset_after")) {
        is Number -> seconds.toDouble()
        is String -> seconds.trim().toDoubleOrNull()
        else -> null
    }?.takeUnless { it == 0.0 }?.let { (it * 1000).toLong().coerceAtLeast(0) }

    private var index = 0
    /** Drag offset in px while a finger moves the pager. */
    private var drag = 0f
    private var animated = 0f
    private var anim: ValueAnimator? = null
    private var slideW = 0f
    private val touchSlop = ViewConfiguration.get(ctx.context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var dragging = false
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ctx.theme.primaryTextColor
        textSize = ctx.scaledSp(14f) * ctx.dp
        cssTypeface = VitroFonts.typeface(ctx.context, 400, ctx.scaledSp(14f))
        textAlign = Paint.Align.CENTER
    }
    private val counterCenter = textPaint.primaryMetrics().let { (it.ascent + it.descent) / 2f }

    /** The pagination's text line, 1.6 of its font's size, ends 10 px above the bottom; the bullets stand on its baseline. */
    private val baseline: Float get() = height - 10f * ctx.dp - 1.6f * textPaint.textSize / 2f - counterCenter
    private val autoplay = guardedRunnable("tick") { turn() }
    private val reset = guardedRunnable("tick") { if (index != clampIndex(initial)) stopAutoplay(); goTo(clampIndex(initial), true) }

    /** A swipe, a bullet or a reset stopped autoplay (until the card is attached again). */
    private var autoplayStopped = false

    init {
        slides.forEach { addView(it) }
        index = clampIndex(initial)
        setWillNotDraw(false)
    }

    /** Swiper's snap points: one per slide with `loop`, else up to the one with the last slide against the end. */
    private fun pages(): Int = when {
        slides.isEmpty() -> 0
        loop || centered -> slides.size
        else -> ceil(lastShift).toInt() + 1
    }

    /** The last page's place without `loop`, in steps: 1.5 for three slides at `slidesPerView: 1.5`. */
    private val lastShift: Float get() = if (centered) slides.size - 1f else (slides.size - perView).coerceAtLeast(0f)

    /** Where page [i] starts, px from the first one. */
    private fun shift(i: Int): Float = (if (loop) i.toFloat() else min(i.toFloat(), lastShift)) * step()

    /**
     * The page a finger that moved [diff] px and let go after [ms] turns to (Swiper's `onTouchEnd`, one card a group):
     * within `longSwipesMs` (300) the next card that way however short the swipe, later the nearer one (`longSwipesRatio`
     * 0.5). [clampIndex] brings it into the pages; with `loop` it stays within Swiper's copies of the cards at the ends.
     */
    private fun pageAfter(diff: Float, ms: Long): Int {
        val at = (shift(index) - drag - animated) / step()
        val card = floor(at).toInt()
        val target = if (ms > 300) card + (if (diff < 0 && at - card >= 0.5f || diff > 0 && at - card > 0.5f) 1 else 0)
        else if (diff < 0) card + 1 else card
        return if (loop) target.coerceIn(-min(ceil(perView).toInt(), slides.size), slides.size) else clampIndex(target)
    }

    private fun clampIndex(i: Int): Int = if (pages() == 0) 0 else if (loop) i.mod(slides.size) else i.coerceIn(0, pages() - 1)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val gap = space * ctx.dp
        slideW = (w - gap * (perView - 1)) / perView
        var h = 0
        for (s in slides) {
            if (s.visibility == GONE) continue
            s.measure(MeasureSpec.makeMeasureSpec(slideW.roundToInt().coerceAtLeast(0), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            h = max(h, s.measuredHeight)
        }
        setMeasuredDimension(w, if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(heightMeasureSpec) else h)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = place()

    private fun step(): Float = slideW + space * ctx.dp

    private fun place() {
        val n = slides.size
        if (n == 0) return
        val origin = (if (centered) (width - slideW) / 2f else 0f) + drag + animated
        for ((i, s) in slides.withIndex()) {
            var x = origin + i * step() - shift(index)
            // With `loop`, each slide sits where it can be seen, as one of Swiper's copies does: less than a step left of
            // the pager, or anywhere right of that.
            if (loop && step() > 0f) x -= (ceil((x + step()) / (n * step())) - 1f) * n * step()
            val left = if (pageRtl(this)) width - x.roundToInt() - s.measuredWidth else x.roundToInt()
            s.layout(left, 0, left + s.measuredWidth, s.measuredHeight)
        }
    }

    // Swiper starts the delay on touchEnd, even when a slide handled the touch.
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val handled = super.dispatchTouchEvent(ev)
        if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) scheduleReset()
        return handled
    }

    private fun scheduleReset() {
        val delay = resetAfterMs ?: return
        removeCallbacks(reset)
        if (isAttachedToWindow && index != clampIndex(initial)) postDelayed(reset, delay)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = ev.x; downY = ev.y; dragging = false; removeCallbacks(reset) }
            MotionEvent.ACTION_MOVE -> if (!dragging && abs(ev.x - downX) > touchSlop && abs(ev.x - downX) > abs(ev.y - downY)) {
                startDrag()
                parent?.requestDisallowInterceptTouchEvent(true)
            }
        }
        return dragging
    }

    @Suppress("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = ev.x; downY = ev.y; return true }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && abs(ev.x - downX) > touchSlop) startDrag()
                if (dragging) {
                    drag = resisted(moved(ev))
                    place()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    val target = pageAfter(moved(ev), ev.eventTime - ev.downTime)
                    animated += drag
                    drag = 0f
                    goTo(target, true)
                } else if (ev.actionMasked == MotionEvent.ACTION_UP && clickable && pagination == "bullets") {
                    bulletAt(ev.x, ev.y)?.let { if (it != index) stopAutoplay(); goTo(it, true) }
                }
                dragging = false
            }
        }
        return true
    }

    /** How far the finger went toward the cards before this one: right, or left where the page runs from the right (`dir="rtl"`). */
    private fun moved(ev: MotionEvent): Float = if (pageRtl(this)) downX - ev.x else ev.x - downX

    /** The finger starts to slide the pager, from where it is, also on its way to a page (Swiper's `sliderFirstMove`). */
    private fun startDrag() {
        dragging = true
        anim?.cancel()
        stopAutoplay()
    }

    /** [d] px of a finger's way, held back past the first and the last page (`resistanceRatio: 0.85`, on CSS px). */
    private fun resisted(d: Float): Float {
        if (loop) return d
        val at = animated + d
        val first = shift(index)
        val last = first - lastShift * step()
        fun over(px: Float) = ((px / ctx.dp).pow(0.85f) - 1f) * ctx.dp
        return when {
            d > 0 && at > first -> first + over(at - first) - animated
            d < 0 && at < last -> last - over(last - at) - animated
            else -> d
        }
    }

    /** Turns to [target]; with `loop` one past either end, whose way there is the short one round. */
    private fun goTo(target: Int, animate: Boolean) {
        val next = clampIndex(target)
        anim?.cancel()
        val from = animated + shift(if (loop) target else next) - shift(index)
        if (index != next) {
            index = next
            scheduleReset()
        }
        if (!animate || !isAttachedToWindow) {
            animated = 0f
            place()
            invalidate()
            return
        }
        anim = ValueAnimator.ofFloat(from, 0f).apply {
            duration = speedMs
            interpolator = PathInterpolator(0.25f, 0.1f, 0.25f, 1f) // CSS `ease`, a transition's default
            addUpdateListener { a -> runGuarded("frame") { animated = a.animatedValue as Float; place(); invalidate() } }
            start()
        }
    }

    /** Autoplay's turn, and the wait for the next one from its end (`waitForTransition`). */
    private fun turn() {
        goTo(if (loop || index < pages() - 1) index + 1 else 0, true)
        scheduleAutoplay(speedMs)
    }

    /** Swiper's autoplay stops on interaction by default (`disableOnInteraction: true`): a swipe, not a tap. */
    private fun stopAutoplay() {
        removeCallbacks(autoplay)
        autoplayPosted = false
        autoplayStopped = true
    }

    /** Whether the next autoplay page turn is posted (tests: nothing is while the card isn't shown). */
    internal var autoplayPosted = false
        private set

    /**
     * Autoplay turns the page only while the card is shown: hidden (a cached view behind another, HA's frontend in
     * front, the screen off) it waits, and as it shows the current page gets its full time again.
     */
    private fun scheduleAutoplay(turning: Long = 0) {
        removeCallbacks(autoplay)
        autoplayPosted = false
        if (!isShown) return
        autoplayMs?.let {
            postDelayed(autoplay, it + turning)
            autoplayPosted = true
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        autoplayStopped = false
        scheduleAutoplay()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        // Shown again: the wait starts over (Swiper's autoplay isn't owed the turns it missed). Not on every change while
        // shown, which would push the next turn back.
        if (!isAttachedToWindow || autoplayMs == null || autoplayStopped) return
        if (!isShown) {
            removeCallbacks(autoplay)
            autoplayPosted = false
        } else if (!autoplayPosted) {
            scheduleAutoplay()
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(autoplay)
        autoplayPosted = false
        removeCallbacks(reset)
        anim?.cancel()
    }

    /** Swiper's bullets: 8 px dots 8 px apart, centered; the current one in the theme color. */
    private fun bulletX(i: Int, count: Int): Float {
        val dot = 8f * ctx.dp
        val pitch = 16f * ctx.dp
        val total = count * pitch
        val x = (width - total) / 2f + i * pitch + (pitch - dot) / 2f + dot / 2f
        return if (pageRtl(this)) width - x else x
    }

    private fun bulletAt(x: Float, y: Float): Int? {
        val count = pages()
        if (count == 1 || abs(y - (baseline - 4f * ctx.dp)) > 12f * ctx.dp) return null
        return (0 until count).minByOrNull { abs(bulletX(it, count) - x) }?.takeIf { abs(bulletX(it, count) - x) <= 8f * ctx.dp }
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val count = pages()
        if (count == 0) return
        when (pagination) {
            // `.swiper-pagination-bullet:only-child { display: none }`.
            "bullets" -> if (count > 1) {
                val theme = ThemeResolver.parseColor(ctx.theme.vars["swiper-pagination-color"] ?: ctx.theme.vars["swiper-theme-color"]) ?: ctx.theme.primaryColor
                val cy = baseline - 4f * ctx.dp
                for (i in 0 until count) {
                    // `.swiper-pagination-bullet { background: #000; opacity: .2 }`, the active one opaque in the theme color.
                    dotPaint.color = if (i == index) theme else Color.argb(51, 0, 0, 0)
                    canvas.drawCircle(bulletX(i, count), cy, 4f * ctx.dp, dotPaint)
                }
            }
            "fraction" -> {
                // The two numbers are spans in the page's line: right to left, the first is on the right.
                canvas.drawText(if (pageRtl(this)) "$count / ${index + 1}" else "${index + 1} / $count", width / 2f, baseline, textPaint)
            }
        }
    }
}

internal object SwipeCardSpec : CardSpec(
    type = "custom:swipe-card",
    build = { SwipeCardView(ctx, card, childBuilder) },
    masonry = MasonrySize.Live { card.childCards.maxOfOrNull { of(it) } ?: 0.0 },
    optionCheck = {
        val params = raw.optJSONObject("parameters") ?: JSONObject()
        for (k in params.keys()) {
            if (k !in VitroSupport.SWIPE_CARD_PARAMETERS) reasons += "swipe-card has a Swiper parameter Vitro doesn't run natively" + (if (k in KNOWN_SWIPER_NAMES) " (`$k`)" else "")
        }
        params.opt("pagination")?.let { p ->
            val type = (p as? JSONObject)?.optString("type", "bullets")?.ifEmpty { "bullets" } ?: "bullets"
            if (type !in setOf("bullets", "fraction")) reasons += "swipe-card `pagination.type` isn't one Vitro draws natively"
            if ((p as? JSONObject)?.optBoolean("dynamicBullets") == true) reasons += "swipe-card `dynamicBullets` isn't drawn natively"
        }
        params.opt("slidesPerView")?.let { v ->
            if (v != "auto" && (v as? Number)?.toDouble()?.takeIf { it > 0 } == null) reasons += "swipe-card `slidesPerView` isn't a value Vitro draws natively"
        }
        if (raw.has("card_width")) reasons += "swipe-card `card_width` isn't drawn natively"
    },
)
