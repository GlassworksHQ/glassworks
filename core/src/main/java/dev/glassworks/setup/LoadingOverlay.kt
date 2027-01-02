/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.os.SystemClock
import android.text.Layout
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import dev.glassworks.frame.BootRest
import dev.glassworks.i18n.Catalog
import dev.glassworks.platform.Platform
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter
import dev.glassworks.ui.StackView
import dev.glassworks.ui.StackView.Look

private val T = Catalog("onboarding")

/**
 * The connecting screen (#63): the boot animation's last frame, carried on. The stack and the
 * "Glassworks" wordmark stay exactly where the boot left them (branding/boot's layout: a 960x480
 * reference page scaled to the screen), on flat night, and only the line under them changes: the
 * boot's "On Aqara S1 Plus" becomes the state ("Starting up", "Connecting to Wi-Fi…", "Connecting to Home
 * Assistant · host"). The stack tells the state as drawn: light rising while it connects, dimmed plates
 * when there is no network to use, the top plate rose and dashed when Home Assistant doesn't answer. A refused account
 * is nothing to wait for: it has a screen of its own over all that ([RefusedScreen]).
 *
 * The first frame is the boot's own ([bootRest], drawn at its trim offset) and fades into the live stack,
 * so nothing jumps. A new state shows only once it has held for [SETTLE_MS], and the one shown stays at
 * least [HOLD_MS]: a state that flickers during boot shows once. An update of the same state (the
 * countdown) changes the words only. MainActivity shows it on page start and hides it on first
 * contentful paint.
 */
