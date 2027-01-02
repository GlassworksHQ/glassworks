/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.drawsBehindKeyboard
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.MirrorFrameLayout
import dev.glassworks.engine.vitro.ui.alignPageStart
import dev.glassworks.engine.vitro.ui.pageTypingField
import dev.glassworks.engine.vitro.ui.typesIn
import dev.glassworks.engine.vitro.ui.followPageParagraph
import dev.glassworks.engine.vitro.ui.rtlByHand
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.OpenWindows
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.span
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.viewport
import dev.glassworks.platform.Platform
import dev.glassworks.ui.Inter
import java.lang.ref.WeakReference
import kotlin.math.max
import kotlin.math.min
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.displayWidthPx

/**
 * HA's `showEnterCodeDialog` (`dialog-enter-code`, frontend 20261125.1), as the alarm and lock controls open it
 * (`setProtectedAlarmControlPanelMode`, `callProtectedLockService`): an `ha-adaptive-dialog` titled with the action,
 * holding a masked `ha-input` labelled "Code".
 *
 * - **A `number` code** (any format but `text`): the field has HA's show/hide toggle, and under it HA's keypad of
 *   `ha-control-button`s, 56 px round (`--ha-border-radius-4xl`), 24 px apart in a 12 px padded grid, digits at
 *   `--ha-font-size-2xl`: 1–9, then a red Clear (`mdi:close`, disabled until something is typed), 0 and a green
 *   Submit (`mdi:check`). On a window at most 450 px tall the grid has six columns, Clear ending the first row. Where it
 *   doesn't fit, it gets smaller ([KeypadFit]). There is no footer: the keypad's Submit, Enter in the field, or the header's Close (cancel).
 * - **A `text` code**: the field alone, and the footer's Cancel and Submit (`ha-button`s: plain, then filled).
 *
 * `ha-adaptive-dialog` decides the frame as the More Info sheet does ([MoreInfoSheet]): a 320 px dialog
 * (`width="small"`) centred over the scrim on a window wider than 870 and taller than 500 CSS px, else a bottom sheet
 * the window's width, as tall as its content (at most 90 % of the window, and 48 px under its top). The field takes
 * focus only where HA's `autofocus` does (not on a window at most 450 px wide or 500 px tall), so a wall panel's
 * keyboard stays down and the keypad is what a finger uses.
 *
 * As HA's: [onCode] runs once on Submit with what was typed (an empty code too: HA sends it and lets the integration
 * refuse it), [onCancel] once on Close, the scrim, Back or Cancel. The code lives only in the dialog, which forgets
 * it when it closes.
 */
internal object HaCodeDialog {
    /**
     * The dialog on screen, or the last one, and its content (which holds the field). Weak: this object lives as long as
     * the process, and a closed dialog, its activity and its field aren't kept for it.
     */
    @Volatile private var shown: WeakReference<Dialog>? = null
    @Volatile private var shownView: WeakReference<EnterCodeView>? = null

    /** The last dialog shown while anything still holds it, for tests. */
    internal var lastShown: Dialog?
        get() = shown?.get()
        set(value) { shown = value?.let(::WeakReference) }

    /** The last dialog's content while anything still holds it, for tests. */
    internal var lastView: EnterCodeView?
        get() = shownView?.get()
        set(value) { shownView = value?.let(::WeakReference) }

    /**
     * Closes the dialog [context] (the page's activity) shows, as if never answered (neither callback runs), and
     * forgets what was typed: the page is going away (`close`). Main thread.
     */
    fun closeFor(context: Context) {
        val dialog = shown?.get() ?: return
        var c: Context? = dialog.context
        while (c != null && c !== context) c = (c as? ContextWrapper)?.baseContext
        if (c == null) return
        shownView?.get()?.forgetCode()
        runCatching { if (dialog.isShowing) dialog.dismiss() }
    }

