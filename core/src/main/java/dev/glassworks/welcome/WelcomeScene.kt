/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.welcome

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.style.ForegroundColorSpan
import android.text.style.MetricAffectingSpan
import android.util.Log
import android.util.TypedValue
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.widget.TextView
import dev.glassworks.i18n.Catalog
import dev.glassworks.setup.LoadingOverlay
import dev.glassworks.setup.SetupPieces
import dev.glassworks.ui.Bakery
import dev.glassworks.ui.Glass
import dev.glassworks.ui.HeadingWidth
import dev.glassworks.ui.Inter
import dev.glassworks.ui.Motion
import dev.glassworks.ui.PlateStack
import dev.glassworks.ui.SetupLight
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

private val T = Catalog("onboarding")

/**
 * "Welcome to Glassworks" (#1878), the first thing a new panel shows, and the phone's setup too. From the boot screen on,
 * without a cut: its stack draws breath, bursts, and its pieces come back together as the mark ([WelcomeGlass], with
 * [WelcomeLetters] over it). Then its words come. [leave] lets the light run out of the mark and takes its outlines along
 * to where the next scene has its stack.
 *
 * Without OpenGL ES 3, or on a device too slow for it, it's a plain one: starting from the exact three-plate stack the boot
 * screen left, the plates glide calmly to where the mark stands as the lamp rises underneath and fills them with glass.
 * With animations off it's the finished picture at once. Either way the words and the button are ordinary views.
 *
 * It fills whatever it's put in. Pocket sets [pocketLampBelowButton] to leave room for the light as the window changes.
 * Main thread. In order:
 *
 * 1. [warm], as early as its size is known: the glass gets ready beside the app's own start.
 * 2. [show], over the boot screen or whatever else has the stack. [onReady]: its words are there. [onStart]: "Get started".
 * 3. [leave] with the place of the next scene's stack, whose words come at `next`; [mark] is where its own stands until then.
 * 4. [gone], at any time: nothing of it is left. [onPlain]: it draws no background after all ([drawsAll]).
 */
class WelcomeScene(context: Context, private val fitTitleWords: Boolean = false) : ViewGroup(context) {
    /** "Get started" was tapped. */
    var onStart: (() -> Unit)? = null

    /** The words are there, and the button: the time it stays counts from here. */
    var onReady: (() -> Unit)? = null

    /** A finger is on the panes: somebody is there. */
    var onTouched: (() -> Unit)? = null

    /** It has begun without the glass after all: whoever holds it draws the background ([drawsAll]). */
    var onPlain: (() -> Unit)? = null

    /** What the scene goes on from: the boot screen's stack, its wordmark and the line under it, as they're on screen now. */
    class Boot(val stack: PlateStack.Place, val word: TextView? = null, val line: TextView? = null) {
        private val at = floatArrayOf(stack.left, stack.top, stack.unit, word?.top?.toFloat() ?: 0f, word?.textSize ?: 0f, line?.top?.toFloat() ?: 0f)
        internal fun sameAs(o: Boot) = at.indices.all { abs(at[it] - o.at[it]) < 0.5f * if (it == 2) 0.01f else 1f }
    }

    /** It covers what's under it, once its first picture is there. Else it draws no background. */
    var drawsAll = false
        private set

    private val g = Glass(context)
    private val dp = g.dp
    private val stack = PlateStack(context, SIDE, SIDE, CORNER).apply { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    /** The title, twice in one place: "Welcome to" shows in one, "Glassworks" in the other, so each can come by itself. */
    private val title = heading().apply { accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }
    private val name = heading().apply { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    private fun heading() = g.text(46f, Glass.TX).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.02f) }

