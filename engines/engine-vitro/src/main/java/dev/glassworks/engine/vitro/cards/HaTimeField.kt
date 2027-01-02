/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Path
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.Layout
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import dev.glassworks.engine.TypingField
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.FieldLeave
import dev.glassworks.engine.vitro.ui.HaFieldFocus
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.runGuarded
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.engine.vitro.ui.Typed
import dev.glassworks.engine.vitro.ui.TypedField
import kotlin.math.ceil
import kotlin.math.roundToInt

/** A time of day as `ha-time-input` shows and reads it (frontend 20261125.5): "HH:mm:ss", on a 12 or 24-hour clock. */
internal object HaTimeInput {
    /** What the fields show: the hour, the minute on two digits, both empty without a time, and "AM" or "PM". */
    class Parts(val hour: String, val minute: String, val half: String)

    fun parts(value: String?, twelve: Boolean): Parts {
        if (value.isNullOrEmpty()) return Parts("", "", "AM")
        val p = value.split(":")
        val h = p[0].toIntOrNull() ?: 0
        val m = p.getOrNull(1)?.toIntOrNull() ?: 0
        val shown = if (!twelve) h else if (h == 0) 12 else if (h in 13..23) h - 12 else h
        return Parts("$shown", m.toString().padStart(2, '0'), if (twelve && h >= 12) "PM" else "AM")
    }

    /**
     * What's typed in a field, [parts] with an empty half on a 24-hour clock, for one that's on [twelve] hours or not: the
     * user can change that meanwhile. Null when it's no time to turn into the other's.
     */
    fun onClock(parts: Parts, twelve: Boolean): Parts? = when {
        parts.half.isNotEmpty() == twelve -> parts
        parts.hour.isEmpty() || parts.minute.isEmpty() -> null
        else -> value(parts, !twelve, null)?.let { parts(it, twelve) }
    }

    /**
     * `_timeChanged`: the time [parts] stand for, with the seconds [previous] had. Null when there's none: nothing typed
     * and nothing before, or no time of a day (an hour past 23, a minute past 59). An hour past 12 on a 12-hour clock is
     * the 24-hour one it says.
     */
    fun value(parts: Parts, twelve: Boolean, previous: String?): String? {
        val typed = parts.hour.toIntOrNull()
        val m = parts.minute.toIntOrNull()
        if (typed == null && m == null && previous.isNullOrEmpty()) return null
        if ((typed ?: 0) !in 0..23 || (m ?: 0) !in 0..59) return null
        var h = typed ?: 0
        if (twelve) {
            if (parts.half == "PM" && h < 12) h += 12
            if (parts.half == "AM" && h == 12) h = 0
        }
        val s = previous?.split(":")?.getOrNull(2)?.toDoubleOrNull()?.toInt() ?: 0
        fun two(n: Int) = n.toString().padStart(2, '0')
        return "${two(h)}:${two(m ?: 0)}:${two(s)}"
    }
}

/**
 * `ha-time-input` in a row (`ha-base-time-input` without seconds): the hour ("hh") and the minute ("mm"), 60 px each with
 * a ":" between them, and on a 12-hour clock an `ha-select` of AM and PM. It runs left to right on every page. A change
 * reports the whole time ([onChange]).
 */
@SuppressLint("ViewConstructor")
internal class HaTimeField(private val ctx: VitroCardContext) : ViewGroup(ctx.context), TypedField {
    override var typedName = ""
    private val look = HaInputLook(ctx)
    private val twelve = HaFormat.useAmPm()
    private val inputs = listOf(input("hh", EditorInfo.IME_ACTION_NEXT), input("mm", EditorInfo.IME_ACTION_DONE))
    private val labels = listOf("hh", "mm").map { l -> look.label(l).also { lineBox(ctx, it, ctx.pageSize(PageSize.XS), 1.2f, gecko = true); VitroAccess.notAControl(it) } }
    private val separator = cssText(ctx, ctx.pageSize(PageSize.M), look.separator).apply { text = ":"; VitroAccess.notAControl(this) }
    private val half = if (twelve) Half() else null
    private val popup = HaDropdownPopup()
    private val clip = Path()
    private var value: String? = null
    private var disabled = false
    private var binding = false

