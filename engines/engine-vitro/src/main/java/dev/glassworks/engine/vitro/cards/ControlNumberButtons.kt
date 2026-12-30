/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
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
import dev.glassworks.platform.Platform

/**
 * HA's `ha-control-number-buttons` as the card features draw it: the value centered on the 20% fill, − at its start
 * and + at its end (minus on the right in a right-to-left page, #3104), the unit hidden at 100 CSS px or less.
 * The centered value exposes HA's adjustable `spinbutton` semantics and keyboard shortcuts (Arrow/Page/Home/End).
 * [onValue] receives the snapped and clamped target value.
 */
internal class ControlNumberButtons(private val ctx: VitroCardContext, private val onValue: (Double) -> Unit) : MirrorFrameLayout(ctx.context) {
    private val fill = featureFill(ctx)
    private var narrow = false
    private var number: String? = null
    private var unitPart = ""
    private var currentValue: Double? = null
    private var minValue: Double? = null
    private var maxValue: Double? = null
    private var stepValue = 1.0
    private var isDisabled = false

    private val value: TextView = object : TextView(ctx.context) {
        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            info.className = "android.widget.SeekBar"
            info.isFocusable = !isDisabled
            val lo = minValue
            val hi = maxValue
            if (lo != null && hi != null && hi >= lo) {
                val cur = (currentValue ?: lo).coerceIn(lo, hi)
                info.rangeInfo = AccessibilityNodeInfo.RangeInfo.obtain(
                    AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_FLOAT,
                    lo.toFloat(),
                    hi.toFloat(),
                    cur.toFloat(),
                )
            }
            if (!isDisabled) {
                val cur = currentValue
                if (hi == null || cur == null || cur < hi) {
                    info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
                }
                if (lo == null || cur == null || cur > lo) {
                    info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
                }
                if (lo != null && hi != null && hi >= lo) {
                    VitroAccess.offerSetProgress(info)
                }
            }
            if (Platform.hasStateDescription) {
                number?.let { "$it$unitPart" }?.takeIf { it.isNotEmpty() }?.let { VitroAccess.Api30.setStateDescription(info, it) }
            }
        }

        override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
            if (!isDisabled) {
                when (action) {
                    AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> return commitFromControl(boundedValue((currentValue ?: 0.0) + stepValue))
                    AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> return commitFromControl(boundedValue((currentValue ?: 0.0) - stepValue))
                    android.R.id.accessibilityActionSetProgress -> {
                        if (!Platform.hasSetProgressAction) return super.performAccessibilityAction(action, arguments)
                        val p = arguments?.getFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, Float.NaN) ?: Float.NaN
                        if (p.isNaN()) return false
                        return commitFromControl(boundedValue(p.toDouble()))
                    }
                }
            }
            return super.performAccessibilityAction(action, arguments)
        }

        override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
            if (isDisabled) return super.onKeyDown(keyCode, event)
            val cur = currentValue ?: 0.0
            val next = when (keyCode) {
                KeyEvent.KEYCODE_DPAD_RIGHT -> boundedValue(cur + stepValue)
                KeyEvent.KEYCODE_DPAD_LEFT -> boundedValue(cur - stepValue)
                KeyEvent.KEYCODE_PAGE_UP -> boundedValue(cur + tenPercentStep())
                KeyEvent.KEYCODE_PAGE_DOWN -> boundedValue(cur - tenPercentStep())
                KeyEvent.KEYCODE_MOVE_HOME -> minValue ?: return true
                KeyEvent.KEYCODE_MOVE_END -> maxValue ?: return true
                else -> return super.onKeyDown(keyCode, event)
            }
            if ((keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) &&
                currentValue != null && next == currentValue
            ) {
                return false
            }
            commitFromControl(next)
            return true
        }
    }.apply {
        cssStyle(ctx, ctx.pageSize(PageSize.M), ctx.primaryInk, ctx.pageWeight(PageWeight.MEDIUM))
        gravity = Gravity.CENTER
        fontFeatureSettings = "tnum"
        maxLines = 1
        isFocusable = true
        // The page's paragraph: "C° 21.0" in a right-to-left page.
        transformationMethod = PageParagraph
    }
    private val minus = stepButton("mdi:minus", -1)
    private val plus = stepButton("mdi:plus", 1)

    init {
        background = fill
        addView(value, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(minus, LayoutParams(ctx.px(35f), MATCH_PARENT, Gravity.START))
        addView(plus, LayoutParams(ctx.px(35f), MATCH_PARENT, Gravity.END))
    }

    private fun boundedValue(raw: Double): Double {
        // `_boundedValue`: snap to a multiple of step, then clamp inside [minValue, maxValue].
        val s = stepValue.takeIf { it > 0.0 } ?: 1.0
        var next = ClimateTargets.roundToStep(Math.round(raw / s) * s, s)
        minValue?.let { next = maxOf(next, it) }
        maxValue?.let { next = minOf(next, it) }
        return next
    }

    private fun tenPercentStep(): Double {
        val lo = minValue
        val hi = maxValue
        if (lo == null || hi == null) return stepValue
        return maxOf((hi - lo) / 10.0, stepValue)
    }

    private fun commitFromControl(next: Double): Boolean {
        if (currentValue != null && next == currentValue) return false
        onValue(next)
        VitroAccess.valueChanged(value)
        return true
    }

    private fun stepButton(iconName: String, sign: Int) = StepIconBox(ctx).apply {
        isClickable = true
        isFocusable = true
        featureRipple(ctx)
        contentDescription = if (sign > 0) HaText.ui("ui.components.number-buttons.increment")
        else HaText.ui("ui.components.number-buttons.decrement")
        VitroAccess.role(this, A11yRole.BUTTON)
        addView(
            MdiIconView(ctx.context).apply { setIcon(iconName, ctx.primaryInk) },
            LayoutParams(ctx.px(16f), ctx.px(16f), Gravity.CENTER),
        )
        setGuardedClickListener { v ->
            if (v.isEnabled && !isDisabled) {
                commitFromControl(boundedValue((currentValue ?: 0.0) + sign * stepValue))
            }
        }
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

    /** Shows [v], written as [text], in [unit], named [name]; − stops at [min] and + at [max], moving by [step]. */
    fun bind(name: String, v: Double?, text: String?, unit: String, min: Double?, max: Double?, disabled: Boolean, step: Double = 1.0) {
        currentValue = v
        minValue = min
        maxValue = max
        stepValue = step.takeIf { it > 0.0 } ?: 1.0
        isDisabled = disabled
        number = text
        unitPart = if (unit.isEmpty()) "" else "${HaFormat.blankBeforeUnit(unit)}$unit"
        showValue()
        value.isEnabled = !disabled
        value.isFocusable = !disabled
        value.contentDescription = text?.let { "$name, $it$unitPart" } ?: name
        val base = ctx.featureDisabled
        val backgroundColor = inkOpacity(base, 0.2f)
        fill.setColor(backgroundColor)
        val fg = if (disabled) base else ctx.primaryInk
        value.setTextColor(underNumberFill(backgroundColor, fg))
        val at = v ?: 0.0
        for ((button, off) in listOf(minus to (disabled || (min != null && at <= min)), plus to (disabled || (max != null && at >= max)))) {
            button.alpha = if (off) 0.4f else 1f
            button.isEnabled = !off
            button.isClickable = !off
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
