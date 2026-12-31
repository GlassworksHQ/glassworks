/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import dev.glassworks.engine.vitro.R
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.alignPageStart
import dev.glassworks.engine.vitro.ui.pageTypingField
import dev.glassworks.engine.vitro.ui.MirrorFrameLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.ui.Inter
import kotlin.math.roundToInt

/** hui-alarm-panel-card uses the same material ha-input for text and number passwords. */
internal class AlarmCodeField(private val ctx: VitroCardContext) : MirrorFrameLayout(ctx.context) {
    private val look = HaInputLook(ctx)
    private val title = HaText.ui("ui.card.alarm_control_panel.code")
    private val label = look.label(title)
    private val secondary get() = ctx.secondaryInk
    private val primary get() = ctx.liveColor("primary-color")
    private val primaryLine get() = ctx.livePaint("primary-color")
    private val quiet get() = ctx.formLine()
    private val valueColor get() = ctx.primaryInk
    private val inset = ctx.px(16f)
    private val digits = extLabel(ctx, ctx.pageCssPx(PageSize.M), valueColor).apply { maxLines = 1 }
    private val dotInk = Rect()
    private var raised = false

    // Android draws the insertion path in the text color when the style supplies no cursor drawable.
    val input = pageTypingField(ContextThemeWrapper(ctx.context, R.style.VitroAlarmInputTheme)).apply {
        look.value(this) // setSingleLine after the password type would remove its dots.
        isSaveEnabled = false
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        cssTypeface = VitroFonts.typeface(ctx.context, Inter.REGULAR, 14f)
        takesOneLine()
        setTextColor(valueColor)
        setPadding(inset, ctx.px(12f), inset, 0)
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        alignPageStart()
        contentDescription = title
        visibility = GONE
        setOnFocusChangeListener { _, focused ->
            backgroundForFocus(focused)
            updateLabel()
        }
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = updateLabel()
        })
    }

    init {
        backgroundForFocus(false)
        ctx.onColors(this) {
            digits.setTextColor(valueColor)
            input.setTextColor(valueColor)
            backgroundForFocus(input.isFocused)
            updateLabel()
        }
        addView(input, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(digits, LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM).apply {
            leftMargin = inset
            rightMargin = inset
            bottomMargin = ctx.px(10f)
        })
        label.gravity = Gravity.TOP or if (pageRtl(this)) Gravity.RIGHT else Gravity.LEFT
        addView(label, LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP).apply { leftMargin = inset })
    }

    private fun backgroundForFocus(focused: Boolean) {
        val radius = 4f * ctx.dp
        val fill = GradientDrawable().apply {
            cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
            setColor(ctx.formFill(false))
        }
        val line = GradientDrawable().apply {
            setColor(if (focused) primaryLine else quiet)
        }
        background = LayerDrawable(arrayOf(fill, line)).apply {
            setLayerGravity(1, Gravity.BOTTOM or Gravity.FILL_HORIZONTAL)
            // GeckoView snaps the resting line down to one device pixel at 1.5x (#3075).
            setLayerHeight(1, ctx.px(if (focused) 2f else 1f).coerceAtLeast(1))
        }
    }

    /** A long number scrolls to its end. Only the dots that fit are visible. */
    fun showDigits() {
        val count = if (input.visibility == VISIBLE) 0 else input.length()
        val fit = (ctx.px(WIDTH - 32f) / digits.paint.measureText("•")).toInt().coerceAtLeast(1)
        digits.text = "•".repeat(minOf(count, fit))
        digits.visibility = if (count > 0) VISIBLE else GONE
        updateLabel()
    }

    private fun updateLabel() {
        val active = input.visibility == VISIBLE && input.isFocused
        raised = active || input.length() > 0
        label.setTextColor(if (active) primary else secondary)
        label.pageTextSize(ctx, ctx.pageSize(if (raised) PageSize.XS else PageSize.M))
    }

    override fun measureChildWithMargins(child: View, widthSpec: Int, widthUsed: Int, heightSpec: Int, heightUsed: Int) {
        if (child === label) look.measureLabel(label, MeasureSpec.getSize(widthSpec))
        else super.measureChildWithMargins(child, widthSpec, widthUsed, heightSpec, heightUsed)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        val top = if (raised) 12f else 20f
        if (label.lineCount > 1) {
            label.offsetTopAndBottom(ctx.px(top) - label.top)
        } else {
            // wa-input-mixin centers the glyphs on a condensed line, including a taller fallback font.
            val p = label.paint
            val fm = p.fontMetrics
            val above = CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, p.textSize, 1.2f * p.textSize)
            label.baselineAt((top * ctx.dp + above).roundToInt())
        }
        if (raised) keepLabelAboveCode()
    }

    // HA wraps without an ellipsis. Use the space above the raised label before dropping
    // any lines that cannot fit between the field's top and the first row of password ink.
    private fun keepLabelAboveCode() {
        val value = if (input.visibility == VISIBLE) input else digits
        value.paint.getTextBounds("•", 0, 1, dotInk)
        val limit = (value.top + value.baseline + dotInk.top - 1).coerceAtLeast(0)
        if (label.bottom <= limit) return
        val lines = label.layout ?: return
        var last = lines.lineCount - 1
        while (last > 0 && lines.getLineBottom(last) > limit) last--
        val height = minOf(lines.getLineBottom(last), limit)
        val y = minOf(label.top, limit - height)
        label.layout(label.left, y, label.right, y + height)
    }

    companion object {
        const val WIDTH = 150f
    }
}
