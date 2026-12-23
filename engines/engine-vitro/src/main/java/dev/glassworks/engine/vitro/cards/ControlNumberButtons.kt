/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import dev.glassworks.engine.vitro.cards.TileCardView.Companion.featureFill
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MirrorFrameLayout
import dev.glassworks.engine.vitro.ui.PageParagraph
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.guardedRunnable
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.ui.Inter

/**
 * HA's `ha-control-number-buttons` as the card features draw it: the value centered on the 20% fill, − at its start
 * and + at its end (minus on the right in a right-to-left page, #3104), the unit hidden at 100 CSS px or less.
 * [onStep] takes a tap's sign.
 */
internal class ControlNumberButtons(private val ctx: VitroCardContext, private val onStep: (Int) -> Unit) : MirrorFrameLayout(ctx.context) {
    private val value = textView(ctx, 14f, ctx.theme.primaryTextColor, Inter.MEDIUM).apply {
        gravity = Gravity.CENTER
        fontFeatureSettings = "tnum"
        maxLines = 1
        // The page's paragraph: "C° 21.0" in a right-to-left page.
        transformationMethod = PageParagraph
    }
    private val minus = stepButton("mdi:minus", -1)
    private val plus = stepButton("mdi:plus", 1)
    private var narrow = false
    private var number: String? = null
    private var unitPart = ""

    init {
        background = featureFill(ctx)
        // HA's tile lets no click out of its features (`ha-tile-container`): not one on the number, nor on a button that's off,
        // which stays clickable for that and does nothing.
        isClickable = true
        VitroAccess.notAControl(this)
        addView(value, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(minus, LayoutParams(ctx.px(35f), MATCH_PARENT, Gravity.START))
        addView(plus, LayoutParams(ctx.px(35f), MATCH_PARENT, Gravity.END))
    }

    private fun stepButton(iconName: String, sign: Int) = StepIconBox(ctx).apply {
        isClickable = true
        isFocusable = true
        applyHaRipple(this, 12f * ctx.dp, ctx.theme.dark)
        contentDescription = if (sign > 0) HaText.ui("ui.components.number-buttons.increment")
        else HaText.ui("ui.components.number-buttons.decrement")
        VitroAccess.role(this, A11yRole.BUTTON)
        addView(
            MdiIconView(ctx.context).apply { setIcon(iconName, ctx.theme.primaryTextColor) },
            LayoutParams(ctx.px(16f), ctx.px(16f), Gravity.CENTER),
        )
        setGuardedClickListener { v -> if (v.isEnabled) onStep(sign) }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val now = w <= ctx.px(100f)
        if (narrow != now) {
            narrow = now
            post(guardedRunnable("layout") { showValue() })
        }
    }

    private fun showValue() = value.setTextIfChanged(numberAndUnit(this, number.orEmpty(), if (narrow) "" else unitPart))

    /** Shows [v], written as [text], in [unit], named [name]; − stops at [min] and + at [max]. */
    fun bind(name: String, v: Double?, text: String?, unit: String, min: Double?, max: Double?, disabled: Boolean) {
        number = text
        unitPart = if (unit.isEmpty()) "" else "${HaFormat.blankBeforeUnit(unit)}$unit"
        showValue()
        value.contentDescription = text?.let { "$name, $it$unitPart" } ?: name
        val fg = if (disabled) disabledColor(ctx) else ctx.theme.primaryTextColor
        value.setTextColor(underNumberFill(ctx, fg))
        val at = v ?: 0.0
        for ((button, off) in listOf(minus to (disabled || (min != null && at <= min)), plus to (disabled || (max != null && at >= max)))) {
            button.alpha = if (off) 0.4f else 1f
            button.isEnabled = !off
            (button.getChildAt(0) as? MdiIconView)?.tintColor = fg
        }
    }
}

private const val RIGHT_TO_LEFT_MARK = '\u200F'

/**
 * What `ha-control-number-buttons` shows for [number] and its [unit] (with the blank before it) in [view]. `.value` is a
 * flex row of the two, laid out in the page's direction: "%45" and "C° 21.0" in a right-to-left page. A mark goes between
 * them there, or the bidi algorithm keeps a % with its number (#3464).
 */
internal fun numberAndUnit(view: View, number: String, unit: String): String =
    if (number.isNotEmpty() && unit.isNotEmpty() && pageRtl(view)) "$number$RIGHT_TO_LEFT_MARK$unit" else number + unit