class LoadingOverlay(
    context: Context,
    private val bootRest: BootRest? = null,
    private val scaleFloor: Float = 0f,
) : FrameLayout(context) {

    /** What the screen says. */
    sealed interface State {
        /** Light rising: on the way. [detail] is the host, or a line of text when [host] is false. */
        data class Connecting(val title: String, val detail: String, val host: Boolean = true) : State

        /** Nothing to wait for (Wi-Fi off, no network): dimmed plates and, when given, a way to fix it. With a [secondaryAction], the account is refused. */
        data class Offline(
            val title: String,
            val detail: String,
            val action: String? = null,
            val secondaryAction: String? = null,
        ) : State {
            val refused get() = action != null && secondaryAction != null
        }

        /** Home Assistant doesn't answer: the top plate rose and dashed, and when it tries again. [other]: another one does. */
        data class Unreachable(val host: String, val retryAt: Long, val other: Boolean = false) : State
    }

    /** The [State.Offline] button. */
    var onAction: (() -> Unit)? = null

    /** "Try again" and "Use another account" where the account is refused. Neither is ever asked for once that's over. */
    var onRefusedRetry: (() -> Unit)? = null
    var onSwitchAccount: (() -> Unit)? = null

    /** Something else is open over this screen. */
    var covered: () -> Boolean = { false }

    var isShowing = false
        private set

    /** The state on screen. */
    var state: State? = null
        private set

    /** The state asked for last; it shows once it has settled. */
    private var target: State? = null
    private var targetSince = 0L
    private var shownSince = 0L

    /** The boot's last frame, by resource id; null when it can't load (the live screen shows at once). Public for tests. */
    var loadRest: (Int) -> android.graphics.drawable.Drawable? = { id -> runCatching { context.getDrawable(id) }.getOrNull() }

    private val rest = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_XY; visibility = View.GONE }
    private val stack = StackView(context).apply { viewBox = true }
    private val word = TextView(context).apply {
        text = WORDMARK
        setTextColor(Glass.TX)
        includeFontPadding = false
        gravity = Gravity.CENTER
        letterSpacing = -0.03f
    }
    private val line = TextView(context).apply {
        setTextColor(Glass.MU)
        includeFontPadding = false
        gravity = Gravity.CENTER
        setSingleLine()
        if (scaleFloor > 0f) ellipsize = TextUtils.TruncateAt.END
    }
    private val defaultBreak = line.breakStrategy
    private var appliedLines = 1
    private var appliedEllipsize: TextUtils.TruncateAt? = if (scaleFloor > 0f) TextUtils.TruncateAt.END else null
    private var appliedBreak = defaultBreak
    private var countdownDigits = 2
    private var measuredW = 0
    private var measuredH = 0

    /** [State.Offline]'s button. Made when it's first shown, as [refused] is: most starts never need them. */
    private val button = lazy(LazyThreadSafetyMode.NONE) {
        Glass(context).ghost("").apply { setOnClickListener { onAction?.invoke() } }.also { under(it, LayoutParams(-2, -2)) }
    }

    /** The whole screen once Home Assistant refuses the account: it covers the boot's mark and the line. */
    private val refused = lazy(LazyThreadSafetyMode.NONE) {
        RefusedScreen(context, StackView(context).apply { viewBox = true; looks = List(3) { Look.DIM } }).apply {
            setBackgroundColor(Glass.BG)
            onRetry = { onRefusedRetry?.invoke() }
            onSwitch = { onSwitchAccount?.invoke() }
            covered = { this@LoadingOverlay.covered() }
            under(this, LayoutParams(-1, -1))
            keepClear()
        }
    }

    private var safeArea = IntArray(4)

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        safeArea = Platform.safeAreaInsets(insets, rootView)
        if (refused.isInitialized()) refused.value.keepClear()
        return super.onApplyWindowInsets(insets)
    }

    private fun RefusedScreen.keepClear() = keepClear(safeArea[0], safeArea[1], safeArea[2], safeArea[3])

    /** Its buttons and its voice are only there while it's what is so, and out from under the boot's picture. */
    private fun refusedLive() {
        if (refused.isInitialized()) refused.value.live = isShowing && come == 1f && state.refuses && target.refuses
    }

    private val State?.refuses get() = (this as? State.Offline)?.refused == true

    /** Over everything but the boot's picture. */
    private fun under(v: View, at: LayoutParams) { v.visibility = View.GONE; addView(v, indexOfChild(rest), at) }

    /** What comes and goes with a state: the line, or the whole of [refused]. */
    private fun words(): View = if (state.refuses) refused.value else line

    /** The boot's device line, in its small spaced capitals ("" without a boot frame). */
    private val deviceLine = bootRest?.line?.uppercase().orEmpty()

    private val settle = Runnable { settle() }
    private val tick = object : Runnable {
        override fun run() {
            val s = state as? State.Unreachable ?: return
            line.text = formatLine(s)
            postDelayed(this, 1000)
        }
    }

    init {
        setBackgroundColor(Glass.BG) // flat night, as the boot ends: nothing to band
        isClickable = true // swallow touches while the page underneath is blank
        addView(stack)
        addView(word)
        addView(line)
        addView(rest) // on top: the first frame is exactly the boot's; the live screen shows as it fades
        visibility = View.GONE
    }

    // ------------------------------------------------------------------ the boot's layout

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val w = measuredWidth; val h = measuredHeight
        if (w <= 0 || h <= 0) return
        measuredW = w; measuredH = h
        applyType(w, h)
        val scale = scale(w, h)
        val side = (STACK_CSS * scale).toInt()
        stack.measure(MeasureSpec.makeMeasureSpec(side, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(side, MeasureSpec.EXACTLY))
        rest.drawable?.let { d -> rest.measure(MeasureSpec.makeMeasureSpec(d.intrinsicWidth, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(d.intrinsicHeight, MeasureSpec.EXACTLY)) }
        measureExact(word, w, (WORD_CSS * WORD_LINE * scale).toInt())
        // Some have more to say than fits beside each other: more lines, clear of the edges.
        val isBoot = isBootLine
        val isEnlarged = !isBoot && enlarged(w, h)
        val ls = if (isBoot) scale else lineScale(w, h)
        val cur = state
        if (!isBoot && (cur is State.Unreachable || cur is State.Connecting)) {
            val formatted = formatLine(cur, w, h)
            if (line.text.toString() != formatted) line.text = formatted
        }
        val words = line.text.toString()
        val wrapAt = if (isEnlarged) 0.86f else 0.96f
        if (!isBoot && line.maxLines != 1 && ('\n' in words || line.paint.measureText(words) > w * wrapAt)) {
            val wrapW = (w * 0.86f).toInt()
            line.measure(MeasureSpec.makeMeasureSpec(wrapW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.AT_MOST))
            // On a small dense screen at large font scale, a long offline paragraph can crowd out the
            // wordmark and button: step the text down (never below the readable floor) so nothing overlaps.
            if (isEnlarged && cur is State.Offline && line.measuredHeight > h * 0.52f) {
                var px = line.textSize
                val minPx = LINE_CSS * LINE_SCALE_FLOOR
                while (line.measuredHeight > h * 0.52f && px > minPx) {
                    px = (px * 0.9f).coerceAtLeast(minPx)
                    line.setTextSize(TypedValue.COMPLEX_UNIT_PX, px)
                    line.measure(MeasureSpec.makeMeasureSpec(wrapW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.AT_MOST))
                }
            }
            // The same room around them as around one line: without font padding, letters reach past the text's own height.
            measureExact(line, line.measuredWidth, line.measuredHeight + (line.textSize * 0.6f).toInt())
        } else measureExact(line, w, (LINE_CSS * 1.6f * ls).toInt())
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l; val h = b - t
        if (w <= 0 || h <= 0) return
        val scale = scale(w, h)
        val viewH = h / scale
        val lockTop = (viewH - (STACK_CSS + GAP_CSS + WORD_CSS * WORD_LINE)) / 2
        val sx = w / 2f - STACK_CSS / 2 * scale
        val sy = lockTop * scale
        stack.layout(sx.toInt(), sy.toInt(), sx.toInt() + stack.measuredWidth, sy.toInt() + stack.measuredHeight)
        if (refused.isInitialized()) refused.value.run { if (visibility == View.VISIBLE) layout(0, 0, w, h) }
        bootRest?.let { br -> rest.layout(br.left, br.top, br.left + rest.measuredWidth, br.top + rest.measuredHeight) }
        val wordTop = ((lockTop + STACK_CSS + GAP_CSS) * scale).toInt()
        word.layout(0, wordTop, w, wordTop + word.measuredHeight)
        // The status line takes the device line's place, near the bottom: the same centre line.
        val isBoot = isBootLine
        val isEnlarged = !isBoot && enlarged(w, h)
        val ls = if (isBoot) scale else lineScale(w, h)
        val deviceMid = if (isBoot) (viewH - DEVICE_BOTTOM - DEVICE_CSS / 2) * scale else h - (DEVICE_BOTTOM + DEVICE_CSS / 2) * ls
        // More lines on a narrow screen grow upwards from the edge's own margin.
        val lineTop = (deviceMid - line.measuredHeight / 2f).coerceAtMost(h - LINE_CSS * 0.6f * ls - line.measuredHeight).toInt()
        val lineLeft = (w - line.measuredWidth) / 2
        line.layout(lineLeft, lineTop, lineLeft + line.measuredWidth, lineTop + line.measuredHeight)
        val baseGap = (12f * scale).toInt().coerceAtLeast(8)
        val gap = if (isEnlarged) maxOf(baseGap, 20) else baseGap
        // Offline's action button: between the wordmark and the line.
        val v = if (button.isInitialized()) button.value.takeIf { it.visibility == View.VISIBLE } else null
        if (v == null) {
            if (!isBoot && state is State.Unreachable && word.bottom > lineTop - gap) {
                makeRoom(lineTop - gap, baseGap, (GAP_CSS * scale).toInt())
            }
            return
        }
        val side = (24f * scale).toInt().coerceAtLeast(16)
        v.measure(MeasureSpec.makeMeasureSpec((w - 2 * side).coerceAtLeast(0), MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(h, MeasureSpec.AT_MOST))
        // Lift the wordmark and stack only by what is missing for the wanted gaps above and below the button.
        makeRoom(lineTop - v.measuredHeight - 2 * gap, baseGap, (GAP_CSS * scale).toInt())
        val y = ((word.bottom + lineTop) / 2f - v.measuredHeight / 2f).toInt()
        val x = (w - v.measuredWidth) / 2
        v.layout(x, y, x + v.measuredWidth, y + v.measuredHeight)
    }

    /** Moves the wordmark up to end at [bottom] if it's lower, with the stack over it, smaller if it must be, from [top] down. */
    private fun makeRoom(bottom: Int, top: Int, between: Int) {
        if (word.bottom <= bottom) return
        word.offsetTopAndBottom(maxOf(bottom - word.bottom, top - word.top))
        val under = word.top - between
        val size = minOf(stack.measuredHeight, under - top).coerceAtLeast(0)
        val left = (width - size) / 2
        val st = (under - size).coerceAtLeast(top)
        stack.layout(left, st, left + size, st + size)
    }

    private fun measureExact(v: View, w: Int, h: Int) =
        v.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))

    // branding/boot/target.py Layout. A density override must never move the live stack away from the baked one.
    private fun scale(w: Int = width, h: Int = height): Float =
        if (w > 0) maxOf(minOf(w / REF_W, h / REF_H), scaleFloor)
        else if (scaleFloor > 0f) scaleFloor else resources.displayMetrics.density

    // Status words stay readable on small or dense screens whose frame sets no boot scaleFloor (#4926),
    // without moving or resizing the boot mark and wordmark.
    private fun lineScale(w: Int = width, h: Int = height): Float {
        val boot = scale(w, h)
        if (scaleFloor > 0f) return boot
        val floor = maxOf(LINE_SCALE_FLOOR, resources.displayMetrics.density)
        return maxOf(boot, floor) * resources.configuration.fontScale.coerceAtLeast(1f)
    }

    /** True when status words are enlarged past the boot scale. */
    private fun enlarged(w: Int = width, h: Int = height): Boolean = lineScale(w, h) > scale(w, h)

    private val isBootLine: Boolean
        get() = bootLine == true || (bootLine == null && deviceLine.isNotEmpty() && line.text == deviceLine)

    // ------------------------------------------------------------------ showing

    /**
     * Shows (or updates) the screen. The first show continues the boot's last frame; later states show
     * once settled (see the class), and an update of the same state changes only its words.
     */
    fun show(s: State) {
        val now = SystemClock.uptimeMillis()
        if (!isShowing) {
            isShowing = true
            target = s; targetSince = now
            bind(s, now)
            animate().cancel()
            visibility = View.VISIBLE
            alpha = 1f
            if (!handedOff) { handedOff = true; continueFromBoot() } // only the first: later it's no boot
            refusedLive()
            return
        }
        if (s == target) return
        if (sameKind(s, state) && sameKind(s, target)) {
            // The same state with new words (the countdown's next retry): no transition.
            target = s
            removeCallbacks(settle)
            state = s
            if (bootLine != true) line.text = formatLine(s) // during the device line, the handoff shows it after
            if (s is State.Offline && sayRefused(s)) refused.value.announce(comes = false)
            refusedLive()
            return
        }
        target = s
        targetSince = now
        refusedLive()
        removeCallbacks(settle)
        // A fade already running ends on the words it started with, never this newer state's (verifier
        // 4bc205dc): stop it; settle starts a new one. The boot's handoff drives the line itself.
        if (boot?.isRunning != true) { words().run { animate().cancel(); alpha = 1f }; state?.let { line.text = formatLine(it) } }
        postDelayed(settle, maxOf(SETTLE_MS, HOLD_MS - (now - shownSince)))
    }

    /**
     * The boot's last picture stays as it is: the welcome goes on from there ([dev.glassworks.welcome.WelcomeScene]).
     * [release] once that's over.
     */
    fun hold() {
        held = true
        boot?.cancel()
        boot = null
        bootAt(0)
    }

    fun release() {
        if (!held) return
        held = false
        bootAt(BOOT_END_MS)
    }

    private var held = false

    /** The stack as it's drawn, its wordmark and the line under it: the boot's, wherever this screen has them. Null before it's laid out. */
    fun bootLook(): dev.glassworks.welcome.WelcomeScene.Boot? {
        if (!isShowing || width == 0 || word.layout == null) return null
        val unit = STACK_CSS * scale() / 120f
        return dev.glassworks.welcome.WelcomeScene.Boot(dev.glassworks.ui.PlateStack.Place(stack.left.toFloat(), stack.top.toFloat(), unit), word, line.takeIf { it.text.isNotEmpty() })
    }

    private fun settle() {
        if (held) { postDelayed(settle, HOLD_MS); return }
        val t = target ?: return
        if (t == state) return
        val now = SystemClock.uptimeMillis()
        val wait = maxOf(SETTLE_MS - (now - targetSince), HOLD_MS - (now - shownSince))
        val handoff = boot?.takeIf { it.isRunning }?.let { BOOT_END_MS - it.currentPlayTime } ?: 0L
        if (wait > 0 || handoff > 0) { postDelayed(settle, maxOf(wait, handoff, 16L)); return }
        // The line fades to the new words; the stack takes the new state's look.
        val words = words()
        words.animate().cancel()
        words.animate().alpha(0f).setStartDelay(0).setDuration(160).withEndAction { fadedOut(t) }.start()
    }

    /** The words have faded out for [asked]: show the newest state asked for, if it changed meanwhile. Public for tests. */
    fun fadedOut(asked: State) {
        if (!isShowing) return
        bind(target ?: asked, SystemClock.uptimeMillis())
        refusedLive()
        words().run { alpha = 0f; animate().alpha(1f).setDuration(260).start() }
    }

    private fun bind(s: State, now: Long) {
        state = s
        shownSince = now
        countdownDigits = 2
        removeCallbacks(tick)
        if (button.isInitialized()) button.value.visibility = View.GONE
        if (refused.isInitialized()) refused.value.visibility = View.GONE
        configureLineWrap(boot = false, s = s, enlarged = width > 0 && enlarged())
        styleLine(boot = false)
        line.text = formatLine(s)
        when (s) {
            is State.Connecting -> { stack.looks = listOf(Look.LIT, Look.OUTLINE, Look.OUTLINE); stack.rising = true }
            is State.Offline -> {
                stack.looks = listOf(Look.DIM, Look.DIM, Look.DIM)
                stack.rising = false
                if (s.refused) {
                    sayRefused(s)
                    refused.value.run { visibility = View.VISIBLE; announce() }
                } else if (s.action != null) button.value.apply { text = s.action; visibility = View.VISIBLE }
            }
            is State.Unreachable -> {
                stack.looks = listOf(Look.PROBLEM, Look.OUTLINE, Look.OUTLINE)
                stack.rising = false
                postDelayed(tick, 1000)
            }
        }
        words().run {
            alpha = 1f
            word.importantForAccessibility = if (this === line) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO else View.IMPORTANT_FOR_ACCESSIBILITY_NO // it's covered
        }
        requestLayout()
    }

    private fun sayRefused(s: State.Offline): Boolean =
        s.refused && refused.value.say(s.title, s.detail, s.action.orEmpty(), s.secondaryAction.orEmpty())

    /**
     * The first frame: the boot's own, with its device line; then the live stack settles from the boot's
     * float into place, the rising light fades in, and the line turns into the state. One clock drives it
     * all ([bootAt]), so a mock-up can draw any moment of it.
     */
    private fun continueFromBoot() {
        boot?.cancel()
        bootLine = null
        restShown = bootRest?.let { br -> loadRest(br.drawable) }?.let { d ->
            rest.setImageDrawable(d)
            rest.visibility = View.VISIBLE
            true
        } ?: false
        bootAt(0)
        boot = ValueAnimator.ofInt(0, BOOT_END_MS.toInt()).apply {
            duration = BOOT_END_MS
            interpolator = LinearInterpolator()
            addUpdateListener { bootAt((it.animatedValue as Int).toLong()) }
            start()
        }
    }

    private var handedOff = false
    private var boot: ValueAnimator? = null
    private var restShown = false
    private var bootLine: Boolean? = null

    /** How much of the state's words the boot's picture has let through. */
    private var come = 1f

    /** The handoff [t] ms after the first frame. */
    private fun bootAt(t: Long) {
        val after = t - BOOT_HOLD_MS
        // The boot's last frame on top, then dissolved into the live screen.
        if (restShown) {
            rest.alpha = 1f - (after / REST_FADE_MS.toFloat()).coerceIn(0f, 1f)
            rest.visibility = if (rest.alpha > 0f) View.VISIBLE else View.GONE
        }
        // The stack, from the boot's rest pose (its loop's first frame, branding/boot/stack.py float_ at 0.8 s).
        val x = (after / SETTLE_STACK_MS.toFloat()).coerceIn(0f, 1f)
        val k = 1f - (0.5f - 0.5f * kotlin.math.cos(Math.PI.toFloat() * x))
        stack.lifts = FloatArray(3) { BOOT_LIFTS[it] * k }
        stack.glow = 1f - (1f - BOOT_GLOW) * k
        stack.risingMix = 1f - k
        // The line: the device line as the boot drew it (in the boot's frame while that shows), then the state.
        // With the boot's frame on top, its own device line fades with it: the state comes in once it's gone.
        val out = if (restShown) REST_FADE_MS else LINE_OUT_MS
        val device = after < out
        if (bootLine != device) {
            bootLine = device
            configureLineWrap(boot = device, s = state, enlarged = !device && width > 0 && enlarged())
            styleLine(boot = device)
            line.text = if (device) deviceLine else state?.let { formatLine(it) }.orEmpty()
            requestLayout()
        }
        come = ((after - out) / LINE_IN_MS.toFloat()).coerceIn(0f, 1f)
        line.alpha = when {
            device && restShown -> 0f
            device -> 1f - (after / LINE_OUT_MS.toFloat()).coerceIn(0f, 1f)
            else -> come
        }
        words().let { if (it !== line) it.alpha = come }
        refusedLive()
    }

    /** The boot's last frame is on screen (tests). */
    val showsBootFrame get() = rest.visibility == View.VISIBLE && rest.alpha > 0f

    /** What the status line says (tests). */
    val lineText get() = line.text.toString()

    /** For the mock-ups: the handoff stopped at [t] ms, the rising light where it would be then. */
    fun previewBoot(t: Long) {
        boot?.cancel()
        boot = null
        stack.held = (t % StackView.CYCLE_MS) / StackView.CYCLE_MS.toFloat()
        bootAt(t)
    }

    /**
     * For an enlarged or floor-scaled countdown that wouldn't fit on one line, breaks at " · " (dropping the dot)
     * using the widest digits so the line count and logo position never shift as seconds count down.
     */
    private fun formatLine(s: State, w: Int = width, h: Int = height, now: Long = SystemClock.elapsedRealtime()): String {
        // Broken between its two parts, or the second line would begin with the dot.
        if (s is State.Connecting && s.detail.isNotEmpty() && w > 0 && enlarged(w, h)) return lineOf(s, now).let {
            if (line.paint.measureText(it) > w * 0.86f) "${s.title}\n${s.detail}" else it
        }
        if (s !is State.Unreachable || w <= 0 || (!enlarged(w, h) && scaleFloor <= 0f)) return lineOf(s, now)
        val left = ((s.retryAt - now + 999) / 1000).coerceAtLeast(0)
        countdownDigits = maxOf(countdownDigits, left.toString().length)
        val limit = (w * 0.86f).toInt() - 1f
        val wideRetry = T("onboarding.loading.retry_in", "seconds" to "8".repeat(countdownDigits).toInt())
        val retrying = T("onboarding.loading.retrying")
        val wideWhen = if (line.paint.measureText(retrying) > line.paint.measureText(wideRetry)) retrying else wideRetry
        val wideTail = if (s.host.isEmpty()) wideWhen else "$wideWhen · ${s.host}"
        val wideWhole = "$UNREACHABLE · $wideTail"
        if (line.paint.measureText(wideWhole) <= limit) return lineOf(s, now)
        val when_ = if (left > 0) T("onboarding.loading.retry_in", "seconds" to left) else retrying
        val tail = when {
            s.host.isEmpty() -> when_
            line.paint.measureText(wideTail) > limit -> "$when_\n${s.host}"
            else -> "$when_ · ${s.host}"
        }
        val other = if (s.other) "\n" + T("onboarding.loading.other") else ""
        return "$UNREACHABLE\n$tail$other"
    }

    private fun configureLineWrap(boot: Boolean, s: State?, enlarged: Boolean) {
        val lines = when {
            boot -> 1
            enlarged -> when {
                s is State.Offline -> 12
                s is State.Unreachable && s.other -> 10
                s is State.Unreachable -> 5
                else -> 5
            }
            s is State.Offline -> 12 // as many as the way out takes: its last step is the one that helps
            s is State.Unreachable && s.other -> if (scaleFloor > 0f) 8 else 4
            s is State.Unreachable && scaleFloor > 0f -> 5
            else -> 1
        }
        val ellipsize = when {
            boot -> if (scaleFloor > 0f) TextUtils.TruncateAt.END else null
            enlarged -> when {
                s is State.Offline -> null
                s is State.Unreachable && s.other -> null
                else -> TextUtils.TruncateAt.END
            }
            s is State.Offline -> null
            else -> if (scaleFloor > 0f) TextUtils.TruncateAt.END else null
        }
        val strategy = if (!boot && enlarged) Layout.BREAK_STRATEGY_BALANCED else defaultBreak
        if (lines != appliedLines) {
            appliedLines = lines
            line.setSingleLine(lines == 1)
            if (lines > 1) line.maxLines = lines
        }
        if (ellipsize != appliedEllipsize) {
            appliedEllipsize = ellipsize
            line.ellipsize = ellipsize
        }
        if (strategy != appliedBreak) {
            appliedBreak = strategy
            line.breakStrategy = strategy
        }
    }

    private fun applyType(w: Int, h: Int) {
        val boot = scale(w, h)
        val wordPx = WORD_CSS * boot
        if (word.textSize != wordPx) word.setTextSize(TypedValue.COMPLEX_UNIT_PX, wordPx)
        val wordFace = Inter.typeface(context, 200, WORD_CSS, opticalSize = 14)
        if (word.typeface != wordFace) word.typeface = wordFace
        val isBoot = isBootLine
        configureLineWrap(boot = isBoot, s = state, enlarged = !isBoot && enlarged(w, h))
        styleLine(boot = isBoot, w = w, h = h)
    }

    private fun styleLine(boot: Boolean, w: Int = width, h: Int = height) {
        if (boot) {
            val px = DEVICE_CSS * scale(w, h)
            if (line.textSize != px) line.setTextSize(TypedValue.COMPLEX_UNIT_PX, px)
            val face = Inter.typeface(context, Inter.MEDIUM, DEVICE_CSS, opticalSize = 14)
            if (line.typeface != face) line.typeface = face
            if (line.letterSpacing != 0.14f) line.letterSpacing = 0.14f
            line.setTextColor(Color.argb((0.8f * 255).toInt(), Color.red(Glass.FA), Color.green(Glass.FA), Color.blue(Glass.FA)))
        } else {
            val px = LINE_CSS * lineScale(w, h)
            if (line.textSize != px) line.setTextSize(TypedValue.COMPLEX_UNIT_PX, px)
            val face = Inter.typeface(context, Inter.REGULAR, LINE_CSS)
            if (line.typeface != face) line.typeface = face
            if (line.letterSpacing != 0f) line.letterSpacing = 0f
            line.setTextColor(Glass.MU)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != measuredW || h != measuredH) applyType(w, h)
    }

    /** Fades out once the dashboard has painted. */
    fun hide() {
        if (!isShowing) return
        isShowing = false
        target = null
        refusedLive()
        removeCallbacks(tick)
        removeCallbacks(settle)
        words().animate().cancel() // on the way to a state that isn't asked for any more
        animate().alpha(0f).setDuration(300).withEndAction {
            if (!isShowing) {
                visibility = View.GONE
                // The boot's handoff goes on while the screen fades, so nothing in it stops or jumps, and ends here: not
                // behind the dashboard. At its end, not where it was: this screen may show again.
                boot?.takeIf { it.isRunning }?.end()
                boot = null
                stack.rising = false
                state = null
            }
        }.start()
    }

    /** For the mock-ups: hold the rising light at one frame. */
    fun previewPhase(p: Float) { stack.held = p }

    companion object {
        val CONNECTING: String get() = T("onboarding.loading.connecting")
        val UNREACHABLE: String get() = T("onboarding.loading.unreachable")
        const val WORDMARK = "Glassworks"

        /** A new state shows once it has held this long (the boot's Wi-Fi state flickers). */
        const val SETTLE_MS = 600L
        /** The state on screen stays at least this long. */
        const val HOLD_MS = 1_000L
        /** The boot's frame stays this long before the live screen takes over. */
        const val BOOT_HOLD_MS = 350L
        private const val REST_FADE_MS = 420L
        private const val SETTLE_STACK_MS = 700L
        private const val LINE_OUT_MS = 200L
        private const val LINE_IN_MS = 300L
        /** When the handoff is over: the stack settled, the line in. */
        val BOOT_END_MS = BOOT_HOLD_MS + maxOf(SETTLE_STACK_MS, REST_FADE_MS + LINE_IN_MS)

        // branding/boot/target.py: the reference page, in CSS px.
        private const val REF_W = 960f
        private const val REF_H = 480f
        private const val STACK_CSS = 150f
        private const val GAP_CSS = 22f
        private const val WORD_CSS = 46f
        private const val WORD_LINE = 1.5f
        private const val DEVICE_CSS = 11f
        private const val DEVICE_BOTTOM = 30f
        /** The status line, a little larger than the device line it replaces. */
        private const val LINE_CSS = 14f
        /** Minimum status-line scale when a frame sets no [scaleFloor] of its own (#4926). */
        private const val LINE_SCALE_FLOOR = 1.1f

        /** The boot's loop at its first frame (stack.py float_ at 0.8 s): units lifted, top plate first. */
        val BOOT_LIFTS = floatArrayOf(7.16f, 4.46f, 3.86f)
        /** And its top plate's breathe there. */
        const val BOOT_GLOW = 0.90f

        private fun sameKind(a: State?, b: State?): Boolean = when {
            a is State.Offline && b is State.Offline -> a.refused && b.refused
            a is State.Unreachable && b is State.Unreachable -> a.host == b.host && a.other == b.other
            else -> false
        }

        /** The one line under the wordmark. */
        fun lineOf(s: State, now: Long = SystemClock.elapsedRealtime()): String = when (s) {
            is State.Connecting -> if (s.detail.isEmpty()) s.title else "${s.title} · ${s.detail}"
            is State.Offline -> if (s.refused) "" else if (s.detail.isEmpty()) s.title else "${s.title} · ${s.detail}"
            is State.Unreachable -> "$UNREACHABLE · ${unreachableLine(s, now)}" + if (s.other) "\n" + T("onboarding.loading.other") else ""
        }

        /** "Trying again in 4 s · homeassistant.local"; "Trying again…" once the time has come. */
        fun unreachableLine(s: State.Unreachable, now: Long): String {
            val left = ((s.retryAt - now + 999) / 1000).coerceAtLeast(0)
            val when_ = if (left > 0) T("onboarding.loading.retry_in", "seconds" to left) else T("onboarding.loading.retrying")
            return if (s.host.isEmpty()) when_ else "$when_ · ${s.host}"
        }
    }
}