    /**
     * Opens the dialog over everything (the More Info sheet included, as HA's sits above other dialogs). [title] heads
     * it; [submitText] names Submit (HA's `ui.common.submit` when null). [over]: where it was asked for
     * ([OpenWindows.spot]), when something was looked up first. By default a disconnect cancels entry.
     * [manageDismissal] lets the alarm sheet keep the prompt through a reconnect and cancel it with the choice.
     * [onAbandoned] releases a pending comparison when the page dismisses the window without either callback.
     */
    fun ask(
        ctx: VitroCardContext,
        codeFormat: String?,
        title: String,
        submitText: String? = title,
        onCancel: () -> Unit = {},
        over: Any? = OpenWindows.spot(ctx.context),
        manageDismissal: ((close: () -> Unit) -> Unit)? = null,
        onAbandoned: () -> Unit = {},
        onCode: (String) -> Unit,
    ) {
        if (over != OpenWindows.spot(ctx.context) || !OpenWindows.canOpen(ctx.context)) return onCancel()
        var settled = false
        lateinit var dialog: Dialog
        var view: EnterCodeView? = null
        var unwatch: () -> Unit = {}
        fun settle(code: String?) {
            if (settled) return
            settled = true
            unwatch()
            // The code lives only until it is answered: the field forgets it, whoever still holds the view.
            view?.forgetCode()
            if (code != null) onCode(code) else onCancel()
            runCatching { if (dialog.isShowing) dialog.dismiss() }
        }
        val shown = runCatching {
            dialog = Dialog(ctx.context, android.R.style.Theme_Translucent_NoTitleBar)
            val content = EnterCodeView(ctx.forDialog(), numeric = codeFormat != "text", title = title, submitText = submitText,
                onSubmit = { settle(it) }, onCancel = { settle(null) })
            view = content
            dialog.setContentView(content)
            // What TalkBack says it's for, as it opens and with its title gone (`makeRoom`), on every Android version.
            dialog.setTitle(title)
            // However it goes (an answer, Back, a page that went away), the typed code goes with it.
            dialog.setOnDismissListener {
                content.forgetCode()
                unwatch()
                if (!settled) {
                    settled = true
                    onAbandoned()
                }
            }
            dialog.setOnCancelListener { settle(null) }
            dialog.window?.let { w ->
                if (w.drawsBehindKeyboard(ctx.context) && !content.numeric) content.avoidKeyboard()
                w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                w.setSoftInputMode(
                    WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                        if (content.autofocus && codeFormat == "text") WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
                        else WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN,
                )
            }
            dialog.showPanelDialog(ctx.context)
            shown = WeakReference(dialog)
            shownView = WeakReference(content)
            OpenWindows.add(OpenWindows.Window(ctx.context, dialog = dialog) { settle(null) })
            if (manageDismissal != null) manageDismissal { settle(null) }
            else unwatch = ctx.watchConnection { up -> if (!up) ctx.main.post { settle(null) } }
        }
        if (shown.isFailure) settle(null)
    }
}

/**
 * The content of [HaCodeDialog]: the scrim and HA's dialog (or sheet) on it. [numeric]: the keypad version; else the
 * text version with its footer.
 */
