/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.text.InputFilter
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.TypingField
import dev.glassworks.engine.vitro.MoreInfoKind
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaIntl
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.inlineLeft
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.typesIn
import dev.glassworks.ui.Inter
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt
import dev.glassworks.engine.vitro.ui.guardedRunnable

/** A timer's More Info: HA's `more-info-timer` ([MoreInfoTimerView]), inside HA's 24 px `.content`. */
internal object MoreInfoTimerPresenter : MoreInfoPresenter {
    override val domains = setOf("timer")
    override val padding = MoreInfoPadding.CONTENT

    override fun handOff(entityId: String, state: EntityState?): String? =
        MoreInfoRoute.entityGap(state)

    override fun mount(host: MoreInfoHost, entityId: String, initial: EntityState?): MoreInfoBinding {
        val view = MoreInfoTimerView(host.ctx, entityId) { host.inFrontend(entityId, MoreInfoKind.EDIT_PRESETS.key, "a timer's presets (edit mode)") }
        MoreInfoFlex.mount(host, view)
        return object : MoreInfoBinding {
            override fun bind(state: EntityState?) = view.update(state)
            override fun release() = view.release()
        }
    }
}

/**
 * `more-info-timer` (HA 20261125.1): the state header with the time left (`computeDisplayTimer`: "12:34", "2:30
 * (Paused)", the state's word while idle), counting down every second while it runs and pulsing in the error color
 * twice when it finishes; `ha-duration-input` (hours, minutes and seconds, seeded once from the configured duration),
 * the actions for the state (Start; Set, Pause, Cancel and Finish; Set, Start, Cancel and Finish), and the presets
 * from the registry entry's options, each a pill that starts the timer for that long.
 *
 * Editing the presets (HA's edit mode: an admin's hold, or the dialog's menu) is HA's own: a hold opens HA's dialog.
 */
