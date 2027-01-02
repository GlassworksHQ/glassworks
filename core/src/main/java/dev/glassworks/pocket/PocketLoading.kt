/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.SystemClock
import android.text.SpannableString
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.animation.AnimationUtils
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.i18n.Catalog
import dev.glassworks.platform.AppWindow
import dev.glassworks.platform.Platform
import dev.glassworks.setup.LoadingOverlay
import dev.glassworks.setup.RefusedScreen
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter
import dev.glassworks.ui.Motion
import dev.glassworks.ui.PlateStack
import dev.glassworks.ui.PlateStack.Place
import dev.glassworks.ui.PlateStack.Pose
import kotlin.math.PI
import kotlin.math.cos

private val T = Catalog("pocket")

/**
 * Glassworks Pocket's loading screen (#1878). Android's splash shows the app's icon, a plate standing in a pocket. This
 * goes on from that picture: the plate rises out of the pocket and lies back as the top of a stack, light climbs the
 * plates while the page loads, and then the top plate lifts off and unfolds into the page. It's one plate from the icon
 * to the dashboard ([PlateStack]).
 *
 * What comes when is [LoadingClock]'s; this draws it. With animations off it's the stack, still, and then the page.
 * Main thread.
 *
 * @param page what's under this screen now: the top plate carries it as it unfolds.
 * @param tryNow someone doesn't want to wait for the next try.
 * @param leave someone takes the other way than waiting ([elsewhere]).
 * @param atHome someone says that they're at home ([asks]).
 * @param slow it has kept someone waiting for [SLOW_MS], and says so now.
 * @param over what's open over this screen, which this one mustn't silence.
 */