    /** Where nobody can tap: how long until it goes on. */
    private val bar = View(context).apply { background = Countdown(); importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    private val start = SetupPieces(context).go().apply {
        textSize = 17f
        typeface = Inter.typeface(context, 600, 17f, opticalSize = 14)
        letterSpacing = -0.01f
        minHeight = (52 * dp).toInt()
        setPadding((32 * dp).toInt(), (12 * dp).toInt(), (32 * dp).toInt(), (12 * dp).toInt())
        setOnClickListener { onStart?.invoke() }
    }
    private val words = listOf(title, name, start, bar)

    init {
        clipChildren = false
        setWillNotDraw(false)
        addView(stack)
        words.forEach { addView(it) }
        visibility = GONE
    }

    // ---- the lamp under it, which is setup's own

    /** From now on what's behind this picture may show through: the night, and the lamp once it's on. */
    var onBehind: (() -> Unit)? = null

    /** The stack is about to be whole: its lamp comes on. [still]: it's just there. */
    var onLamp: ((still: Boolean) -> Unit)? = null

    private var behind = false
    private var lampOn = false

    private fun lampFrom(t: Float) {
        if (t >= WelcomeMotion.BEHIND && !behind) { behind = true; glass?.isOpaque = false; onBehind?.invoke() }
        if (t >= WelcomeMotion.LAMP) lampComes(still = false)
    }

    private fun lampComes(still: Boolean) {
        if (lampOn) return
        if (!behind) { behind = true; onBehind?.invoke() }
        lampOn = true
        onLamp?.invoke(still)
    }

    /** The lamp passes where the next scene's words come: they wait for it. */
    var wordsWait = false

    // ---- showing

    private enum class Stage { WAITING, PREPARING, GLASS, COMING, ASLEEP, THERE, LEAVING }

    private var stage = Stage.WAITING
    private var askedAt = 0L

    private var boot: (() -> Boot?)? = null
    private var only: WelcomeLevel? = null

    /**
     * Sets the words, and plays as soon as it has a size. [button]: someone can tap it. [still]: only the finished picture.
     * [boot]: what it goes on from, asked once it's laid out; without one it starts from a stack and wordmark of its own. [only]: how much of
     * the glass to draw, however slow that is, to look at it and to measure. [goesOn]: without a button, how many
     * milliseconds after [onReady] its holder goes on, which a thin bar shows.
     */
    fun show(button: Boolean, goesOn: Long = 0, still: Boolean = false, only: WelcomeLevel? = null, boot: (() -> Boot?)? = null) {
        askedAt = SystemClock.uptimeMillis()
        stop()
        dropGlass()
        said = T("onboarding.welcome.title")
        requestLayout()
        start.text = T("onboarding.welcome.go")
        tappable = button
        start.visibility = if (button) INVISIBLE else GONE
        start.isEnabled = true
        bar.visibility = if (button || goesOn <= 0) GONE else VISIBLE
        counts = if (bar.visibility == VISIBLE) goesOn else 0L
        (bar.background as Countdown).reset()
        for (v in words) v.translationY = 0f
        this.boot = boot
        this.only = only
        from = null
        told = false
        behind = false
        lampOn = false
        ran = null
        plainFor = when {
            still -> "already-there"
            !Motion.animatorsOn(context) -> "animations-off"
            GlassTry.failed(context) -> "last-try-crashed"
            else -> "no-opengl-es3"
        }
        drawsAll = !still && Motion.animatorsOn(context) && WelcomeGlass.possible(context)
        if (!drawsAll) { cool(); GlassTry.forgive(context) }
        stack.alpha = 1f
        stack.visibility = if (drawsAll) INVISIBLE else VISIBLE
        stage = if (still) Stage.THERE else Stage.WAITING
        if (rests && !still) finishOnWake()
        visibility = VISIBLE
        if (width > 0) { poses(); at(if (still) IN_MS else 0f) }
        else if (!still) { for (v in words) v.alpha = 0f; shows(0f) }
        if (still) post { if (stage == Stage.THERE) readyOnce() }
        requestLayout()
    }

    /**
     * It will be shown soon, on a screen of [width] by [height] pixels: the glass gets ready now, beside whatever the app
     * still has to do. [gone] gives it back where it never is.
     */
    fun warm(width: Int, height: Int) {
        if (rests || warmed != null || glass != null || !Motion.animatorsOn(context) || !WelcomeGlass.possible(context)) return
        warmed = WelcomeGlass(context).apply { warm(WelcomeShow.Layout.about(width / dp, height / dp), width, height) }
    }

    /** For the previews: the next one stops here, seconds after the boot screen, and after "Get started". */
    var until = Float.MAX_VALUE
    var untilGone = Float.MAX_VALUE

    /** There is a button; it's there to be tapped, or for a key, from when it can be seen and until it was. */
    private var tappable = false
    private fun shows(alpha: Float) {
        start.alpha = alpha
        if (tappable) start.visibility = if (alpha > 0f) VISIBLE else INVISIBLE
    }

    private var warmed: WelcomeGlass? = null
    private fun cool() { warmed?.free(); warmed = null }

    /** The screen is off, or it's on again. */
    private var rests = false

    /**
     * The screen went off ([on] false): nothing is drawn. Sleep in the first 1.5 seconds skips the opening.
     * Later, what moves waits where it is and goes on from there.
     * The way on never waits: [leave] takes no time in the dark, and a [leave] that's under way is over.
     */
    fun screen(on: Boolean) {
        if (rests == !on) return
        rests = !on
        if (rests) {
            cool()
            if (visibility == VISIBLE && stage != Stage.LEAVING && stage != Stage.THERE &&
                SystemClock.uptimeMillis() - askedAt <= EARLY_SLEEP_MS) return finishOnWake()
            if (fadeGlass != null) dropGlass()
        }
        when (stage) {
            Stage.ASLEEP -> {
                stage = Stage.THERE
                stack.visibility = if (markFits) VISIBLE else INVISIBLE
                lampComes(still = true)
                at(IN_MS)
                readyOnce()
                requestLayout()
            }
            Stage.WAITING -> if (on && visibility == VISIBLE) requestLayout()
            Stage.PREPARING -> if (rests) { dropGlass(); stage = Stage.WAITING }
            Stage.LEAVING -> if (rests) finish()
            Stage.GLASS -> if (rests) { vsync.removeFrameCallback(frames); glass?.rest() } else glassGoesOn()
            Stage.COMING -> if (rests) clock.pause() else { last = SystemClock.uptimeMillis(); clock.resume() }
            else -> {}
        }
        if (!rests) bar.invalidate()
    }

    /** Retire the surface now, including any pending first picture. The button and its timer wait for wake. */
    private fun finishOnWake() {
        stop()
        dropGlass()
        drawsAll = false
        plainFor = "screen-off"
        stage = Stage.ASLEEP
    }

    private fun glassGoesOn() {
        lastT = -1f // it only stood still
        glass?.play()
        vsync.postFrameCallback(frames)
    }

    /** Nothing of it is left: it can be shown again. */
    fun gone() {
        if (stage != Stage.WAITING) ran()
        after = null
        removeCallbacks(stuck)
        removeCallbacks(nextDue)
        cool()
        stop()
        dropGlass()
        stage = Stage.WAITING
        visibility = GONE
    }

    /**
     * The words go, and the mark flies to [to], the box of the next scene's stack in this view's pixels, and is gone as that
     * one takes its place: [arriving] gets how much of the next one is there, 0 to 1. Without [to] it fades where it is.
     * [next] is the time for the next scene's words, while the mark is on its way; [done] when nothing of this is left.
     */
    fun leave(to: PlateStack.Place?, going: (Float) -> Unit = {}, arriving: (Float) -> Unit = {}, next: () -> Unit = {}, done: () -> Unit) {
        if (stage == Stage.LEAVING) return
        start.isEnabled = false
        val was = stage
        stop()
        val glass = glass
        if (rests || !moving() || was == Stage.WAITING || was == Stage.PREPARING) { gone(); next(); arriving(1f); done(); return }
        stage = Stage.LEAVING
        onArriving = arriving
        onGoing = going
        after = done
        onNext = next
        if (glass != null && was == Stage.GLASS) {
            if (to != null) glass.moved(space(WelcomeShow.Spot(to, dp)))
            glass.leave()
            if (untilGone == Float.MAX_VALUE) postDelayed(stuck, STUCK_MS)
            return
        }
        if (glass != null) dropGlass()
        lampComes(still = false)
        target = to
        for (i in 0..2) { fromPose[i].set(stack.plates[i].pose); fromLook[i].set(stack.plates[i].look) }
        for (i in words.indices) wordsFrom[i] = words[i].alpha
        if (wordsWait) postDelayed(nextDue, (WAITS_AT * 1000).toLong()) else nextDue.run()
        run(OUT_MS)
        postDelayed(stuck, STUCK_MS)
    }

    /** It never ended its way out (a driver that hangs): whoever waits goes on. */
    private val stuck = Runnable { if (stage == Stage.LEAVING) { Log.w(WelcomeGlass.TAG, "stuck on its way out"); finish() } }

    private var onNext: (() -> Unit)? = null
    private val nextDue = Runnable { onNext?.also { onNext = null }?.invoke() }

    private var target: PlateStack.Place? = null
    private var onArriving: (Float) -> Unit = {}
    private var onGoing: (Float) -> Unit = {}
    private var after: (() -> Unit)? = null

    /** On a window: Android still says so while it's being taken off one. */
    private var here = false

    override fun onAttachedToWindow() { super.onAttachedToWindow(); here = true }

    private fun moving() = here && isShown && width > 0 && Motion.animatorsOn(context)

    // ---- the clock

    /**
     * Its own time, never more than [STEP_MS] a frame: the app has only just started and does a lot, and a move that skips its
     * middle is no move. It takes a little longer then.
     */
    private var time = 0f
    private var length = 0f
    private var last = 0L
    private val clock: ValueAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
        interpolator = LinearInterpolator()
        addUpdateListener {
            val now = SystemClock.uptimeMillis()
            time += min((now - last).toFloat(), STEP_MS)
            last = now
            if (time >= length) it.cancel() else { at(time); if (stage == Stage.COMING && time >= READY_MS) readyOnce() }
        }
        addListener(object : AnimatorListenerAdapter() {
            private var off = false
            override fun onAnimationStart(animation: Animator) { off = false }
            override fun onAnimationEnd(animation: Animator) { if (!off) { off = true; ended() } }
        })
    }