internal class MoreInfoTimerView(
    private val ctx: VitroCardContext,
    private val entityId: String,
    private val openInFrontend: () -> Unit = {},
) : LinearLayout(ctx.context) {
    private val header = MoreInfoStateHeader(ctx)
    private val field = TimerDurationField(ctx)
    private val fieldRow: LinearLayout
    private val below: View
    private val actions = TimerFlowRow(ctx, gapCss = 8f, rowGapCss = 8f, maxWidthCss = Float.MAX_VALUE)
    private val presets = TimerFlowRow(ctx, gapCss = 16f, rowGapCss = 16f, maxWidthCss = 384f)
    private var state: EntityState? = null
    private var shownActions: List<String>? = null
    private var entryLoaded = false
    private var entry: JSONObject? = null
    private var finishedPulse: ValueAnimator? = null
    private val tick = guardedRunnable("tick") { refresh() }

    /** The duration typed (or the configured one), as HA's `_duration`: null until the state seeds it. */
    private var duration: JSONObject? = null

    init {
        orientation = VERTICAL
        addView(header, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        // HA centers the duration, actions and presets together in the space the state header leaves.
        MoreInfoFlex.addGap(this)
        // ha-duration-input, centred as a 190.3 px box: the 188 px field and the 2.3 px GeckoView's number inputs leave
        // past it (the device run: the field 8 device px further right than a 201 px box, which Chromium's 13 px make).
        fieldRow = LinearLayout(ctx.context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(field, LayoutParams(ctx.px(188f), ctx.px(56f)))
            addView(View(ctx.context), LayoutParams(Math.round(2.33f * ctx.dp), 1))
        }
        // `.controls > *:not(:last-child)`: 24 px under the field (the actions always follow).
        addView(fieldRow, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = ctx.px(24f) })
        addView(actions, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(presets, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        below = MoreInfoFlex.addGap(this)
        field.onChange = { d -> duration = d }
        ctx.callWs(JSONObject().put("type", "config/entity_registry/get").put("entity_id", entityId)) { ok, result, _ ->
            ctx.main.post {
                entryLoaded = true
                entry = (result as? JSONObject)?.takeIf { ok }
                refresh()
            }
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        // LinearLayout gives the lower gap the odd pixel. HA centers the whole controls block
        // below the fractional header, then snaps the field and its underline independently.
        val headerEnd = header.naturalHeightPx
        val controls = below.top - fieldRow.top
        val top = headerEnd + ((height - headerEnd - controls) / 2f).coerceAtLeast(0f)
        val shift = (top.roundToInt() - fieldRow.top).coerceIn(header.bottom - fieldRow.top, below.height)
        if (shift != 0) {
            fieldRow.offsetTopAndBottom(shift)
            actions.offsetTopAndBottom(shift)
            if (presets.visibility == VISIBLE) presets.offsetTopAndBottom(shift)
        }
        field.topRemainder = top - fieldRow.top
    }

    fun update(s: EntityState?) {
        val previous = state
        state = s
        if (s != null && duration == null) {
            // Seeded once from the configured duration: the field never follows the countdown.
            duration = durationData(s.attributes["duration"]?.toString())
            field.bind(duration)
        }
        if (s != null && justFinished(previous, s)) pulse()
        refresh()
    }

    fun release() {
        removeCallbacks(tick)
        finishedPulse?.cancel()
    }

    override fun onDetachedFromWindow() {
        release()
        super.onDetachedFromWindow()
    }

    /** VitroView shows the sheet before it's on screen: the countdown starts ticking once it is. */
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        refresh()
    }

    private fun refresh() {
        removeCallbacks(tick)
        val s = state
        var ticks = 0L
        val text = if (s == null) HaText.ui("state.default.unknown") else HaStateDisplay.timerDisplay(s, ctx.now()) { ticks = it }
        header.bind(s, text)
        if (ticks > 0 && isAttachedToWindow) postDelayed(tick, ticks)
        field.isEnabled = s != null
        bindActions(s?.state)
        bindPresets(s)
    }

    /** The actions for the timer's state, as `more-info-timer` renders them. */
    private fun bindActions(timerState: String?) {
        val shown = when (timerState) {
            "idle" -> listOf("start")
            "active" -> listOf("set", "pause", "cancel", "finish")
            "paused" -> listOf("set", "resume", "cancel", "finish")
            else -> emptyList()
        }
        if (shown == shownActions) return
        shownActions = shown
        actions.removeAllViews()
        for (a in shown) {
            val b = HaButton(ctx, accent = false, small = true)
            b.setLabel(HaText.ui(
                when (a) {
                    "set" -> "ui.card.timer.actions.set"
                    "pause" -> "ui.card.timer.actions.pause"
                    "cancel" -> "ui.card.timer.actions.cancel"
                    "finish" -> "ui.card.timer.actions.finish"
                    else -> "ui.card.timer.actions.start"
                },
            ))
            b.setOnGuardedClick {
                when (a) {
                    // Start (idle) and Set: (re)start with the duration in the field.
                    "start", "set" -> {
                        // HA's field fires `change` on the blur the tap causes; a tap here takes no focus, so the
                        // field is read now.
                        field.commit()
                        start(duration)
                    }
                    // A paused timer's Start resumes it.
                    "resume" -> call("start")
                    else -> call(a)
                }
            }
            actions.addView(b, ViewGroup.LayoutParams(WRAP_CONTENT, ctx.px(32f)))
        }
        // No actions (unavailable): HA's `.actions` is there, empty and 0 px tall.
    }

    /**
     * The presets: shown when the entry's `timer.presets` is unset or has some (`shouldShowFavoriteOptions`), as
     * pills once there are any. The element is there (and the actions keep their 24 px under them) even when empty.
     */
    private fun bindPresets(s: EntityState?) {
        val raw = entry?.optJSONObject("options")?.optJSONObject("timer")?.opt("presets")
        val list = raw as? JSONArray
        val element = entryLoaded && entry != null && (raw == null || raw == JSONObject.NULL || (list != null && list.length() > 0))
        (actions.layoutParams as LayoutParams).let { lp ->
            val b = if (element) ctx.px(24f) else 0
            if (lp.bottomMargin != b) {
                lp.bottomMargin = b
                actions.layoutParams = lp
            }
        }
        val values = if (element) presetsOf(list) else emptyList()
        presets.visibility = if (values.isEmpty()) GONE else VISIBLE
        if (presets.tag != values) {
            presets.tag = values
            presets.removeAllViews()
            for (v in values) presets.addView(presetPill(v))
        }
        val disabled = s?.state == "unavailable"
        for (i in 0 until presets.childCount) {
            val pill = presets.getChildAt(i) as TextView
            pill.isEnabled = !disabled
            pill.setTextColor(if (disabled) ctx.theme.disabledTextColor else ctx.theme.primaryTextColor)
        }
    }

    /** `ha-control-button` as a preset: a 36 px pill, at least 72 px, 8 px inside, 12 px around it in its slot. */
    private fun presetPill(seconds: Int): TextView = cssText(ctx, ctx.pageSize(PageSize.M), ctx.theme.primaryTextColor, Inter.MEDIUM).apply {
        val label = presetLabel(seconds)
        text = label
        maxLines = 1
        gravity = Gravity.CENTER
        minWidth = ctx.px(72f)
        setPadding(ctx.px(8f), 0, ctx.px(8f), 0)
        // ha-control-button's positioned ::before fill paints over the text, below the ripple.
        val radius = 18f * ctx.dp
        val fill = GradientDrawable().apply {
            cornerRadius = radius
            setColor(CardSurface.withAlpha(disabledColor(ctx), 0.2f))
        }
        // LayerDrawable reads changingConfigurations immediately, before a lazy HaRipple has a drawable.
        foreground = LayerDrawable(arrayOf(fill, HaRipple(radius, ctx.theme.dark).ripple()))
        contentDescription = HaText.ui("ui.dialogs.more_info_control.timer.preset.set", "value" to label)
        isClickable = true
        isFocusable = true
        setOnGuardedClick { start(null, raw = seconds) }
        setOnGuardedLongClick {
            // An admin's hold is HA's edit mode; anyone else's is a tap, as HA's action handler without a hold.
            if (ctx.haUser().optBoolean("is_admin", false)) openInFrontend() else start(null, raw = seconds)
            true
        }
        layoutParams = ViewGroup.LayoutParams(WRAP_CONTENT, ctx.px(36f))
        tag = PRESET_SLOT_PADDING
    }

    private fun call(service: String) {
        ctx.callService("timer", service, JSONObject().put("entity_id", entityId), null)
    }

    /** `timer.start`, with HA's duration object ([d]) or a preset's seconds ([raw]), or none. */
    private fun start(d: JSONObject?, raw: Int? = null) {
        val data = JSONObject().put("entity_id", entityId)
        when {
            raw != null -> data.put("duration", raw)
            d != null -> data.put("duration", d)
        }
        ctx.callService("timer", "start", data, null)
    }

    /** `timer-finished-pulse`: the header's color to `--error-color` and back, twice over a second (none when still). */
    private fun pulse() {
        finishedPulse?.cancel()
        if (!AnimatorScale.animating(context)) return
        val error = ctx.theme.color("error-color")
        val base = ctx.theme.primaryTextColor
        finishedPulse = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 500L
            repeatCount = 1
            interpolator = android.view.animation.LinearInterpolator()
            // `ease-in-out` applies to each keyframe interval: to the error color over the first half, back over the second.
            val ease = android.view.animation.PathInterpolator(0.42f, 0f, 0.58f, 1f)
            addUpdateListener {
                val f = it.animatedValue as Float
                val k = if (f < 0.5f) ease.getInterpolation(f * 2) else 1f - ease.getInterpolation((f - 0.5f) * 2)
                header.setStateColor(blend(base, error, k))
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) = header.setStateColor(base)
            })
            start()
        }
    }

    internal fun actionLabels(): List<String> = (0 until actions.childCount).map { actions.getChildAt(it).contentDescription.toString() }
    internal fun presetLabels(): List<String>? =
        if (presets.visibility != VISIBLE) null else (0 until presets.childCount).map { (presets.getChildAt(it) as TextView).text.toString() }
    internal val durationField: TimerDurationField get() = this.field

    companion object {
        private const val PRESET_SLOT_PADDING = "preset"

        /** HA's `timerJustFinished`: it ran out or was finished (a cancel ends in idle too, as `cancelled`). */
        fun justFinished(old: EntityState?, s: EntityState): Boolean =
            old != null && old.state != "idle" && s.state == "idle" && s.attributes["last_transition"] == "finished"

        /** `createDurationData` of a duration string ("0:05:00"): hours, minutes, seconds and milliseconds. */
        fun durationData(raw: String?): JSONObject? {
            val text = raw?.trim() ?: return null
            if (text.isEmpty()) return null
            val negative = text.startsWith("-")
            val parts = text.split(":").map { p ->
                val n = p.trim().toDoubleOrNull() ?: Double.NaN
                if (negative && p.isNotEmpty()) -kotlin.math.abs(n) else n
            }
            // A part that isn't a finite number (HA's `Number` gives NaN or Infinity) seeds nothing JSON can hold: the
            // field stays at its zeros, as `ha-duration-input` shows an unreadable duration.
            if (parts.size == 1) return if (parts[0].isFinite()) JSONObject().put("seconds", jsonNumber(parts[0])) else null
            if (parts.size > 3) return null
            fun orZero(v: Double?) = if (v == null || !v.isFinite() || v == 0.0) 0.0 else v
            val seconds = orZero(parts.getOrNull(2))
            val whole = seconds.toLong().toDouble()
            val ms = (Math.round((seconds - whole) * 10000) / 10000.0 * 1000).toLong()
            return JSONObject().put("hours", jsonNumber(orZero(parts[0]))).put("minutes", jsonNumber(orZero(parts.getOrNull(1))))
                .put("seconds", jsonNumber(whole)).put("milliseconds", ms)
        }

        private fun jsonNumber(v: Double): Any = if (v == floor(v) && !v.isInfinite()) v.toLong() else v

        /**
         * `normalizeTimerPresets`: each as JavaScript's `Number` reads it (`true` is 1, text a number or nothing),
         * floored, over zero, each once, in order.
         */
        fun presetsOf(list: JSONArray?): List<Int> {
            val out = LinkedHashSet<Int>()
            if (list != null) for (i in 0 until list.length()) {
                val n = when (val v = list.opt(i)) {
                    is Number -> v.toDouble()
                    is Boolean -> if (v) 1.0 else 0.0
                    is String -> v.trim().toDoubleOrNull()
                    else -> null
                } ?: continue
                if (n.isFinite() && floor(n) > 0) out += floor(n).toInt()
            }
            return out.toList()
        }

        /** `timerPresetLabel`: "1:00:00", "5:00", or "45 seconds" in the user's language. */
        fun presetLabel(seconds: Int): String {
            val h = seconds / 3600
            val m = (seconds % 3600) / 60
            val s = seconds % 60
            fun pad(n: Int) = if (n < 10) "0$n" else "$n"
            return when {
                h > 0 -> "$h:${pad(m)}:${pad(s)}"
                m > 0 -> "$m:${pad(s)}"
                else -> HaIntl.of(HaLocale.current.language).unitAmount(s.toLong(), "second")
            }
        }

        private fun blend(a: Int, b: Int, k: Float): Int = Color.argb(
            (Color.alpha(a) + (Color.alpha(b) - Color.alpha(a)) * k).roundToInt(),
            (Color.red(a) + (Color.red(b) - Color.red(a)) * k).roundToInt(),
            (Color.green(a) + (Color.green(b) - Color.green(a)) * k).roundToInt(),
            (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * k).roundToInt(),
        )
    }
}

