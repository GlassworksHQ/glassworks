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
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.assist.AudioLevel
import dev.glassworks.assist.Fader
import dev.glassworks.assist.LevelSmoother
import dev.glassworks.assist.VoiceLevels
import dev.glassworks.assist.VoiceTexts
import dev.glassworks.assist.VoiceTexts.assistText
import dev.glassworks.assist.VoiceUi
import dev.glassworks.i18n.Language
import dev.glassworks.theme.Themes
import dev.glassworks.ui.Inter
import dev.glassworks.ui.LampLight
import dev.glassworks.ui.Motion
import dev.glassworks.ui.OverlayStage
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
 * bitmaps are released when hidden so idle memory is zero. Main thread only.
 */
class VoiceOverlay(context: Context) : FrameLayout(context) {

    /** Stops the current run (streaming and playback); also enables "Tap anywhere to cancel". */
    var onCancel: (() -> Unit)? = null
        set(v) { field = v; if (active) applyTexts() }

    /** The overlay started appearing (true) or going (false); TimerOverlay and screen policy follow it. */
    var onShowingChanged: ((Boolean) -> Unit)? = null

    /** A touch screen: shows tap hints and takes taps to cancel/close. Without touch (Mirror), hides hints and ignores taps. */
    var touch: () -> Boolean = { true }

    /** The overlays' theme now: read when attached, when shown, and when settings change. */
    var theme: () -> Themes.Pick = { KioskPrefs(context).overlayPick }

    /** Optional lamp light override (for callers supplying a neutral gray fallback or custom lamp). */
    var lightOverride: (() -> LampLight?)? = null

    private enum class Phase { WAKE, LISTENING, THINKING, SPEAKING, DONE, ERROR }

    private val dp = resources.displayMetrics.density
    private fun px(v: Float) = (v * dp).roundToInt()
    private val interp = PathInterpolator(0.65f, 0f, 0.35f, 1f)
    private val ease: (Float) -> Float = { interp.getInterpolation(it.coerceIn(0f, 1f)) }

    private var pick: Themes.Pick? = null
    internal var palette: Themes.Palette = Themes.DEFAULT.palette
        private set

    // ---------------------------------------------------------------- views

