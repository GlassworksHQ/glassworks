/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.timers

import android.content.Context
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.Size
import android.util.TypedValue
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.TimerBoard
import dev.glassworks.assist.Fader
import dev.glassworks.i18n.Catalog
import dev.glassworks.theme.Themes
import dev.glassworks.ui.Inter
import dev.glassworks.ui.Motion
import dev.glassworks.ui.OverlayStage
import kotlin.math.ceil

private val T = Catalog("timers")

/**
 * Finished timer takeover on the shared full-screen stage ([OverlayStage]): the theme's own ground rises over the
 * dashboard (`Veil.FULL`), one lamp sits at the bottom edge (`sy = 0.88`, `opacity = 1.0`), and the finished timer's
 * name, length, optional still-running pill, and a primary "Stop" button stand centered in the light.
 *
 * On touch screens, tapping "Stop" or anywhere on the stage dismisses it ([TimerBoard.dismissFinished], which also
 * stops the chimes). On no-touch screens ([touch] false), the button is replaced with a quiet self-closing hint.
 * It also ends by itself 60 s after the last finish. Main thread only.
 */
class TimerDoneView(context: Context) : FrameLayout(context) {

    /** After a tap dismissed it (the overlay refreshes the timers). */
    var onDismissed: (() -> Unit)? = null

    /** Fires when this stage starts showing (true) or finishes hiding (false). */
    var onShowingChanged: ((Boolean) -> Unit)? = null

    private val dp = resources.displayMetrics.density
    private fun px(v: Float) = (v * dp + 0.5f).toInt()
    private val interp = PathInterpolator(0.65f, 0f, 0.35f, 1f)
    private val ease: (Float) -> Float = { interp.getInterpolation(it.coerceIn(0f, 1f)) }

    /** The shared full-screen stage (veil + bottom lamp + content container). */
    val stage = OverlayStage(context, OverlayStage.Veil.FULL)