    private var runs = false
    private var told = false
    private var counts = 0L

    private fun readyOnce() {
        if (told) return
        told = true
        if (counts > 0) (bar.background as Countdown).run(counts)
        // Beside the event log's times of the boot (tools/perf/welcome.py).
        Log.i(WelcomeGlass.TAG, "its words are there at ${SystemClock.uptimeMillis()}")
        ran()
        onReady?.invoke()
    }

    /** Which scene this is, in one line of the log: the glass, or the plain one and why ([plainFor], a token). Again only if that changes. */
    private fun ran() {
        val now = when {
            stage == Stage.WAITING || stage == Stage.PREPARING || stage == Stage.ASLEEP -> "nothing:over-before-its-first-picture"
            !drawsAll -> "plain:$plainFor"
            else -> "glass:${glass?.level ?: return}"
        }
        if (now != ran) { ran = now; Log.i(WelcomeGlass.TAG, "ran as $now") }
    }

    private var ran: String? = null
    private var plainFor = ""

    /** Holds still where it is: nothing comes of the move it was in. */
    private fun stop() { runs = false; clock.cancel() }

    private fun run(ms: Float) {
        length = ms
        time = 0f
        last = SystemClock.uptimeMillis()
        at(0f)
        runs = true
        clock.duration = (ms * SLOWEST).toLong()
        clock.start()
        if (rests) clock.pause()
    }

    private fun ended() {
        if (!runs) return
        runs = false
        when (stage) {
            Stage.COMING -> if (time >= length || !here || clock.animatedFraction >= 1f) { stage = Stage.THERE; at(IN_MS); readyOnce() }
            Stage.LEAVING -> finish()
            else -> {}
        }
    }

    override fun onDetachedFromWindow() {
        here = false
        removeCallbacks(stuck)
        clock.cancel()
        cool()
        // Whoever waited for its way out goes with this window: nothing starts from here any more.
        if (stage == Stage.LEAVING) gone() else if (glass != null) plain("off-its-window")
        super.onDetachedFromWindow()
    }