    /** The shared full-screen stage (veil + bottom lamp + content container). */
    val stage = OverlayStage(context, OverlayStage.Veil.ASSIST)
    private val column = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        clipChildren = false
        clipToPadding = false
    }
    private val eyebrow = TextView(context).apply {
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
    private val echo = TextView(context).apply {
        includeFontPadding = false
        gravity = Gravity.CENTER_HORIZONTAL
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
        visibility = View.GONE
    }
    private val mainRow = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        clipChildren = false
        clipToPadding = false
    }
    private val errorDotBg = GradientDrawable().apply { shape = GradientDrawable.OVAL }
    private val errorDot = View(context).apply {
        background = errorDotBg
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        visibility = View.GONE
    }
    private val main = TextView(context).apply {
        includeFontPadding = false
        gravity = Gravity.CENTER_HORIZONTAL
        hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val errorSub = TextView(context).apply {
        includeFontPadding = false
        gravity = Gravity.CENTER_HORIZONTAL
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        visibility = View.GONE
    }
    private val hint = TextView(context).apply {
        includeFontPadding = false
        gravity = Gravity.CENTER_HORIZONTAL
        setSingleLine(true)
        ellipsize = TextUtils.TruncateAt.END
        visibility = View.GONE
    }

    // ---------------------------------------------------------------- state

    private var ui = VoiceUi()
    private var errorUi = VoiceUi()
    private var phase = Phase.LISTENING
    private var active = false
    private var cancelledRun = false
    private var isLongReply = false
    private var shownAt = 0L
    private var lastFrame = 0L
    private var looping = false
    private var lastW = 0
    private var lastH = 0
    private var currentMainText = ""

    private val vis = Fader(260f, 320f)
    private val level = LevelSmoother()

    private val holdEnd = Runnable { hide() }
    private val frame = Choreographer.FrameCallback {
        looping = false
        render(SystemClock.uptimeMillis())
    }

    /** Bytes currently held by the stage's lamp bitmaps (for memory tests/measurements). */
    val lampBytes: Int get() = stage.lampBytes

    init {
        clipChildren = false
        clipToPadding = false
        visibility = View.GONE
        outlineProvider = null
        elevation = 16 * dp
        isFocusable = false
        isClickable = false
        setOnClickListener { onTap() }

        addView(stage, LayoutParams(-1, -1))
        mainRow.addView(errorDot, LinearLayout.LayoutParams(px(7f), px(7f)).apply { marginEnd = px(10f) })
        mainRow.addView(main, LinearLayout.LayoutParams(-2, -2))

        column.addView(eyebrow, LinearLayout.LayoutParams(-1, -2))
        column.addView(echo, LinearLayout.LayoutParams(-1, -2))
        column.addView(mainRow, LinearLayout.LayoutParams(-1, -2))
        column.addView(errorSub, LinearLayout.LayoutParams(-1, -2))
        column.addView(hint, LinearLayout.LayoutParams(-1, -2))
        stage.content.addView(column, LayoutParams(-1, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))

        applyStageLook(stage.look)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        if (w > 0 && h > 0 && (w != lastW || h != lastH)) {
            lastW = w
            lastH = h
            layoutMetrics(w, h)
            if (active) fitMainText(currentMainText)
        }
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
        removeCallbacks(holdEnd)
        stage.releaseLamp()
        super.onDetachedFromWindow()
    }

    private fun applyTheme() {
        val p = runCatching { theme() }.getOrDefault(Themes.DEFAULT)
        val override = lightOverride?.invoke()
        if (pick?.id == p.id && palette == p.palette && override == null) return
        pick = p
        palette = p.palette
        val look = stage.applyTheme(palette, light = override)
        applyStageLook(look)
    }

    private fun applyStageLook(look: OverlayStage.StageLook) {
        eyebrow.setTextColor(look.mu)
        echo.setTextColor(look.mu)
        main.setTextColor(look.ink)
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
        when {
            st == "wake" || st == "listening" -> {
                if (fresh) cancelledRun = false
                if (cancelledRun && !active) return
                removeCallbacks(holdEnd) // a new wake or follow-up during done/error cancels the hold
                enter(if (st == "wake") Phase.WAKE else Phase.LISTENING, now)
            }
            st == "thinking" || st == "speaking" -> {
                if (cancelledRun && !active) return
                removeCallbacks(holdEnd)
                enter(if (st == "thinking") Phase.THINKING else Phase.SPEAKING, now)
            }
            st.startsWith("error") -> if (fresh) {
                // A panel-side problem (mic, models) outside a run doesn't pop the overlay up.
                if (next.errorLocal && !active) return
                cancelledRun = false
                errorUi = next
                enter(Phase.ERROR, now)
                hold(ERROR_HOLD_MS)
            }
            else -> if (fresh && active) when (phase) { // idle / off
                Phase.SPEAKING -> if (next.announcement) hide() else { enter(Phase.DONE, now); hold(DONE_HOLD_MS) }
                Phase.DONE, Phase.ERROR -> Unit // the hold ends it
                else -> hide() // e.g. thinking -> idle: HA ended the run without a reply
            }
        }
        if (active) applyTexts()
    }

    private fun enter(p: Phase, now: Long) {
        val entering = !active
        show(now)
        phase = p
        if (entering || !animates()) render(now, schedule = animates())
        else startLoop()
    }

    private fun show(now: Long) {
        if (active) return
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
        visibility = View.GONE
        stage.setPresence(0f)
        stage.clearTextOver()
        stage.releaseLamp()
        currentMainText = ""
        isLongReply = false
    }

    private fun hold(ms: Long) {
        removeCallbacks(holdEnd)
        postDelayed(holdEnd, ms)
    }

    private fun onTap() {
        if (!active || !isTouch()) return
        if (phase != Phase.DONE && phase != Phase.ERROR) {
            cancelledRun = true
            onCancel?.invoke()
        }
        hide()
    }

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
        val bottomPad = when {
            compact -> px(if (isLongReply) 108f else 128f)
            upright -> (h * if (isLongReply) 0.27f else 0.30f).roundToInt().coerceIn(px(160f), px(340f))
            else -> px(if (isLongReply) 128f else if (phase == Phase.ERROR) 142f else 150f)
        }
        column.setPadding(sidePad, topPad, sidePad, bottomPad)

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
            Phase.SPEAKING, Phase.DONE -> {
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
                errorSub.text = assistText("assist.errorHint")
                errorSub.visibility = View.VISIBLE
                mainText = VoiceTexts.friendlyError(errorUi.state, errorUi.errorLocal)
            }
        }

        val canTap = isTouch()
        isClickable = active && canTap
        when {
            !canTap -> hint.visibility = View.GONE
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
        isLongReply = (phase == Phase.SPEAKING || phase == Phase.DONE) && mainText.length > 68
        if (wasLong != isLongReply && lastW > 0 && lastH > 0) layoutMetrics(lastW, lastH)
        currentMainText = mainText
        fitMainText(mainText)
        main.text = mainText
        if (lastW > 0 && lastH > 0) {
            layoutMetrics(lastW, lastH)
            requestLayout()
        }
        if (!animates()) render(SystemClock.uptimeMillis(), schedule = false)
    }

    private fun fitMainText(text: String) {
        val compact = isCompact()
        val sidePad = px(if (compact) 24f else if (isUpright()) 36f else 48f)
        val dotReserve = if (phase == Phase.ERROR) px(17f) else 0
        val maxColW = px(if (compact) 432f else 720f)
        val availW = (min(if (lastW > 0) lastW else px(960f), maxColW + 2 * sidePad) - 2 * sidePad - dotReserve).coerceAtLeast(1)

        val steps = if (compact) {
            if (isLongReply) listOf(20f to 5, 18f to 6, 16.5f to 6) else listOf(26f to 2, 22f to 3, 19f to 4)
        } else {
            if (isLongReply) listOf(25f to 4, 22f to 5, 20f to 6) else listOf(34f to 2, 28f to 3, 24f to 4)
        }

        val paint = TextPaint(main.paint)
        fun sizePx(sp: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, resources.displayMetrics)
        fun extra(p: TextPaint, mult: Float) = p.fontMetricsInt.let { mult * p.textSize - (it.descent - it.ascent) }

        val lineMult = if (isLongReply) 1.26f else 1.18f
        var chosenSp = steps.last().first
        var chosenLines = steps.last().second
        for ((sp, maxLines) in steps) {
            paint.textSize = sizePx(sp)
            paint.typeface = Inter.typeface(context, Inter.MEDIUM, sp)
            val lines = if (text.isEmpty()) 1 else StaticLayout.Builder.obtain(text, 0, text.length, paint, availW)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setIncludePad(false)
                .setLineSpacing(extra(paint, lineMult), 1f)
                .setBreakStrategy(main.breakStrategy)
                .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
                .build().lineCount
            if (lines <= maxLines) {
                chosenSp = sp
                chosenLines = maxLines
                break
            }
        }
        main.typeface = Inter.typeface(context, Inter.MEDIUM, chosenSp)
        main.setTextSize(TypedValue.COMPLEX_UNIT_SP, chosenSp)
        main.letterSpacing = if (chosenSp >= 28f) -0.024f else -0.018f
        main.setLineSpacing(extra(main.paint, lineMult), 1f)
        main.maxLines = chosenLines
        main.ellipsize = TextUtils.TruncateAt.END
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

        when (phase) {
            Phase.WAKE, Phase.LISTENING -> {
                if (animated && active) {
                    val raw = max(VoiceLevels.mic, AudioLevel.LISTENING_FLOOR)
                    val smoothed = level.step(voiceCurve(raw), dt)
                    val env = (0.18f + 0.82f * smoothed).coerceIn(0.18f, 1f)
                    val sy = 0.54f + env * 0.30f
                    val op = 0.78f + env * 0.22f
                    val sf = if (isLight) 0.45f + env * 0.55f else 1f
                    stage.setLamp(scaleY = sy, glowAlpha = op, slitAlpha = 1f, slitFrac = sf, barAlpha = 1f)
                    needsNext = true
                } else {
                    val sy = if (ui.heard.isNotBlank()) 0.76f else 0.72f
                    val op = if (ui.heard.isNotBlank()) 0.98f else 0.96f
                    stage.setLamp(scaleY = sy, glowAlpha = op, slitAlpha = 1f, slitFrac = 1f, barAlpha = 1f)
                }
            }
            Phase.THINKING -> {
                if (animated && active) {
                    val b = 0.5f + 0.5f * sin(tSec * 1.9f)
                    val sy = 0.40f + b * 0.08f
                    val op = 0.54f + b * 0.14f
                    val sf = if (isLight) 0.55f + b * 0.15f else 1f
                    stage.setLamp(scaleY = sy, glowAlpha = op, slitAlpha = 0.78f, slitFrac = sf, barAlpha = 1f)
                    needsNext = true
                } else {
                    stage.setLamp(scaleY = 0.44f, glowAlpha = 0.62f, slitAlpha = 0.78f, slitFrac = if (isLight) 0.62f else 1f, barAlpha = 1f)
                }
            }
            Phase.SPEAKING -> {
                if (animated && active) {
                    val target = if (VoiceLevels.ttsPlaying) AudioLevel.ttsPulse((now - shownAt).toDouble()) else 0.18f
                    val env = level.step(target, dt).coerceIn(0.18f, 1f)
                    val base = if (isLongReply) 0.46f else 0.54f
                    val span = if (isLongReply) 0.22f else 0.30f
                    val sy = base + env * span
                    val op = 0.78f + env * 0.22f
                    val sf = if (isLight) 0.45f + env * 0.55f else 1f
                    stage.setLamp(scaleY = sy, glowAlpha = op, slitAlpha = 1f, slitFrac = sf, barAlpha = 1f)
                    needsNext = true
                } else {
                    val sy = if (isLongReply) 0.62f else 0.74f
                    val op = if (isLongReply) 0.90f else 0.96f
                    stage.setLamp(scaleY = sy, glowAlpha = op, slitAlpha = 1f, slitFrac = 1f, barAlpha = 1f)
                }
            }
            Phase.DONE -> {
                stage.setLamp(scaleY = 0.44f, glowAlpha = 0.55f, slitAlpha = 0.78f, slitFrac = if (isLight) 0.62f else 1f, barAlpha = 1f)
            }
            Phase.ERROR -> {
                stage.setLamp(scaleY = 0.24f, glowAlpha = 0.14f, slitAlpha = 0.65f, slitFrac = if (isLight) 0.16f else 1f, barAlpha = 0.14f)
            }
        }

        if (!active && v <= 0f) {
            finishHide()
            return
        }
        if (schedule && needsNext) startLoop()
    }

    companion object {
        const val DONE_HOLD_MS = 1_000L
        const val ERROR_HOLD_MS = 2_800L

        /** Opens up the real mic speech band (0.06..0.55) into 0..1 so the lamp answers normal speech clearly. */
        internal fun voiceCurve(level: Float): Float {
            val norm = ((level - AudioLevel.LISTENING_FLOOR) / (0.55f - AudioLevel.LISTENING_FLOOR)).coerceIn(0f, 1f)
            return norm.pow(0.7f)
        }
    }
}