/**
 * Children in centred rows that wrap, [gapCss] apart and [rowGapCss] between rows, at most [maxWidthCss] wide: a flex
 * row with `flex-wrap: wrap; justify-content: center`. A child tagged as a preset gets its slot's 12 px each side.
 */
internal class TimerFlowRow(private val ctx: VitroCardContext, gapCss: Float, rowGapCss: Float, private val maxWidthCss: Float) : ViewGroup(ctx.context) {
    private val gap = ctx.px(gapCss)
    private val rowGap = ctx.px(rowGapCss)
    private fun slotPad(v: View) = if (v.tag == "preset") ctx.px(12f) else 0
    private fun outerW(v: View) = v.measuredWidth + 2 * slotPad(v)

    private fun rows(width: Int): List<List<View>> {
        val limit = if (maxWidthCss == Float.MAX_VALUE) width else min(width, ctx.px(maxWidthCss))
        val out = ArrayList<List<View>>()
        var row = ArrayList<View>()
        var used = 0
        for (i in 0 until childCount) {
            val v = getChildAt(i)
            val w = outerW(v)
            if (row.isNotEmpty() && used + gap + w > limit) {
                out += row
                row = ArrayList()
                used = 0
            }
            used += (if (row.isEmpty()) 0 else gap) + w
            row += v
        }
        if (row.isNotEmpty()) out += row
        return out
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        for (i in 0 until childCount) {
            val v = getChildAt(i)
            v.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(v.layoutParams.height, MeasureSpec.EXACTLY))
        }
        val rows = rows(width)
        val h = rows.sumOf { r -> r.maxOf { it.measuredHeight } } + rowGap * (rows.size - 1).coerceAtLeast(0)
        setMeasuredDimension(width, h)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val rtl = pageRtl(this)
        var y = 0
        for (row in rows(r - l)) {
            val rowW = row.sumOf { outerW(it) } + gap * (row.size - 1)
            var x = (r - l - rowW) / 2
            val rowH = row.maxOf { it.measuredHeight }
            for (v in row) {
                val left = inlineLeft(rtl, width, x + slotPad(v), v.measuredWidth)
                v.layout(left, y, left + v.measuredWidth, y + v.measuredHeight)
                x += outerW(v) + gap
            }
            y += rowH + rowGap
        }
    }
}