    // ---- where things are

    private var box = PlateStack.Place(0f, 0f, 1f)

    /** Where its mark stands over the words, in this view's pixels, once it's laid out. */
    val mark: PlateStack.Place get() = box

    /** On a square or upright panel the lamp sits between the mark and the first line, even if the title wraps. */
    val lampLimit: Float get() = title.top - 14f * dp

    private val markFits get() = box.unit * TALL >= 56f * dp

    /** Pocket chooses where the lamp goes from the space inside the system bars. Panels use their own shape. */
    internal var pocketLampBelowButton: Boolean? = null
        set(value) {
            if (field == value) return
            field = value
            // The bars can change without changing this view's size.
            forceLayout()
        }

    /** Room for a line of light on a phone, clear of the mark, words, button and navigation bar. */
    internal fun lampY(wanted: Float, foot: Float): Float? {
        val belowButton = pocketLampBelowButton ?: return null
        if (!markFits) return null
        val first = if (belowButton) start.bottom + 8f * dp else box.top + (TOP + TALL) * box.unit + 14f * dp
        val last = if (belowButton) foot - 8f * dp else title.top - 30f * dp
        return if (first <= last) wanted.coerceIn(first, last) else null
    }

    /** Where the boot screen's stack stands where nobody shows one: as this shape has it. */
    private fun ownBootPlace(): PlateStack.Place {
        val w = width / dp; val h = height / dp
        val shape = WelcomeShape.of(w, h)
        val s = shape.scale(w, h)
        val unit = shape.bootUnit * s * dp
        return PlateStack.Place((w * dp - BOX * unit) / 2f, h * shape.boot * dp - BOX / 2f * unit, unit)
    }

