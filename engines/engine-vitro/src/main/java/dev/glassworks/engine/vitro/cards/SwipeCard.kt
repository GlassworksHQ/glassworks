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
import android.graphics.Rect
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.jsTruthy
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.DashboardCamera
import dev.glassworks.engine.vitro.ui.SpillsPastEdges
import dev.glassworks.engine.vitro.ui.ViewportCull
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.shadowReachPx
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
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
    /** `spaceBetween`: CSS px, or a share of the pager's width (`"10%"`). */
    private val space: Float = (params.opt("spaceBetween") as? Number)?.toFloat() ?: 0f
    private val spaceShare: Float? = spaceShare(params.opt("spaceBetween"))
    private var gap = 0f
    private val centered = params.optBoolean("centeredSlides", false)
    // One card alone has no other to go round to: it stays where it is.
    private val loop = params.optBoolean("loop", false) && slides.size > 1
    private val speedMs = (params.opt("speed") as? Number)?.toLong() ?: 300L
    private val pagination: String? = if (params.has("pagination")) {
        val p = params.opt("pagination") as? JSONObject
        if (p != null && p.has("type")) p.text("type") else "bullets"
    } else null
    private val clickable = (params.opt("pagination") as? JSONObject)?.optBoolean("clickable", false) == true
    private val initial: Int = (config.raw.opt("start_card") as? Number)?.toInt()?.minus(1)
        ?: (params.opt("initialSlide") as? Number)?.toInt() ?: 0
    private val autoplayOptions: JSONObject? = when (val a = params.opt("autoplay")) {
        true -> JSONObject()
        is JSONObject -> a.takeIf { !it.has("enabled") || jsTruthy(it.opt("enabled")) }
        else -> null
    }
    /** The wait between two turns, as `setTimeout` reads it: a number as text too, and 0 for what isn't one. */
    private val autoplayMs: Long? = autoplayOptions?.let {
        when (val d = it.opt("delay")) {
            null -> 3000L
            is Number -> d.toLong()
            is String -> HaFormat.jsNumber(d)?.toLong() ?: 0L
            else -> 0L
        }.coerceAtLeast(0)
    }
    private fun autoplayOption(key: String, default: Boolean) = autoplayOptions?.let { if (it.has(key)) jsTruthy(it.opt(key)) else default } ?: default
    private val stopsOnInteraction = autoplayOption("disableOnInteraction", true)
    private val stopsAtTheEnd = autoplayOption("stopOnLastSlide", false)
    private val backward = autoplayOption("reverseDirection", false)
    private val turnMs: Long = if (autoplayOption("waitForTransition", true)) speedMs else 0L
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
    /** Where the finger that can move the pager came down, when, and where it is. */
    private var downX = 0f
    private var downY = 0f
    private var downAt = 0L
    private var atX = 0f
    private var dragging = false
    /** The rest of this touch isn't the pager's: it scrolls the page, or a finger was lifted. */
    private var givenUp = false
    /** The bullet the finger came down on. */
    private var pressed: Int? = null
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
    private val reset = guardedRunnable("tick") { turnByUser(clampIndex(initial)) }

    /** Autoplay has ended (until the card is attached again). */
    private var autoplayStopped = false

    /** Slides currently marked hidden from this pager (outside `[0, width)`), to avoid redundant subtree walks. */
    private val slideHidden = BooleanArray(slides.size)

    /** Enclosing pagers or scrollers that currently hide this pager (pausing its autoplay). */
    private var outerHiddenBy: MutableSet<View>? = null

    init {
        slides.forEach { addView(it) }
        index = clampIndex(initial)
        clipChildren = false // dispatchDraw clips at the pager's edges (.swiper-container), not each slide's box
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
        gap = spaceShare?.let { it * w } ?: (space * ctx.dp)
        slideW = (w - gap * (perView - 1)) / perView
        var h = 0
        for (s in slides) {
            if (s.visibility == GONE) continue
            s.measure(MeasureSpec.makeMeasureSpec(slideW.roundToInt().coerceAtLeast(0), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            h = max(h, s.measuredHeight)
        }
        setMeasuredDimension(w, if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(heightMeasureSpec) else h)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // Android's ViewGroup.getChildVisibleRect skips self-clipping when our parent has clipChildren=false
        // (VitroView, HaGridLayout, ExactStackColumn), but always intersects mClipBounds. Setting clipBounds
        // keeps getGlobalVisibleRect/getLocalVisibleRect accurate for off-screen cameras, charts, and marquees.
        clipBounds = Rect(0, 0, w, h)
    }

    // Moving a stack leaves its children's own bounds unchanged. Find its cameras on layout,
    // including after a card replaces children, so a drag never has to walk the slide tree.
    private val nestedCameras = arrayOfNulls<MutableList<DashboardCamera>>(slides.size)

    private fun collectCameras(i: Int, parent: ViewGroup) {
        for (k in 0 until parent.childCount) {
            val child = parent.getChildAt(k)
            if (child is DashboardCamera) {
                val cameras = nestedCameras[i] ?: ArrayList<DashboardCamera>().also { nestedCameras[i] = it }
                cameras.add(child)
            } else if (child is ViewGroup) collectCameras(i, child)
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        for ((i, slide) in slides.withIndex()) {
            nestedCameras[i]?.clear()
            if (slide is ViewGroup) collectCameras(i, slide)
        }
        place()
    }

    private fun step(): Float = slideW + gap

    /** Distance to shift a wrapped copy during a `loop` drag/animation; 0 when no wrap copy is active. */
    private fun loopWrapPx(): Float = if (loop && drag + animated != 0f && slides.size >= perView) slides.size * step() else 0f

    /** A span in pager coordinates, including its loop copy, against the whole pager or its visible part. */
    internal fun overlapsViewportX(left: Float, right: Float, viewport: Rect? = null): Boolean {
        val start = viewport?.left ?: 0
        val end = viewport?.right ?: width
        if (left < end && right > start) return true
        val round = loopWrapPx()
        if (round <= 0f) return false
        val shift = if (pageRtl(this)) -round else round
        return left + shift < end && right + shift > start
    }

    /** Android clips the real child before drawTheOtherEnd paints its copy. Check the camera's own
     * bounds against the part of the pager still visible inside any surrounding scroller. */
    internal fun showsLoopCamera(camera: View, viewport: Rect): Boolean {
        if (loopWrapPx() <= 0f || !getLocalVisibleRect(viewport)) return false
        cameraBounds.set(0f, 0f, camera.width.toFloat(), camera.height.toFloat())
        var child = camera
        while (child !== this) {
            val group = child.parent as? ViewGroup ?: return false
            if (!child.matrix.isIdentity) child.matrix.mapRect(cameraBounds)
            cameraBounds.offset((child.left - group.scrollX).toFloat(), (child.top - group.scrollY).toFloat())
            if (group !== this) {
                if (group.clipChildren && !cameraBounds.intersect(0f, 0f, group.width.toFloat(), group.height.toFloat())) return false
                // The offset above already accounts for scroll. An inner pager clips in these
                // local coordinates even though it lets its children paint past their own edges.
                if (group.getClipBounds(cameraClip)) {
                    val clip = cameraClip
                    if (!cameraBounds.intersect(clip.left.toFloat(), clip.top.toFloat(), clip.right.toFloat(), clip.bottom.toFloat())) return false
                }
            }
            child = group
        }
        return cameraBounds.top < viewport.bottom && cameraBounds.bottom > viewport.top &&
            overlapsViewportX(cameraBounds.left, cameraBounds.right, viewport)
    }

    private val cameraBounds = RectF()
    private val cameraClip = Rect()
    private var hadLoopCopy = false

    private fun place() {
        val n = slides.size
        if (n == 0) return
        val rtl = pageRtl(this)
        val stepPx = step()
        val hasLoopCopy = loopWrapPx() > 0f
        val copyChanged = hasLoopCopy != hadLoopCopy
        hadLoopCopy = hasLoopCopy
        val origin = (if (centered) (width - slideW) / 2f else 0f) + drag + animated
        for ((i, s) in slides.withIndex()) {
            var x = origin + i * stepPx - shift(index)
            // With `loop`, each slide sits where it can be seen, as one of Swiper's copies does: less than a step left of
            // the pager, or anywhere right of that.
            if (loop && stepPx > 0f) x -= (ceil((x + stepPx) / (n * stepPx)) - 1f) * n * stepPx
            val left = if (rtl) width - x.roundToInt() - s.measuredWidth else x.roundToInt()
            val right = left + s.measuredWidth
            val moved = left != s.left
            s.layout(left, 0, right, s.measuredHeight)
            if (width > 0) {
                val wasHidden = slideHidden[i]
                updateSlideHidden(i, s.visibility == GONE || !overlapsViewportX(left.toFloat(), right.toFloat()))
                // A camera in the second column can enter later than the slide, after its pause ends.
                // The copy can appear or disappear between two frames that round to the same pixel.
                if (copyChanged || (moved && (!wasHidden || !slideHidden[i]))) {
                    nestedCameras[i]?.forEach { it.recheckVisibility() }
                }
            }
        }
    }

    private fun updateSlideHidden(i: Int, hidden: Boolean) {
        if (slideHidden[i] == hidden) return
        slideHidden[i] = hidden
        propagatePagerHidden(slides[i], hidden)
        if (!hidden) invalidate()
    }

    private fun propagatePagerHidden(v: View, hidden: Boolean) {
        if (v is CardSurface) v.setPagerHidden(this, hidden)
        if (v is SwipeCardView) v.setOuterPagerHidden(this, hidden)
        if (v is ViewGroup) for (k in 0 until v.childCount) propagatePagerHidden(v.getChildAt(k), hidden)
    }

    /** [card] (an `auto-entities` or `entity-filter` slide) replaced its children: pause them if its slide is off-screen. */
    internal fun syncHiddenSlide(card: View) {
        var child: View = card
        var p = card.parent
        while (p is View && p !== this) { child = p; p = p.parent }
        val i = slides.indexOf(child)
        if (i >= 0 && slideHidden[i]) propagatePagerHidden(card, true)
    }

    internal fun setOuterPagerHidden(owner: View, hidden: Boolean) {
        val set = outerHiddenBy
        val changed = if (hidden) (set ?: HashSet<View>(2).also { outerHiddenBy = it }).add(owner) else set?.remove(owner) == true
        if (!changed) return
        if (set != null && set.isEmpty()) outerHiddenBy = null
        syncAutoplay()
    }

    private fun syncAutoplay() {
        if (!isAttachedToWindow || autoplayMs == null || autoplayStopped) return
        if (!isShown || outerHiddenBy != null) {
            removeCallbacks(autoplay)
            autoplayPosted = false
        } else if (!autoplayPosted) {
            scheduleAutoplay()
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
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            removeCallbacks(reset)
            begin(ev)
            // The pagination lies over the cards: what's touched there never reaches them.
            return pressed != null || onPagination(ev.y)
        }
        follow(ev)
        return dragging
    }

    @Suppress("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> begin(ev)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging) letGo(ev.eventTime)
                else if (ev.actionMasked == MotionEvent.ACTION_UP && !givenUp) pressed?.takeIf { it == bulletAt(ev.x, ev.y) }?.let(::turnByUser)
            }
            else -> follow(ev)
        }
        return true
    }

    /** Swiper's `onTouchStart`: a finger came down, or a second one before the first had moved. */
    private fun begin(ev: MotionEvent) {
        downX = ev.x
        downY = ev.y
        downAt = ev.eventTime
        atX = ev.x
        dragging = false
        givenUp = false
        pressed = if (clickable && pagination == "bullets" && ev.pointerCount == 1) bulletAt(ev.x, ev.y) else null
    }

    /**
     * Swiper's `onTouchMove`, whether a card has the touch or the pager. The finger's way past the slop decides once: up to
     * 45 degrees it's the pager's until it lifts, steeper it's the page's. Two fingers move nothing, and the first of
     * them to lift ends the swipe (`onTouchEnd`).
     */
    private fun follow(ev: MotionEvent) {
        when (ev.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN -> if (!dragging) begin(ev)
            MotionEvent.ACTION_POINTER_UP -> {
                if (dragging) letGo(ev.eventTime)
                givenUp = true
            }
            MotionEvent.ACTION_MOVE -> {
                if (givenUp || ev.pointerCount > 1) return
                if (!dragging) {
                    val dx = abs(ev.x - downX)
                    val dy = abs(ev.y - downY)
                    if (hypot(dx, dy) <= touchSlop) return
                    if (dy > dx) { givenUp = true; return }
                    startDrag()
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                atX = ev.x
                drag = resisted(moved())
                place()
            }
        }
    }

    /** The swipe ends: the page it turns to slides in from where the finger left it. */
    private fun letGo(at: Long) {
        val target = pageAfter(moved(), at - downAt)
        animated += drag
        drag = 0f
        dragging = false
        givenUp = true
        goTo(target, true)
        resumeAutoplay()
    }

    /** How far the finger went toward the cards before this one: right, or left where the page runs from the right (`dir="rtl"`). */
    private fun moved(): Float = if (pageRtl(this)) downX - atX else atX - downX

    /** The finger starts to slide the pager, from where it is, also on its way to a page (Swiper's `sliderFirstMove`). */
    private fun startDrag() {
        dragging = true
        anim?.cancel()
        interruptAutoplay()
    }

    /** A bullet's or the reset's turn. */
    private fun turnByUser(target: Int) {
        if (target == index) return goTo(target, true)
        interruptAutoplay()
        goTo(target, true)
        resumeAutoplay()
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

    /** Autoplay's turn, and the wait for the next one from its end (or from its start without `waitForTransition`). */
    private fun turn() {
        val way = if (backward) -1 else 1
        val last = pages() - 1
        val atEnd = !loop && (if (backward) index == 0 else index >= last)
        if (atEnd && stopsAtTheEnd) return stopAutoplay()
        goTo(if (!atEnd) index + way else if (backward) last else 0, true)
        scheduleAutoplay(turnMs)
    }

    /** A swipe, a bullet or a reset (not a tap) ends autoplay, or with `disableOnInteraction: false` holds it until its page is there. */
    private fun interruptAutoplay() {
        if (stopsOnInteraction) return stopAutoplay()
        removeCallbacks(autoplay)
        autoplayPosted = false
    }

    private fun resumeAutoplay() {
        if (autoplayMs != null && !autoplayStopped && isAttachedToWindow) scheduleAutoplay(turnMs)
    }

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
        if (!isShown || outerHiddenBy != null) return
        autoplayMs?.let {
            postDelayed(autoplay, (it + turning).coerceAtLeast(16))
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
        syncAutoplay()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(autoplay)
        autoplayPosted = false
        removeCallbacks(reset)
        anim?.cancel()
        // Back on the screen, it stands on its page, not on the way there.
        animated = 0f
        drag = 0f
        dragging = false
        givenUp = true
        place()
    }

    /** Swiper's bullets: 8 px dots 8 px apart, centered; the current one in the theme color. */
    private fun bulletX(i: Int, count: Int): Float {
        val dot = 8f * ctx.dp
        val pitch = 16f * ctx.dp
        val total = count * pitch
        val x = (width - total) / 2f + i * pitch + (pitch - dot) / 2f + dot / 2f
        return if (pageRtl(this)) width - x else x
    }

    /**
     * Whether [y] is in the pagination's line, which goes across the whole pager. A bullet alone is `display: none` and
     * leaves the line no height; "1 / 1" still fills it.
     */
    private fun onPagination(y: Float): Boolean {
        if (pagination == "bullets" && pages() <= 1) return false
        val bottom = height - 10f * ctx.dp
        return pagination in DRAWN_PAGINATION && y <= bottom && y >= bottom - 1.6f * textPaint.textSize
    }

    private fun bulletAt(x: Float, y: Float): Int? {
        val count = pages()
        if (count == 1 || abs(y - (baseline - 4f * ctx.dp)) > 12f * ctx.dp) return null
        return (0 until count).minByOrNull { abs(bulletX(it, count) - x) }?.takeIf { abs(bulletX(it, count) - x) <= 8f * ctx.dp }
    }

    /** On its way round, a `loop` with no card to spare shows one at both ends: it leaves on one side as it comes in on the other. */
    private fun drawTheOtherEnd(canvas: Canvas) {
        if (!loop || drag + animated == 0f || slides.size < perView) return
        val round = slides.size * step()
        val rtl = pageRtl(this)
        for (s in slides) {
            if (if (rtl) s.right - round <= 0f else s.left + round >= width) continue
            val saved = canvas.save()
            canvas.translate(if (rtl) -round else round, 0f)
            drawChild(canvas, s, drawingTime)
            canvas.restoreToCount(saved)
        }
    }

    /** How many px past its bounds [v] (or a descendant) can paint via shadow or spill; [Int.MAX_VALUE] when unbounded spill. */
    private fun paintReachPx(v: View): Int {
        var reach = 0
        if (v is CardSurface) {
            if (v.contentSpills) return Int.MAX_VALUE
            reach = max(reach, v.shadowReachPx)
        }
        if (v is SpillsPastEdges) return Int.MAX_VALUE
        if (v is ViewGroup) for (k in 0 until v.childCount) {
            reach = max(reach, paintReachPx(v.getChildAt(k)))
            if (reach == Int.MAX_VALUE) return Int.MAX_VALUE
        }
        return reach
    }

    /** Off-screen slides skip drawing once their painted area (box + shadow/spill) clears `[0, width)`. */
    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        val i = slides.indexOf(child)
        if (i >= 0 && slideHidden[i] && !ViewportCull.mustDraw(child)) {
            val reach = paintReachPx(child)
            if (reach == 0 || child.left - width >= reach || child.right <= -reach) return false
        }
        return super.drawChild(canvas, child, drawingTime)
    }

    /** `.swiper-container { overflow: hidden }`: what holds the card doesn't clip it (a section, #4386). */
    override fun dispatchDraw(canvas: Canvas) {
        val saved = canvas.save()
        canvas.clipRect(0, 0, width, height)
        super.dispatchDraw(canvas)
        drawTheOtherEnd(canvas)
        drawPagination(canvas)
        canvas.restoreToCount(saved)
    }

    private fun drawPagination(canvas: Canvas) {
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

    internal companion object {
        val DRAWN_PAGINATION = setOf("bullets", "fraction")
        private val SHARE = Regex("""\s*(\d+(?:\.\d+)?)%\s*""")

        /** `"10%"` as 0.1; null for anything else. */
        fun spaceShare(v: Any?): Float? = (v as? String)?.let(SHARE::matchEntire)?.let { it.groupValues[1].toFloat() / 100f }
    }
}

internal object SwipeCardSpec : CardSpec(
    type = "custom:swipe-card",
    build = { SwipeCardView(ctx, card, childBuilder) },
    masonry = MasonrySize.Live { card.childCards.maxOfOrNull { of(it) } ?: 0.0 },
    optionCheck = {
        val params = raw.optJSONObject("parameters") ?: JSONObject()
        /** [option], or the value it has, goes to the web card. */
        fun web(option: String) { reasons += "swipe-card `$option` isn't drawn natively" }
        for (k in params.keys()) {
            if (k !in VitroSupport.SWIPE_CARD_PARAMETERS) reasons += "swipe-card has a Swiper parameter Vitro doesn't run natively" + (if (k in KNOWN_SWIPER_NAMES) " (`$k`)" else "")
        }
        params.opt("pagination")?.let { p ->
            val obj = p as? JSONObject
            val type = if (obj != null && obj.has("type")) obj.text("type") else "bullets"
            if (type != null && type !in SwipeCardView.DRAWN_PAGINATION) web("pagination.type")
            if (obj?.optBoolean("dynamicBullets") == true) web("dynamicBullets")
            if (jsTruthy(obj?.opt("hideOnClick"))) web("hideOnClick")
        }
        params.opt("slidesPerView")?.let { v ->
            if (v != "auto" && (v as? Number)?.toDouble()?.takeIf { it > 0 } == null) web("slidesPerView")
        }
        params.opt("spaceBetween")?.let { v ->
            // Swiper glues any other text to the cards' places (300 px and "10" are "30010").
            if (v is String && SwipeCardView.spaceShare(v) == null) web("spaceBetween")
        }
        if (jsTruthy((params.opt("autoplay") as? JSONObject)?.opt("pauseOnMouseEnter"))) web("pauseOnMouseEnter")
        if (raw.has("card_width")) web("card_width")
    },
)