/**
 * `ha-duration-input` (`ha-base-time-input`, 24 h, seconds, required): three `ha-input`s 60 px wide (hours, minutes,
 * seconds; labels "hh*", "mm*", "ss*" at 10 px, 16 px in and 12 px down; values 14 px, the `<input>`'s computed size
 * in frontend 20261125.1 (#1814), centred, minutes and seconds on two digits) with ":" between them, on `--ha-color-form-background` with 4 px top corners and a 1 px
 * `--ha-color-border-neutral-loud` line along the bottom (2 px in the primary color while a field has focus). A
 * change reports HA's normalized duration ([onChange]).
 */
@SuppressLint("ViewConstructor")
internal class TimerDurationField(private val ctx: VitroCardContext) : ViewGroup(ctx.context) {
    var onChange: ((JSONObject) -> Unit)? = null
    var topRemainder = 0f
        set(v) { if (field != v) { field = v; invalidate() } }
    private val fill = GradientDrawable().apply {
        val r = 4f * ctx.dp
        cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        setColor(formBackground())
    }
    private val line = Paint().apply { style = Paint.Style.FILL }
    private val inputs = List(3) { i -> input(i) }
    private val labels = listOf("hh", "mm", "ss").map { l ->
        cssText(ctx, ctx.pageSize(PageSize.XS), labelColor()).apply {
            text = "$l*"
            includeFontPadding = false
        }
    }
    private val separators = List(2) {
        cssText(ctx, ctx.pageSize(PageSize.M), separatorColor()).apply {
            text = ":"
            gravity = Gravity.CENTER
        }
    }
    /** An input's width, CSS px: 60, or what three of them share of a wider field (`flex-grow: 1`). */
    private var inputCss = INPUT

