/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.TextView
import dev.glassworks.engine.TypingField
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.guardedRunnable
import dev.glassworks.engine.vitro.ui.mirrorChildren
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.runGuarded
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.engine.vitro.ui.Typed
import dev.glassworks.engine.vitro.ui.TypedField
import dev.glassworks.ui.Inter
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

internal fun VitroCardContext.formFill(disabled: Boolean) = if (disabled) {
    colorOverride("ha-color-form-background-disabled") ?: theme.color("ha-color-form-background-disabled")
} else colorOverride("ha-color-form-background") ?: theme.color("ha-color-form-background")

internal fun VitroCardContext.formLine() =
    colorOverride("ha-color-border-neutral-loud") ?: theme.color("ha-color-border-neutral-loud")

internal fun VitroCardContext.formSecondary() =
    colorOverride("ha-color-text-secondary") ?: theme.color("ha-color-text-secondary")

// wa.globals.ts computes the input value from primary text at the root. A picker reads its headline at the field.
internal fun VitroCardContext.inputInk() = componentInk("wa-form-control-value-color") ?: theme.primaryTextColor

internal fun VitroCardContext.selectInk(): Int {
    if (HaRelease.has(HaChange.COMBO_BOX_HEADLINE_COLOR, haConfig())) {
        componentInk("ha-combo-box-item-headline-color")?.let { return it }
    }
    return primaryInk
}

/** How an `ha-input` (`appearance="material"`, frontend 20261125.5) looks, for the fields that draw one. */
internal class HaInputLook(private val ctx: VitroCardContext) {
    private val fill = GradientDrawable().apply {
        val r = 4f * ctx.dp
        cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
    }
    private val line = Paint().apply { style = Paint.Style.FILL }
    private var quiet = 0
    private var background = 0
    private var disabledBackground = 0
    private var danger = 0
    var active = 0
        private set

    init { updateColors() }

    fun updateColors() {
        quiet = ctx.formLine()
        background = ctx.formFill(false)
        disabledBackground = ctx.formFill(true)
        danger = ctx.colorOverride("ha-color-border-danger-normal") ?: ctx.theme.color("ha-color-border-danger-normal")
        active = ctx.colorOverride("primary-color") ?: ctx.theme.primaryColor
    }

    /** `wa-input:disabled`: the base, with its line, at half opacity. */
    var disabled = false
    private fun faded(color: Int) = if (disabled) inkOpacity(color, DISABLED) else color

    /** `--ha-color-text-secondary`: a time's ":". */
    val separator get() = ctx.formSecondary()

    /** A card's own `--ha-color-form-background` ([HaInputField.colors]). */
    var form: Int? = null

    /** The base: `--ha-color-form-background` with 4 px top corners, 56 px tall (or [heightPx] for a textarea). */
    fun drawBase(canvas: Canvas, left: Int, right: Int, heightPx: Int = bottomPx) {
        fill.setColor(faded(if (disabled) disabledBackground else form ?: background))
        fill.setBounds(left, 0, right, heightPx)
        fill.draw(canvas)
    }

    /** `::part(base)::after`: the 1 px line along the bottom, 2 px in the primary color with focus, red when invalid. */
    fun drawLine(canvas: Canvas, left: Int, right: Int, focused: Boolean = false, invalid: Boolean = false, heightPx: Int = bottomPx) {
        line.color = when {
            disabled -> faded(quiet)
            invalid -> danger
            focused -> active
            else -> quiet
        }
        val bottom = heightPx.toFloat()
        val css = if (focused) 2f else 1f
        val top = inRow(HEIGHT - css)?.let { minOf(it, heightPx - 1).toFloat() } ?: (bottom - max(1f, css * ctx.dp))
        canvas.drawRect(left.toFloat(), top, right.toFloat(), bottom, line)
    }

    /** Where the box starts in its row, app units from the field's top. Null: not in a row that has an exact place, or a textarea. */
    private var fromAu: Int? = null

    /**
     * Places the box in its row. GeckoView draws the line between its own edges: 2 or 3 px of the 2.6 that 1 CSS px is at 2.625x, by where
     * the row is. True when that's new.
     */
    fun place(au: Int): Boolean = (fromAu != au).also { fromAu = au }

