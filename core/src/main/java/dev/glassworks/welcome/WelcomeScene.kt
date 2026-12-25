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
import android.graphics.Paint
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.widget.TextView
import dev.glassworks.i18n.Catalog
import dev.glassworks.setup.SetupPieces
import dev.glassworks.ui.Bakery
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter
import dev.glassworks.ui.Motion
import dev.glassworks.ui.PlateStack
import dev.glassworks.ui.SetupLight
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

private val T = Catalog("onboarding")

/**
 * "Welcome to Glassworks" (#1878), the first thing a new panel shows, and the phone's setup too. From the boot screen on,
 * without a cut: its stack draws breath, bursts, and its pieces come back together as the mark ([WelcomeGlass], with
 * [WelcomeLetters] over it). [leave] takes the mark along to where the next scene has its stack.
 *
 * Without OpenGL ES 3, or on a device too slow for it, it's a plain one: a phone, a tablet and a wall panel come up, front
 * on; each turns, lies back and drops onto the one before, and they are the mark. With animations off it's the finished
 * picture at once. Either way the words and the button are ordinary views.
 *
 * It fills whatever it's put in and knows nothing of who shows it. Main thread.
 */
class WelcomeScene(context: Context) : ViewGroup(context) {
    /** "Get started" was tapped. */
    var onStart: (() -> Unit)? = null

    /** The words are there, and the button: the time it stays counts from here. */
    var onReady: (() -> Unit)? = null

    /** A finger is on the panes: somebody is there. */
    var onTouched: (() -> Unit)? = null

    /** It has begun without the glass after all: whoever holds it draws the background ([drawsAll]). */
    var onPlain: (() -> Unit)? = null

    /** What the scene goes on from: the boot screen's stack, its wordmark and the line under it, as they're on screen now. */
    class Boot(val stack: PlateStack.Place, val word: TextView? = null, val line: TextView? = null)

    /** It covers what's under it, once its first picture is there. Else it draws no background. */
    var drawsAll = false
        private set