    /** Where input [i] starts, px. */
    private fun inputAt(i: Int) = ctx.px((inputCss + GAP) * i)
    private val inputBounds = Array(3) { IntArray(4) }
    private var binding = false

    /** The values [bind] last showed: a field that still shows them hasn't changed (HA fires no `change`). */
    private var bound: List<String> = emptyList()

    init {
        setWillNotDraw(false)
        background = fill
        inputs.forEach { addView(it); typesIn(it) }
        labels.forEach { addView(it) }
        separators.forEach { addView(it) }
        // The field itself holds focus only while [blur] parks it here, so a D-pad never stops on it.
        setOnFocusChangeListener { _, has ->
            if (!has) {
                isFocusableInTouchMode = false
                isFocusable = false
            }
        }
    }

    private fun formBackground() = ctx.theme.color("ha-color-form-background")
    private val lineColor = ctx.theme.color("ha-color-border-neutral-loud")
    private fun separatorColor() = ctx.theme.color("ha-color-text-secondary")

    /** The floating label's color, as HA's page draws it (155 dark, 94 light). */
    private fun labelColor() = if (ctx.theme.dark) 0xFF9B9B9B.toInt() else 0xFF5E5E5E.toInt()

    private fun input(index: Int) = TypingField(ctx.context).apply {
        background = null
        setPadding(0, 0, 0, 0)
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, ctx.pageCssPx(PageSize.M))
        pageFont(ctx, Inter.REGULAR)
        includeFontPadding = false
        setTextColor(ctx.theme.primaryTextColor)
        gravity = Gravity.CENTER
        setSingleLine(true)
        inputType = InputType.TYPE_CLASS_NUMBER
        imeOptions = if (index < 2) EditorInfo.IME_ACTION_NEXT else EditorInfo.IME_ACTION_DONE
        // `_onFocus` selects the field's value, so a digit typed replaces it ("05" then 1 is "1"); a number input
        // ignores `maxlength`, so 120 minutes is taken (and carried into hours). Nine digits at most, so the total
        // in seconds stays a Long (HA's own limit, a timedelta, is 999,999,999 days).
        setSelectAllOnFocus(true)
        filters = arrayOf(InputFilter.LengthFilter(MAX_DIGITS))
        // HA's fields are named by their labels alone.
        contentDescription = listOf("hh", "mm", "ss")[index]
        setOnFocusChangeListener { _, focused ->
            if (!focused) changed()
            // `ha-input`'s label in the primary color while it has the focus.
            labels[index].setTextColor(if (focused) ctx.theme.primaryColor else labelColor())
            invalidate()
            this@TimerDurationField.invalidate()
        }
        setOnEditorActionListener { _, _, _ ->
            changed()
            false
        }
    }

    /** Shows [d] (`createDurationData`'s object): hours as they are, minutes and seconds on two digits. */
    fun bind(d: JSONObject?) {
        binding = true
        try {
            val h = d?.optLong("hours", 0) ?: 0
            val m = d?.optLong("minutes", 0) ?: 0
            val s = d?.optLong("seconds", 0) ?: 0
            inputs[0].setText("$h")
            inputs[1].setText(m.toString().padStart(2, '0'))
            inputs[2].setText(s.toString().padStart(2, '0'))
            bound = values()
        } finally {
            binding = false
        }
    }

    /**
     * Reads the fields now, as the blur HA's tap on Start or Set causes would (a tap here takes no focus): a changed
     * field reports, and the field it had focus leaves, with the keyboard.
     */
    fun commit() {
        changed()
        blur()
    }

    /**
     * Moves focus off the inputs, so a tap back in selects the value as HA's does. A bare `clearFocus()` hands focus
     * back to the first focusable view in touch mode below Android 9 (the hours), so the field itself takes it.
     */
    private fun blur() {
        val focused = inputs.firstOrNull { it.isFocused } ?: return
        isFocusable = true
        isFocusableInTouchMode = true
        if (!requestFocus()) focused.clearFocus()
        (context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.hideSoftInputFromWindow(focused.windowToken, 0)
    }

    /** A field changed: HA's `normalizeDuration` of the three (seconds and minutes carried up), shown and reported. */
    private fun changed() {
        if (binding || values() == bound) return
        fun n(i: Int) = inputs[i].text?.toString()?.trim()?.toLongOrNull() ?: 0L
        val total = n(0) * 3600 + n(1) * 60 + n(2)
        val d = JSONObject().put("hours", total / 3600).put("minutes", (total % 3600) / 60).put("seconds", total % 60)
        bind(d)
        onChange?.invoke(d)
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        inputs.forEach { it.isEnabled = enabled }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        inputCss = if (w <= ctx.px(3 * INPUT + 2 * GAP)) INPUT else (w / ctx.dp - 2 * GAP) / 3
        for (c in labels + separators) c.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        // The value's line centred 34 px down (12 px of label room over a line centred in the 56 px field).
        val cy = (34f * ctx.dp).roundToInt()
        for ((i, e) in inputs.withIndex()) {
            val boxLeft = inputAt(i)
            val boxRight = ctx.px((inputCss + GAP) * i + inputCss)
            val (start, end) = contentEdges(i)
            e.setPadding(0, 0, 0, 0)
            e.measure(MeasureSpec.makeMeasureSpec(end - start, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            val textH = e.measuredHeight
            val textTop = cy - textH / 2
            val eLeft = min(boxLeft, start)
            val eRight = maxOf(boxRight, end)
            val eTop = min(0, textTop)
            val eBottom = maxOf(h, textTop + textH)
            e.setPadding(start - eLeft, textTop - eTop, eRight - end, eBottom - (textTop + textH))
            e.measure(MeasureSpec.makeMeasureSpec(eRight - eLeft, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(eBottom - eTop, MeasureSpec.EXACTLY))
            inputBounds[i].apply { this[0] = eLeft; this[1] = eTop; this[2] = eRight; this[3] = eBottom }
        }
        setMeasuredDimension(w, h)
    }

    /** Input [i]'s value box, px from the field's left: its 60 px less 16 px at the outer ends and 4 px elsewhere. */
    private fun contentEdges(i: Int): Pair<Int, Int> {
        val left = inputAt(i)
        val start = left + ctx.px(if (i == 0) 16f else 4f)
        val end = left + ctx.px(inputCss) - ctx.px(if (i == 2) 16f else 4f)
        return start to end
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        for ((i, e) in inputs.withIndex()) {
            val box = inputBounds[i]
            e.layout(box[0], box[1], box[2], box[3])
            val label = labels[i]
            val lx = ctx.px((inputCss + GAP) * i + 16f)
            val ly = ctx.px(12f)
            label.layout(lx, ly, lx + label.measuredWidth, ly + label.measuredHeight)
        }
        // ha-base-time-input centers each colon in the content of its 56 px border box.
        val content = 56f * ctx.dp - CardSurface.borderPx(1f, ctx.dp)
        for ((i, s) in separators.withIndex()) {
            val left = ctx.px(inputCss + GAP / 2 + (inputCss + GAP) * i) - s.measuredWidth / 2
            val top = ((content - s.measuredHeight) / 2f).roundToInt()
            s.layout(left, top, left + s.measuredWidth, top + s.measuredHeight)
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        // ha-base-time-input's separators have a CSS border. Each ha-input instead paints
        // its own ::after box, whose 1 CSS px height can cover two rows on a 1.5x sheet.
        val bottom = height.toFloat()
        val borderTop = bottom - CardSurface.borderPx(1f, ctx.dp)
        for (i in inputs.indices) {
            val left = inputAt(i).toFloat()
            val right = ctx.px((inputCss + GAP) * i + inputCss).toFloat()
            val focused = inputs[i].isFocused
            line.color = if (focused) ctx.theme.primaryColor else lineColor
            val top = Math.round(bottom + topRemainder - (if (focused) 2f else 1f) * ctx.dp)
            canvas.drawRect(left, top.toFloat(), right, bottom, line)
            if (i < inputs.lastIndex) {
                line.color = lineColor
                canvas.drawRect(right, borderTop, inputAt(i + 1).toFloat(), bottom, line)
            }
        }
    }

    internal fun values(): List<String> = inputs.map { it.text.toString() }
    internal fun type(index: Int, text: String) {
        inputs[index].setText(text)
        changed()
    }

    private companion object {
        const val MAX_DIGITS = 9

        /** An input and the colon's room between two, CSS px. */
        const val INPUT = 60f
        const val GAP = 4f
    }
}