    private val column = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        clipChildren = false
        clipToPadding = false
    }
    private val label = textView()
    private val main = textView()
    private val sub = textView()
    private val restPill = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val restHead = textView()
    private val rest = textView()
    private val stopButton = textView()
    private val selfHint = textView()

    private val pillBg = GradientDrawable().apply { cornerRadius = 999f * dp }
    private val buttonBg = GradientDrawable().apply { cornerRadius = 999f * dp }

    private val vis = Fader(260f, 180f)
    private var pick: Themes.Pick? = null
    private var active = false
    private var looping = false
    private var lastTexts: TimerTexts.DoneTexts? = null
    private var lastAnnounced = ""
    private var columnPx = px(COLUMN_DP)
    /** The space around the rows when there's room: none until a screen needs a narrower or other column. */
    private var sidePad = 0
    private var topPad = 0
    private var bottomPad = 0
    private var compact = false
    private var portrait = false

    private val frame = Choreographer.FrameCallback { looping = false; render(SystemClock.uptimeMillis()) }

    val showing: Boolean get() = active

    /** Bytes currently held by the stage's lamp bitmaps (0 when hidden or on light homes). */
    val lampBytes: Int get() = stage.lampBytes

    /**
     * A touch screen shows the primary "Stop" button and accepts taps to dismiss. Without touch (the Mirror) the button
     * is hidden and [SELF_HINT] explains that the screen closes by itself after a minute.
     */
    var touch = true
        set(v) {
            if (v != field) {
                field = v
                syncTouchUi()
                isClickable = active && v
            }
        }

    init {
        visibility = View.GONE
        clipChildren = false
        clipToPadding = false
        outlineProvider = null
        isClickable = false
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_NONE
        setOnClickListener { if (active && touch) dismiss() }

        addView(stage, LayoutParams(-1, -1))
        stage.setLamp(scaleY = 0.88f, glowAlpha = 1f, slitAlpha = 1f, slitFrac = 1f, barAlpha = 1f)
        stage.setPresence(0f)

        styleEyebrow(label)

        main.gravity = Gravity.CENTER_HORIZONTAL
        main.letterSpacing = -0.028f
        main.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE

        sub.gravity = Gravity.CENTER_HORIZONTAL
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        sub.typeface = Inter.typeface(context, Inter.REGULAR, 16f)

        restHead.typeface = Inter.typeface(context, Inter.MEDIUM, 10.5f)
        restHead.letterSpacing = 0.16f
        restHead.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
        restHead.setSingleLine(true)
        restHead.isAllCaps = true
        restHead.text = T("timers.done.still_running")

        rest.typeface = Inter.typeface(context, Inter.REGULAR, 14.5f)
        rest.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
        rest.fontFeatureSettings = "tnum"
        rest.setSingleLine(true)
        rest.ellipsize = TextUtils.TruncateAt.END

        restPill.background = pillBg
        restPill.setPadding(px(16f), px(8f), px(16f), px(8f))
        restPill.addView(restHead, LinearLayout.LayoutParams(-2, -2))
        restPill.addView(rest, LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(10f) })
        restPill.visibility = View.GONE

        stopButton.background = buttonBg
        stopButton.gravity = Gravity.CENTER
        stopButton.typeface = Inter.typeface(context, Inter.MEDIUM, 15f)
        stopButton.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        stopButton.setSingleLine(true)
        stopButton.ellipsize = TextUtils.TruncateAt.END
        stopButton.minHeight = px(48f)
        stopButton.minWidth = px(112f)
        stopButton.setPadding(px(28f), px(12f), px(28f), px(12f))
        stopButton.isClickable = true
        stopButton.isFocusable = true
        stopButton.text = STOP_LABEL
        stopButton.setOnClickListener { if (active) dismiss() }

        selfHint.gravity = Gravity.CENTER_HORIZONTAL
        selfHint.setSingleLine(true)
        selfHint.ellipsize = TextUtils.TruncateAt.END
        selfHint.isAllCaps = false
        selfHint.letterSpacing = 0f
        selfHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        selfHint.typeface = Inter.typeface(context, Inter.REGULAR, 12.5f)
        selfHint.text = SELF_HINT

        column.addView(label, LinearLayout.LayoutParams(-1, -2))
        column.addView(main, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8f) })
        column.addView(sub, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8f) })
        column.addView(restPill, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(16f) })
        column.addView(stopButton, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(22f) })
        column.addView(selfHint, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(20f) })

        stage.content.addView(column, LayoutParams(-1, -1))
        applyLook(stage.look)
        syncTouchUi()
    }

    override fun onDetachedFromWindow() {
        Choreographer.getInstance().removeFrameCallback(frame)
        looping = false
        // No more frames: a fade ends here, or this would keep every touch and Back if it came into a window again.
        if (active) { vis.snap(1f); applyPresence(1f) } else if (visibility == View.VISIBLE) { vis.snap(0f); finishHide() }
        stage.releaseLamp()
        super.onDetachedFromWindow()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        if (w > 0 && h > 0) {
            takeBack()
            fit(w, h)
            giveWay(w, h)
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        updateTextOver()
    }

    private fun fit(screenW: Int, screenH: Int) {
        val isCompact = minOf(screenW, screenH) <= px(340f) || (screenW <= 520 && screenH <= 520)
        val isPortrait = screenH > screenW
        val side = px(if (isCompact) 24f else if (isPortrait) 36f else 56f)
        val col = minOf(px(COLUMN_DP), screenW - 2 * side).coerceAtLeast(1)

        if (col != columnPx || isCompact != compact || isPortrait != portrait) {
            columnPx = col
            compact = isCompact
            portrait = isPortrait
            sidePad = side
            topPad = px(if (isCompact) 20f else if (isPortrait) 48f else 28f)
            bottomPad = px(if (isCompact) 88f else if (isPortrait) 210f else 130f)
            size(col, isCompact)
        }
        fitHeight(screenH)
    }

    /**
     * Stop (or the hint in its place) gets its room before anything else. On a screen too short for it all, the space
     * under it goes first, then the timers still running, the heading, and how long the timer was.
     */
    private fun fitHeight(screenH: Int) {
        val texts = lastTexts
        val shown = mutableListOf<View>(label, main, if (touch) stopButton else selfHint)
        if (!texts?.sub.isNullOrEmpty()) shown += sub
        if (!texts?.rest.isNullOrEmpty()) shown += restPill
        val anyHeight = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        val widest = MeasureSpec.makeMeasureSpec(columnPx, MeasureSpec.AT_MOST)
        val full = MeasureSpec.makeMeasureSpec(columnPx, MeasureSpec.EXACTLY)
        var needed = 0
        val heights = shown.associateWith { v ->
            val lp = v.layoutParams as LinearLayout.LayoutParams
            v.measure(if (lp.width == ViewGroup.LayoutParams.WRAP_CONTENT) widest else full, anyHeight)
            (v.measuredHeight + lp.topMargin).also { needed += it }
        }
        val least = minOf(px(MIN_EDGE_DP), bottomPad)
        for (v in listOf(restPill, label, sub)) {
            if (needed <= screenH - topPad - least) break
            if (shown.remove(v)) needed -= heights.getValue(v)
        }
        // The same answer each time, so this asks for another layout only when a row comes or goes.
        for (v in listOf(label, sub, restPill)) {
            val to = if (v in shown) View.VISIBLE else View.GONE
            if (v.visibility != to) v.visibility = to
        }
        val bottom = (screenH - topPad - needed).coerceIn(least, bottomPad)
        if (column.paddingLeft != sidePad || column.paddingTop != topPad || column.paddingBottom != bottom) {
            column.setPadding(sidePad, topPad, sidePad, bottom)
        }
    }

    private fun size(col: Int, isCompact: Boolean) {
        label.layoutParams.width = col
        main.layoutParams.width = col
        sub.layoutParams.width = col
        selfHint.layoutParams.width = col
        val headW = restHead.paint.measureText(restHead.text.toString().uppercase()).toInt()
        rest.maxWidth = (col - px(44f) - headW).coerceAtLeast(px(60f))
        stopButton.maxWidth = col
        (restPill.layoutParams as LinearLayout.LayoutParams).topMargin = px(if (isCompact) 10f else 16f)
        (stopButton.layoutParams as LinearLayout.LayoutParams).topMargin = px(if (isCompact) 14f else 22f)
        (selfHint.layoutParams as LinearLayout.LayoutParams).topMargin = px(if (isCompact) 12f else 20f)
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isCompact) 14.5f else 16f)
        val hintSp = if (isCompact) 11.5f else 12.5f
        selfHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, hintSp)
        selfHint.typeface = Inter.typeface(context, Inter.REGULAR, hintSp)
        lastTexts?.let { styleMain(main, it.main, col, isCompact) }
    }

    /**
     * Where a notification's card lies over this stage, in its px, or null. A card with the doorbell's buttons never waits for
     * a timer, so the timer's name and Stop move out from under it: beside it, or below it where the screen is too narrow.
     */
    var card: RectF? = null
        set(v) {
            if (v == field) return
            field = v?.let(::RectF)
            if (!active) return
            // The card tells where it is from its own layout pass, in which a request for another one gets lost.
            if (isInLayout) post { requestLayout() } else requestLayout()
        }

    /** The least room this needs beside or below a card: its name on two lines and Stop. */
    fun leastRoom(): Size {
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        val end = if (touch) stopButton else selfHint
        end.measure(free, free)
        val name = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 2 * 1.08f * LEAST_SP, resources.displayMetrics)
        return Size(px(LEAST_WIDTH_DP), ceil(name).toInt() + px(14f) + end.measuredHeight + 2 * px(ROOM_PAD_DP))
    }

    /** The column's padding on the whole screen, while the words and Stop are in a part of it ([giveWay]). */
    private var wholeScreen: Rect? = null

    /** The words and Stop have the whole screen again, as [fit] left them. */
    private fun takeBack() {
        val pads = wholeScreen ?: return
        wholeScreen = null
        (column.layoutParams as LayoutParams).setMargins(0, 0, 0, 0)
        column.setPadding(pads.left, pads.top, pads.right, pads.bottom)
        showLines(0)
        size(columnPx, compact)
    }

    /** How many of the less important lines are out: what else runs, the length, the headline. */
    private var linesOut = 0

    private fun showLines(out: Int) {
        linesOut = out
        restPill.visibility = if (out > 0 || rest.text.isEmpty()) View.GONE else View.VISIBLE
        sub.visibility = if (out > 1 || sub.text.isEmpty()) View.GONE else View.VISIBLE
        label.visibility = if (out > 2) View.GONE else View.VISIBLE
    }

    private fun measureColumn(width: Int): Int {
        column.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        return column.measuredHeight
    }

    /** What [fit] has laid out for the whole screen moves into the free part of it if [card] would cover some of it. */
    private fun giveWay(w: Int, h: Int) {
        val card = card ?: return
        val gap = px(8f)
        val tall = measureColumn(w)
        val lines = (0 until column.childCount).map(column::getChildAt).filter { it.visibility == View.VISIBLE }
        val half = lines.maxOf { v ->
            val words = (v as? TextView)?.takeIf { it !== stopButton }?.layout
            if (words == null) v.measuredWidth.toFloat() else minOf(v.measuredWidth.toFloat(), (0 until words.lineCount).maxOf(words::getLineWidth))
        } / 2
        val top = column.paddingTop + maxOf(0, h - tall) / 2f
        val bottom = h - column.paddingBottom - maxOf(0, h - tall) / 2f
        if (!card.intersects(w / 2f - half - gap, top - gap, w / 2f + half + gap, bottom + gap)) return

        val before = card.left.toInt() - gap
        val after = w - ceil(card.right).toInt() - gap
        val above = card.top.toInt() - gap
        val below = h - ceil(card.bottom).toInt() - gap
        val room = when {
            maxOf(before, after) >= px(LEAST_WIDTH_DP) -> if (before >= after) Rect(0, 0, before, h) else Rect(w - after, 0, w, h)
            below >= above -> Rect(0, h - below, w, h)
            else -> Rect(0, 0, w, above)
        }
        wholeScreen = Rect(column.paddingLeft, column.paddingTop, column.paddingRight, column.paddingBottom)
        val pad = px(ROOM_PAD_DP)
        val col = minOf(px(COLUMN_DP), room.width() - 2 * pad).coerceAtLeast(1)
        (column.layoutParams as LayoutParams).setMargins(room.left, room.top, w - room.right, h - room.bottom)
        column.setPadding(pad, pad, pad, pad)
        size(col, isCompact = true)
        // First the other lines go, then the name gets smaller. Its two lines and Stop always stay.
        var out = 0
        while (true) {
            showLines(out)
            if (measureColumn(room.width()) <= room.height() || out == 3) break
            out++
        }
        val name = lastTexts?.main.orEmpty()
        for (sp in NAME_STEPS_COMPACT) {
            if (column.measuredHeight <= room.height()) break
            styleMain(main, name, col, isCompact = true, most = sp)
            measureColumn(room.width())
        }
        // What is left over goes below, where the lamp is.
        column.setPadding(pad, pad, pad, pad + (room.height() - column.measuredHeight).coerceIn(0, px(88f)))
    }

    private fun updateTextOver() {
        if (!active || visibility != View.VISIBLE) {
            stage.clearTextOver()
            return
        }
        val lowest = listOf(stopButton, selfHint, restPill, sub, main)
            .filter { it.visibility == View.VISIBLE && it.height > 0 }
            .maxOfOrNull { column.top + it.bottom } ?: 0
        if (lowest > 0) {
            val colLeft = (column.left + column.paddingLeft).toFloat()
            val colRight = (column.right - column.paddingRight).toFloat()
            stage.setTextOver(colLeft, colRight, lowest.toFloat())
        } else {
            stage.clearTextOver()
        }
    }

    private var displayed: List<TimerBoard.Done> = emptyList()

    /** Shows, updates or hides from [TimerBoard.done]; call when timers change and once a second. */
    fun refresh(now: Long = SystemClock.elapsedRealtime()) {
        TimerBoard.expire(now)
        val done = TimerBoard.done
        // For a call or a notification's view it makes room at once: a fade would lie over Answer.
        if (done.isEmpty() || TimerBoard.waits) { hide(atOnce = TimerBoard.waits); return }
        displayed = done
        val texts = TimerTexts.done(done, TimerBoard.timers, now)
        if (texts != lastTexts) apply(texts)
        show()
        if (vis.value >= 1f) announce(texts)
    }

    /**
     * Says what finished, once on opening and again when another timer finishes; the running timers' ticking time stays
     * out. Only once faded in: Android sends nothing for a hidden view, and calls a see-through one not visible.
     */
    private fun announce(t: TimerTexts.DoneTexts) {
        if (isShown && displayed === TimerBoard.done) {
            val quiet = if (TimerBoard.audible) displayed.filter { it.silenced } else displayed
            if (quiet.isNotEmpty()) TimerBoard.onShown?.invoke(quiet.map { it.id })
        }
        val words = listOf(t.label, t.main, t.sub).filter { it.isNotEmpty() }.joinToString(". ")
        if (words == lastAnnounced) return
        lastAnnounced = words
        main.contentDescription = words
        contentDescription = words
    }

    private fun apply(t: TimerTexts.DoneTexts) {
        lastTexts = t
        if (label.text?.toString() != t.label) label.text = t.label
        if (main.text?.toString() != t.main) {
            styleMain(main, t.main, columnPx, compact)
            main.text = t.main
        }
        if (sub.text?.toString() != t.sub) sub.text = t.sub
        restHead.text = T("timers.done.still_running")
        rest.text = t.rest
        requestLayout() // [fitHeight] shows the rows that have words and room
        stopButton.text = STOP_LABEL
        selfHint.text = SELF_HINT
        syncTouchUi()
        updateTextOver()
    }

    private fun syncTouchUi() {
        stopButton.visibility = if (touch) View.VISIBLE else View.GONE
        selfHint.visibility = if (touch) View.GONE else View.VISIBLE
    }

    private fun dismiss() {
        TimerBoard.dismissFinished()
        hide()
        onDismissed?.invoke()
    }

    /**
     * Back does what a tap does. One pressed while this still comes up was for what was there before: it's used up, and the
     * timer rings on. So is one on its way out.
     */
    fun back(): Boolean {
        if (visibility != View.VISIBLE) return false
        if (active && vis.value >= 1f) dismiss()
        return true
    }

    private fun show() {
        if (active) return
        active = true
        forgetAnnounced() // also while the last one is still fading out
        dropPress()
        isClickable = touch
        val now = SystemClock.uptimeMillis()
        if (visibility != View.VISIBLE) {
            vis.snap(0f)
            visibility = View.VISIBLE
        }
        if (!Motion.animatorsOn(context)) {
            vis.snap(1f)
            applyPresence(1f)
            onShowingChanged?.invoke(true)
            return
        }
        vis.set(1f, now)
        onShowingChanged?.invoke(true)
        startLoop()
    }

    private fun hide(atOnce: Boolean = false) {
        if (!active) {
            if (atOnce && visibility == View.VISIBLE) { vis.snap(0f); finishHide() }
            return
        }
        active = false
        dropPress()
        isClickable = false
        if (atOnce || !Motion.animatorsOn(context)) {
            vis.snap(0f)
            finishHide()
            onShowingChanged?.invoke(false)
            return
        }
        vis.set(0f, SystemClock.uptimeMillis())
        onShowingChanged?.invoke(false)
        startLoop()
    }

    /** On its way out it can still be seen: every touch stays here until it's gone, and none does anything. */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean =
        if (active || !touch || ev.actionMasked == MotionEvent.ACTION_CANCEL) super.dispatchTouchEvent(ev) else true

    /** Lets go of a finger still down on Stop, so lifting it can't dismiss the next timer to finish. */
    private fun dropPress() {
        val now = SystemClock.uptimeMillis()
        val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        dispatchTouchEvent(cancel)
        cancel.recycle()
    }

    private fun finishHide() {
        applyPresence(0f)
        stage.clearTextOver()
        stage.releaseLamp()
        visibility = View.GONE
        lastTexts = null
        displayed = emptyList()
        forgetAnnounced()
    }

    /** Without this, the same words next time would be no change, and so not said. */
    private fun forgetAnnounced() {
        lastAnnounced = ""
        main.contentDescription = null
        contentDescription = null
    }

    private fun startLoop() {
        if (looping || visibility != View.VISIBLE) return
        looping = true
        Choreographer.getInstance().postFrameCallback(frame)
    }

    private fun render(now: Long) {
        val v = vis.update(now, ease)
        applyPresence(v)
        if (!active && v <= 0f) {
            finishHide()
            return
        }
        // Stop redrawing once faded in: zero continuous frames while Timer Done stays up.
        if (active && v >= 1f) {
            lastTexts?.let(::announce)
            return
        }
        startLoop()
    }

    private fun applyPresence(v: Float) {
        stage.setPresence(v)
        column.translationY = (1f - v) * 10f * dp
    }

    /** Takes [p]'s colors onto the shared stage (theme ground veil, bottom lamp, and contrast-checked text/controls). */
    fun theme(p: Themes.Pick) {
        if (pick?.id == p.id && pick?.palette == p.palette) return
        pick = p
        val look = stage.applyTheme(p.palette)
        applyLook(look)
    }

    private fun applyLook(l: OverlayStage.StageLook) {
        label.setTextColor(l.mu)
        main.setTextColor(l.ink)
        sub.setTextColor(l.mu)
        restHead.setTextColor(l.raisedMu)
        rest.setTextColor(l.ink)
        pillBg.setColor(l.raised)
        pillBg.setStroke(px(1f), l.edge)
        buttonBg.setColor(l.primaryBg)
        stopButton.setTextColor(l.primaryFg)
        selfHint.setTextColor(l.hint)
    }

    private fun textView() = TextView(context).apply { includeFontPadding = false }

    private fun styleEyebrow(tv: TextView) {
        tv.typeface = Inter.typeface(context, Inter.MEDIUM, 11.5f)
        tv.letterSpacing = 0.16f
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        tv.gravity = Gravity.CENTER_HORIZONTAL
        tv.setSingleLine(true)
        tv.ellipsize = TextUtils.TruncateAt.END
        tv.isAllCaps = true
    }

    private fun styleMain(tv: TextView, text: String, width: Int, isCompact: Boolean, most: Float = Float.MAX_VALUE) {
        val paint = TextPaint(tv.paint)
        fun sizePx(sp: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, resources.displayMetrics)
        fun extra(p: TextPaint) = p.fontMetricsInt.let { 1.08f * p.textSize - (it.descent - it.ascent) }
        val steps = (if (isCompact) NAME_STEPS_COMPACT else NAME_STEPS).filter { it <= most }
        var chosenSp = steps.last()
        var chosenLines = 2
        for (sp in steps) {
            paint.textSize = sizePx(sp)
            paint.typeface = Inter.typeface(context, Inter.BOLD, sp)
            val lines = StaticLayout.Builder.obtain(text, 0, text.length, paint, width.coerceAtLeast(1))
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setIncludePad(false)
                .setLineSpacing(extra(paint), 1f)
                .build().lineCount
            val limit = if (sp >= 36f) 1 else 2
            if (lines <= limit) {
                chosenSp = sp
                chosenLines = limit
                break
            }
        }
        tv.typeface = Inter.typeface(context, Inter.BOLD, chosenSp)
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, chosenSp)
        tv.setLineSpacing(extra(tv.paint), 1f)
        tv.maxLines = chosenLines
        tv.ellipsize = TextUtils.TruncateAt.END
    }

    companion object {
        const val COLUMN_DP = 760f
        private const val LEAST_SP = 20f
        private val NAME_STEPS = listOf(44f, 36f, 28f, 24f, LEAST_SP)
        private val NAME_STEPS_COMPACT = listOf(34f, 28f, 24f, LEAST_SP)
        private const val LEAST_WIDTH_DP = 220f
        private const val ROOM_PAD_DP = 12f
        /** The least room under the last row, on a screen with none to spare. */
        private const val MIN_EDGE_DP = 20f
        /** Primary action on touch screens: dismisses the finished timer and stops its chime. */
        val STOP_LABEL: String get() = T("timers.done.stop")
        /** [TimerBoard.DONE_HOLD_MS] in words: how it ends where nothing can be tapped. */
        val SELF_HINT: String get() = T("timers.done.closes_by_itself")
    }
}