    private val g = Glass(context)
    private val dp = g.dp
    private val stack = PlateStack(context, SIDE, SIDE, CORNER).apply { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    private val title = g.text(44f, Glass.TX, 650).apply { gravity = Gravity.CENTER; letterSpacing = -0.03f; setLineSpacing(0f, 1.02f); accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }
    private val start = SetupPieces(context).go().apply { setOnClickListener { onStart?.invoke() } }
    private val words = listOf<TextView>(title, start)

    init {
        clipChildren = false
        setWillNotDraw(false)
        addView(stack)
        words.forEach { addView(it) }
        visibility = GONE
    }

    // ---- showing

    private enum class Stage { WAITING, PREPARING, GLASS, COMING, THERE, LEAVING }

    private var stage = Stage.WAITING

    private var boot: (() -> Boot?)? = null
    private var only: WelcomeLevel? = null

    /**
     * Sets the words, and plays as soon as it has a size. [button]: someone can tap it. [still]: only the finished picture.
     * [boot]: what it goes on from, asked once it's laid out; null and it starts with the plain one. [only]: how much of
     * the glass to draw, however slow that is, to look at it and to measure.
     */
    fun show(button: Boolean, still: Boolean = false, only: WelcomeLevel? = null, boot: (() -> Boot?)? = null) {
        stop()
        dropGlass()
        title.text = T("onboarding.welcome.title")
        title.setTextColor(Glass.TX)
        start.text = T("onboarding.welcome.go")
        start.visibility = if (button) VISIBLE else GONE
        start.isEnabled = true
        for (v in words) { v.scaleX = 1f; v.scaleY = 1f; v.translationY = 0f }
        this.boot = boot
        this.only = only
        drawsAll = boot != null && !still && Motion.animatorsOn(context) && WelcomeGlass.possible(context)
        if (!drawsAll) cool()
        stack.visibility = if (drawsAll) INVISIBLE else VISIBLE
        stage = if (still) Stage.THERE else Stage.WAITING
        visibility = VISIBLE
        at(if (still) IN_MS else 0f)
        if (still) post { if (stage == Stage.THERE) onReady?.invoke() }
        requestLayout()
    }

    /**
     * It will be shown soon, on a screen of [width] by [height] pixels: the glass gets ready now, beside whatever the app
     * still has to do. [gone] gives it back where it never is.
     */
    fun warm(width: Int, height: Int) {
        if (warmed != null || glass != null || !Motion.animatorsOn(context) || !WelcomeGlass.possible(context)) return
        warmed = WelcomeGlass(context).apply { warm(WelcomeShow.Layout.about(width / dp, height / dp), width, height) }
    }

    private var warmed: WelcomeGlass? = null
    private fun cool() { warmed?.free(); warmed = null }

    /** Nothing of it is left: it can be shown again. */
    fun gone() {
        after = null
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
    fun leave(to: PlateStack.Place?, arriving: (Float) -> Unit = {}, next: () -> Unit = {}, done: () -> Unit) {
        if (stage == Stage.LEAVING) return
        start.isEnabled = false
        val was = stage
        stop()
        val glass = glass
        if (!moving() || was == Stage.WAITING || was == Stage.PREPARING) { gone(); next(); arriving(1f); done(); return }
        stage = Stage.LEAVING
        onArriving = arriving
        after = done
        onNext = next
        if (glass != null && was == Stage.GLASS) {
            if (to != null) glass.moved(space(WelcomeShow.Spot(to, dp)))
            glass.leave()
            return
        }
        target = to
        for (i in 0..2) { fromPose[i].set(stack.plates[i].pose); fromLook[i].set(stack.plates[i].look) }
        for (i in words.indices) wordsFrom[i] = words[i].alpha
        next()
        run(OUT_MS)
    }

    private var onNext: (() -> Unit)? = null

    private var target: PlateStack.Place? = null
    private var onArriving: (Float) -> Unit = {}
    private var after: (() -> Unit)? = null

    private fun moving() = isAttachedToWindow && isShown && width > 0 && Motion.animatorsOn(context)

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

    private fun readyOnce() {
        if (told) return
        told = true
        // Beside the event log's times of the boot (tools/perf/welcome.py).
        Log.i(WelcomeGlass.TAG, "its words are there at ${SystemClock.uptimeMillis()}")
        onReady?.invoke()
    }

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
    }

    private fun ended() {
        if (!runs) return
        runs = false
        when (stage) {
            Stage.COMING -> if (time >= length || !isAttachedToWindow || clock.animatedFraction >= 1f) { stage = Stage.THERE; at(IN_MS); readyOnce() }
            Stage.LEAVING -> finish()
            else -> {}
        }
    }

    override fun onDetachedFromWindow() {
        clock.cancel()
        cool()
        if (glass != null) { dropGlass(); if (stage == Stage.LEAVING) finish() else plain() }
        super.onDetachedFromWindow()
    }

    // ---- where things are

    private var box = PlateStack.Place(0f, 0f, 1f)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        fun exact(v: Int) = MeasureSpec.makeMeasureSpec(v, MeasureSpec.EXACTLY)
        for (v in arrayOf<View?>(stack, glass, letters)) v?.measure(exact(w), exact(h))
        val short = min(w, h) / dp
        size(title, when { short >= 700f -> 60f; w / dp >= 700f -> 52f; w / dp >= 440f -> 44f; else -> 40f })
        val wide = MeasureSpec.makeMeasureSpec((min(w - 2 * SIDES * dp, 680f * dp)).toInt().coerceAtLeast(0), MeasureSpec.AT_MOST)
        words.forEach { it.measure(wide, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)) }
        setMeasuredDimension(w, h)
    }

    private fun size(v: TextView, sp: Float) {
        if (v.tag == sp) return
        v.tag = sp
        v.textSize = sp
        v.typeface = Inter.typeface(context, 600, sp)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = (r - l).toFloat()
        val h = (b - t).toFloat()
        for (v in arrayOf<View?>(stack, glass, letters)) v?.layout(0, 0, r - l, b - t)
        val button = start.visibility != GONE
        val text = title.measuredHeight + if (button) BUTTON_GAP * dp + start.measuredHeight else 0f
        // The mark takes what the words leave, up to a good size, and goes where that's too little to see it by.
        val room = h - text - (2 * EDGE + MARK_GAP) * dp
        val unit = min(min(room, h * 0.4f) / TALL, w * 0.5f / BOX)
        val mark = if (unit * TALL >= 56f * dp) unit * TALL else 0f
        var y = max((h - text - mark - (if (mark > 0f) MARK_GAP * dp else 0f)) / 2f, 0f)
        box = PlateStack.Place(w / 2f - BOX / 2f * unit, y - TOP * unit, unit.coerceAtLeast(0.01f))
        stack.visibility = if (mark > 0f && !drawsAll) VISIBLE else INVISIBLE
        if (mark > 0f) y += mark + MARK_GAP * dp
        fun put(v: View, top: Float) = v.layout(((w - v.measuredWidth) / 2f).toInt(), top.toInt(), ((w + v.measuredWidth) / 2f).toInt(), (top + v.measuredHeight).toInt())
        put(title, y); y += title.measuredHeight + BUTTON_GAP * dp
        put(start, y)
        poses(w)
        when (stage) {
            Stage.WAITING -> if (visibility == VISIBLE && w > 0) begin()
            Stage.COMING -> at(time)
            Stage.THERE -> at(IN_MS)
            else -> {}
        }
    }

    private fun begin() {
        if (!isAttachedToWindow) return
        told = false
        if (drawsAll) return prepare()
        // Whoever holds it may fade in yet: what counts is that it can be seen at all.
        if (!Motion.animatorsOn(context)) { stage = Stage.THERE; at(IN_MS); readyOnce(); return }
        stage = Stage.COMING
        run(IN_MS)
    }

    // ---- the glass

    private var glass: WelcomeGlass? = null
    private var letters: WelcomeLetters? = null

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
        val at = boot?.invoke() ?: return plain()
        from = at
        val from = SystemClock.uptimeMillis()
        val glass = (warmed?.takeIf { only == null } ?: WelcomeGlass(context)).apply { alpha = 0f }
        if (warmed === glass) warmed = null else cool()
        val letters = WelcomeLetters(context).apply { visibility = INVISIBLE }
        this.glass = glass
        this.letters = letters
        post { // not in the middle of a layout
            if (this.glass !== glass) return@post
            addView(glass, 0)
            addView(letters, 1)
            var made: WelcomeLetters.Made? = null
            var ok = false
            fun go() {
                if (this.glass !== glass || !ok) return
                letters.use(made ?: return)
                // The title is its letters' from here on; a screen reader still reads the view.
                title.setTextColor(0)
                title.alpha = 1f
                stage = Stage.GLASS
                letters.visibility = VISIBLE
                letters.at(0f, -1f)
                glass.play()
                Log.i(WelcomeGlass.TAG, "moves ${SystemClock.uptimeMillis() - from} ms after it was asked to, at ${SystemClock.uptimeMillis()}")
                vsync.postFrameCallback(frames)
            }
            val word = at.word?.let(letters::source)
            val line = at.line?.let(letters::source)
            val heading = letters.source(title)
            val w = width
            Bakery.bake("the welcome's letters", { letters.make(word, heading, line, w) }) { made = it; go() }
            glass.onLost = { if (this.glass === glass) { dropGlass(); if (stage == Stage.LEAVING) finish() else plain() } }
            glass.start(space(), only) { can -> ok = can; if (can) go() else if (this.glass === glass) plain() }
        }
    }

    /** Without the glass: the plain one from its start, or its finished picture where the scene was already on its way. */
    private fun plain() {
        val under = stage == Stage.GLASS
        dropGlass()
        drawsAll = false
        title.setTextColor(Glass.TX)
        stack.visibility = VISIBLE
        for (v in words) { v.scaleX = 1f; v.scaleY = 1f }
        onPlain?.invoke()
        if (under || !isAttachedToWindow) { stage = Stage.THERE; at(IN_MS); readyOnce() } else { stage = Stage.COMING; run(IN_MS) }
        requestLayout()
    }

    private fun dropGlass() {
        vsync.removeFrameCallback(frames)
        val g = glass ?: return
        glass = null
        g.onLost = null
        g.free()
        removeView(g)
        letters?.let { it.free(); removeView(it) }
        letters = null
        from = null
    }

    private val vsync = Choreographer.getInstance()

    /** The words, by the glass's clock. */
    private val frames = object : Choreographer.FrameCallback {
        override fun doFrame(now: Long) {
            val glass = glass ?: return
            vsync.postFrameCallback(this)
            val t = glass.time
            val x = glass.gone
            // Over the boot's own last picture, which it starts from.
            glass.alpha = (if (x < GONE_AT) WelcomeMotion.part(t, 0f, 0.24f) else 1f - WelcomeMotion.part(x, GONE_AT, GONE_AT + 0.22f))
            letters?.at(t, x)
            val c = WelcomeMotion.part(t, glass.ready, glass.ready + 0.6f)
            val out = if (x < 0f) 0f else WelcomeMotion.part(x, 0f, 0.42f)
            val s = back(c)
            start.alpha = min(1f, c * 2.4f) * (1f - out)
            start.scaleX = (0.86f + 0.14f * s) * (1f - out * 0.08f)
            start.scaleY = start.scaleX
            start.translationY = ((1f - s) * 26f + out * 8f) * dp
            if (c >= 1f) readyOnce()
            if (x < 0f) return
            if (x >= NEXT_AT) onNext?.also { onNext = null }?.invoke()
            onArriving(WelcomeMotion.part(x, GONE_AT - 0.15f, GONE_AT + 0.1f))
            if (x >= GONE_AT + 0.22f) finish()
        }
    }

    /** A finger anywhere on the scene leans the panes towards it, as a plate would under it. */
    @SuppressLint("ClickableViewAccessibility") // nothing to click: "Get started" is a button of its own
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val glass = glass
        if (glass == null || stage != Stage.GLASS || !told) return super.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                val reach = min(width, height) * 0.4f
                glass.lean((e.x - box.left - BOX / 2f * box.unit) / reach, (e.y - box.top - BOX / 2f * box.unit) / reach)
                onTouched?.invoke()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> glass.lean(0f, 0f)
        }
        return true
    }

    /** Past its end a little, and back. */
    private fun back(x: Float): Float { val y = x - 1f; return 1f + 2.4f * y * y * y + 1.4f * y * y }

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

    private val low = List(3) { PlateStack.Pose() }
    private val stands = List(3) { PlateStack.Pose() }
    private val turns = List(3) { PlateStack.Pose() }
    private val above = List(3) { PlateStack.Pose() }
    private val lies = List(3) { PlateStack.Pose() }
    private val screen = List(3) { i -> PlateStack.Look().apply { glass = 1f; lit = SCREEN_LIT[i]; sheen = 0.5f; rim = 0.9f; standing = 1f } }
    private val inMark = List(3) { i -> if (i == 0) PlateStack.Look.lit() else PlateStack.Look.outline(if (i == 1) PlateStack.SECOND else PlateStack.THIRD) }
    private val dim = List(3) { i -> PlateStack.Look().set(screen[i]).apply { glass = 0f; rim = 0f } }
    private val nothing = PlateStack.Look()
    private val fromPose = List(3) { PlateStack.Pose() }
    private val fromLook = List(3) { PlateStack.Look() }
    private val toPose = PlateStack.Pose()
    private val viaPose = PlateStack.Pose()
    private val wordsFrom = FloatArray(2)

    /** Every pose a plate goes through, for a view [w] wide. */
    private fun poses(w: Float) {
        // As far apart as the screen lets them, the outer two's edges still on it.
        val apart = min(w / box.unit * 0.5f - 52f, 112f).coerceAtLeast(34f)
        for (i in 0..2) {
            val sw = SCREEN_W[i]; val sh = SCREEN_H[i]
            val cx = BOX / 2f + SCREEN_X[i] * apart
            val cy = BOX / 2f + SCREEN_Y[i]
            stands[i].flat(cx - sw / 2f, cy - sh / 2f, sw, sh, SCREEN_R[i], box)
            low[i].set(stands[i]).lift(-26f).grow(0.92f)
            stack.stacked(i, box, lies[i])
            above[i].set(lies[i]).lift(DROP)
            turns[i].mix(stands[i], above[i], 0.5f).grow(1.12f).lift(34f)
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
            val fold = FOLD_AT[i]
            val land = fold + FOLD_MS
            when {
                ms < fold -> {
                    val k = part(ms, RISE_AT[i], RISE_MS)
                    p.pose.mix(low[i], stands[i], PlateStack.OUT.getInterpolation(k))
                    p.look.mix(dim[i], screen[i], min(1f, k * 1.8f))
                }
                ms < land -> {
                    val k = part(ms, fold, FOLD_MS)
                    p.pose.bend(stands[i], turns[i], above[i], PlateStack.IN_OUT.getInterpolation(k))
                    p.look.mix(screen[i], inMark[i], if (i == 0) k else k * 0.55f)
                }
                else -> {
                    val k = part(ms, land, SETTLE_MS)
                    p.pose.mix(above[i], lies[i], PlateStack.SETTLE.getInterpolation(k))
                    p.look.mix(screen[i], inMark[i], if (i == 0) 1f else 0.55f + 0.45f * min(1f, k * 1.4f))
                    if (i == 0) p.look.flash = 0.42f * bump(part(ms, land + 90f, 620f))
                }
            }
        }
        // The last one has landed: a ring goes out from under it, and the light runs up through the plates once.
        ring = part(ms, FOLD_AT[0] + FOLD_MS + 90f, 900f)
        val run = part(ms, LIGHT_AT, LIGHT_MS)
        stack.climbing = if (run <= 0f || run >= 1f) 0f else sin(PI.toFloat() * run)
        stack.phase = 2f * PI.toFloat() * run
        for (i in words.indices) {
            val k = PlateStack.OUT.getInterpolation(part(ms, WORDS_AT + i * 110f, 460f))
            words[i].alpha = k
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
        for (i in words.indices) words[i].alpha = wordsFrom[i] * (1f - part(ms, 0f, 190f))
        onArriving(part(ms, OUT_MS * 0.66f, OUT_MS * 0.34f))
    }

    /** For the mock-ups: stopped [ms] in. */
    fun previewAt(ms: Float) {
        stop()
        drawsAll = false
        stage = Stage.COMING
        time = ms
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
        // The mark, in units of its box of 120, as PlateStack has it: what's drawn of it is 98 high, from 11 down.
        private const val BOX = 120f
        private const val SIDE = 60f
        private const val CORNER = 9f
        private const val TOP = 11f
        private const val TALL = 98f

        // The three screens, from the mark's top plate down: a wall panel, a tablet, a phone. In units.
        private val SCREEN_W = floatArrayOf(124f, 88f, 40f)
        private val SCREEN_H = floatArrayOf(66f, 64f, 82f)
        private val SCREEN_R = floatArrayOf(7f, 7f, 8f)
        private val SCREEN_X = floatArrayOf(0f, -1f, 1f)
        private val SCREEN_Y = floatArrayOf(4f, -8f, -4f)
        private val SCREEN_LIT = floatArrayOf(1f, 0.6f, 0.6f)

        // When each comes up, and when it turns: the phone lies down first, the panel lands on top.
        private val RISE_AT = floatArrayOf(0f, 110f, 200f)
        private const val RISE_MS = 560f
        private val FOLD_AT = floatArrayOf(1_000f, 850f, 700f)
        private const val FOLD_MS = 620f
        private const val SETTLE_MS = 420f
        private const val DROP = 15f
        private const val WORDS_AT = 1_480f
        private const val LIGHT_AT = 2_100f
        private const val LIGHT_MS = 1_500f

        /** All of the way in, and the way out. */
        const val IN_MS = LIGHT_AT + LIGHT_MS
        const val OUT_MS = 760f

        /** The plain one's words and button are there. */
        private const val READY_MS = WORDS_AT + 110f + 460f

        // The glass's way out, seconds after the tap: the next scene's words, and its own stack.
        private const val NEXT_AT = 0.42f
        private const val GONE_AT = 1.36f

        private const val STEP_MS = 34f
        private const val SLOWEST = 4f

        private const val SIDES = 24f
        private const val EDGE = 20f
        private const val MARK_GAP = 26f
        private const val BUTTON_GAP = 26f

        /** How far [ms] is on the way that starts at [from] and takes [over], 0 to 1. */
        private fun part(ms: Float, from: Float, over: Float) = ((ms - from) / over).coerceIn(0f, 1f)

        /** Up fast and slowly down again. */
        private fun bump(k: Float) = if (k <= 0f || k >= 1f) 0f else if (k < 0.18f) k / 0.18f else (1f - k) / 0.82f
    }
}
