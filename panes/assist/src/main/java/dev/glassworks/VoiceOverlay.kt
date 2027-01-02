/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

import android.content.Context
import android.content.SharedPreferences
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.Choreographer
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.PathInterpolator
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.assist.AudioLevel
import dev.glassworks.assist.Fader
import dev.glassworks.assist.LevelSmoother
import dev.glassworks.assist.TextFade
import dev.glassworks.assist.VoiceLevels
import dev.glassworks.assist.VoiceTexts
import dev.glassworks.assist.VoiceTexts.assistText
import dev.glassworks.assist.VoiceUi
import dev.glassworks.i18n.Language
import dev.glassworks.theme.Themes
import dev.glassworks.ui.Inter
import dev.glassworks.ui.Motion
import dev.glassworks.ui.OverlayStage
import dev.glassworks.ui.Soft
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Full-screen voice assistant overlay on the shared [OverlayStage]: the home's own ground rises over the dashboard,
 * one lamp at the bottom edge follows the microphone and spoken reply (or a 2 px accent line on light homes), and
 * what was heard and answered stand above it.
 *
 * Cheap on slow panels (API 23 / A133): zero per-frame allocations, no orbs or edge strips, Choreographer runs only
 * while fading or animating live voice/thinking states (and never continuously under reduced motion), and lamp
 * bitmaps are released when hidden so idle memory is zero. Its views are made when it first shows ([build]).
 * Main thread only.
 */
class VoiceOverlay(context: Context) : FrameLayout(context), CoversScreen {
    override val coversScreen: Boolean get() = active
    override val hidesBehind: Boolean get() = visibility == VISIBLE

    /** Stops the current run (streaming and playback); also enables "Tap anywhere to cancel". */
    var onCancel: (() -> Unit)? = null
        set(v) { field = v; if (active) applyTexts() }

    /** Answers the question that waits (state `question`): a tap calls it, and the overlay stays for the run that follows. */
    var onAnswer: (() -> Unit)? = null

    /** The overlay started appearing (true) or going (false); TimerOverlay and screen policy follow it. */
    var onShowingChanged: ((Boolean) -> Unit)? = null

    /** A touch screen: shows tap hints and takes taps to cancel/close. Without touch (Mirror), hides them and ignores taps; a question says how to answer. */
    var touch: () -> Boolean = { true }

    /** The overlays' theme now: read when attached, when shown, and when settings change. */
    var theme: () -> Themes.Pick = { KioskPrefs(context).overlayPick }

    private enum class Phase { WAKE, LISTENING, THINKING, SPEAKING, QUESTION, DONE, ERROR }

    private val dp = resources.displayMetrics.density
    private fun px(v: Float) = (v * dp).roundToInt()
    private val interp = PathInterpolator(0.65f, 0f, 0.35f, 1f)
    private val ease: (Float) -> Float = { interp.getInterpolation(it.coerceIn(0f, 1f)) }

    private var pick: Themes.Pick? = null
    internal var palette: Themes.Palette = Themes.DEFAULT.palette
        private set

    // ---------------------------------------------------------------- views

