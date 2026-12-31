/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Color
import android.graphics.Rect
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.ActionGestures
import dev.glassworks.engine.vitro.ui.CardSpill
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import kotlin.math.floor
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout

/**
 * HA's cover helpers (`data/cover.ts`, `common/entity/cover_icon.ts`). [modern] is HA 2026.12's frontend (20261125.1):
 * a cover without a position is never "fully open", so its open button stays enabled while it's open; a door's and a
 * gate's buttons show a door or a gate, and an awning's open down. Before (20261028.5, and Mushroom's own copy of
 * these helpers to this day), the state said open, and an awning, door, gate and curtain all opened sideways.
 */
internal object CoverState {
    private fun position(s: EntityState): Number? = s.attributes["current_position"] as? Number

    private fun fullyOpen(s: EntityState, modern: Boolean, noStop: Boolean): Boolean = when {
        modern && !(noStop && openWithoutStop(s)) -> position(s)?.toDouble() == 100.0
        s.attributes.containsKey("current_position") -> position(s)?.toDouble() == 100.0
        else -> s.state == "open"
    }

    private fun fullyClosed(s: EntityState): Boolean =
        if (s.attributes.containsKey("current_position")) position(s)?.toDouble() == 0.0 else s.state == "closed"

    private fun assumed(s: EntityState) = s.attributes["assumed_state"] == true

    /** 2027.1 ([HaChange.COVER_OPEN_NO_STOP]): a cover that can't stop partway is all the way open when it says open. */
    fun openWithoutStop(s: EntityState): Boolean =
        !s.attributes.containsKey("current_position") && s.state == "open" && !s.supports(CoverFeatures.STOP)

    fun canOpen(s: EntityState, modern: Boolean, noStop: Boolean = false): Boolean =
        s.state != "unavailable" && (assumed(s) || (!fullyOpen(s, modern, noStop) && s.state != "opening"))

    fun canClose(s: EntityState): Boolean =
        s.state != "unavailable" && (assumed(s) || (!fullyClosed(s) && s.state != "closing"))

    private val SIDEWAYS = setOf("awning", "door", "gate", "curtain")

    fun openIcon(s: EntityState, modern: Boolean): String = if (modern) {
        when (s.deviceClass) {
            "door" -> "mdi:door-open"
            "gate" -> "mdi:gate-open"
            "curtain" -> "mdi:arrow-expand-horizontal"
            "awning" -> "mdi:arrow-down"
            else -> "mdi:arrow-up"
        }
    } else if (s.deviceClass in SIDEWAYS) "mdi:arrow-expand-horizontal" else "mdi:arrow-up"

    fun closeIcon(s: EntityState, modern: Boolean): String = if (modern) {
        when (s.deviceClass) {
            "door" -> "mdi:door-closed"
            "gate" -> "mdi:gate"
            "curtain" -> "mdi:arrow-collapse-horizontal"
            "awning" -> "mdi:arrow-up"
            else -> "mdi:arrow-down"
        }
    } else if (s.deviceClass in SIDEWAYS) "mdi:arrow-collapse-horizontal" else "mdi:arrow-down"
}

/** HA's fan speeds (`data/fan.ts`): a fan with few steps is set by named or numbered speeds instead of a slider. */
internal object FanSpeeds {
    private const val MAX_FOR_BUTTONS = 6
    private const val MAX_FOR_DISCRETE_SPEEDS = 11

    /** HA 2026.12's narrowest speed button (`SPEED_BUTTON_MIN_WIDTH`, WCAG 2.2 AA's target size), in CSS px. */
    const val BUTTON_MIN_WIDTH = 24
    private val NAMED = mapOf(
        2 to listOf("off", "on"),
        3 to listOf("off", "low", "high"),
        4 to listOf("off", "low", "medium", "high"),
    )

    private fun jsRound(v: Double): Long = floor(v + 0.5).toLong()

    /** `computeFanSpeedCount`: off plus the discrete speeds for `percentage_step` [step]. */
    fun speedCount(step: Double): Int = (jsRound(100.0 / step) + 1).toInt()

    /** `computeFanSpeeds`: up to 11 speeds (`MAX_FOR_DISCRETE_SPEEDS`), or null above that. */
    fun speeds(step: Double): List<String>? {
        val count = speedCount(step)
        if (count > MAX_FOR_DISCRETE_SPEEDS) return null
        return NAMED[count] ?: (listOf("off") + (1 until count).map { "$it" })
    }

    /** `computeDefaultFanSpeedStyle`: buttons for up to 6 speeds, slider above. */
    fun defaultStyle(step: Double): String = if (speedCount(step) <= MAX_FOR_BUTTONS) "buttons" else "slider"

    /** `supportsFanSpeedStyleChoice`: 3..11 speeds; 2-speed off/on always draws buttons, >11 always draws a slider. */
    fun supportsStyleChoice(step: Double): Boolean = speedCount(step) in 3..MAX_FOR_DISCRETE_SPEEDS