@SuppressLint("ViewConstructor")
internal class EnterCodeView(
    private val ctx: VitroCardContext,
    val numeric: Boolean,
    title: String,
    submitText: String?,
    private val onSubmit: (String) -> Unit,
    private val onCancel: () -> Unit,
) : FrameLayout(ctx.context) {
    private val theme = ctx.theme

    /** `ha-adaptive-dialog`'s dialog mode: not `(max-width: 870px), (max-height: 500px)`. */
    val wide = ctx.viewport.widthCss > SHEET_MAX_WIDTH && ctx.viewport.heightCss > SHEET_MAX_HEIGHT
    private val shadow = if (wide) DialogShadow(theme.dark, ctx.dp, DialogCorners.dialog(theme) * ctx.dp) else null

    /** `dialog-enter-code`'s `_narrow`: `(max-width: 450px), (max-height: 500px)`, where the field isn't focused. */
    val autofocus = !(ctx.viewport.widthCss <= 450f || ctx.viewport.heightCss <= 500f)

    /** The keypad's columns: six on a window at most 450 px tall, else three. */
    val columns = if (ctx.viewport.heightCss <= 450f) 6 else 3

    // Keep the title's extra height in CSS pixels until each edge is rounded.
    private val headerHeight = 20f + maxOf(48f, 1.2f * ctx.pageCssPx(PageSize.XL))
    private val fieldEnd = headerHeight + FIELD
    private val hintEnd = fieldEnd + 8f
    private val keypadTop = hintEnd + 12f

    /** The masked field, as typed or keyed. */
    val codeInput: EditText = pageTypingField(ctx.context)
    private val codeLabel = HaText.ui("ui.dialogs.enter_code.input_label").ifEmpty { "Code" }
    private val label = cssText(ctx.pageSize(PageSize.M), labelColor())
    private var raisedLabel: Boolean? = null
    private val eye = MdiIconView(ctx.context)
    private var showing = false

    /** The keypad's keys by value (`1`…`0`, `clear`, `submit`); empty for a text code. */
    val keys = LinkedHashMap<String, View>()

    /** The footer's buttons (a text code only). */
    var cancelButton: View? = null
        private set
    var submitButton: View? = null
        private set

    /** The header's Close. */
    val closeButton: View

    /** The dialog's header bar (`ha-dialog-header`), for device-parity chrome checks (#2212). */
    internal val headerChromeView: View

    /** The dialog's footer bar (text code only), for device-parity chrome checks (#2212). */
    internal var footerChromeView: View? = null
        private set

    /** The dialog (or sheet) itself, without the scrim. */
    val panel = CappedColumn(ctx)

    /** The dialog's body, and the keypad in it (a number code only). */
    private lateinit var body: LinearLayout
    private var grid: KeypadGrid? = null

    /** How much of the window's height the dialog may take, and what it leaves free, px, with no keyboard open. */
    private var keepsFree = 1f to 0

    /** The bottom-sheet drag handle bounds in [panel]'s coordinates, or null in centered dialog mode (#2212). */
    internal fun handleBounds(): Rect? = panel.handleBounds()

    init {
        background = MoreInfoScrim(theme.vars, wide)
        isClickable = true
        setOnClickListener { onCancel() }
        VitroAccess.notAControl(this)

        val dp = ctx.dp
        val radius = (if (wide) DialogCorners.dialog(theme) else DialogCorners.sheet(theme)) * dp
        panel.apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            VitroAccess.notAControl(this)
            background = GradientDrawable().apply {
                setColor(dialogSurface(theme, wide))
                cornerRadii = if (wide) FloatArray(8) { radius } else floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
            }
            clipToOutline = true
            if (!wide) handle = GradientDrawable().apply {
                cornerRadius = 8f * dp
                setColor(theme.dividerColor)
            }
        }

        // ha-dialog-header's 48 px minimum applies to the content, before 10 px of padding on each side.
        val header = DialogHeader(ctx)
        closeButton = FrameLayout(ctx.context).apply {
            addView(MdiIconView(ctx.context).apply { setIcon("mdi:close", theme.primaryTextColor) }, LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
            applyHaRipple(this, 999f * dp, theme.dark)
            VitroAccess.role(this, A11yRole.BUTTON, HaText.ui("ui.common.close").ifEmpty { "Close" })
            setOnClickListener { onCancel() }
        }
        header.addClose(closeButton)
        val titleView = cssText(ctx.pageSize(PageSize.XL), theme.primaryTextColor, Inter.MEDIUM).apply {
            followPageParagraph()
            text = title
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        lineBox(ctx, titleView, ctx.pageSize(PageSize.XL), 1.2f, gecko = true)
        header.addTitle(titleView, end = ctx.span(0f, 4f))
        headerChromeView = header
        panel.addView(header, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        // The dialog's body: `0 --ha-space-6 --ha-space-6`.
        body = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        padBody(if (numeric) KeypadFit.FULL else null)
        body.addView(codeField(), LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, ctx.span(headerHeight, fieldEnd)).apply {
            bottomMargin = ctx.span(fieldEnd, hintEnd) // ha-input's bottom padding sits outside the material base.
        })
        if (numeric) {
            body.addView(keypad(submitText).also { grid = it }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = ctx.span(hintEnd, keypadTop)
            })
        }
        val scroll = DialogBodyScroll(ctx).apply {
            isVerticalScrollBarEnabled = false
            addView(body, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        panel.addView(scroll, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 1f))
        if (!numeric) {
            val f = footer(submitText)
            footerChromeView = f
            panel.addView(f, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }

        if (wide) {
            // `min(var(--ha-dialog-width-sm, 320px), 95vw)`, centred; at most the window less 80 px tall.
            val w = min(ctx.px(320f), (ctx.context.resources.displayWidthPx * 0.95f).toInt())
            keepsFree = 1f to ctx.px(80f)
            addView(panel, LayoutParams(w, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        } else {
            // ha-bottom-sheet: `min(90vh, 100vh - 48px)`.
            keepsFree = 0.9f to ctx.px(48f)
            addView(panel, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        }
        if (autofocus) codeInput.requestFocus() else closeButton.requestFocus()
        updateClear()
    }

    private val keyboardRoom = KeyboardRoom()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val room = MeasureSpec.getSize(heightMeasureSpec) - paddingTop - paddingBottom
        makeRoom(room, keyboard = keyboardRoom.taken(MeasureSpec.getSize(widthMeasureSpec), room) && !numeric)
        grid?.let { fitKeypad(it, MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight, room) }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /** 0 and Submit always show: the keypad is as large as what the title and the field leave of the dialog in [width] x [room] allows. */
    private fun fitKeypad(grid: KeypadGrid, width: Int, room: Int) {
        val inside = (if (wide) panel.layoutParams.width else width) - 2 * ctx.span(0f, 24f)
        val fit = KeypadFit.of(columns, 12 / columns, inside / ctx.dp, panel.cap(room) / ctx.dp - keypadTop)
        if (fit == grid.fit) return
        grid.fit = fit
        padBody(fit)
    }

    /** `0 --ha-space-6 --ha-space-6`, under the keypad as [fit] has it; null: under the field. */
    private fun padBody(fit: KeypadFit?) {
        val end = if (fit != null) keypadTop + fit.down * (12 / columns) else hintEnd
        body.setPadding(ctx.span(0f, 24f), 0, ctx.span(0f, 24f), ctx.span(end, end + (fit?.below ?: 24f)))
    }

    /**
     * With the [keyboard] open the field stays whole, over its buttons: on a low screen the sheet's usual limits left a part of it,
     * with nothing of what's typed (30 of its 56 px on 960 x 480 with 266 px of keyboard, #4189). So the dialog takes all of the [room] over the
     * keyboard, and where that isn't enough for its title too, the title goes; Cancel is there to close it.
     */
    private fun makeRoom(room: Int, keyboard: Boolean) {
        panel.capFraction = if (keyboard) 1f else keepsFree.first
        panel.capBelow = if (keyboard) 0 else keepsFree.second
        val title = !keyboard || room >= ctx.px(fieldEnd + FOOTER)
        if (title == (headerChromeView.visibility == VISIBLE)) return
        headerChromeView.visibility = if (title) VISIBLE else GONE
        // Under the handle, where the title was.
        panel.setPadding(0, if (title) 0 else ctx.px(16f), 0, 0)
    }

    override fun dispatchDraw(canvas: Canvas) {
        shadow?.draw(canvas, panel)
        super.dispatchDraw(canvas)
    }

    /** Back and Escape close it, as Escape closes HA's dialog. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK || event.keyCode == KeyEvent.KEYCODE_ESCAPE) {
            if (event.action == KeyEvent.ACTION_UP) onCancel()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    /** What the field holds now. */
    val code: String get() = codeInput.text?.toString().orEmpty()

    /** Empties the field: the dialog was answered or closed, and the code lives only until then. */
    fun forgetCode() {
        if (showing) {
            showing = false
            codeInput.inputType = codeInputType()
            paintEye(eye.parent as View)
        }
        codeInput.setText("")
    }

    /** The keypad's digit: `_numberClick`, appended to what's in the field. */
    fun press(value: String) {
        when (value) {
            "clear" -> forgetCode()
            "submit" -> onSubmit(code)
            else -> codeInput.append(value)
        }
    }

    // ---- ha-input ----

    /**
     * `ha-input` (material): 56 px in `--ha-color-form-background` with 4 px top corners and a 1 px bottom line in
     * `--ha-color-border-neutral-loud` (2 px in the primary color while focused). Its label sits 20 px down at 14 px,
     * and rises to 10 px, 12 px down, once there's a value or focus; the value is masked. [numeric] adds the show/hide
     * button at the end.
     */
    private fun codeField(): View {
        val box = object : MirrorFrameLayout(ctx.context) {
            private val line = Paint().apply { style = Paint.Style.FILL }

            init { setWillNotDraw(false) }

            override fun dispatchDraw(canvas: Canvas) {
                super.dispatchDraw(canvas)
                val focused = codeInput.isFocused
                line.color = if (focused) theme.primaryColor else fieldLine()
                val h = (if (focused) 2f else 1f) * ctx.dp
                canvas.drawRect(0f, height - max(h, 1f), width.toFloat(), height.toFloat(), line)
            }
        }
        val r = 4f * ctx.dp
        box.background = GradientDrawable().apply {
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            setColor(formBackground())
        }
        box.typesIn(codeInput)
        label.maxLines = 1
        box.addView(label, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginStart = ctx.px(16f) })
        codeInput.apply {
            background = null
            setSingleLine(true)
            takesOneLine()
            setTextColor(theme.primaryTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, ctx.scaledSp(ctx.pageSize(PageSize.L)))
            cssTypeface = VitroFonts.typeface(ctx.context, Inter.REGULAR, ctx.scaledSp(ctx.pageSize(PageSize.L)))
            includeFontPadding = false
            val start = ctx.px(16f)
            val end = if (numeric) ctx.px(64f) else start
            if (rtlByHand(this)) setPadding(end, ctx.px(24f), start, ctx.px(6f))
            else setPaddingRelative(start, ctx.px(24f), end, ctx.px(6f))
            alignPageStart()
            inputType = codeInputType()
            isSaveEnabled = false
            Platform.noAutofill(this)
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI or IME_FLAG_NO_PERSONALIZED_LEARNING
            contentDescription = codeLabel
            // The eye reveals the field visually. Its name and editing actions stay available without the code.
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.isPassword = true
                    info.text = null
                }

                override fun dispatchPopulateAccessibilityEvent(host: View, event: AccessibilityEvent): Boolean = true

                override fun sendAccessibilityEventUnchecked(host: View, event: AccessibilityEvent) {
                    event.isPassword = true
                    event.beforeText = null
                    event.text.clear()
                    super.sendAccessibilityEventUnchecked(host, event)
                }
            }
            setOnEditorActionListener { _, action, event ->
                val enter = action == EditorInfo.IME_ACTION_DONE || (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
                if (enter) onSubmit(code)
                enter
            }
            setOnFocusChangeListener { _, _ -> placeLabel(); box.invalidate() }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    placeLabel()
                    updateClear()
                }
            })
        }
        box.addView(codeInput, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        if (numeric) {
            val toggle = FrameLayout(ctx.context).apply {
                addView(eye, LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
                applyHaRipple(this, 999f * ctx.dp, theme.dark)
                VitroAccess.role(this, A11yRole.BUTTON)
                setOnClickListener {
                    showing = !showing
                    val at = codeInput.selectionEnd
                    codeInput.inputType = codeInputType()
                    codeInput.setSelection(at.coerceIn(0, codeInput.length()))
                    paintEye(this)
                }
            }
            paintEye(toggle)
            box.addView(toggle, LayoutParams(ctx.px(48f), ctx.px(48f), Gravity.END or Gravity.CENTER_VERTICAL).apply {
                marginEnd = ctx.px(16f)
            })
        }
        placeLabel()
        return box
    }

    private fun codeInputType(): Int = when {
        numeric && showing -> InputType.TYPE_CLASS_NUMBER
        numeric -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
    }

    /** ha-input's toggle: `mdi:eye` to show the code, `mdi:eye-off` to hide it, named for what it does. */
    private fun paintEye(button: View) {
        val color = theme.color("ha-color-text-secondary")
        eye.setIcon(if (showing) "mdi:eye-off" else "mdi:eye", color)
        button.contentDescription = if (showing) HaText.ui("ui.components.input.hide_password").ifEmpty { "Hide password" }
        else HaText.ui("ui.components.input.show_password").ifEmpty { "Show password" }
    }

    private fun placeLabel() {
        val raised = codeInput.isFocused || !codeInput.text.isNullOrEmpty()
        label.setTextColor(if (raised && codeInput.isFocused) theme.primaryColor else labelColor())
        if (raisedLabel == raised) return
        raisedLabel = raised
        val size = ctx.pageSize(if (raised) PageSize.XS else PageSize.M)
        label.setTextSize(TypedValue.COMPLEX_UNIT_DIP, ctx.scaledSp(size))
        label.text = codeLabel
        // wa-input-mixin sets --ha-line-height-condensed on both label states.
        lineBox(ctx, label, size, 1.2f, gecko = true)
        (label.layoutParams as LayoutParams).topMargin = ctx.span(headerHeight, headerHeight + if (raised) 12f else 20f)
        label.requestLayout()
    }

    // ---- the keypad ----

    /** `.keypad`: HA's `BUTTONS` in its grid ([KeypadGrid]), each an `ha-control-button`. */
    private fun keypad(submitText: String?): KeypadGrid {
        val grid = KeypadGrid(ctx.context, columns, ExactOrigin.fraction(keypadTop * ctx.dp.toDouble()))
        for (value in KeypadGrid.order(columns)) {
            val key: View = when (value) {
                "clear" -> controlButton(icon = "mdi:close", tint = red(), name = HaText.ui("ui.common.clear").ifEmpty { "Clear" })
                "submit" -> controlButton(
                    icon = "mdi:check", tint = green(),
                    name = submitText?.ifEmpty { null } ?: HaText.ui("ui.common.submit").ifEmpty { "Submit" },
                )
                else -> controlButton(digit = value, name = value)
            }
            key.setOnClickListener { if (key.isEnabled) press(value) }
            if (value == "submit") key.ignoresEarlyTouches()
            keys[value] = key
            grid.addView(key)
        }
        return grid
    }

    /**
     * An `ha-control-button` 56 px round: its `::before` fill ([tint], or `--disabled-color`) at 20 %, the content in
     * [tint] (or the primary text color); a digit at 24 px / 500, an icon at 24 px. Named [name] for TalkBack.
     */
    private fun controlButton(digit: String? = null, icon: String? = null, tint: Int? = null, name: String): View {
        // Gecko snaps a centered glyph to the nearest pixel. FrameLayout truncates a half-pixel gap.
        val b = object : FrameLayout(ctx.context) {
            override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
                val child = getChildAt(0)
                val x = (width - child.measuredWidth + 1) / 2
                val y = (height - child.measuredHeight + 1) / 2
                child.layout(x, y, x + child.measuredWidth, y + child.measuredHeight)
            }
        }
        val fill = GradientDrawable().apply { cornerRadius = 28f * ctx.dp }
        b.background = fill
        if (digit != null) {
            b.addView(cssText(ctx.pageSize(PageSize.XXL), theme.primaryTextColor, Inter.MEDIUM).apply {
                text = digit
                gravity = Gravity.CENTER
                // Center the glyph box using Gecko's outward-rounded font metrics.
                val fm = paint.fontMetrics
                val (up, down) = CssLineBoxSpan.geckoAscentDescent(-fm.ascent, fm.descent, textSize)
                lineBox(ctx, this, ctx.pageSize(PageSize.XXL), (up + down) / textSize, gecko = true)
            }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        }
        if (icon != null) {
            b.addView(MdiIconView(ctx.context).apply { alpha = 0.95f }, LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
        }
        b.tag = ControlLook(fill, icon, tint)
        applyHaRipple(b, 28f * ctx.dp, theme.dark)
        VitroAccess.role(b, A11yRole.BUTTON, name)
        paintControl(b, enabled = true)
        return b
    }

    private class ControlLook(val fill: GradientDrawable, val icon: String?, val tint: Int?)

    /** `ha-control-button:disabled`: `--disabled-color` at 20 %, the content in `--disabled-text-color`. */
    private fun paintControl(b: View, enabled: Boolean) {
        val look = b.tag as ControlLook
        b.isEnabled = enabled
        val tint = look.tint
        val background = if (enabled && tint != null) tint else disabledColor()
        look.fill.setColor(CardSurface.withAlpha(background, 0.2f))
        val fg = if (!enabled) theme.disabledTextColor else tint ?: theme.primaryTextColor
        val child = (b as ViewGroup).getChildAt(0)
        if (child is MdiIconView && look.icon != null) child.setIcon(look.icon, fg)
        // The positioned ::before paints over bare text. Only slotted icons get the 0.95 opacity.
        if (child is TextView) child.setTextColor(ButtonCardColors.mixColors(fg, background, 20f))
    }

    /** `_showClearButton`: Clear is enabled only while the field holds something. */
    private fun updateClear() {
        keys["clear"]?.let { paintControl(it, enabled = code.isNotEmpty()) }
    }

    // ---- the text code's footer ----

    /** `ha-dialog-footer`: `12px 16px 16px`, the buttons at the end 12 px apart: Cancel (plain), then Submit. */
    private fun footer(submitText: String?): View {
        val cancel = HaButton(ctx, accent = false).apply {
            setFooterLabel(HaText.ui("ui.common.cancel").ifEmpty { "Cancel" })
            setOnClickListener { onCancel() }
        }
        val submit = HaButton(ctx, accent = true).apply {
            setFooterLabel(submitText?.ifEmpty { null } ?: HaText.ui("ui.common.submit").ifEmpty { "Submit" })
            setOnClickListener { onSubmit(code) }
            ignoresEarlyTouches()
        }
        cancelButton = cancel
        submitButton = submit
        return DialogFooter(ctx, cancel, submit, hintEnd + 24f)
    }

    // ---- colors ----

    private fun disabledColor(): Int = theme.color("disabled-color")
    private fun red(): Int = theme.color("red-color")
    private fun green(): Int = theme.color("green-color")
    private fun formBackground(): Int = theme.color("ha-color-form-background")
    private fun fieldLine(): Int = theme.color("ha-color-border-neutral-loud")
    private fun labelColor(): Int = theme.secondaryTextColor

    private fun cssText(sizeSp: Float, color: Int, weight: Int = Inter.REGULAR): TextView = TextView(ctx.context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, ctx.scaledSp(sizeSp))
        cssTypeface = VitroFonts.typeface(ctx.context, weight, ctx.scaledSp(sizeSp))
        includeFontPadding = false
        setTextColor(color)
    }

    private companion object {
        // EditorInfo names this flag from API 26. Earlier keyboards ignore it.
        const val IME_FLAG_NO_PERSONALIZED_LEARNING = 0x1000000
        const val SHEET_MAX_WIDTH = 870
        const val SHEET_MAX_HEIGHT = 500

        /** The field's and the button bar's heights, CSS px. */
        const val FIELD = 56f
        const val FOOTER = 68f
    }
}

/**
 * `.keypad`: a grid of [columns] equal cells, 56 px square, 24 px apart in 12 px of padding, as wide as its content, or smaller as
 * [fit] says. The lengths are added up uncut and each edge is rounded once, as GeckoView does. HA's CSS grid places its keys ([order]).
 */
@SuppressLint("ViewConstructor")
internal class KeypadGrid(
    context: android.content.Context, private val columns: Int, private val topFraction: Float = 0f,
) : ViewGroup(context) {
    private val dp = resources.displayMetrics.density.toDouble()

    var fit = KeypadFit.FULL
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
        }

    /** The left and right edges, px, of the key at [n] across, in the middle of its cell. */
    private fun start(n: Int): Int = ExactOrigin.snap(0f, ((fit.across - fit.key) / 2.0 + n * fit.across.toDouble()) * dp)
    private fun end(n: Int): Int = ExactOrigin.snap(0f, ((fit.across + fit.key) / 2.0 + n * fit.across.toDouble()) * dp)

    /** The top and bottom edges of the key at [n] down. */
    private fun top(n: Int): Int = ExactOrigin.snap(topFraction, ((fit.down - fit.key) / 2.0 + n * fit.down.toDouble()) * dp)
    private fun bottom(n: Int): Int = ExactOrigin.snap(topFraction, ((fit.down + fit.key) / 2.0 + n * fit.down.toDouble()) * dp)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        for (i in 0 until childCount) {
            val c = i % columns
            val r = i / columns
            getChildAt(i).measure(
                MeasureSpec.makeMeasureSpec(end(c) - start(c), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(bottom(r) - top(r), MeasureSpec.EXACTLY),
            )
        }
        val rows = (childCount + columns - 1) / columns
        setMeasuredDimension(ExactOrigin.roundHalfUp(columns * fit.across * dp), ExactOrigin.snap(topFraction, rows * fit.down * dp))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        // `direction: ltr`: the keypad reads left to right in every language.
        for (i in 0 until childCount) {
            val c = i % columns
            val r = i / columns
            getChildAt(i).layout(start(c), top(r), end(c), bottom(r))
        }
    }

    companion object {
        /**
         * HA's `BUTTONS` as its grid places them. Three columns: Clear is pinned to row 4 (`grid-row-start: 4`; its
         * `grid-column-start: 0` is invalid and ignored), so it takes that row's first cell, and 0 and Submit follow
         * it: 1–9, then Clear, 0, Submit. Six columns (a window at most 450 px tall): Clear is pinned to row 1,
         * column 6, so the rows read 1–5, Clear and 6–9, 0, Submit. In reading order.
         */
        fun order(columns: Int): List<String> =
            if (columns == 6) listOf("1", "2", "3", "4", "5", "clear", "6", "7", "8", "9", "0", "submit")
            else listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "clear", "0", "submit")
    }
}