    private fun inRow(css: Float): Int? = fromAu?.let { GeckoSnap.snap(it + GeckoSnap.au(css * ctx.dp, ctx.dp), ctx.dp) }
    private val bottomPx: Int get() = inRow(HEIGHT) ?: ctx.px(HEIGHT)

    /** `ha-base-time-input`'s ":" box between two fields: the base's color, with a border of its own. */
    fun drawBetween(canvas: Canvas, left: Int, right: Int) {
        val bottom = bottomPx.toFloat()
        line.color = background
        canvas.drawRect(left.toFloat(), 0f, right.toFloat(), bottom, line)
        line.color = quiet
        canvas.drawRect(left.toFloat(), bottom - max(1f, kotlin.math.floor(ctx.dp)), right.toFloat(), bottom, line)
    }

    /** The label, 10 px over a value and 14 px in an empty field, in `--secondary-text-color`. */
    fun label(text: String): TextView = cssText(ctx, ctx.pageSize(PageSize.XS), ctx.secondaryInk).apply { this.text = text }

    /** Wrap between the two 16 px insets, keeping the longest word whole even in a narrower field. */
    fun measureLabel(label: TextView, width: Int) {
        val word = label.text.split(' ').maxOf { ceil(label.paint.measureText(it)).toInt() }
        val room = max(word, width - 2 * ctx.px(16f))
        label.measure(
            View.MeasureSpec.makeMeasureSpec(room, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
    }

    /** The `<input>`'s own: 14 px in the primary text color, no box. */
    fun <T : TextView> value(view: T): T = view.apply {
        background = null
        setPadding(0, 0, 0, 0)
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, ctx.pageCssPx(PageSize.M))
        pageFont(ctx, Inter.REGULAR)
        includeFontPadding = false
        setTextColor(ctx.inputInk())
        setSingleLine(true)
    }

    companion object {
        const val HEIGHT = 56f

        const val DISABLED = 0.5f

        /** An `<input>`'s own width where nothing sets one, px: HTML's 20 columns, as GeckoView makes them. */
        fun naturalPx(ctx: VitroCardContext, value: TextView): Int {
            // Gecko's average character width is whole device px.
            val column = EntityRowControls.geckoColumnPx(value.paint, VitroFonts.faceFor(VitroFonts.familyOf(ctx.context))).roundToInt()
            return EntityRowControls.geckoInputWidthPx(20, column.toFloat(), ctx.dp).roundToInt()
        }

        /**
         * Moves focus off [input] to [parking], so a tap back in is a new focus: a bare `clearFocus()` hands focus back
         * to the first focusable view in touch mode below Android 9. [parking] is focusable only while it holds it.
         */
        fun blur(input: EditText, parking: View) {
            if (!input.isFocused) return
            parking.isFocusable = true
            parking.isFocusableInTouchMode = true
            if (!parking.requestFocus()) input.clearFocus()
            (input.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.hideSoftInputFromWindow(input.windowToken, 0)
        }

        fun parksFocus(view: View) = view.setOnFocusChangeListener { v, has ->
            if (!has) {
                v.isFocusableInTouchMode = false
                v.isFocusable = false
            }
        }
    }
}

/**
 * Tells a field its user has left (another field took the focus) from a field that lost its focus because it went:
 * Android takes the focus off a view it removes, hides or turns off before the view hears of it, and a browser fires no
 * `change` for an input that leaves the page. So a lost focus waits for the event it came with to end, and is the
 * user's when [field] is still on screen and enabled then: [left]. Otherwise what was typed goes: [dropped].
 */
internal class FieldLeave(private val field: View, private val left: () -> Unit, private val dropped: () -> Unit) {
    private var pending = false
    private var handedOver = false

    /** The focus went and what was typed hasn't been sent or dropped yet: a row drawn again meanwhile leaves it as it is. */
    val waiting: Boolean get() = pending
    private val settle = field.guardedRunnable("change") {
        if (!pending) return@guardedRunnable
        pending = false
        if (field.isAttachedToWindow && field.isShown && field.isEnabled) left() else dropped()
    }

    /** The text goes to the field that takes this one's place: the focus it loses for that isn't its user leaving it. */
    fun handOver() { handedOver = true }

    fun lostFocus() {
        if (handedOver) {
            handedOver = false
            return
        }
        pending = true
        field.removeCallbacks(settle)
        field.post(settle)
    }

    /** From the field's `onDetachedFromWindow`. */
    fun detached() {
        pending = false
        field.removeCallbacks(settle)
        field.runGuarded("change") { dropped() }
    }
}

/** A one-line `<input>` takes the line breaks out of what's pasted; Android's would keep them behind a space. */
private val ONE_LINE = InputFilter { source, start, end, _, _, _ ->
    val part = source.subSequence(start, end)
    if (part.any { it == '\n' || it == '\r' }) part.filterNot { it == '\n' || it == '\r' } else null
}

/** An input of one line, as an `<input>`: no line break gets into it. Before its other filters, so a limit counts what's left. */
internal fun EditText.takesOneLine() {
    filters = arrayOf(ONE_LINE) + filters
}

/** The value of a read-only `<input>`: like an `EditText`'s, no text of its own to the device parity run (`VitroDump`). */
internal class InputValueText(context: Context) : TextView(context)

/**
 * One `ha-input` in a row, 56 px tall with 8 px under it: a value under its [setLabel] label, or in the field's middle
 * without one. To type in ([onChange]: HA's `change`, on Done or as the field is left), or, with an [icon] at its end,
 * read only: a tap anywhere is [onTap] (`ha-date-input`). [fieldWidth]: the field's own width in a row, px, from the width
 * the row offers it.
 */
@SuppressLint("ViewConstructor")
internal class HaInputField(
    private val ctx: VitroCardContext,
    private val icon: String? = null,
    /** Whether what holds the field draws the label itself, over the field's neighbours ([drawLabel]). */
    private val labelOnTop: Boolean = false,
    private val multiline: Boolean = false,
    /** Whether HA's entity-text rule (`input_text`) reverts `"unknown"` / `"unavailable"` on commit. */
    private val rejectUnknown: Boolean = true,
    /**
     * A text of its own, no entity's value: it stays as typed through Done and leaving the field, until what holds the
     * field reads it ([typedText]) or the field goes, and nothing older ever comes back.
     */
    private val draft: Boolean = false,
    private val fieldWidth: (Int) -> Int = { it },
) : ViewGroup(ctx.context), TypedField, SnapsInRow {
    override var typedName = ""
    private val look = HaInputLook(ctx)
    private val label = look.label("")
    private val typed: EditText? = if (icon == null) TypingField(ctx.context) else null
    private val shown: TextView = look.value(typed ?: InputValueText(ctx.context))
    private val glyph: MdiIconView? = icon?.let { MdiIconView(ctx.context).apply { setIcon(it, ctx.secondaryInk) } }
    private var ownValueColor: Int? = null
    private var labelText = ""
    private var disabled = false
    private var rules = Rules()
    private var invalid = false

    /** The value last confirmed by [bind]. */
    private var bound = ""

    /** The value last sent by [commit] while waiting for [bind] or [settled]. */
    private var pending: String? = null
    private var settle: Runnable? = null

    /** The user typed since the field last showed [bound]: only then does leaving it send a value. */
    private var edited = false
    private var settingText = false
    var onChange: ((String) -> Unit)? = null
    /** Live edits as the user types (`@input`), never fired on programmatic [bind] or [FieldLeave] drop. */
    var onInput: ((String) -> Unit)? = null
    var onTap: (() -> Unit)? = null

    private val leave = FieldLeave(this, left = { commit(); refresh() }, dropped = ::drop)

    /** What a text entity allows: [pattern] and [required] are checked as the field is left (`autoValidate`), and [max] while typing. */
    class Rules(val min: Int = 0, val max: Int? = null, pattern: String? = null, val password: Boolean = false, val required: Boolean = false) {
        private val source = pattern?.ifEmpty { null }
        private val regex = source?.let { runCatching { Regex(it) }.getOrNull() }
        fun allows(text: String): Boolean = (!required || text.isNotEmpty()) && (source == null || text.isEmpty() || (text.length >= min && regex?.matches(text) != false))
        override fun equals(other: Any?) = other is Rules && other.min == min && other.max == max && other.source == source && other.password == password && other.required == required
        override fun hashCode() = listOf(min, max, source, password, required).hashCode()
    }

    init {
        setWillNotDraw(false)
        clipChildren = false
        addView(shown)
        addView(label)
        ctx.onColors(this) {
            look.updateColors()
            shown.setTextColor(ownValueColor ?: ctx.inputInk())
            typed?.setHintTextColor(hintColor())
            glyph?.tintColor = ctx.secondaryInk
            label.setTextColor(labelColor())
            invalidate()
        }
        glyph?.let { addView(it) }
        VitroAccess.notAControl(label)
        val start = if (pageRtl(this)) Gravity.RIGHT else Gravity.LEFT
        shown.gravity = start or if (multiline) Gravity.TOP else Gravity.CENTER_VERTICAL
        label.gravity = start or Gravity.TOP // each line of one that wraps
        if (multiline) {
            shown.isSingleLine = false
            shown.minLines = 2
            shown.maxLines = 6
        }
        if (typed == null) {
            shown.ellipsize = null
            setGuardedClickListener { if (!disabled) onTap?.invoke() }
        } else {
            isClickable = true // the 8 px under it aren't the row's to tap (`hui-generic-entity-row`'s slot stops clicks)
            VitroAccess.notAControl(this)
            HaInputLook.parksFocus(this)
            typed.setHintTextColor(hintColor())
            typed.imeOptions = (if (multiline) EditorInfo.IME_ACTION_NONE else EditorInfo.IME_ACTION_DONE) or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            typed.setOnFocusChangeListener { _, focused ->
                if (!focused) leave.lostFocus()
                runGuarded("change") { refresh() }
            }
            if (!multiline) {
                typed.setOnEditorActionListener { _, _, _ ->
                    runGuarded("change") { commit(); HaInputLook.blur(typed, this) }
                    true
                }
            }
            typed.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    if (!settingText) edited = true
                }
                override fun afterTextChanged(s: Editable?) {
                    if (settingText) return
                    runGuarded("input") {
                        onInput?.invoke(s?.toString().orEmpty())
                        refresh()
                    }
                }
            })
        }
        applyRules()
    }

    private fun applyRules() {
        val t = typed ?: return
        val flags = when {
            rules.password -> InputType.TYPE_TEXT_VARIATION_PASSWORD
            multiline -> InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            else -> InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        if (multiline) t.isSingleLine = false // before the type: after it, it would take a password's dots
        t.inputType = InputType.TYPE_CLASS_TEXT or flags
        if (multiline) {
            t.minLines = 2
            t.maxLines = 6
        }
        t.pageFont(ctx, Inter.REGULAR) // a password's input type sets a face of its own
        t.filters = listOfNotNull(rules.max?.let { InputFilter.LengthFilter(it) }).toTypedArray()
        if (!multiline) t.takesOneLine()
    }

    /** How far right of its view, a fraction of a px, the text is drawn: where GeckoView has it. */
    var textShift = 0f
        set(v) { field = v; label.translationX = v; shown.translationX = v }

    /** Shows [value] under [label], named [name] for TalkBack; [hint] stands in for an empty value. */
    fun bind(value: String, label: String, name: String, disabled: Boolean, hint: String = "", rules: Rules = Rules()) {
        if (rules != this.rules) {
            this.rules = rules
            applyRules()
        }
        labelText = label
        this.disabled = disabled
        typed?.hint = hint
        // What's being typed or waiting for HA stays across metadata-only rebinds; a new confirmed value (or becoming
        // unavailable) clears any pending write and shows once the field is left unchanged.
        if (value != bound || value == pending || disabled) clearPending()
        bound = value
        if (typed?.isFocused != true && !leave.waiting && pending == null) showBound()
        isEnabled = !disabled
        shown.isEnabled = !disabled
        if (typed != null) typed.contentDescription = name
        else {
            shown.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            VitroAccess.role(this, A11yRole.BUTTON, listOf(name, value).filter { it.isNotEmpty() }.joinToString(", "))
        }
        refresh()
    }

    private fun showBound() {
        settingText = true
        try { shown.text = bound } finally { settingText = false }
        edited = false
    }

    override fun typed(): Typed? = typed?.let { Typed.of(listOf(it), unsent = edited || draft && it.length() > 0, secret = rules.password) }

    override fun handOver() = leave.handOver()

    override fun putBack(typed: Typed) {
        val input = this.typed?.takeIf { !disabled } ?: return
        settingText = true
        try { typed.putIn(listOf(input)) { v, text -> v.setText(text); edited = true } } finally { settingText = false }
        refresh()
    }

    /** What's in the field now, sent or not. */
    val typedText: String get() = shown.text.toString()

    private fun cancelSettle() {
        settle?.let { ctx.main.removeCallbacks(it) }
        settle = null
    }

    private fun clearPending() {
        cancelSettle()
        pending = null
    }

    /** Called on the main thread when HA answers the [onChange] write for [sent]. */
    fun settled(sent: String, ok: Boolean) {
        if (pending != sent) return
        cancelSettle()
        fun revert() {
            pending = null
            if (!edited && typed?.isFocused != true) {
                showBound()
                invalid = !rules.allows(bound)
                refresh()
            }
        }
        if (!ok) {
            revert()
            return
        }
        val timer = Runnable {
            settle = null
            if (pending == sent) revert()
        }
        settle = timer
        ctx.main.postDelayed(timer, VitroCardContext.OPTIMISTIC_SETTLE_MS)
    }

    /** Empties the field and leaves it, its keyboard closed: what was in it isn't sent ([onChange]). */
    fun clear() {
        clearPending()
        bound = ""
        showBound()
        typed?.takeIf { it.isFocused }?.let { HaInputLook.blur(it, this) }
        refresh()
    }

    /** The field's own `--ha-color-form-background` and value color where its card sets them; null: the theme's. */
    fun colors(form: Int?, value: Int?) {
        look.form = form
        ownValueColor = value
        shown.setTextColor(value ?: ctx.inputInk())
        invalidate()
    }

    /** Checks [Rules] against the current text and updates the error underline; true when valid. */
    fun validate(): Boolean {
        invalid = !rules.allows(shown.text.toString())
        refresh()
        return !invalid
    }

    /** `_valueChanged`: what was typed goes out once; "unavailable" and "unknown" are no values, and go back. */
    private fun commit() {
        if (typed == null || draft) return
        if (disabled) return drop()
        if (!edited) {
            // Left as it was, or already sent (Done, then the focus goes): the entity's value, checked all the same
            // (`autoValidate` on every blur).
            if (typed.text.toString() != (pending ?: bound)) showBound()
            invalid = !rules.allows(typed.text.toString())
            return refresh()
        }
        val text = typed.text.toString()
        edited = false
        invalid = !rules.allows(text)
        if (text == (pending ?: bound)) return
        if (rejectUnknown && (text == "unavailable" || text == "unknown")) {
            clearPending()
            return showBound()
        }
        cancelSettle()
        pending = text
        onChange?.invoke(text)
    }

    /** What was typed goes with a field that goes: it shows the entity's value again if it comes back. */
    private fun drop() {
        invalid = false
        clearPending()
        if (typed == null) return
        val same = shown.text.toString() == bound
        if (same) edited = false else showBound()
        if (!same) refresh()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        cancelSettle()
        leave.detached()
    }

    private fun hintColor() = ctx.colorOverride("ha-color-neutral-60") ?: ctx.theme.color("ha-color-neutral-60")

    private fun labelColor() = when {
        invalid -> ctx.colorOverride("ha-color-fill-danger-loud-resting") ?: ctx.theme.color("ha-color-fill-danger-loud-resting")
        typed?.isFocused == true -> look.active
        else -> ctx.secondaryInk
    }

    private fun refresh() {
        val labeled = labelText.isNotEmpty()
        val focused = typed?.isFocused == true
        if (invalid && rules.allows(shown.text.toString())) invalid = false
        val raised = focused || shown.text.isNotEmpty() || (labeled && !typed?.hint.isNullOrEmpty())
        label.visibility = if (labeled) VISIBLE else GONE
        label.setTextColor(labelColor())
        val size = ctx.pageSize(if (raised) PageSize.XS else PageSize.M)
        label.tag = raised
        label.pageTextSize(ctx, size)
        label.text = labelText
        lineBox(ctx, label, size, 1.2f, gecko = true)
        val fade = if (disabled) HaInputLook.DISABLED else 1f
        label.alpha = fade
        shown.alpha = fade
        glyph?.alpha = fade
        // The `<input>` fills the field, so a tap anywhere on it types: its text under the label, clear of the sides.
        val near = ctx.px(16f)
        val far = near + if (glyph != null) ctx.px(24f) else 0
        val rtl = pageRtl(this)
        val topPad = when {
            multiline && labeled -> ctx.px(26f)
            multiline -> ctx.px(12f)
            labeled -> ctx.px(12f)
            else -> 0
        }
        val bottomPad = if (multiline) ctx.px(10f) else 0
        shown.setPadding(if (rtl) far else near, topPad, if (rtl) near else far, bottomPad)
        requestLayout()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = fieldWidth(MeasureSpec.getSize(widthMeasureSpec))
        fun exactly(size: Int) = MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY)
        glyph?.measure(exactly(ctx.px(24f)), exactly(ctx.px(24f)))
        val minBox = ctx.px(HaInputLook.HEIGHT)
        if (multiline) {
            shown.measure(exactly(w), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            val boxH = max(minBox, shown.measuredHeight)
            if (shown.measuredHeight != boxH) shown.measure(exactly(w), exactly(boxH))
        } else {
            shown.measure(exactly(w), exactly(minBox))
        }
        look.measureLabel(label, w)
        setMeasuredDimension(w, shown.measuredHeight + ctx.px(8f))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        shown.layout(0, 0, w, shown.measuredHeight)
        val x = ctx.px(16f)
        val top = ctx.px(if (label.tag == true) 12f else 20f)
        label.layout(x, top, x + label.measuredWidth, top + label.measuredHeight)
        // Past the text, which has nothing left in a very narrow field: the icon runs on out of its end then.
        glyph?.let { val at = max(x, w - x - it.measuredWidth); it.layout(at, x, at + it.measuredWidth, x + it.measuredHeight) }
        mirrorChildren(this)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        look.disabled = disabled
        val focused = typed?.isFocused == true
        if (multiline) {
            val boxH = shown.measuredHeight.coerceAtLeast(ctx.px(HaInputLook.HEIGHT))
            look.drawBase(canvas, 0, width, boxH)
            look.drawLine(canvas, 0, width, focused, invalid, boxH)
        } else {
            look.drawBase(canvas, 0, width)
            look.drawLine(canvas, 0, width, focused, invalid)
        }
    }

    override fun snapIn(row: View, topAu: Int, boxAu: Int) =
        startAt(topAu + (boxAu - GeckoSnap.au((HaInputLook.HEIGHT + 8f) * ctx.dp, ctx.dp)) / 2 - top * GeckoSnap.perPx(ctx.dp))

    /** Its box starts [au] app units from its top, in the row it's in. */
    fun startAt(au: Int) { if (!multiline && look.place(au)) invalidate() }

    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean =
        !(labelOnTop && child === label) && super.drawChild(canvas, child, drawingTime)

    /** The label, on the canvas of the view that holds the field ([labelOnTop]). */
    fun drawLabel(canvas: Canvas) {
        if (label.visibility != VISIBLE) return
        canvas.save()
        canvas.translate(left.toFloat(), top.toFloat())
        super.drawChild(canvas, label, drawingTime)
        canvas.restore()
    }

    /** The field's width where nothing sets one, px: its input's, the sides' and the icon's. */
    val naturalWidth: Int get() = HaInputLook.naturalPx(ctx, shown) + shown.paddingLeft + shown.paddingRight

    /** The input typed in, and what the field shows (tests). */
    internal val editor: EditText get() = typed!!
    internal val text: String get() = shown.text.toString()

    /** Types [text] and leaves the field (tests). */
    internal fun type(text: String) {
        typed!!.setText(text)
        commit()
        refresh()
    }

    internal val showsInvalid: Boolean get() = invalid
}