    /** `resolveFanSpeedStyle`: honors [style] only when the fan supports a style choice. */
    fun resolveStyle(step: Double, style: String?): String =
        if (supportsStyleChoice(step)) (style ?: defaultStyle(step)) else defaultStyle(step)

    /** `isNumberedFanSpeed`. */
    fun numbered(speed: String): Boolean = speed.toDoubleOrNull() != null

    /** `fanPercentageToSpeed`. */
    fun fromPercentage(value: Double, speeds: List<String>, step: Double): String =
        speeds.getOrNull(jsRound(value / step).toInt()) ?: "off"

    /** `fanSpeedToPercentage`. */
    fun toPercentage(speed: String, speeds: List<String>, step: Double): Long {
        val i = speeds.indexOf(speed)
        return if (i < 0) 0 else floor(i * step).toLong()
    }

    /** `computeFanSpeedIcon`: none for a numbered speed (its number shows). */
    fun icon(speed: String, speeds: List<String>): String? = when {
        speed == "on" -> "mdi:fan"
        speed == "off" -> "mdi:fan-off"
        numbered(speed) -> null
        else -> listOf("mdi:fan-speed-1", "mdi:fan-speed-2", "mdi:fan-speed-3").getOrNull(speeds.indexOf(speed) - 1)
    }

    /** The feature's `_localizeSpeed`, each option's accessible name. */
    fun label(s: EntityState, speed: String): String = when {
        speed == "on" || speed == "off" -> HaDisplay.stateLabel(s.copy(state = speed)) ?: s.copy(state = speed).plainState()
        numbered(speed) -> HaText.ui("ui.card.fan.speed.numbered", "speed" to HaFormat.formatNumber(speed))
        speed == "low" -> HaText.ui("ui.card.fan.speed.low")
        speed == "medium" -> HaText.ui("ui.card.fan.speed.medium")
        speed == "high" -> HaText.ui("ui.card.fan.speed.high")
        else -> speed
    }
}

/**
 * HA's `ha-control-select` as a card feature styles it (`card-feature-styles.ts`): the options side by side with no gap,
 * on the background color at 20%, each a 12 px rounded box; the selected one filled with the feature color and its
 * content white. An option shows its 20 px icon, its label (14 px / 500, up to two lines), or both. The options run from
 * the right in a right-to-left page ([MirrorLinearLayout], #3104).
 *
 * None of its boxes clips: an icon wider than its option (a thermostat's seven modes in a narrow column) shows whole, over
 * its neighbours and past the row's ends. Each option paints over the ones before it (`.option { z-index: 0 }`), so a
 * selected one's color covers what an earlier icon has over it, in either direction.
 */