    /** The boot screen's look where nobody shows one: the stack and the wordmark, as this shape has them. A phone has no wordmark. */
    private fun ownBoot(): Boot {
        val w = width / dp; val h = height / dp
        val shape = WelcomeShape.of(w, h)
        val s = shape.scale(w, h)
        val word = TextView(context).apply {
            text = NAME
            setTextColor(Glass.TX)
            includeFontPadding = false
            letterSpacing = -0.005f
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 44f * s * dp)
            typeface = Inter.typeface(context, 200, 44f, opticalSize = 14)
            val any = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            measure(any, any)
            val x = (this@WelcomeScene.width - measuredWidth) / 2; val y = (h * shape.word * dp - measuredHeight / 2f).toInt()
            layout(x, y, x + measuredWidth, y + measuredHeight)
        }
        return Boot(ownBootPlace(), word.takeIf { shape != WelcomeShape.TALL })
    }

    private fun bootPlace(): PlateStack.Place =
        (if (stage == Stage.WAITING || (stage == Stage.COMING && time <= 0f)) boot?.invoke()?.also { from = it } else from)?.stack ?: ownBootPlace()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        fun exact(v: Int) = MeasureSpec.makeMeasureSpec(v, MeasureSpec.EXACTLY)
        for (v in arrayOf<View?>(stack, glass, letters)) v?.measure(exact(w), exact(h))
        val shape = WelcomeShape.of(w / dp, h / dp)
        val sp = (shape.size * shape.scale(w / dp, h / dp)).coerceIn(30f, 64f)
        val key = Triple(said, sp, shape.lines)
        if (title.tag != key) {
            title.tag = key
            for (v in arrayOf(title, name)) write(v, sp, shape.lines)
            headingWidth = if (fitTitleWords && resources.configuration.fontScale > 1f) HeadingWidth(title, sp) else null
        }
        val room = (w - 2 * SIDES * dp).toInt().coerceAtLeast(0)
        headingWidth?.fit(room, name)
        val wide = MeasureSpec.makeMeasureSpec(room, MeasureSpec.AT_MOST)
        for (v in arrayOf(title, name, start)) v.measure(wide, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        bar.measure(exact((BAR_W * dp).toInt()), exact((BAR_H * dp).toInt().coerceAtLeast(2)))
        setMeasuredDimension(w, h)
    }

    private var headingWidth: HeadingWidth? = null
    private var said = ""

    /** Both have all of the title, so both break and stand alike; each shows its own part of it. */
    private fun write(v: TextView, sp: Float, lines: Boolean) {
        val at = said.indexOf(NAME)
        val apart = at > 0 && said[at - 1] == ' '
        val text = SpannableString(if (lines && apart) said.substring(0, at - 1) + "\n" + said.substring(at) else said)
        v.textSize = sp
        // The cut for small text, as the boot's own words have it.
        v.typeface = Inter.typeface(context, 450, sp, opticalSize = 14)
        v.letterSpacing = -0.022f
        // Without the name in it, a translation of its own is one part.
        val from = if (at >= 0) at else 0
        val to = if (at >= 0) at + NAME.length else said.length
        text.setSpan(Weight(Inter.typeface(context, 640, sp, opticalSize = 14), -0.03f), from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        fun ink(color: Int, a: Int, b: Int) { if (b > a) text.setSpan(ForegroundColorSpan(color), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
        ink(if (v === title) SOFT else 0, 0, from)
        ink(if (v === title) 0 else BRIGHT, from, to)
        ink(if (v === title) SOFT else 0, to, text.length)
        v.text = text
    }

    private class Weight(private val face: Typeface, private val spacing: Float) : MetricAffectingSpan() {
        override fun updateMeasureState(p: TextPaint) { p.typeface = face; p.letterSpacing = spacing }
        override fun updateDrawState(p: TextPaint) = updateMeasureState(p)
    }

    /** A thin line that fills. Its own clock: it has as long as whoever holds this waits. */
    private inner class Countdown : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var from = 0L
        private var takes = 0L
        fun run(ms: Long) { from = SystemClock.uptimeMillis(); takes = ms; invalidateSelf() }
        fun reset() { takes = 0L; invalidateSelf() }
        override fun draw(c: Canvas) {
            val r = bounds.height() / 2f
            val k = if (takes <= 0L) 0f else ((SystemClock.uptimeMillis() - from) / takes.toFloat()).coerceIn(0f, 1f)
            paint.color = 0x1FFFFFFF
            c.drawRoundRect(0f, 0f, bounds.width().toFloat(), 2 * r, r, r, paint)
            paint.color = Glass.TX
            if (k > 0f) c.drawRoundRect(0f, 0f, max(bounds.width() * k, 2 * r), 2 * r, r, r, paint)
            // Animations off: it only says that it goes on.
            if (k > 0f && k < 1f && !rests && Motion.animatorsOn(context)) bar.postInvalidateOnAnimation()
        }
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(filter: ColorFilter?) = Unit
        @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = (r - l).toFloat()
        val h = (b - t).toFloat()
        for (v in arrayOf<View?>(stack, glass, letters)) v?.layout(0, 0, r - l, b - t)
        val shape = WelcomeShape.of(w / dp, h / dp)
        val scale = shape.scale(w / dp, h / dp)
        // Where the shape has them; closer together, and up, where large letters need more room.
        val under = if (start.visibility != GONE) start else bar
        val tall = if (under.visibility != GONE) under.measuredHeight.toFloat() else 0f
        val edge = EDGE * dp
        val words = title.measuredHeight.toFloat()
        var y = h * shape.button - tall / 2f
        var top = h * shape.title - words / 2f
        if (top + words + APART * dp > y) y = top + words + APART * dp
        y = min(y, h - edge - tall)
        top = min(top, y - APART * dp - words)
        // The mark takes what the words leave, up to its size, and goes where that's too little to see it by.
        val gap = when (pocketLampBelowButton) {
            true -> MARK_GAP
            false -> 54f // 24 dp below the plates and 30 dp above the title
            null -> if (shape == WelcomeShape.WIDE) MARK_GAP else LAMP_GAP
        }
        val room = top - (EDGE + gap) * dp
        val whole = shape.unit * scale * dp
        val unit = min(whole, room / TALL)
        val middle = min(h * shape.mark, top - gap * dp - (TOP + TALL - BOX / 2f) * unit)
        box = PlateStack.Place(w / 2f - BOX / 2f * unit, middle - BOX / 2f * unit, unit.coerceAtLeast(0.01f))
        stack.visibility = if (markFits && !drawsAll) VISIBLE else INVISIBLE
        fun put(v: View, top: Float) = v.layout(((w - v.measuredWidth) / 2f).toInt(), top.toInt(), ((w - v.measuredWidth) / 2f).toInt() + v.measuredWidth, top.toInt() + v.measuredHeight)
        put(title, top); put(name, top)
        put(start, y + tall / 2f - start.measuredHeight / 2f)
        put(bar, y + tall / 2f - bar.measuredHeight / 2f)
        if (w > 0f) poses()
        when (stage) {
            Stage.WAITING -> if (!rests && visibility == VISIBLE && w > 0) begin()
            Stage.COMING -> at(time)
            Stage.THERE -> at(IN_MS)
            Stage.PREPARING, Stage.GLASS -> glass?.moved(space()) // another size, or larger letters
            else -> {}
        }
    }

    private fun begin() {
        if (!here) return
        if (drawsAll) return prepare()
        // Whoever holds it may fade in yet: what counts is that it can be seen at all.
        if (!Motion.animatorsOn(context)) { stage = Stage.THERE; at(IN_MS); readyOnce(); return }
        stage = Stage.COMING
        run(IN_MS)
    }

    // ---- the glass

    private var glass: WelcomeGlass? = null
    private var letters: WelcomeLetters? = null
    private var fadeGlass: ValueAnimator? = null

    /** The screen as the glass has it, with the next scene's stack at [next]. */
    private fun space(next: WelcomeShow.Spot? = null): WelcomeShow.Layout {
        val rest = WelcomeShow.Spot(box, dp)
        return WelcomeShow.Layout(width / dp, height / dp, from?.let { WelcomeShow.Spot(it.stack, dp) } ?: rest, rest, next ?: rest)
    }

    private var from: Boot? = null

    /** Everything is made while the boot screen still stands there. Then it moves, or the plain one does. */
    private fun prepare() {
        stage = Stage.PREPARING
        words.forEach { it.alpha = 0f }
        shows(0f)
        val at = boot?.invoke() ?: ownBoot()
        from = at
        val asked = SystemClock.uptimeMillis()
        val glass = (warmed?.takeIf { only == null } ?: WelcomeGlass(context)).apply { alpha = 0f }
        if (warmed === glass) warmed = null else cool()
        glass.until = until
        glass.untilGone = untilGone
        val letters = WelcomeLetters(context).apply { visibility = INVISIBLE }
        this.glass = glass
        this.letters = letters
        post { // not in the middle of a layout
            if (this.glass !== glass) return@post
            addView(glass, 0)
            addView(letters, 1)
            var made: WelcomeLetters.Made? = null
            var ok = false
            var bakes = 0
            lateinit var go: () -> Unit
            fun bake() {
                bakes++
                val word = from?.word?.let(letters::source)
                val line = from?.line?.let(letters::source)
                Bakery.bake("the welcome's letters", { letters.make(word, line) }) { made = it; go() }
            }
            go = fun() {
                if (this.glass !== glass || !ok) return
                val m = made ?: return
                // The window may have grown since (Android's bars went), and the boot screen with it. One that keeps moving isn't chased.
                val now = boot?.invoke()
                if (bakes < 2 && now != null && from?.sameAs(now) == false) { made = null; from = now; return bake() }
                glass.moved(space())
                letters.use(m)
                stage = Stage.GLASS
                lastT = -1f
                letters.visibility = VISIBLE
                letters.at(WelcomeMotion.START)
                if (!rests) glassGoesOn()
                Log.i(WelcomeGlass.TAG, "moves ${SystemClock.uptimeMillis() - asked} ms after it was asked to, at ${SystemClock.uptimeMillis()}")
            }
            bake()
            wireGlass(glass)
            glass.start(space(), only) { can -> ok = can; if (can) go() else if (this.glass === glass) plain(glass.why) }
        }
    }

    private fun wireGlass(glass: WelcomeGlass) {
        glass.onLost = { if (this.glass === glass) { dropGlass(); if (stage == Stage.LEAVING) finish() else plain(glass.why) } }
        glass.onTooSlow = {
            if (this.glass === glass) when (stage) {
                Stage.GLASS -> plain(glass.why, fadeOutGlass = true)
                Stage.LEAVING -> finish()
                else -> {}
            }
        }
    }

    /** For tests: enters [Stage.GLASS] with [glass] wired through [wireGlass], without needing OpenGL ES 3. */
    internal fun enterGlassForTest(glass: WelcomeGlass) {
        stop()
        dropGlass()
        drawsAll = true
        this.glass = glass
        stage = Stage.GLASS
        visibility = VISIBLE
        wireGlass(glass)
        addView(glass, 0)
    }

    /** Without the glass, for [why]: the plain one from its start, or calmly into its finished picture when already playing. */
    private fun plain(why: String, fadeOutGlass: Boolean = false) {
        if (rests) return finishOnWake()
        plainFor = why
        val under = stage == Stage.GLASS
        drawsAll = false
        if (under) {
            if (!behind) { behind = true; onBehind?.invoke() }
            stack.visibility = if (markFits) VISIBLE else INVISIBLE
            stage = Stage.THERE
            if (width > 0) poses()
            at(IN_MS)
            if (told) ran()
            readyOnce()
            onPlain?.invoke()
            val g = glass
            val l = letters
            if (fadeOutGlass && g != null && moving()) {
                vsync.removeFrameCallback(frames)
                g.onLost = null
                g.onTooSlow = null
                g.rest()
                val gFrom = g.alpha
                val lFrom = l?.alpha ?: 0f
                g.bringToFront()
                l?.bringToFront()
                stack.alpha = 1f
                fadeGlass?.cancel()
                fadeGlass = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = GIVE_UP_FADE_MS
                    interpolator = LinearInterpolator()
                    addUpdateListener {
                        val k = WelcomeMotion.smooth(it.animatedFraction)
                        g.alpha = gFrom * (1f - k)
                        l?.alpha = lFrom * (1f - k)
                    }
                    addListener(object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            if (fadeGlass === animation) fadeGlass = null
                            dropGlass()
                        }
                    })
                    start()
                }
            } else {
                dropGlass()
                stack.alpha = 1f
            }
        } else {
            val savedBoot = from
            dropGlass()
            from = savedBoot
            stack.alpha = 1f
            stack.visibility = if (markFits) VISIBLE else INVISIBLE
            if (told) ran()
            onPlain?.invoke()
            if (width > 0) poses()
            if (!here || !Motion.animatorsOn(context)) { stage = Stage.THERE; at(IN_MS); readyOnce() } else { stage = Stage.COMING; run(IN_MS) }
        }
        requestLayout()
    }

    private fun dropGlass() {
        fadeGlass?.let { fadeGlass = null; it.cancel() }
        stack.alpha = 1f
        vsync.removeFrameCallback(frames)
        val g = glass ?: return
        glass = null
        g.onLost = null
        g.onTooSlow = null
        g.free()
        removeView(g)
        letters?.let { it.free(); removeView(it) }
        letters = null
        from = null
    }

    private val vsync = Choreographer.getInstance()

    /** The glass's clock as the last frame had it, and when it last moved. */
    private var lastT = -1f
    private var lastX = -1f
    private var ticked = 0L

    /** The words, by the glass's clock. */
    private val frames = object : Choreographer.FrameCallback {
        override fun doFrame(now: Long) {
            val glass = glass ?: return
            val t = glass.time
            val x = glass.gone
            val ms = SystemClock.uptimeMillis()
            if (t != lastT || x != lastX || t >= until) { lastT = t; lastX = x; ticked = ms }
            else if (ms - ticked > HANGS_MS && stage == Stage.GLASS) { Log.w(WelcomeGlass.TAG, "its thread hangs"); return plain("no-frames-on-its-thread") }
            vsync.postFrameCallback(this)
            // Over the boot's own last picture, which it starts from.
            glass.alpha = if (x < GONE_AT) WelcomeMotion.part(t, WelcomeMotion.START, WelcomeMotion.START + 0.24f) else 1f - WelcomeMotion.part(x, GONE_AT, GONE_AT + FADES)
            // They fly in its flash: a frame before the glass has it, they would light up on the dark.
            letters?.at(glass.shown)
            lampFrom(t)
            val out = if (x < 0f) 0f else WelcomeMotion.smooth(WelcomeMotion.part(x, 0f, 0.17f))
            comes(title, t - WelcomeMotion.TITLE, 0.28f, out)
            comes(name, t - WelcomeMotion.TITLE - 0.05f, 0.28f, out)
            val c = t - glass.ready
            for (v in arrayOf(start, bar)) {
                val a = WelcomeMotion.smooth(WelcomeMotion.part(c, 0f, 0.22f)) * (1f - out)
                if (v === start) shows(a) else v.alpha = a
                val k = 1f - WelcomeMotion.part(c, 0f, 0.5f)
                v.translationY = (k * k * k * k * 12f + out * 6f) * dp
            }
            if (c >= 0.3f) readyOnce()
            if (x < 0f) return
            onGoing(x)
            if (x >= if (wordsWait) WAITS_AT else NEXT_AT) onNext?.also { onNext = null }?.invoke()
            onArriving(WelcomeMotion.part(x, GONE_AT - 0.15f, GONE_AT + 0.1f))
            if (x >= GONE_AT + FADES) finish()
        }
    }

    /** A line of the title rises into its place. */
    private fun comes(v: View, t: Float, fades: Float, out: Float) {
        v.alpha = WelcomeMotion.smooth(WelcomeMotion.part(t, 0f, fades)) * (1f - out)
        v.translationY = ((1f - WelcomeMotion.outQuint(WelcomeMotion.part(t, 0f, 0.5f))) * 10f - 8f * out) * dp
    }

    /** A finger drawn over the scene leans the panes, and slides them over each other. */
    @SuppressLint("ClickableViewAccessibility") // nothing to click: "Get started" is a button of its own
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val glass = glass
        if (glass == null || stage != Stage.GLASS || !told) return super.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; onTouched?.invoke() }
            MotionEvent.ACTION_MOVE -> glass.lean((e.x - downX) / width * 3f, (e.y - downY) / height * 2.4f)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { glass.lean(0f, 0f); onTouched?.invoke() }
        }
        return true
    }

    private var downX = 0f
    private var downY = 0f

    private fun finish() {
        val done = after
        val arriving = onArriving
        val next = onNext
        onNext = null
        gone()
        next?.invoke()
        arriving(1f)
        done?.invoke()
    }

    // ---- the move

    private val bootPose = List(3) { PlateStack.Pose() }
    private val lies = List(3) { PlateStack.Pose() }
    private val bootLook = List(3) { i ->
        PlateStack.Look().apply {
            if (i == 0) { glass = 1f; lit = LoadingOverlay.BOOT_GLOW; sheen = 0.85f; rim = 0.95f }
            else line = BOOT_LINE[i]
        }
    }
    private val inMark = List(3) { i -> PlateStack.Look().apply { glass = 1f; lit = WelcomeMotion.SOLID[i]; sheen = WelcomeMotion.SOLID[i]; rim = 1f } }
    private val nothing = PlateStack.Look()
    private val fromPose = List(3) { PlateStack.Pose() }
    private val fromLook = List(3) { PlateStack.Look() }
    private val toPose = PlateStack.Pose()
    private val viaPose = PlateStack.Pose()
    private val wordsFrom = FloatArray(4)

    /** Every plate starts exactly where the boot screen left it and glides calmly to its resting place in the mark. */
    private fun poses() {
        val bp = bootPlace()
        for (i in 0..2) {
            stack.stacked(i, bp, bootPose[i]).lift(LoadingOverlay.BOOT_LIFTS[i])
            stack.stacked(i, box, lies[i])
        }
    }

    /** Everything as it is [ms] in, on the way in or out. */
    private fun at(ms: Float) {
        if (stage == Stage.LEAVING) out(ms) else come(ms)
        stack.invalidate()
    }

    private fun come(ms: Float) {
        for (i in 0..2) {
            val p = stack.plates[i]
            val move = PlateStack.IN_OUT.getInterpolation(part(ms, MOVE_AT[i], MOVE_MS))
            p.pose.mix(bootPose[i], lies[i], move)
            val fill = PlateStack.OUT.getInterpolation(part(ms, FILL_AT[i], FILL_MS[i]))
            p.look.mix(bootLook[i], inMark[i], fill)
            if (i == 0) p.look.flash = 0.22f * bump(part(ms, SHIMMER_AT, 560f))
        }
        // The lamp rises centered under the mark as the stack begins its glide.
        if (!lampOn && ms >= LAMP_AT) lampComes(still = stage == Stage.THERE || !moving())
        // Once settled, a subtle ring goes out from under the mark and light climbs through the plates once.
        ring = part(ms, RING_AT, 900f)
        val run = part(ms, LIGHT_AT, LIGHT_MS)
        stack.climbing = if (run <= 0f || run >= 1f) 0f else sin(PI.toFloat() * run)
        stack.phase = 2f * PI.toFloat() * run
        for (i in words.indices) {
            val k = PlateStack.OUT.getInterpolation(part(ms, WORD_AT[i], 460f))
            if (words[i] === start) shows(k) else words[i].alpha = k
            words[i].translationY = (1f - k) * 16f * dp
        }
        if (ring > 0f && ring < 1f || ringWas) invalidate()
        ringWas = ring > 0f && ring < 1f
    }

    private fun out(ms: Float) {
        ring = 1f
        stack.climbing = 0f
        val to = target
        for (i in 0..2) {
            val p = stack.plates[i]
            // The top one leads.
            val k = part(ms, 60f + 45f * i, OUT_MS - 60f - 90f)
            if (to != null) {
                stack.stacked(i, to, toPose)
                viaPose.mix(fromPose[i], toPose, 0.5f).lift(16f)
                p.pose.bend(fromPose[i], viaPose, toPose, PlateStack.IN_OUT.getInterpolation(k))
                p.look.mix(fromLook[i], nothing, part(k, 0.62f, 0.38f))
            } else {
                p.pose.set(fromPose[i]).lift(10f * PlateStack.OUT.getInterpolation(k))
                p.look.mix(fromLook[i], nothing, k)
            }
        }
        for (i in words.indices) (wordsFrom[i] * (1f - part(ms, 0f, 190f))).let { if (words[i] === start) shows(it) else words[i].alpha = it }
        onArriving(part(ms, OUT_MS * 0.66f, OUT_MS * 0.34f))
    }

    /** For the mock-ups: stopped [ms] in. */
    fun previewAt(ms: Float) {
        stop()
        dropGlass()
        drawsAll = false
        stack.visibility = if (markFits) VISIBLE else INVISIBLE
        stage = Stage.COMING
        time = ms
        if (width > 0) poses()
        at(ms)
    }

    // ---- the ring under the mark

    private var ring = 0f
    private var ringWas = false
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f * dp }

    override fun onDraw(canvas: Canvas) {
        if (ring <= 0f || ring >= 1f || stack.visibility != VISIBLE) return
        val s = 44f + 66f * PlateStack.OUT.getInterpolation(ring)
        val cx = box.left + BOX / 2f * box.unit
        val cy = box.top + 78f * box.unit
        ink.color = SetupLight.fade(SetupLight.now.a, 0.55f * (1f - ring))
        canvas.drawOval(cx - s * box.unit, cy - s * 0.52f * box.unit, cx + s * box.unit, cy + s * 0.52f * box.unit, ink)
    }

    override fun hasOverlappingRendering() = false

    companion object {
        private const val EARLY_SLEEP_MS = 1_500L
        private const val GIVE_UP_FADE_MS = 260L
        // The mark, in units of its box of 120, as PlateStack has it: what's drawn of it is 98 high, from 11 down.
        private const val BOX = 120f
        private const val SIDE = 60f
        private const val CORNER = 9f
        private const val TOP = 11f
        private const val TALL = 98f

        // The boot screen's lower outlines (StackView.W): middle 0.45, bottom 0.20.
        private val BOOT_LINE = floatArrayOf(1f, 0.45f, 0.2f)

        // Calm glide from the boot stack to the mark: bottom leads gently, lamp rises below and fills the plates bottom-up.
        private val MOVE_AT = floatArrayOf(120f, 60f, 0f)
        private const val MOVE_MS = 980f
        private const val LAMP_AT = 320f
        private val FILL_AT = floatArrayOf(940f, 740f, 520f)
        private val FILL_MS = floatArrayOf(420f, 520f, 520f)
        private const val SHIMMER_AT = 1_120f
        private const val RING_AT = 1_150f
        private val WORD_AT = floatArrayOf(1_360f, 1_410f, 1_590f, 1_590f) // title, name, button/bar
        private const val LIGHT_AT = 1_450f
        private const val LIGHT_MS = 1_400f

        /** All of the way in, and the way out. */
        const val IN_MS = LIGHT_AT + LIGHT_MS
        const val OUT_MS = 760f

        /** The plain one's words and button are there. */
        private const val READY_MS = 1_590f + 460f

        // The glass's way out, seconds after the tap: the next scene's words, and its own stack.
        private const val NEXT_AT = 0.38f
        private const val WAITS_AT = 0.66f
        private const val GONE_AT = 0.86f
        private const val FADES = 0.2f

        /** In every language's title, and the one part of it that's bright. */
        private const val NAME = LoadingOverlay.WORDMARK
        private const val BRIGHT = 0xFFF4F6FA.toInt()
        private const val SOFT = 0xA6F4F6FA.toInt()

        private const val STEP_MS = 34f

        /** Its way out takes under a second and a half, however it goes. */
        private const val STUCK_MS = 2_500L

        /** The glass's clock stood still for so long: its thread hangs in the driver. */
        private const val HANGS_MS = 3_000L
        private const val SLOWEST = 4f

        private const val SIDES = 20f
        private const val EDGE = 20f
        private const val MARK_GAP = 8f
        private const val LAMP_GAP = 32f
        private const val APART = 16f
        private const val BAR_W = 120f
        private const val BAR_H = 3f

        /** How far [ms] is on the way that starts at [from] and takes [over], 0 to 1. */
        private fun part(ms: Float, from: Float, over: Float) = ((ms - from) / over).coerceIn(0f, 1f)

        /** Up fast and slowly down again. */
        private fun bump(k: Float) = if (k <= 0f || k >= 1f) 0f else if (k < 0.18f) k / 0.18f else (1f - k) / 0.82f
    }
}