@SuppressLint("ViewConstructor")
internal class PocketLoading(context: Context, private val page: () -> View?, private val tryNow: () -> Unit,
    private val leave: () -> Unit = {}, private val atHome: () -> Unit = {}, private val slow: () -> Unit = {}, private val over: () -> View? = { null }) : FrameLayout(context) {
    private val dp = resources.displayMetrics.density
    internal val clock = LoadingClock()

    /** It covers the page: from [connecting] or [unreachable] until [hide], which it unfolds after. */
    val isShowing get() = clock.waiting

    private val word = text(25f, 600, Glass.TX).apply {
        letterSpacing = -0.03f
        val name = T("pocket.name")
        text = SpannableString(name).apply { setSpan(ForegroundColorSpan(POCKET), name.indexOf(' ') + 1, name.length, 0) }
    }
    private val line = text(15f, Inter.REGULAR, Glass.MU).apply {
        setLineSpacing(0f, 1.2f)
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }

    /** The seconds to the next try, under [line] and apart from it: TalkBack says what's wrong once, and not every second. */
    private val wait = text(15f, Inter.REGULAR, Glass.MU).apply {
        setLineSpacing(0f, 1.2f)
        ellipsize = TextUtils.TruncateAt.END
    }
    private val again = button(T("pocket.loading.tryNow")) {
        val then = stuck
        if (then == null) { retrying(); changed(); tryNow() } else if (SystemClock.elapsedRealtime() - stuckAt > HomeWord.LATE_TAP_MS) then()
    }

    /** What [again] does while waiting is no use ([stuck]). */
    private var stuck: (() -> Unit)? = null

    /** [stuck]'s second way, "Use another account": Home Assistant refuses this one, which has words of its own ([refused]). */
    private var stuckSecond: (() -> Unit)? = null
    private val refused by lazy(LazyThreadSafetyMode.NONE) {
        fun tap(then: () -> Unit) { if (SystemClock.elapsedRealtime() - stuckAt > HomeWord.LATE_TAP_MS) then() }
        RefusedScreen(context).apply {
            onRetry = { tap { stuck?.invoke() } }
            covered = { over() != null }
            onSwitch = { tap { stuckSecond?.invoke() } }
            onOther = { leave() }
            visibility = INVISIBLE
            this@PocketLoading.addView(this, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
    }

    /** What that's about, and since when: a tap on what the button was before doesn't count. */
    private var stuckOn: Any? = null
    private var stuckAt = 0L
    val isStuck get() = stuck != null

    /** Another way than waiting, beside [again] or under it: [elsewhere]. */
    private val other = button("") { leave() }

    /** Under both: [asks]. Of its own, so that no other button turns into it under a finger. */
    private val mine = button("") { if (SystemClock.elapsedRealtime() - askedAt > HomeWord.LATE_TAP_MS) atHome() }
    private var askedAt = 0L
    private var asking = false

    /** Asks on [button] whether someone is at home, or, with null, not any more. A tap that was on its way as it came up doesn't count. */
    fun asks(button: String?) {
        if ((button != null) == asking) return
        asking = button != null
        if (button != null) { mine.text = button; askedAt = SystemClock.elapsedRealtime() }
        mine.visibility = if (asking) VISIBLE else GONE
    }

    private fun button(words: String, act: () -> Unit) = text(15f, Inter.MEDIUM, Glass.TX).apply {
        text = words
        val pill = GradientDrawable().apply { cornerRadius = BUTTON_DP * dp / 2; setColor(0x14FFFFFF) }
        background = RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), pill, pill)
        setPadding((22 * dp).toInt(), 0, (22 * dp).toInt(), 0)
        minimumHeight = (BUTTON_DP * dp).toInt()
        isFocusable = true
        saysButton()
        setOnClickListener { act() }
    }
    private val stack = PlateStack(context)
    private val pocket = PocketMark(context)

    /** All that's said and its buttons, which scroll where they need more than the window has. */
    private val words = LoadingWords(context, listOf(word, line, wait, other, again, mine), ::fullHeight)

    private fun text(sp: Float, weight: Int, color: Int) = TextView(context).apply {
        textSize = sp
        typeface = Inter.typeface(context, weight, sp)
        setTextColor(color)
        includeFontPadding = false
        gravity = Gravity.CENTER
    }

    init {
        setWillNotDraw(false)
        addView(words, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        for (v in listOf(stack, pocket)) addView(v)
        mine.visibility = GONE
        clock.still = !Motion.animatorsOn(context)
    }

    // ---- what it says

    private var home = ""
    private var retryAt = 0L

    /** Home Assistant doesn't answer, and says so until a new try has taken [SETTLE_MS]: most fail at once. */
    private var unreachable = false

    /** [late] is on its way: a page that starts over doesn't start the wait over. */
    private var timed = false
    private val late = Runnable { say(); slow() }
    private val settle = Runnable {
        unreachable = false
        clock.troubled = false
        say()
    }
    private val count = object : Runnable {
        override fun run() {
            val left = retryAt - SystemClock.elapsedRealtime()
            wait.text = if (left > 0) T("pocket.loading.retryIn", "seconds" to (left + 999) / 1000) else T("pocket.loading.retrying")
            if (left > 0) postDelayed(this, (left - 1) % 1000 + 1)
        }
    }

    /** On the way to [home]. Only a slow one gets words. */
    fun connecting(home: String) {
        this.home = home
        opened = null
        unstuck()
        clock.cover()
        if (unreachable) {
            retrying()
            removeCallbacks(settle)
            postDelayed(settle, SETTLE_MS)
        } else {
            says(connectingTo())
            if (!clock.says && !timed) postDelayed(late, SLOW_MS)
            timed = true
        }
        changed()
    }

    /** [home] doesn't answer, in these [words] if there's more to say. The next try is at [retryAt], in SystemClock.elapsedRealtime. */
    fun unreachable(home: String, retryAt: Long, words: String? = null) {
        this.home = home
        this.retryAt = retryAt
        opened = null
        unstuck()
        clock.cover()
        removeCallbacks(late)
        timed = false
        removeCallbacks(settle)
        unreachable = true
        clock.troubled = true
        clock.says = true
        says(words ?: if (home.isEmpty()) LoadingOverlay.UNREACHABLE else T("pocket.loading.unreachable", "home" to home))
        removeCallbacks(count)
        count.run()
        changed()
    }

    /** Nothing gets through by waiting: it says [words] and [why], and [act] is on the button, which does [then], for the network [on]. */
    fun stuck(words: String, why: String, act: String, on: Any?, then: () -> Unit) =
        stuck(words, why, act, on, secondAct = null, secondThen = null, then = then)

    /** As [stuck], with a second button [secondAct] running [secondThen] beside [act]: the account is refused, and it looks as on a panel. */
    fun stuck(
        words: String,
        why: String,
        act: String,
        on: Any?,
        secondAct: String?,
        secondThen: (() -> Unit)?,
        then: () -> Unit,
    ) {
        if (stuck == null || again.text.toString() != act || stuckOn != on) stuckAt = SystemClock.elapsedRealtime()
        stuckOn = on
        val was = stuckSecond != null
        startOver()
        opened = null
        clock.cover()
        clock.troubled = true
        clock.says = true
        again.text = act
        stuck = then
        if (secondAct != null && secondThen != null) {
            stuckSecond = secondThen
            line.text = "" // said again once it's wanted again
            if (refused.say(words, why, act, secondAct) || !was) refused.announce(comes = !was)
            refused.other(other.text.toString(), offered)
            this.words.measureAgain()
        } else {
            says(words)
            wait.text = why
        }
        changed()
    }

    private fun unstuck() {
        if (stuck == null) return
        stuck = null
        if (stuckSecond != null) { stuckSecond = null; refused.live = false; show(refused, 0f); words.measureAgain() }
        clock.troubled = false
        again.text = T("pocket.loading.tryNow")
    }

    private fun connectingTo() = if (home.isEmpty()) LoadingOverlay.CONNECTING else T("pocket.loading.connecting", "home" to home)

    private fun say() {
        clock.says = true
        says(connectingTo())
        changed()
    }

    /** Setting the same words again would say them again. */
    private fun says(words: String) {
        if (line.text.toString() == words) return
        line.text = words
        this.words.scrollTo(0, 0)
    }

    private fun retrying() {
        removeCallbacks(count)
        retryAt = 0
        count.run()
    }

    /** The page is there: the stack opens into it. */
    fun hide() {
        if (!isShowing) return
        removeCallbacks(late)
        removeCallbacks(settle)
        removeCallbacks(count)
        unreachable = false
        timed = false
        clock.ready()
        changed()
    }

    /** Another home opens: nothing that was said of the last one is about it. */
    fun startOver() {
        unstuck()
        for (r in listOf(late, settle, count)) removeCallbacks(r)
        unreachable = false
        timed = false
        retryAt = 0
        clock.troubled = false
        clock.says = false
    }

    /** It has said where to, or that nobody answers: someone has waited. */
    val saysWhy get() = clock.says

    private var offered = false

    /**
     * Another way than waiting, in [words]. They have their room before they're [offered], so that the stack doesn't move for
     * them.
     */
    fun elsewhere(words: String, offered: Boolean) {
        if (other.text.toString() != words) other.text = words
        if (stuckSecond != null) refused.other(words, offered)
        if (this.offered == offered) return
        this.offered = offered
        changed()
    }

    private var opened: (() -> Unit)? = null

    /** Runs [then] once nothing of this is over the page any more: now, or after it unfolds. Not when it's covered again first. */
    fun afterwards(then: () -> Unit) { if (clock.shown) opened = then else then() }

    // ---- the splash before it

    /** The first picture fades in: no splash showed it already. */
    private var fadesIn = true
    private val begin = Runnable { begin() }
    private var waitsForSplash = false
    private var drawn = false

    private fun begin() {
        if (!waitsForSplash) return
        waitsForSplash = false
        removeCallbacks(begin)
        clock.start()
        changed()
    }

    /**
     * Goes on from Android 12's launch splash. Android leaves it up until this has drawn once, and it shows this
     * screen's first picture: with it gone, the same picture is there and starts to move. An older Android has none, and a
     * start without one goes on by itself. [splash]: there may be one. Not when Android only made the activity again, for
     * another language or font size.
     */
    fun startFrom(activity: Activity, splash: Boolean = true) {
        waitsForSplash = true
        fadesIn = !splash || !AppWindow.onSplashEnd(activity, ::takeOver)
        if (fadesIn) begin()
    }

    /** The splash goes now. [icon]: the view its icon is in, still in its place. */
    internal fun takeOver(icon: View?) {
        if (icon == null || icon.width == 0) fadesIn = true else if (waitsForSplash) {
            // Where Android really put it.
            val (x, y) = IntArray(2).also(icon::getLocationInWindow)
            val unit = icon.width / SPLASH_VIEW
            getLocationInWindow(here)
            seatAt = Place(x + icon.width / 2f - 60 * unit - here[0], y + icon.height / 2f - 60 * unit - here[1], unit)
            seat()
            frame()
        }
        begin()
    }

    // ---- time

    private var last = 0L
    private var ticking = false

    /** The next frame. Not an animator's: Android ends those by itself in some battery savers, and this would stay up. */
    private val tick = Runnable {
        ticking = false
        clock.step((AnimationUtils.currentAnimationTimeMillis() - last).toFloat())
        changed()
    }

    /** The setting for animations, as it was when someone last came to the app. */
    private var off = !Motion.animatorsOn(context)

    /** Something lies over it, the setup's picture of the dashboard: nobody sees it move, and it's gone the moment the page is there. */
    var covered = false
        set(v) { if (field != v) { field = v; changed() } }

    /** Draws where the clock is, and lets it run on while something moves. */
    private fun changed() {
        val still = off || covered || !AppWindow.animates
        if (still != clock.still) clock.still = still
        frame()
        if (!clock.moving || !isAttachedToWindow || windowVisibility != VISIBLE) return stop()
        if (ticking) return
        ticking = true
        last = AnimationUtils.currentAnimationTimeMillis()
        postOnAnimation(tick)
    }

    private fun stop() {
        ticking = false
        removeCallbacks(tick)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        changed()
    }

    override fun onDetachedFromWindow() {
        stop()
        for (r in listOf(late, settle, count, begin)) removeCallbacks(r)
        carry(null)
        hush(false)
        super.onDetachedFromWindow()
    }

    /** Someone has the app in front. */
    private var looking = false

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        // Someone who left in the middle of it doesn't come back to the rest of it.
        if (visibility == VISIBLE) clock.comeBack() else if (looking) clock.leave()
        looking = visibility == VISIBLE
        off = !Motion.animatorsOn(context)
        changed()
    }

    // ---- places

    private val here = IntArray(2)
    private var seatAt: Place? = null
    private var standAt = Place(0f, 0f, 1f)
    private val seat = Pose()
    private val full = Pose()
    private val stood = List(3) { Pose() }
    private val above = Pose()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (stuckSecond != null) (refused.layoutParams as LayoutParams).run {
            topMargin = maxOf(REFUSED_EDGE_DP * dp, barTop).toInt()
            bottomMargin = maxOf(REFUSED_EDGE_DP * dp, barBottom).toInt()
            refused.keepClear(barLeft, 0, barRight, 0)
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /** How high the words and the buttons are in a window [w] wide, once they're measured for it. */
    private inner class Room(w: Int) {
        // The words' room is the same whatever they say, so that the stack never moves for them.
        val lines = line.lineCount * line.lineHeight
        val between = (BUTTONS_GAP_DP * dp).toInt()
        val both = again.measuredWidth + between + other.measuredWidth
        val beside = both <= w - 2 * SIDE_DP * dp
        val buttons = if (beside) maxOf(again.measuredHeight, other.measuredHeight) else again.measuredHeight + between + other.measuredHeight
        private val more = if (mine.visibility == GONE) 0 else between + mine.measuredHeight
        val words = word.measuredHeight + lines + maxOf(wait.measuredHeight, wait.lineHeight) + buttons + more + (LINE_GAP_DP + BUTTON_GAP_DP) * dp
        val whole = words + head + foot
    }

    /** What [words] need to show all of it, edges too, or 0 while they say nothing: then there's the picture to see, or [refused]. */
    private fun fullHeight(w: Int) = if (clock.says && stuckSecond == null) Room(w).whole.toInt() else 0

    /** Where the words may start and end: this is drawn under Android's bars, and a button there couldn't be tapped. */
    private val head get() = maxOf(EDGE_DP * dp, barTop)
    private val foot get() = maxOf(EDGE_DP * dp, barBottom)
    private var barTop = 0f
    private var barBottom = 0f
    private var barLeft = 0
    private var barRight = 0

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        val (left, top, right, bottom) = Platform.safeAreaInsets(insets, rootView)
        barLeft = left
        barRight = right
        barTop = top.toFloat()
        barBottom = bottom.toFloat()
        maxOf(left, right).let { if (words.paddingLeft != it) words.setPadding(it, 0, it, 0) } // the same on both sides: under the picture
        words.measureAgain()
        return super.onApplyWindowInsets(insets)
    }

    /** The words fill the window by themselves, and scroll. There's no place for the picture. */
    private var low = false
    private var saidAtLayout = false

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        val h = b - t
        if (w <= 0 || h <= 0) return
        words.layout(0, 0, w, h)
        saidAtLayout = clock.says
        if (stuckSecond != null) layoutRefused(w, h) else layoutWords(w, h)
        stack.layout(0, 0, w, h)
        for (i in stood.indices) stack.stacked(i, standAt, stood[i])
        full.fill(0f, 0f, w.toFloat(), h.toFloat(), AppWindow.corner(this), standAt.unit) // the page ends with the screen's own corners
        if (changed) sky(w, h)
        if (changed || seatAt == null) { // the splash's place is the first screen's: after a turn, the middle of the new one
            getLocationInWindow(here)
            val unit = SPLASH_UNIT_DP * dp
            seatAt = Place(rootView.width / 2f - here[0] - 60 * unit, rootView.height / 2f - here[1] - 60 * unit, unit)
        }
        seat()
        frame()
    }

    private fun layoutWords(w: Int, h: Int) {
        val wide = w - words.paddingLeft - words.paddingRight
        val room = Room(wide)
        low = clock.says && room.whole > h
        val box = minOf(BOX_DP * dp, h - room.words - (WORD_GAP_DP + 2 * EDGE_DP) * dp).coerceAtLeast(MIN_BOX_DP * dp)
        // With large text on a low screen it's the picture that goes over the edge, never the words or a button.
        val top = minOf(MIDDLE * h - box / 2, h - foot - room.words - WORD_GAP_DP * dp - box)
        standAt = Place((w - box) / 2, top, box / 120f)
        fun put(v: View, y: Float) = ((wide - v.measuredWidth) / 2).let { x -> v.layout(x, y.toInt(), x + v.measuredWidth, y.toInt() + v.measuredHeight) }
        val under = if (low) head else top + box + WORD_GAP_DP * dp
        put(word, under)
        put(line, under + word.measuredHeight + LINE_GAP_DP * dp)
        put(wait, (line.top + room.lines).toFloat())
        val row = wait.top + maxOf(wait.measuredHeight, wait.lineHeight) + BUTTON_GAP_DP * dp
        put(again, row)
        put(other, if (room.beside) row else row + again.measuredHeight + room.between)
        put(mine, row + room.buttons + room.between)
        val middle = other.left
        if (room.beside && other.text.isNotEmpty()) {
            again.offsetLeftAndRight((wide - room.both) / 2 - again.left)
            other.offsetLeftAndRight(again.right + room.between - other.left)
        }
        aloneX = (middle - other.left).toFloat()
        aloneY = row.toInt() - other.top.toFloat()
    }

    /** [refused] under the stack, or in the middle where only the words have room. */
    private fun layoutRefused(w: Int, h: Int) {
        val at = refused.layoutParams as LayoutParams
        val words = refused.measuredHeight
        val under = h - at.bottomMargin - words
        val room = under - at.topMargin - WORD_GAP_DP * dp
        low = room < REFUSED_BOX_DP * dp
        val box = minOf(BOX_DP * dp, room).coerceAtLeast(REFUSED_BOX_DP * dp)
        val top = minOf(MIDDLE * h - box / 2, under - WORD_GAP_DP * dp - box)
        standAt = Place((w - box) / 2, top, box / 120f)
        val y = (if (low) (at.topMargin + under) / 2f else top + box + WORD_GAP_DP * dp).toInt()
        refused.layout(0, y, w, y + words)
    }

    /** How far [other] is from the middle of the first row, where it is while there's no [again]. */
    private var aloneX = 0f
    private var aloneY = 0f

    private fun seat() {
        val at = seatAt ?: return
        seat.flat(PocketMark.X, PocketMark.Y, PocketMark.W, PocketMark.H, PocketMark.CORNER, at)
        pocket.layout(at.left.toInt(), at.top.toInt(), (at.left + 120 * at.unit).toInt(), (at.top + 120 * at.unit).toInt())
    }

    // ---- a frame

    /** Everything as it is at the clock's time. */
    private fun frame() {
        hush(clock.shown && !clock.through && isAttachedToWindow)
        // Before this is gone: with animations off that's at once.
        if (stuckSecond != null) refused.live = clock.waiting && clock.troubled && clock.open < 0f
        val there = 1 - clock.vanished
        if (alpha != there) alpha = there
        val seen = if (clock.shown) VISIBLE else GONE
        if (visibility != seen) visibility = seen
        if (!clock.shown) {
            carry(null)
            opened?.let { post(it) }
            opened = null
            return
        }
        if (width == 0) return
        if (saidAtLayout != clock.says) words.measureAgain() // its words may take the picture's place, or give it back
        val at = clock.at
        val open = clock.open
        val lead = clock.lead
        fun way(from: Float, to: Float) = if (open >= 0f) span(open, lead + from * clock.unfold, lead + to * clock.unfold) else 0f
        val bad = clock.trouble
        val fade = if (fadesIn) PlateStack.OUT.getInterpolation(span(at, 0f, 120f)) else 1f

        // Out of the pocket: a small dip, then up. The pocket falls away under it.
        val dip = wave(span(at, 90f, 190f)) * (1 - span(at, 190f, 330f))
        val rise = 62 * square(span(at, 190f, 330f))
        val fall = 4 * dip + 100 * square(span(clock.passed, 250f, 600f))
        pocket.alpha = fade * (1 - span(clock.passed, 330f, 560f))
        pocket.visibility = if (pocket.alpha > 0f) VISIBLE else INVISIBLE
        pocket.translationY = fall * (seatAt?.unit ?: 0f)
        pocket.light = 5 * dip - rise - fall

        // It lies back as the top of the stack.
        val (top, second, third) = stack.plates
        val lying = span(at, 330f, LoadingClock.LAID)
        above.set(seat).lift(rise - 5 * dip)
        if (lying > 0f) {
            via.set(stood[0]).lift(34f).grow(1.12f)
            top.pose.bend(above, via, stood[0], 0.35f * lying + 0.65f * PlateStack.OUT.getInterpolation(lying))
        } else top.pose.set(above)

        // The other two come out from under it.
        val a = at - SPLASH_MS
        val squeeze = if (lead > 0f && open >= 0f) wave(span(open, 0f, lead)) else 0f
        val drop = way(0f, 0.39f)
        second.pose.set(stood[1]).lift(PlateStack.GAP * (1 - PlateStack.SETTLE.getInterpolation(span(a, 430f, 860f))) + 6 * squeeze - 70 * drop * drop)
        third.pose.set(stood[2]).lift(2 * PlateStack.GAP * (1 - PlateStack.SETTLE.getInterpolation(span(a, 480f, 980f))) + 11 * squeeze - 95 * drop * drop)
        second.look.line = PlateStack.SECOND * span(a, 430f, 600f) * (1 - drop)
        third.look.line = PlateStack.THIRD * span(a, 480f, 680f) * (1 - drop)
        stack.climbing = span(a, 900f, 1300f) * (1 - bad)
        stack.phase = a / 1000 * LoadingClock.LIGHT

        // And the top one opens: lifted off, over the whole screen, clear.
        val unfold = way(0f, 1f)
        if (open >= 0f) {
            above.set(top.pose).lift(-3 * squeeze)
            via.set(top.pose).lift(34f).grow(1.5f)
            val ease = PlateStack.IN_OUT.getInterpolation(unfold)
            top.pose.bend(above, via, full, if (lead > 0f) ease else 0.4f * unfold + 0.6f * ease)
        }
        val clear = wave(way(0.415f, 0.88f))
        top.look.glassAt(fade * (1 - bad) * (1 - clear))
        top.look.standing = 1 - lying
        top.look.rim *= 1 - way(0.12f, 0.51f) // it grows with the plate, to a thick gray band
        top.look.trouble = bad
        stack.alpha = if (low) 0f else 1f
        pocket.alpha *= stack.alpha
        stack.invalidate()

        // All of it is out of sight before the page takes touches, for TalkBack too.
        val spoken = if (open >= 0f) 1 - span(open, 0f, 0.25f * clock.unfold) else 1f
        if (stuckSecond != null) show(refused, bad * spoken)
        val usual = if (stuckSecond != null) 0f else spoken // the words of a refused account are in the place of all these
        show(word, PlateStack.OUT.getInterpolation(span(a, 420f, 820f)) * usual)
        show(line, clock.said * usual)
        show(wait, bad * usual)
        show(again, bad * usual)
        show(other, if (!offered || other.text.isEmpty() || stuckSecond != null) 0f else spoken * if (clock.says) clock.said else 1f)
        other.translationX = aloneX * (1 - bad)
        other.translationY = aloneY * (1 - bad)
        other.isEnabled = offered && open < 0f
        if (asking) show(mine, clock.said * spoken) else mine.alpha = clock.said * spoken
        again.isEnabled = clock.troubled && open < 0f && (retryAt > 0 || stuck != null) // not while it's trying already

        night = span(clock.passed, 0f, 400f)
        hole = clear > 0f
        carry(if (hole) top.pose else null)
        invalidate()
    }

    private val via = Pose()

    private fun show(v: View, alpha: Float) {
        v.alpha = alpha
        val seen = if (alpha > 0f) VISIBLE else INVISIBLE
        if (v.visibility != seen) v.visibility = seen
    }

    /** The page goes with the plate, where Android can turn a view like that. A page on a surface of its own can't: it stays, and the plate opens over it. */
    private fun carry(pose: Pose?) {
        if (!AppWindow.turns) return
        val view = if (pose != null) page() else null
        if (carried !== view) {
            if (turns) carried?.let { AppWindow.turn(it, null) }
            carried = view
            turns = view != null && !hasSurface(view)
        }
        if (view == null || pose == null || !turns) return
        getLocationInWindow(here)
        val x = here[0]
        val y = here[1]
        view.getLocationInWindow(here)
        pose.toMatrix(matrix, width.toFloat(), height.toFloat(), scratch)
        matrix.preTranslate((here[0] - x).toFloat(), (here[1] - y).toFloat())
        matrix.postTranslate((x - here[0]).toFloat(), (y - here[1]).toFloat())
        AppWindow.turn(view, matrix)
    }

    private var carried: View? = null

    /** [carried] can be turned: looked up once as it's picked up, since a dashboard is a lot of views. */
    private var turns = false
    private val matrix = Matrix()
    private val scratch = FloatArray(9)

    private fun hasSurface(v: View): Boolean {
        if (v is SurfaceView) return true
        if (v is ViewGroup) for (i in 0 until v.childCount) if (hasSurface(v.getChildAt(i))) return true
        return false
    }

    // ---- the night around it

    private var night = 0f

    /** The top plate is clear enough to see the page through it. */
    private var hole = false
    private val around = Path()
    private val flat = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Glass.BG }
    private val sky = Paint(Paint.ANTI_ALIAS_FLAG).apply { isDither = true }

    private fun sky(w: Int, h: Int) {
        val glow = 0xFF000000.toInt() or part(16) or part(8) or part(0)
        sky.shader = RadialGradient(0f, 0f, 1f, glow, Glass.BG, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(Matrix().apply { setScale(420 * dp, 360 * dp); postTranslate(w / 2f, MIDDLE * h) })
        }
    }

    private fun part(shift: Int) = (((Glass.BG shr shift) and 0xFF) * 0.878f + ((SKY shr shift) and 0xFF) * 0.122f + 0.5f).toInt() shl shift

    override fun onDraw(canvas: Canvas) {
        sky.alpha = (night * 255).toInt()
        if (!hole) {
            canvas.drawColor(Glass.BG)
            if (night > 0f) canvas.drawPaint(sky)
            return
        }
        around.rewind()
        around.fillType = Path.FillType.EVEN_ODD // rewind takes it back
        around.addRect(0f, 0f, width.toFloat(), height.toFloat(), Path.Direction.CW)
        stack.plates[0].pose.addTo(around)
        if (night < 1f) canvas.drawPath(around, flat)
        canvas.drawPath(around, sky)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        // Drawn once, so the splash goes now. If none comes to go, this starts without.
        if (waitsForSplash && !drawn) postDelayed(begin, SPLASH_WAIT_MS)
        drawn = true
    }

    /** Nothing gets through to a page that isn't there to see: no touch, no mouse, and no finger that explores with TalkBack. */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent) = true

    override fun onHoverEvent(event: MotionEvent): Boolean {
        super.onHoverEvent(event)
        return !clock.through
    }

    /**
     * Once the page is nearly there ([LoadingClock.through]), a finger that comes down is the page's, from its first touch to
     * its last. One that came down before that stays here until it lifts: the page never gets half a tap.
     */
    override fun dispatchTouchEvent(event: MotionEvent) =
        if (event.actionMasked == MotionEvent.ACTION_DOWN && clock.through) false else super.dispatchTouchEvent(event)

    /** What's under this: TalkBack says nothing of a page nobody can see. What's [over] it still speaks. */
    private var hushed: Hush? = null

    private fun hush(on: Boolean) {
        if (on == (hushed != null)) return
        hushed?.end()
        hushed = null
        val all = (parent as? ViewGroup)?.takeIf { on } ?: return
        val above = over()
        hushed = Hush((0 until all.childCount).map(all::getChildAt).filter { it !== this && it !== above }, focus = false)
    }

    companion object {
        /** On the way for this long, it says where to. */
        const val SLOW_MS = 3_000L

        /** A new try shows once it has taken this long. */
        const val SETTLE_MS = 600L

        private const val SPLASH_WAIT_MS = 700L

        /** How much later than the approved phone stack this one starts: the plate is in the pocket first. */
        private const val SPLASH_MS = 290f

        // branding/boot/pocket_icon.py draws the splash's icon on 288 dp, 1.5 dp to a unit. The view Android has it in is
        // the part that shows, 192 dp.
        private const val SPLASH_VIEW = 128f
        private const val SPLASH_UNIT_DP = 1.5f

        // The approved layout, in dp of a screen 690 high.
        private const val BOX_DP = 180f
        private const val MIN_BOX_DP = 72f
        private const val MIDDLE = 280f / 690f
        private const val EDGE_DP = 24f
        internal const val SIDE_DP = 30f

        /** A refused account's words come nearer to the edges before they get smaller, and a stack smaller than this isn't worth its room. */
        private const val REFUSED_EDGE_DP = 12f
        private const val REFUSED_BOX_DP = 56f
        private const val WORD_GAP_DP = 20f
        private const val LINE_GAP_DP = 12f
        private const val BUTTON_GAP_DP = 18f
        private const val BUTTON_DP = 44f
        private const val BUTTONS_GAP_DP = 10f

        private const val POCKET = 0xFFA5B4FC.toInt()
        private const val SKY = 0xFF4F7CF0.toInt()

        private fun span(t: Float, from: Float, to: Float) = ((t - from) / (to - from)).coerceIn(0f, 1f)
        private fun wave(x: Float) = 0.5f - 0.5f * cos(PI.toFloat() * x)
        private fun square(x: Float) = x * x
    }
}