internal class HaControlSelect(
    private val ctx: VitroCardContext,
    private val guardTap: Boolean = false,
) : MirrorLinearLayout(ctx.context), ReadsTileOriginY {
    /** [haIcon]: HA draws the icon with an `ha-icon` (an attribute mode's), not a plain svg ([FeatureIconInsets]). */
    class Option(
        val value: String, val icon: String?, val label: String?, val ariaLabel: String?, val haIcon: Boolean = false,
        val singleLine: Boolean = false, val onSelect: (String) -> Unit,
    )

    private val insets = FeatureIconInsets(ctx)

    override fun readOriginY(card: View) {
        // An icon over a label isn't in the row's middle: none of the features draws one.
        for (i in views.indices) views[i].second?.takeIf { options[i].label == null }?.let { insets.place(it, card, this, options[i].haIcon) }
    }

    private val fill = ctx.featureShape()
    private var options: List<Option> = emptyList()
    private val views = ArrayList<Triple<FrameLayout, MdiIconView?, TextView?>>()
    private var selected: String? = null
    private var color: Int = ctx.theme.primaryColor
    private var disabled = false
    private val spill = CardSpill(this)
    private var overflows = false

    init {
        orientation = HORIZONTAL
        background = fill
        clipChildren = false
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        overflows = views.any { (box, icon, _) -> icon != null && box.measuredWidth < icon.measuredWidth }
        updateSpill()
    }

    /** An icon past the row's end shows there: nothing round the row in its card clips it then. */
    private fun updateSpill() = if (overflows) spill.spill() else spill.unspill()

    /** The option entering the radio group lands on: the selected option, or the first when none is selected. */
    private fun tabbableIndex(): Int {
        val idx = options.indexOfFirst { it.value == selected }
        return if (idx >= 0) idx else 0
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.RadioGroup"
        if (options.isNotEmpty()) {
            info.collectionInfo = AccessibilityNodeInfo.CollectionInfo.obtain(
                1,
                options.size,
                false,
                AccessibilityNodeInfo.CollectionInfo.SELECTION_MODE_SINGLE,
            )
        }
    }

    override fun onRequestFocusInDescendants(direction: Int, previouslyFocusedRect: Rect?): Boolean {
        if (!disabled && views.isNotEmpty()) {
            if (views[tabbableIndex()].first.requestFocus(direction, previouslyFocusedRect)) return true
        }
        return super.onRequestFocusInDescendants(direction, previouslyFocusedRect)
    }

    override fun addFocusables(views: ArrayList<View>, direction: Int, focusableMode: Int) {
        if (disabled || this.views.isEmpty()) return
        val focused = this.views.firstOrNull { it.first.isFocused }?.first
        (focused ?: this.views[tabbableIndex()].first).addFocusables(views, direction, focusableMode)
    }

    private fun commitOption(o: Option) {
        if (disabled) return
        // HA's select takes the new value at once, then tells the feature.
        selected = o.value
        paint()
        o.onSelect(o.value)
    }

    fun setOptions(list: List<Option>) {
        options = list
        removeAllViews()
        views.clear()
        list.forEachIndexed { i, o ->
            val content = LinearLayout(ctx.context).apply {
                orientation = VERTICAL
                gravity = Gravity.CENTER
                // `.option .content`: 2 px padding, 4 px (ha-space-1) at the sides.
                setPadding(ctx.px(4f), ctx.px(2f), ctx.px(4f), ctx.px(2f))
                clipChildren = false
                clipToPadding = false
            }
            val icon = o.icon?.let { MdiIconView(ctx.context).also { v -> content.addView(v, LayoutParams(ctx.px(20f), ctx.px(20f))) } }
            val label = o.label?.let { text ->
                val tv = if (o.singleLine) {
                    // HA 2026.11+ clips overflowing single-line labels at the end edge without wrapping or ellipsis.
                    object : TextView(ctx.context) {
                        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                            if (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
                                val avail = (MeasureSpec.getSize(widthMeasureSpec) - compoundPaddingLeft - compoundPaddingRight).coerceAtLeast(0)
                                gravity = if (paint.measureText(this.text, 0, this.text.length) > avail) {
                                    Gravity.START or Gravity.CENTER_VERTICAL
                                } else {
                                    Gravity.CENTER
                                }
                            }
                            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                        }
                    }.apply {
                        maxLines = 1
                        ellipsize = null
                        setHorizontallyScrolling(true)
                    }
                } else {
                    TextView(ctx.context).apply {
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                        // --ha-line-height-condensed.
                        setLineSpacing(0f, 1.2f)
                    }
                }
                tv.apply {
                    this.text = text
                    setTextSize(TypedValue.COMPLEX_UNIT_DIP, ctx.scaledSp(ctx.pageSize(PageSize.M)))
                    cssTypeface = VitroFonts.typeface(ctx.context, ctx.pageWeight(PageWeight.MEDIUM), ctx.scaledSp(ctx.pageSize(PageSize.M)))
                    includeFontPadding = false
                    gravity = Gravity.CENTER
                }.also { v ->
                    content.addView(v, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                        if (icon != null) topMargin = ctx.px(4f)
                    })
                }
            }
            val box = FrameLayout(ctx.context).apply {
                isClickable = true
                isFocusable = true
                clipChildren = false
                featureRipple(ctx)
                contentDescription = o.ariaLabel ?: o.label
                addView(content, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
                VitroAccess.role(this, A11yRole.RADIO) { selected == o.value }
                setGuardedClickListener { commitOption(o) }
                setOnKeyListener { v, keyCode, event ->
                    if (disabled || views.isEmpty()) return@setOnKeyListener false
                    when (keyCode) {
                        KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                            val step = if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1
                            val next = i + if (pageRtl(this@HaControlSelect)) -step else step
                            if (next !in views.indices) return@setOnKeyListener false
                            if (event.action == KeyEvent.ACTION_DOWN) views[next].first.requestFocus()
                            true
                        }
                        KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_DPAD_CENTER -> {
                            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) v.performClick()
                            true
                        }
                        else -> false
                    }
                }
                if (guardTap) ActionGestures.guardTap(this)
            }
            addView(box, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
            views += Triple(box, icon, label)
        }
        paint()
    }

    /** Selects [value] (null: none) in [featureColor]; [unavailable] greys the select as HA's `disabled` does. */
    fun bind(value: String?, featureColor: Int, unavailable: Boolean, background: Int = featureColor) {
        selected = value
        disabled = unavailable
        repaint(featureColor, background)
    }

    /** A color answer while an alarm awaits a lookup or dialog leaves the user's selection in place. */
    fun repaint(featureColor: Int, background: Int) {
        color = featureColor
        fill.setColor(inkOpacity(background, 0.2f))
        paint()
    }

    private fun paint() {
        val selectColor = if (disabled) ctx.featureDisabled else color
        val text = if (disabled) ctx.featureDisabledInk else ctx.primaryInk
        options.forEachIndexed { i, o ->
            val (box, icon, label) = views[i]
            val on = o.value == selected
            box.background = if (on) ctx.featureShape().apply { setColor(selectColor) } else null
            val fg = if (on) Color.WHITE else text
            o.icon?.let { icon?.setIcon(it, fg) }
            label?.setTextColor(fg)
            box.isEnabled = !disabled
            box.isFocusable = !disabled
        }
    }
}