    /** The user typed in a part since the field last showed [value]: only then does leaving it send a time. */
    private var edited = false
    private val leave = FieldLeave(this, left = { changed() }, dropped = ::show)
    var onChange: ((String) -> Unit)? = null
    /** Live edits as the user types in hour/minute, never fired on programmatic [bind] or [show]. */
    var onInput: (() -> Unit)? = null

    init {
        setWillNotDraw(false)
        HaFieldFocus.parks(this)
        inputs.forEachIndexed { i, input ->
            addView(input)
            input.setOnFocusChangeListener { _, focused ->
                if (!focused) leave.lostFocus()
                labels[i].setTextColor(if (focused) look.active else ctx.secondaryInk)
                invalidate()
            }
        }
        labels.forEach { addView(it) }
        addView(separator)
        half?.let { addView(it) }
        ctx.onColors(this) {
            look.updateColors()
            separator.setTextColor(look.separator)
            inputs.forEach { it.setTextColor(ctx.inputInk()) }
            labels.forEachIndexed { i, label -> label.setTextColor(if (inputs[i].isFocused) look.active else ctx.secondaryInk) }
            invalidate()
        }
    }

    private fun input(name: String, action: Int) = look.value(TypingField(ctx.context)).apply {
        gravity = Gravity.CENTER
        inputType = InputType.TYPE_CLASS_NUMBER
        imeOptions = action or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        // `_onFocus` selects the number, so the first digit typed replaces it.
        setSelectAllOnFocus(true)
        filters = arrayOf(InputFilter.LengthFilter(2))
        tag = name
        setOnEditorActionListener { v, act, _ ->
            changed()
            if (act == EditorInfo.IME_ACTION_DONE) HaFieldFocus.blur(v as EditText, this@HaTimeField)
            act == EditorInfo.IME_ACTION_DONE
        }
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { if (!binding) edited = true }
            override fun afterTextChanged(s: Editable?) {
                if (!binding) runGuarded("input") { onInput?.invoke() }
            }
        })
    }

    /** Shows [value] ("HH:mm:ss", or null for none), named [name] for TalkBack. */
    fun bind(value: String?, name: String, disabled: Boolean) {
        val valueChanged = value != this.value
        this.value = value
        this.disabled = disabled
        isEnabled = !disabled
        // One being typed in (or with an uncommitted edit when the bound value didn't change) keeps what's typed.
        if (inputs.none { it.isFocused } && !leave.waiting && (valueChanged || !hasPendingEdit)) show()
        inputs.forEach {
            it.isEnabled = !disabled
            it.alpha = if (disabled) HaInputLook.DISABLED else 1f
            it.contentDescription = "$name, ${it.tag}"
        }
        labels.forEach { it.alpha = if (disabled) HaInputLook.DISABLED else 1f }
        half?.bind(name)
        invalidate()
    }

    private fun show() {
        val p = HaTimeInput.parts(value, twelve)
        binding = true
        try {
            // Only what differs: the minute, tapped as the hour is left, keeps its number selected.
            for ((input, text) in inputs.zip(listOf(p.hour, p.minute))) if (input.text.toString() != text) input.setText(text)
        } finally {
            binding = false
        }
        edited = false
        half?.show(p.half)
    }

    /** The hour, the minute and, on a 12-hour clock, the half of the day they're in. */
    override fun typed(): Typed? = Typed.of(inputs, unsent = edited)?.let { it.with(it.texts?.plus(half?.shown.orEmpty())) }

    override fun handOver() = leave.handOver()

    override fun putBack(typed: Typed) {
        if (disabled) return
        val shown = typed.texts?.let { HaTimeInput.onClock(HaTimeInput.Parts(it[0], it[1], it[2]), twelve) }
        binding = true
        try {
            typed.with(shown?.let { listOf(it.hour, it.minute) }).putIn(inputs) { v, text -> v.setText(text); edited = true }
        } finally {
            binding = false
        }
        shown?.let { half?.show(it.half) }
    }

    /** True when either field's text differs from the bound [value] (a live edit not yet committed). */
    internal val hasPendingEdit: Boolean
        get() {
            val before = HaTimeInput.parts(value, twelve)
            return inputs[0].text.toString() != before.hour || inputs[1].text.toString() != before.minute
        }

    /** Commits a pending hour or minute edit before a dirty check or explicit form submit (such as dialog Save). */
    internal fun commitPending() {
        if (hasPendingEdit) changed()
    }

    /** One of the parts changed: the time goes out once, guarded as a click is; one that's no time of a day goes back. */
    private fun changed(picked: String? = null) {
        if (!binding) runGuarded("change") { if (disabled) show() else commit(picked) }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        leave.detached()
    }

    private fun commit(picked: String?) {
        if (picked == null && !edited) return show()
        val before = HaTimeInput.parts(value, twelve)
        // With nothing typed the fields can still show an older time: a picked half goes with the one HA has now.
        val (hour, minute) = if (edited) inputs.map { it.text.toString() } else listOf(before.hour, before.minute)
        val now = HaTimeInput.Parts(hour, minute, picked ?: half?.shown ?: "AM")
        if (now.hour == before.hour && now.minute == before.minute && now.half == before.half) return
        val next = HaTimeInput.value(now, twelve, value)
        if (next == null || next == value) {
            show()
            return
        }
        value = next
        show()
        onChange?.invoke(next)
    }

    /** `ha-select` of AM and PM, the last 3 px of its end behind the field's (`overflow: hidden`). */
    private inner class Half : ViewGroup(ctx.context) {
        val text = cssText(ctx, ctx.pageSize(PageSize.M), ctx.selectInk())
        private val arrow = MdiIconView(ctx.context).apply { setIcon("mdi:menu-down", ctx.secondaryInk) }
        var shown = "AM"
            private set

        init {
            addView(text)
            addView(arrow)
            ctx.onColors(this) {
                text.setTextColor(ctx.selectInk())
                arrow.tintColor = ctx.secondaryInk
            }
            applyHaRipple(this, 4f * ctx.dp, ctx.theme.dark)
            setGuardedClickListener { if (!disabled) popup.options(this, ctx.theme, listOf("AM" to "AM", "PM" to "PM"), shown) { changed(picked = it) } }
        }

        /** The text's own width: `measureText` rounds it up to a whole px. */
        val textWidth: Float get() = Layout.getDesiredWidth(shown, text.paint)

        fun show(half: String) {
            shown = half
            text.text = half
            requestLayout()
        }

        fun bind(name: String) {
            isEnabled = !disabled
            // ha-combo-box-item's own half opacity inside the field's.
            text.alpha = if (disabled) HaInputLook.DISABLED * HaInputLook.DISABLED else 1f
            arrow.alpha = if (disabled) HaInputLook.DISABLED else 1f
            VitroAccess.role(this, A11yRole.BUTTON, "$name, $shown")
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            text.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            arrow.measure(MeasureSpec.makeMeasureSpec(ctx.px(20f), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(ctx.px(20f), MeasureSpec.EXACTLY))
            setMeasuredDimension(ceil(HALF_SIDES * ctx.dp + textWidth).toInt(), ctx.px(HaInputLook.HEIGHT))
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val top = (height - text.measuredHeight) / 2
            text.layout(ctx.px(16f), top, ctx.px(16f) + text.measuredWidth, top + text.measuredHeight)
            val at = width - ctx.px(8f + 26f)
            val mid = (height - arrow.measuredHeight) / 2
            arrow.layout(at, mid, at + arrow.measuredWidth, mid + arrow.measuredHeight)
        }
    }

    /** Its width whatever the row gives it, px: `ha-base-time-input` doesn't shrink. */
    val naturalWidth: Int
        get() {
            val h = half ?: return ctx.px(HALF_START + 4f + 3f)
            // The nearest px: one too many can take the room of the name's first letter and its "…".
            return ((HALF_START + HALF_SIDES - 1f) * ctx.dp + h.textWidth).roundToInt()
        }

    /** [naturalWidth] before rounding. */
    val exactWidth: Float get() = half?.let { (HALF_START + HALF_SIDES - 1f) * ctx.dp + it.textWidth } ?: ((HALF_START + 4f + 3f) * ctx.dp)

    /** How far right of the view, a fraction of a px, the texts are drawn: where GeckoView has them. */
    var textShift = 0f
        set(v) { field = v; shiftTexts() }

    private fun shiftTexts() {
        for (v in inputs + labels + listOfNotNull(half?.text)) v.translationX = textShift
        // The ":" is centered by its own width, not its view's whole px.
        separator.translationX = 62f * ctx.dp - Layout.getDesiredWidth(separator.text, separator.paint) / 2f + textShift - separator.left
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        fun exactly(size: Int) = MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY)
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        inputs.forEachIndexed { i, v ->
            // `padding: 12px 0 0`: the number under its label, across the field's own sides.
            v.setPadding(ctx.px(if (i == 0) 16f else 4f), ctx.px(12f), ctx.px(if (i == 1 && half == null) 16f else 4f), 0)
            v.measure(exactly(ctx.px(FIELD)), exactly(ctx.px(HaInputLook.HEIGHT)))
        }
        (labels + separator + listOfNotNull(half)).forEach { it.measure(free, free) }
        setMeasuredDimension(naturalWidth, ctx.px(HaInputLook.HEIGHT))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        inputs.forEachIndexed { i, v -> val x = ctx.px(PITCH * i); v.layout(x, 0, x + v.measuredWidth, v.measuredHeight) }
        labels.forEachIndexed { i, v -> val x = ctx.px(PITCH * i + 16f); v.layout(x, ctx.px(12f), x + v.measuredWidth, ctx.px(12f) + v.measuredHeight) }
        val x = (62f * ctx.dp - separator.measuredWidth / 2f).roundToInt()
        val y = (ctx.px(HaInputLook.HEIGHT) - separator.measuredHeight) / 2
        separator.layout(x, y, x + separator.measuredWidth, y + separator.measuredHeight)
        shiftTexts()
        half?.let { val s = ctx.px(HALF_START); it.layout(s, 0, s + it.measuredWidth, it.measuredHeight) }
        clip.reset()
        val c = 4f * ctx.dp
        // The box may end a px further down, by where its row is.
        clip.addRoundRect(0f, 0f, width.toFloat(), height + 1f, floatArrayOf(c, c, c, c, 0f, 0f, 0f, 0f), Path.Direction.CW)
    }

    /** As [HaInputField.startAt]. */
    fun startAt(au: Int) { if (look.place(au)) invalidate() }

    override fun draw(canvas: Canvas) {
        canvas.save()
        canvas.clipPath(clip)
        super.draw(canvas)
        canvas.restore()
    }

    override fun onDraw(canvas: Canvas) {
        // The ":" box runs 4 px under the fields beside it, and stays whole when they're faded.
        look.drawBetween(canvas, ctx.px(56f), ctx.px(68f))
        look.disabled = disabled
        inputs.forEachIndexed { i, v ->
            val x = ctx.px(PITCH * i)
            look.drawBase(canvas, x, x + ctx.px(FIELD))
            look.drawLine(canvas, x, x + ctx.px(FIELD), v.isFocused)
        }
        half?.let { look.drawBase(canvas, it.left, it.right); look.drawLine(canvas, it.left, it.right) }
        look.disabled = false
    }

    /** The hour's input and the minute's, and what they and the select show (tests). */
    internal val editors: List<EditText> get() = inputs
    internal val texts: List<String> get() = inputs.map { it.text.toString() } + listOfNotNull(half?.shown)

    /** Types [text] in the hour (0) or the minute (1) and leaves it, or picks [text] of AM and PM (2) (tests). */
    internal fun type(index: Int, text: String) {
        if (index == 2) changed(picked = text) else { inputs[index].setText(text); changed() }
    }

    private companion object {
        const val FIELD = 60f
        const val PITCH = 64f

        /** Where the AM and PM select starts, 4 px over the minute's end. */
        const val HALF_START = 120f

        /** Around the select's text: 16 px, then 8 px, the arrow's 32 and 8 px. */
        const val HALF_SIDES = 64f
    }
}