    /** The shared full-screen stage (veil + bottom lamp + content container). */
    val stage by lazy(LazyThreadSafetyMode.NONE) { OverlayStage(context, OverlayStage.Veil.ASSIST) }
    private val column by lazy(LazyThreadSafetyMode.NONE) {
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            clipChildren = false
            clipToPadding = false
        }
    }
    private val eyebrow by lazy(LazyThreadSafetyMode.NONE) {
        TextView(context).apply {
            includeFontPadding = false
            gravity = Gravity.CENTER_HORIZONTAL
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
            typeface = Inter.typeface(context, Inter.MEDIUM, 11.5f)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            letterSpacing = 0.18f
            isAllCaps = true
            visibility = View.GONE
        }
    }
    private val echo by lazy(LazyThreadSafetyMode.NONE) {
        TextView(context).apply {
            includeFontPadding = false
            gravity = Gravity.CENTER_HORIZONTAL
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
            visibility = View.GONE
        }
    }
    private val mainRow by lazy(LazyThreadSafetyMode.NONE) {
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            clipChildren = false
            clipToPadding = false
        }
    }
    private val errorDotBg = GradientDrawable().apply { shape = GradientDrawable.OVAL }
    private val errorDot by lazy(LazyThreadSafetyMode.NONE) {
        View(context).apply {
            background = errorDotBg
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            visibility = View.GONE
        }
    }
    private val mainSlot by lazy(LazyThreadSafetyMode.NONE) {
        FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
        }
    }
    private val mainOut by lazy(LazyThreadSafetyMode.NONE) {
        TextView(context).apply {
            includeFontPadding = false
            gravity = Gravity.CENTER_HORIZONTAL
            hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            visibility = View.GONE
        }
    }
    private val main by lazy(LazyThreadSafetyMode.NONE) {
        TextView(context).apply {
            includeFontPadding = false
            gravity = Gravity.CENTER_HORIZONTAL
            hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_NONE
        }
    }
    private val errorSub by lazy(LazyThreadSafetyMode.NONE) {
        TextView(context).apply {
            includeFontPadding = false
            gravity = Gravity.CENTER_HORIZONTAL
            maxLines = 4
            ellipsize = TextUtils.TruncateAt.END
            visibility = View.GONE
        }
    }
    private val hint by lazy(LazyThreadSafetyMode.NONE) {
        TextView(context).apply {
            includeFontPadding = false
            gravity = Gravity.CENTER_HORIZONTAL
            maxLines = 2 // large text in a long language
            ellipsize = TextUtils.TruncateAt.END
            hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
            visibility = View.GONE
        }
    }

    // ---------------------------------------------------------------- state

    private var ui = VoiceUi()
    private var errorUi = VoiceUi()
    private var phase = Phase.LISTENING
    private var active = false
    private var cancelledRun = false

    /** The cancelled run has ended (idle came): an announcement from now on is a new one. */
    private var cancelledRunEnded = false
    private var isLongReply = false
    private var shownAt = 0L
    private var lastFrame = 0L
    private var looping = false
    private var lastW = 0
    private var lastH = 0
    /** The room under the words for the lamp, on a screen tall enough for it ([fitHeight]). */
    private var lampRoom = 0
    private var currentMainText = ""
    private var fadingText = false
    private var textFadeStart = 0L

    private var lampReady = false
    private var curScaleY = 0f
    private var curGlowAlpha = 0f
    private var curSlitAlpha = 0f
    private var curSlitFrac = 1f
    private var curBarAlpha = 1f

    private var easingPhase = false
    private var easeStart = 0L
    private var fromScaleY = 0f
    private var fromGlowAlpha = 0f
    private var fromSlitAlpha = 0f
    private var fromSlitFrac = 1f
    private var fromBarAlpha = 1f

    private val vis = Fader(260f, 180f)
    private val level = LevelSmoother()

    private val holdEnd = Runnable { hide() }
    private val frame = Choreographer.FrameCallback {
        looping = false
        render(SystemClock.uptimeMillis())
    }

    /** Bytes currently held by the stage's lamp bitmaps (for memory tests/measurements). */
    val lampBytes: Int get() = if (built) stage.lampBytes else 0

    /** Current on-screen lamp height, glow alpha, and animation state (for tests). */
    val lampScaleYNow: Float get() = curScaleY
    val lampGlowAlphaNow: Float get() = curGlowAlpha
    val isLooping: Boolean get() = looping
    val isFadingText: Boolean get() = fadingText

    init {
        clipChildren = false
        clipToPadding = false
        visibility = View.GONE
        outlineProvider = null
        elevation = 16 * dp
        isFocusable = false
        isClickable = false
        setOnClickListener { onTap() }
    }

    private var built = false

    private fun build() {
        if (built) return
        built = true
        addView(stage, LayoutParams(-1, -1))
        mainSlot.addView(mainOut, LayoutParams(-2, -2, Gravity.CENTER))
        mainSlot.addView(main, LayoutParams(-2, -2, Gravity.CENTER))
        mainRow.addView(errorDot, LinearLayout.LayoutParams(px(7f), px(7f)).apply { marginEnd = px(10f) })
        mainRow.addView(mainSlot, LinearLayout.LayoutParams(-2, -2))

        column.addView(eyebrow, LinearLayout.LayoutParams(-1, -2))
        column.addView(echo, LinearLayout.LayoutParams(-1, -2))
        column.addView(mainRow, LinearLayout.LayoutParams(-1, -2))
        column.addView(errorSub, LinearLayout.LayoutParams(-1, -2))
        column.addView(hint, LinearLayout.LayoutParams(-1, -2))
        stage.content.addView(column, LayoutParams(-1, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))

        applyStageLook(stage.applyTheme(palette))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        if (built && w > 0 && h > 0 && (w != lastW || h != lastH)) {
            lastW = w
            lastH = h
            layoutMetrics(w, h)
        }
        if (built && w > 0 && h > 0) fitHeight(h)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (active && column.height > 0) {
            val textBottom = (column.bottom - column.paddingBottom).toFloat()
            if (textBottom > 0f) {
                stage.setTextOver(
                    (column.left + column.paddingLeft).toFloat(),
                    (column.right - column.paddingRight).toFloat(),
                    textBottom,
                )
            } else {
                stage.clearTextOver()
            }
        }
    }

    private val languageChanged: () -> Unit = {
        post { if (isAttachedToWindow && active) applyTexts() }
    }

    /** Held strongly while attached so SharedPreferences' weak listener list keeps it across GCs. */
    private var kiosk: KioskPrefs? = null

    private val themeChanged = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key in KioskPrefs.THEME_KEYS) post { applyTheme() }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        Language.addListener(languageChanged)
        applyTheme()
        kiosk = runCatching { KioskPrefs(context) }.getOrNull()?.also { it.registerListener(themeChanged) }
    }

    override fun onDetachedFromWindow() {
        Language.removeListener(languageChanged)
        runCatching { kiosk?.unregisterListener(themeChanged) }; kiosk = null
        Choreographer.getInstance().removeFrameCallback(frame)
        looping = false
        forgetPress()
        removeCallbacks(holdEnd)
        // No more frames: a fade ends here, or this would keep every touch and Back if it came into a window again.
        if (!active && visibility == View.VISIBLE) { vis.snap(0f); finishHide() }
        if (built) stage.releaseLamp()
        super.onDetachedFromWindow()
    }

    private fun applyTheme() {
        val p = runCatching { theme() }.getOrDefault(Themes.DEFAULT)
        if (pick?.id == p.id && palette == p.palette) return
        pick = p
        palette = p.palette
        if (built) applyStageLook(stage.applyTheme(palette)) // else when they're made
    }

    private fun applyStageLook(look: OverlayStage.StageLook) {
        eyebrow.setTextColor(look.mu)
        echo.setTextColor(look.mu)
        main.setTextColor(look.ink)
        mainOut.setTextColor(look.ink)
        errorSub.setTextColor(look.mu)
        hint.setTextColor(look.hint)
        errorDotBg.setColor(look.rose)
        errorDot.invalidate()
    }

    // ---------------------------------------------------------------- state changes

    /** Applies the latest voice snapshot; [enabled] is VoicePrefs.overlay. */
    fun update(next: VoiceUi, enabled: Boolean) {
        val prev = ui
        ui = next
        if (!enabled) { hide(); return }
        val now = SystemClock.uptimeMillis()
        val st = next.state
        val fresh = next.seq != prev.seq
        if (fresh || st != prev.state) forgetPress(question = st == "question")
        when {
            st == "wake" || st == "listening" -> {
                if (fresh) cancelledRun = false
                if (cancelledRun && !active) return
                removeCallbacks(holdEnd) // a new wake or follow-up during done/error cancels the hold
                enter(if (st == "wake") Phase.WAKE else Phase.LISTENING, now)
            }
            st == "thinking" || st == "speaking" -> {
                // Home Assistant can announce something with no wake or listening before it.
                if (fresh && cancelledRunEnded && next.announcement) cancelledRun = false
                if (cancelledRun && !active) return
                removeCallbacks(holdEnd)
                enter(if (st == "thinking") Phase.THINKING else Phase.SPEAKING, now)
            }
            st == "question" -> {
                if (cancelledRun && !active) return
                removeCallbacks(holdEnd) // idle ends it, after 30 s
                enter(Phase.QUESTION, now)
            }
            st.startsWith("error") -> if (fresh) {
                // A panel-side problem (mic, models) outside a run doesn't pop the overlay up.
                if (next.errorLocal && !active) return
                cancelledRun = false
                errorUi = next
                enter(Phase.ERROR, now)
                hold(errorHoldMs())
            }
            else -> if (fresh) { // idle / off
                cancelledRunEnded = true
                if (active) when (phase) {
                    Phase.SPEAKING -> if (next.announcement) hide() else { enter(Phase.DONE, now); hold(DONE_HOLD_MS) }
                    Phase.DONE, Phase.ERROR -> Unit // the hold ends it
                    else -> hide() // e.g. thinking -> idle: HA ended the run without a reply
                }
            }
        }
        if (active) applyTexts()
    }

    private fun lampGroup(p: Phase): Int = when (p) {
        Phase.WAKE, Phase.LISTENING -> 0
        Phase.THINKING -> 1
        Phase.SPEAKING -> 2
        Phase.QUESTION, Phase.DONE -> 3
        Phase.ERROR -> 4
    }

    private fun enter(p: Phase, now: Long) {
        val entering = !active
        val prev = phase
        show(now)
        phase = p
        if (!entering && lampReady && lampGroup(prev) != lampGroup(p)) {
            if (animates()) {
                fromScaleY = curScaleY
                fromGlowAlpha = curGlowAlpha
                fromSlitAlpha = curSlitAlpha
                fromSlitFrac = curSlitFrac
                fromBarAlpha = curBarAlpha
                easeStart = now
                easingPhase = true
            } else {
                easingPhase = false
            }
        }
        if (entering || !animates()) render(now, schedule = animates())
        else startLoop()
    }

    private fun show(now: Long) {
        if (active) return
        build()
        forgetPress()
        active = true
        onShowingChanged?.invoke(true)
        isClickable = isTouch()
        if (visibility != View.VISIBLE) {
            applyTheme()
            level.reset()
            shownAt = now
            lastFrame = now
            visibility = View.VISIBLE
            if (animates()) {
                vis.snap(0f)
                stage.setPresence(0f)
            } else {
                vis.snap(1f)
                stage.setPresence(1f)
            }
        }
        if (animates()) {
            vis.set(1f, now)
            startLoop()
        } else {
            vis.snap(1f)
            render(now, schedule = false)
        }
    }

    private fun hide() {
        removeCallbacks(holdEnd)
        if (!active) return
        forgetPress()
        active = false
        isClickable = false
        onShowingChanged?.invoke(false)
        if (!animates()) {
            vis.snap(0f)
            finishHide()
            return
        }
        val now = SystemClock.uptimeMillis()
        vis.set(0f, now)
        startLoop()
    }

    private fun finishHide() {
        Choreographer.getInstance().removeFrameCallback(frame)
        looping = false
        forgetPress()
        visibility = View.GONE
        stage.setPresence(0f)
        stage.clearTextOver()
        stage.releaseLamp()
        lampReady = false
        easingPhase = false
        fadingText = false
        mainOut.visibility = View.GONE
        mainOut.text = ""
        mainOut.alpha = 0f
        main.alpha = 1f
        main.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_NONE
        currentMainText = ""
        isLongReply = false
    }

    private fun hold(ms: Long) {
        removeCallbacks(holdEnd)
        postDelayed(holdEnd, ms)
    }

    private fun onTap() {
        if (isTouch()) press()
    }

    /** All of it is one button: it answers the question that waits, or cancels, or closes. */
    private fun press() {
        if (!active) return
        if (phase == Phase.QUESTION) {
            onAnswer?.invoke()
            return
        }
        close()
    }

    /** Back closes it, a question that waits for an answer too. It's used up while this is still on its way out. */
    fun back(): Boolean {
        if (visibility != View.VISIBLE) return false
        if (active) close()
        return true
    }

    /** The key held down on what shows now, and nothing else: only its release presses. */
    private var heldKey = KeyEvent.KEYCODE_UNKNOWN

    /** Something else shows now, or nothing: a key or a finger that went down before doesn't answer it. */
    private fun forgetPress(question: Boolean = false) {
        heldKey = KeyEvent.KEYCODE_UNKNOWN
        if (question) { isPressed = false; cancelPendingInputEvents() }
    }

    /**
     * A keyboard or a remote, on a panel without touch too: OK presses it, Esc closes it. What would move about the dashboard under it
     * does nothing, and everything else (the volume, Back) goes on.
     */
    override fun takesKey(event: KeyEvent): Boolean {
        if (visibility != View.VISIBLE) return false
        val down = event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0
        when (event.keyCode) {
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_SPACE ->
                if (down) heldKey = event.keyCode
                else if (event.action == KeyEvent.ACTION_UP && event.keyCode == heldKey) {
                    forgetPress()
                    if (!event.isCanceled) press()
                }
            KeyEvent.KEYCODE_ESCAPE -> if (down) back()
            KeyEvent.KEYCODE_TAB, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> Unit
            else -> return false
        }
        return true
    }

    /** A screen reader reads the words in it, and says what a double tap does. */
    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        if (!active || !isClickable) return
        info.className = Button::class.java.name
        info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, when (phase) {
            Phase.QUESTION -> assistText("assist.dialog.answer")
            Phase.SPEAKING, Phase.DONE, Phase.ERROR -> assistText("assist.dialog.close")
            else -> assistText("assist.dialog.cancel")
        }))
    }

    /** Long enough to read from across the room, and longer where the letters are large or a screen reader says them. */
    private fun errorHoldMs(): Long {
        val large = resources.configuration.fontScale.coerceIn(1f, 2f)
        val reader = context.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true
        return (ERROR_HOLD_MS * if (reader) 2f else large).toLong()
    }

    private fun close() {
        if (phase != Phase.DONE && phase != Phase.ERROR) {
            cancelledRun = true
            cancelledRunEnded = false
            onCancel?.invoke()
        }
        hide()
    }

    /** On its way out it can still be seen: every touch stays here until it's gone, and none does anything. */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean =
        if (active || !isTouch() || ev.actionMasked == MotionEvent.ACTION_CANCEL) super.dispatchTouchEvent(ev) else true

    private fun isTouch(): Boolean = runCatching { touch() }.getOrDefault(true)
    private fun animates(): Boolean = Motion.animatorsOn(context)

    // ---------------------------------------------------------------- texts & layout

    private fun isCompact(w: Int = lastW, h: Int = lastH): Boolean =
        w > 0 && h > 0 && w / dp <= 520f && h / dp <= 520f

    private fun isUpright(w: Int = lastW, h: Int = lastH): Boolean = h > w

    private fun layoutMetrics(w: Int, h: Int) {
        val compact = isCompact(w, h)
        val upright = isUpright(w, h)
        val sidePad = px(if (compact) 24f else if (upright) 36f else 48f)
        val topPad = px(if (compact) 20f else 28f)
        lampRoom = when {
            compact -> px(if (isLongReply) 108f else 128f)
            upright -> (h * if (isLongReply) 0.27f else 0.30f).roundToInt().coerceIn(px(160f), px(340f))
            else -> px(if (isLongReply) 128f else if (phase == Phase.ERROR) 142f else 150f)
        }
        column.setPadding(sidePad, topPad, sidePad, column.paddingBottom)

        val gap = px(if (compact) 8f else 11f)
        (echo.layoutParams as LinearLayout.LayoutParams).topMargin = 0
        (mainRow.layoutParams as LinearLayout.LayoutParams).topMargin = gap
        (errorSub.layoutParams as LinearLayout.LayoutParams).topMargin = px(if (compact) 6f else 8f)
        (hint.layoutParams as LinearLayout.LayoutParams).topMargin = px(if (compact) 10f else 14f)

        val echoSp = if (compact) 13.5f else 16f
        echo.setTextSize(TypedValue.COMPLEX_UNIT_SP, echoSp)
        echo.typeface = Inter.typeface(context, Inter.REGULAR, echoSp)

        val subSp = if (compact) 13.5f else 16f
        errorSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, subSp)
        errorSub.typeface = Inter.typeface(context, Inter.REGULAR, subSp)

        val hintSp = if (compact) 11.5f else 12.5f
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, hintSp)
        hint.typeface = Inter.typeface(context, Inter.REGULAR, hintSp)

        val maxColW = px(if (compact) 432f else 720f)
        val lp = column.layoutParams as LayoutParams
        val targetW = min(w, maxColW + 2 * sidePad)
        if (lp.width != targetW) lp.width = targetW
    }

    private fun applyTexts() {
        val heardCap = ui.heard.trim().replaceFirstChar { it.uppercaseChar() }
        val mainText: String
        when (phase) {
            Phase.WAKE, Phase.LISTENING -> {
                if (heardCap.isNotEmpty()) {
                    eyebrow.text = assistText("assist.listen")
                    mainText = heardCap
                } else {
                    eyebrow.text = assistText("assist.dialog.title")
                    mainText = assistText("assist.listen")
                }
                eyebrow.visibility = View.VISIBLE
                echo.visibility = View.GONE
                errorDot.visibility = View.GONE
                errorSub.visibility = View.GONE
            }
            Phase.THINKING -> {
                eyebrow.text = assistText("assist.thinking")
                eyebrow.visibility = View.VISIBLE
                echo.visibility = View.GONE
                errorDot.visibility = View.GONE
                errorSub.visibility = View.GONE
                mainText = heardCap.ifEmpty { VoiceTexts.PROMPT }
            }
            Phase.SPEAKING, Phase.QUESTION, Phase.DONE -> {
                eyebrow.visibility = View.GONE
                errorDot.visibility = View.GONE
                errorSub.visibility = View.GONE
                if (!ui.announcement && heardCap.isNotEmpty()) {
                    echo.text = heardCap
                    echo.visibility = View.VISIBLE
                } else {
                    echo.visibility = View.GONE
                }
                mainText = if (ui.announcement && ui.reply.isBlank()) VoiceTexts.ANNOUNCEMENT else ui.reply
            }
            Phase.ERROR -> {
                eyebrow.visibility = View.GONE
                echo.visibility = View.GONE
                errorDot.visibility = View.VISIBLE
                errorSub.text = VoiceTexts.errorHint(errorUi.state, errorUi.errorLocal)
                errorSub.visibility = View.VISIBLE
                mainText = VoiceTexts.friendlyError(errorUi.state, errorUi.errorLocal)
            }
        }

        val canTap = isTouch()
        isClickable = active && canTap
        when {
            !canTap && phase == Phase.QUESTION -> { // the only way to answer there
                hint.text = assistText("assist.sayAnswer")
                hint.visibility = View.VISIBLE
            }
            !canTap -> hint.visibility = View.GONE
            phase == Phase.QUESTION -> {
                hint.text = assistText("assist.tapAnswer")
                hint.visibility = View.VISIBLE
            }
            phase == Phase.SPEAKING || phase == Phase.DONE || phase == Phase.ERROR -> {
                hint.text = assistText("assist.tapClose")
                hint.visibility = View.VISIBLE
            }
            onCancel != null -> {
                hint.text = assistText("assist.tap")
                hint.visibility = View.VISIBLE
            }
            else -> hint.visibility = View.GONE
        }

        val wasLong = isLongReply
        isLongReply = (phase == Phase.SPEAKING || phase == Phase.QUESTION || phase == Phase.DONE) && mainText.length > 68
        if (wasLong != isLongReply && lastW > 0 && lastH > 0) layoutMetrics(lastW, lastH)

        val changed = mainText != currentMainText
        // New words wait for [render] to say them, once they can be seen.
        if (changed || !saysMainText()) { main.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_NONE; told = false }
        val livePartial = (phase == Phase.WAKE || phase == Phase.LISTENING) && ui.heard.isNotBlank()
        if (changed) {
            if (currentMainText.isNotEmpty() && mainText.isNotEmpty() && animates() && !livePartial) {
                mainOut.text = currentMainText
                mainOut.typeface = main.typeface
                mainOut.setTextSize(TypedValue.COMPLEX_UNIT_PX, main.textSize)
                mainOut.letterSpacing = main.letterSpacing
                mainOut.setLineSpacing(main.lineSpacingExtra, main.lineSpacingMultiplier)
                mainOut.maxLines = main.maxLines
                mainOut.ellipsize = main.ellipsize
                mainOut.setTextColor(stage.look.ink)
                mainOut.visibility = View.VISIBLE
                mainOut.alpha = 1f
                main.alpha = 0f
                textFadeStart = SystemClock.uptimeMillis()
                fadingText = true
                startLoop()
            } else {
                fadingText = false
                mainOut.visibility = View.GONE
                mainOut.alpha = 0f
                main.alpha = 1f
            }
            currentMainText = mainText
            fitMainText(mainText)
            if (main.text?.toString() != mainText) main.text = mainText
        } else if (wasLong != isLongReply) {
            fitMainText(mainText)
        }
        if (lastW > 0 && lastH > 0) {
            layoutMetrics(lastW, lastH)
            requestLayout()
        }
        if (!animates()) render(SystemClock.uptimeMillis(), schedule = false)
    }

    /** A screen reader says answers and errors; listening, the words heard so far and thinking stay quiet. */
    private var told = false // those on the screen now
    private fun saysMainText() = phase == Phase.SPEAKING || phase == Phase.QUESTION || phase == Phase.DONE || phase == Phase.ERROR

    /**
     * The question, the hint and the answer all stay on the screen. On one too short for that, the room for the lamp
     * goes first, then the answer gets smaller, and then it ends in "…" on its last whole line. A long answer takes what room there is.
     */
    private fun fitHeight(h: Int) {
        val width = MeasureSpec.makeMeasureSpec(columnW(), MeasureSpec.EXACTLY)
        val anyHeight = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        var others = (mainRow.layoutParams as LinearLayout.LayoutParams).topMargin
        for (v in listOf(eyebrow, echo, errorSub, hint)) {
            if (v.visibility == View.GONE) continue
            v.measure(width, anyHeight)
            others += v.measuredHeight + (v.layoutParams as LinearLayout.LayoutParams).topMargin
        }
        val room = h - column.paddingTop - others
        val least = minOf(px(MIN_EDGE_DP), lampRoom)
        val words = fitMainText(currentMainText, room - least)
        val bottom = (room - words).coerceIn(least, lampRoom)
        // Words that reach up to where the dashboard shows through need more of the ground behind them.
        stage.veilKind = if (h - bottom - words - others < h * VEIL_CLEAR) OverlayStage.Veil.FULL else OverlayStage.Veil.ASSIST
        if (bottom != column.paddingBottom) column.setPadding(column.paddingLeft, column.paddingTop, column.paddingRight, bottom)
    }

    /** How wide the words may be. */
    private fun columnW(): Int {
        val compact = isCompact()
        val sidePad = px(if (compact) 24f else if (isUpright()) 36f else 48f)
        return min(if (lastW > 0) lastW else px(960f), px(if (compact) 432f else 720f) + 2 * sidePad) - 2 * sidePad
    }

    /** Sizes the main words for [text], in [room] px of height if they can be, and returns their height. */
    private fun fitMainText(text: String, room: Int = Int.MAX_VALUE): Int {
        val compact = isCompact()
        val dotReserve = if (phase == Phase.ERROR) px(17f) else 0
        val availW = (columnW() - dotReserve).coerceAtLeast(1)

        val steps = if (compact) {
            if (isLongReply) listOf(20f to 5, 18f to 6, 16.5f to 6) else listOf(26f to 2, 22f to 3, 19f to 4)
        } else {
            if (isLongReply) listOf(25f to 4, 22f to 5, 20f to 6) else listOf(34f to 2, 28f to 3, 24f to 4)
        }

        val paint = TextPaint(main.paint)
        fun sizePx(sp: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, resources.displayMetrics)
        fun spacing(sp: Float) = if (sp >= 28f) -0.024f else -0.018f
        fun extra(p: TextPaint, mult: Float) = p.fontMetricsInt.let { mult * p.textSize - (it.descent - it.ascent) }

        val lineMult = if (isLongReply) 1.26f else 1.18f
        fun lines(sp: Float): StaticLayout {
            paint.textSize = sizePx(sp)
            paint.typeface = Inter.typeface(context, Inter.MEDIUM, sp)
            paint.letterSpacing = spacing(sp) // as it will be drawn, or measuring twice could give two answers
            return StaticLayout.Builder.obtain(text, 0, text.length, paint, availW)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setIncludePad(false)
                .setLineSpacing(extra(paint, lineMult), 1f)
                .setBreakStrategy(main.breakStrategy)
                .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
                .build()
        }
        fun StaticLayout.fits() = getLineTop(lineCount) <= room
        // A few lines under the lamp if they'll do. A longer answer gets the whole screen before its letters get smaller again.
        val sizes = steps.map { it.first } + if (isLongReply && !compact) listOf(16.5f) else emptyList()
        val chosenSp = steps.firstOrNull { (sp, most) -> lines(sp).let { it.lineCount <= most && it.fits() } }?.first
            ?: sizes.firstOrNull { lines(it).fits() } ?: sizes.last()
        val chosen = lines(chosenSp)
        val chosenLines = (1..chosen.lineCount).lastOrNull { chosen.getLineTop(it) <= room } ?: 1
        val height = chosen.getLineTop(chosenLines)
        // Android centers a cut line as if the letters behind the "…" were still there, closer together by this spacing,
        // so the "…" ran out of the view: words that are cut have none.
        val whole = chosenLines == chosen.lineCount
        val letters = if (whole) spacing(chosenSp) else 0f
        main.typeface = Inter.typeface(context, Inter.MEDIUM, chosenSp)
        main.setTextSize(TypedValue.COMPLEX_UNIT_SP, chosenSp)
        main.letterSpacing = letters
        main.setLineSpacing(extra(main.paint, lineMult), 1f)
        val most = if (whole) maxOf(chosenLines, steps.first().second) else chosenLines
        if (main.maxLines != most) main.maxLines = most // setting it always asks for a layout
        main.ellipsize = TextUtils.TruncateAt.END
        return height
    }

    // ---------------------------------------------------------------- frame loop

    private fun startLoop() {
        if (looping || visibility != View.VISIBLE) return
        looping = true
        Choreographer.getInstance().postFrameCallback(frame)
    }

    private fun render(now: Long, schedule: Boolean = true) {
        val dt = (now - lastFrame).coerceIn(0L, 100L).toFloat()
        lastFrame = now
        val v = vis.update(now, ease)
        stage.setPresence(v)

        val animated = animates()
        val isLight = stage.look.isLight
        val tSec = (now - shownAt) / 1000f
        var needsNext = !vis.settled

        if (active) {
            val tSy: Float
            val tGlow: Float
            val tSlit: Float
            val tSlitFrac: Float
            val tBar: Float
            when (phase) {
                Phase.WAKE, Phase.LISTENING -> {
                    if (animated) {
                        val raw = max(VoiceLevels.mic, AudioLevel.LISTENING_FLOOR)
                        val smoothed = level.step(voiceCurve(raw), dt)
                        val env = (0.18f + 0.82f * smoothed).coerceIn(0.18f, 1f)
                        tSy = 0.54f + env * 0.30f
                        tGlow = 0.78f + env * 0.22f
                        tSlit = 1f
                        tSlitFrac = if (isLight) 0.45f + env * 0.55f else 1f
                        tBar = 1f
                        needsNext = true
                    } else {
                        tSy = if (ui.heard.isNotBlank()) 0.76f else 0.72f
                        tGlow = if (ui.heard.isNotBlank()) 0.98f else 0.96f
                        tSlit = 1f
                        tSlitFrac = 1f
                        tBar = 1f
                    }
                }
                Phase.THINKING -> {
                    if (animated) {
                        val b = 0.5f + 0.5f * sin(tSec * 1.9f)
                        tSy = 0.40f + b * 0.08f
                        tGlow = 0.54f + b * 0.14f
                        tSlit = 0.78f
                        tSlitFrac = if (isLight) 0.55f + b * 0.15f else 1f
                        tBar = 1f
                        needsNext = true
                    } else {
                        tSy = 0.44f
                        tGlow = 0.62f
                        tSlit = 0.78f
                        tSlitFrac = if (isLight) 0.62f else 1f
                        tBar = 1f
                    }
                }
                Phase.SPEAKING -> {
                    if (animated) {
                        val target = if (VoiceLevels.ttsPlaying) AudioLevel.ttsPulse((now - shownAt).toDouble()) else 0.18f
                        val env = level.step(target, dt).coerceIn(0.18f, 1f)
                        val base = if (isLongReply) 0.46f else 0.54f
                        val span = if (isLongReply) 0.22f else 0.30f
                        tSy = base + env * span
                        tGlow = 0.78f + env * 0.22f
                        tSlit = 1f
                        tSlitFrac = if (isLight) 0.45f + env * 0.55f else 1f
                        tBar = 1f
                        needsNext = true
                    } else {
                        tSy = if (isLongReply) 0.62f else 0.74f
                        tGlow = if (isLongReply) 0.90f else 0.96f
                        tSlit = 1f
                        tSlitFrac = 1f
                        tBar = 1f
                    }
                }
                Phase.QUESTION, Phase.DONE -> {
                    tSy = 0.44f
                    tGlow = 0.55f
                    tSlit = 0.78f
                    tSlitFrac = if (isLight) 0.62f else 1f
                    tBar = 1f
                }
                Phase.ERROR -> {
                    tSy = 0.24f
                    tGlow = 0.14f
                    tSlit = 0.65f
                    tSlitFrac = if (isLight) 0.16f else 1f
                    tBar = 0.14f
                }
            }

            if (!lampReady || !animated || !easingPhase) {
                curScaleY = tSy
                curGlowAlpha = tGlow
                curSlitAlpha = tSlit
                curSlitFrac = tSlitFrac
                curBarAlpha = tBar
                lampReady = true
                easingPhase = false
            } else {
                val k = ((now - easeStart) / PHASE_EASE_MS).coerceIn(0f, 1f)
                val ek = Soft.easeInOutCubic(k)
                curScaleY = fromScaleY + (tSy - fromScaleY) * ek
                curGlowAlpha = fromGlowAlpha + (tGlow - fromGlowAlpha) * ek
                curSlitAlpha = fromSlitAlpha + (tSlit - fromSlitAlpha) * ek
                curSlitFrac = fromSlitFrac + (tSlitFrac - fromSlitFrac) * ek
                curBarAlpha = fromBarAlpha + (tBar - fromBarAlpha) * ek
                if (k >= 1f) easingPhase = false else needsNext = true
            }
            stage.setLamp(scaleY = curScaleY, glowAlpha = curGlowAlpha, slitAlpha = curSlitAlpha, slitFrac = curSlitFrac, barAlpha = curBarAlpha)
        }

        if (fadingText) {
            val k = ((now - textFadeStart) / TEXT_FADE_MS).coerceIn(0f, 1f)
            if (k >= 1f || !animated) {
                fadingText = false
                mainOut.visibility = View.GONE
                mainOut.alpha = 0f
                main.alpha = 1f
            } else {
                mainOut.alpha = TextFade.outgoingAlpha(k, Soft::easeInOutCubic)
                main.alpha = TextFade.incomingAlpha(k, Soft::easeInOutCubic)
                needsNext = true
            }
        }

        if (!active && v <= 0f) {
            finishHide()
            return
        }
        // Turning this on is what says the words. Not while they fade in: Android calls a see-through view not visible. A screen reader
        // that isn't here yet comes here instead, and says them with what a double tap does. Before, it would talk into the microphone.
        if (active && v >= 1f && !fadingText && saysMainText() && !told) {
            told = true
            if (isAccessibilityFocused || !isClickable || !performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)) {
                main.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }
        }
        if (schedule && needsNext) startLoop()
    }

    companion object {
        const val DONE_HOLD_MS = 1_000L
        const val ERROR_HOLD_MS = 6_000L
        /** The top of the screen, where [OverlayStage.Veil.ASSIST] is too thin to read on. */
        const val VEIL_CLEAR = 0.27f
        /** The least room under the words, on a screen with none to spare. */
        private const val MIN_EDGE_DP = 20f
        internal const val PHASE_EASE_MS = 500f
        internal const val TEXT_FADE_MS = 200f

        /** Opens up the real mic speech band (0.06..0.55) into 0..1 so the lamp answers normal speech clearly. */
        internal fun voiceCurve(level: Float): Float {
            val norm = ((level - AudioLevel.LISTENING_FLOOR) / (0.55f - AudioLevel.LISTENING_FLOOR)).coerceIn(0f, 1f)
            return norm.pow(0.7f)
        }
    }
}
