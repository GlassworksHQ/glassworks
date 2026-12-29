/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.View.GONE
import android.view.View.MeasureSpec
import android.view.View.VISIBLE
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.cards.TileCardView.Companion.featureFill
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.truthy
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.ActionGestures
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MirrorFrameLayout
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import org.json.JSONObject
import java.util.Locale

/** HA's `src/data/valve.ts` (identical across HA 2026.10, 2026.11, and 2026.12). */
internal object ValveLogic {
    const val OPEN = 1
    const val CLOSE = 2
    const val SET_POSITION = 4
    const val STOP = 8

    private fun numericPosition(s: EntityState): Double? =
        (s.attributes["current_position"] as? Number)?.toDouble()?.takeIf { it.isFinite() }

    private fun hasPosition(s: EntityState): Boolean = s.attributes["current_position"] != null

    fun isFullyOpen(s: EntityState): Boolean =
        if (hasPosition(s)) numericPosition(s) == 100.0 else s.state == "open"

    fun isFullyClosed(s: EntityState): Boolean =
        if (hasPosition(s)) numericPosition(s) == 0.0 else s.state == "closed"

    fun canOpen(s: EntityState): Boolean =
        s.state != "unavailable" && (s.attributes["assumed_state"] == true || (!isFullyOpen(s) && s.state != "opening"))

    fun canClose(s: EntityState): Boolean =
        s.state != "unavailable" && (s.attributes["assumed_state"] == true || (!isFullyClosed(s) && s.state != "closing"))

    fun canStop(s: EntityState): Boolean = s.state != "unavailable"

    /** Same uncertainty rule as HA's `ha-entity-toggle` / `hui-valve-open-close-card-feature`: `assumed_state || unknown`. */
    fun isUncertain(s: EntityState): Boolean = truthy(s.attributes["assumed_state"]) || s.state == "unknown"

    /**
     * `valve-position`'s color without a card `color`: `stateColorCss(stateObj)` under
     * `--state-valve-inactive-color: stateColorCss(stateObj, "open")`.
     */
    fun positionColor(tile: TileCardView, s: EntityState): Int {
        val ctx = tile.cardContext
        val open = HaStateColor.of(ctx, s, "open") ?: ctx.theme.activeColor("valve")
        if (s.state == "unavailable" || HaStateActive.of(s)) return HaStateColor.of(ctx, s) ?: open
        val key = s.state.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "_")
        s.deviceClass?.let { dc -> HaStateColor.property(ctx, listOf("state", "valve", dc, key, "color").joinToString("-"))?.let { return it } }
        return HaStateColor.property(ctx, listOf("state", "valve", key, "color").joinToString("-")) ?: open
    }
}

/**
 * HA's `hui-valve-open-close-card-feature` (identical across HA 2026.10, 2026.11, and 2026.12):
 * - For `valve` entities supporting `OPEN` or `CLOSE`.
 * - When `assumed_state` is truthy or `state === "unknown"`: renders an `ha-control-button-group` of
 *   Close (`mdi:valve-closed`), Stop (`mdi:stop`), and Open (`mdi:valve-open`) in HA's exact order,
 *   with active state filled solid (`opacity: 1`) and white icon.
 * - Otherwise: renders an `ha-control-switch` (`mdi:valve-open` / `mdi:valve-closed`) whose toggle
 *   sends `valve.open_valve` or `valve.close_valve`.
 */
internal fun TileCardView.buildValveOpenCloseFeature(entityId: String): View {
    val ctx = cardContext
    fun data() = JSONObject().put("entity_id", entityId)

    // 1. Switch mode (`ha-control-switch`).
    val knob = FrameLayout(ctx.context).apply {
        background = ctx.featureKnobShape()
    }
    val knobIcon = MdiIconView(ctx.context)
    knob.addView(knobIcon, FrameLayout.LayoutParams(ctx.px(20f), ctx.px(20f), Gravity.CENTER))
    val switchTrack = ctx.featureShape()
    var switchChecked = false
    val switchBar = object : MirrorFrameLayout(ctx.context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            knob.layoutParams.width = MeasureSpec.getSize(widthMeasureSpec) / 2
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }.apply {
        background = switchTrack
        isClickable = true
        isFocusable = true
        featureRipple(ctx)
        contentDescription = HaText.ui("ui.card.common.toggle")
        VitroAccess.role(this, A11yRole.SWITCH) { switchChecked }
        addView(knob, FrameLayout.LayoutParams(0, MATCH_PARENT))
    }

    var cancelSwitchGesture: () -> Unit = {}
    var switchGen = 0
    var detached = false

    fun isOpenState(s: EntityState): Boolean =
        s.state == "open" || s.state == "closing" || s.state == "opening"

    fun tintSwitch(s: EntityState) {
        val color = featureColor(s)
        switchTrack.setColor(inkOpacity(color, 0.2f))
        (knob.background as GradientDrawable).setColor(color)
    }

    fun paintSwitch(checked: Boolean, s: EntityState) {
        switchChecked = checked
        tintSwitch(s)
        (knob.layoutParams as FrameLayout.LayoutParams).gravity = if (checked) Gravity.END else Gravity.START
        knob.requestLayout()
        knobIcon.setIcon(if (checked) "mdi:valve-open" else "mdi:valve-closed", Color.WHITE)
        val disabled = s.state == "unavailable"
        if (disabled) cancelSwitchGesture()
        switchBar.alpha = if (disabled) 0.5f else 1f
        switchBar.isEnabled = !disabled
        // Stay clickable while disabled so taps do not fall through to the tile behind it.
        switchBar.isClickable = true
    }

    fun sendSwitch(wantOpen: Boolean) {
        val cur = ctx.store[entityId] ?: return
        if (cur.domain != "valve" || cur.state == "unavailable" || ValveLogic.isUncertain(cur)) return
        if (!supports(cur, ValveLogic.OPEN) && !supports(cur, ValveLogic.CLOSE)) return
        val gen = ++switchGen
        paintSwitch(wantOpen, cur)
        ctx.callServiceThen("valve", if (wantOpen) "open_valve" else "close_valve", data(), null) { ok ->
            if (!ok) {
                ctx.main.post {
                    if (!detached && gen == switchGen) {
                        ctx.store[entityId]?.let { s ->
                            if (!ValveLogic.isUncertain(s)) paintSwitch(isOpenState(s), s)
                        }
                    }
                }
            }
        }
    }

    switchBar.setGuardedClickListener { sendSwitch(!switchChecked) }
    cancelSwitchGesture = installControlSwitchGestures(
        switchBar,
        ctx.dp,
        vertical = false,
        reversed = false,
        tapToken = { ctx.store[entityId]?.let { s -> if (s.state == "unavailable" || ValveLogic.isUncertain(s)) null else isOpenState(s) } },
        onSwipe = ::sendSwitch,
    )
    installControlSwitchKeys(switchBar, vertical = false, reversed = false, arrows = false, isChecked = { switchChecked }, onDirectional = ::sendSwitch)

    renewingSubscription {
        detached = false
        ({
            detached = true
            switchGen++
            cancelSwitchGesture()
        })
    }

    // 2. Uncertain-state button group mode (`ha-control-button-group`: Close, Stop, Open).
    class ValveBtn(val bit: Int, val box: FrameLayout, val icon: MdiIconView, val iconName: String, val label: () -> String)
    val buttonRow = MirrorLinearLayout(ctx.context).apply { orientation = LinearLayout.HORIZONTAL }
    val valveButtons = listOf(
        Triple(ValveLogic.CLOSE, "close_valve", "mdi:valve-closed" to { HaText.ui("ui.card.valve.close_valve") }),
        Triple(ValveLogic.STOP, "stop_valve", "mdi:stop" to { HaText.ui("ui.card.valve.stop_valve") }),
        Triple(ValveLogic.OPEN, "open_valve", "mdi:valve-open" to { HaText.ui("ui.card.valve.open_valve") }),
    ).map { (bit, service, meta) ->
        val (iconName, labelFn) = meta
        val icon = MdiIconView(ctx.context).apply { alpha = 0.95f }
        val box = FrameLayout(ctx.context).apply {
            background = featureFill(ctx)
            featureRipple(ctx)
            isFocusable = true
            VitroAccess.role(this, A11yRole.BUTTON)
            addView(icon, FrameLayout.LayoutParams(ctx.px(20f), ctx.px(20f), Gravity.CENTER))
            setGuardedClickListener { v ->
                if (!v.isEnabled) return@setGuardedClickListener
                val cur = ctx.store[entityId] ?: return@setGuardedClickListener
                if (cur.domain != "valve" || !supports(cur, bit)) return@setGuardedClickListener
                val allowed = when (bit) {
                    ValveLogic.CLOSE -> ValveLogic.canClose(cur)
                    ValveLogic.OPEN -> ValveLogic.canOpen(cur)
                    else -> ValveLogic.canStop(cur)
                }
                if (allowed) ctx.callService("valve", service, data(), null)
            }
            ActionGestures.guardTap(this)
        }
        buttonRow.addView(box, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        ValveBtn(bit, box, icon, iconName, labelFn)
    }

    val holder = FrameLayout(ctx.context).apply {
        addView(switchBar, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(buttonRow, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    featureBinders += PendingFeature { s, colorsOnly ->
        if (colorsOnly && s != null && switchBar.visibility == VISIBLE) {
            tintSwitch(s)
            return@PendingFeature
        }
        if (!colorsOnly) switchGen++
        val supported = s != null &&
            s.domain == "valve" &&
            (supports(s, ValveLogic.OPEN) || supports(s, ValveLogic.CLOSE))
        holder.visibility = if (supported) VISIBLE else GONE
        if (s != null && supported) {
            val isOpen = isOpenState(s)
            val isClosed = s.state == "closed"
            val uncertain = ValveLogic.isUncertain(s)
            if (uncertain) cancelSwitchGesture()
            buttonRow.visibility = if (uncertain) VISIBLE else GONE
            switchBar.visibility = if (uncertain) GONE else VISIBLE
            if (uncertain) {
                val openColor = HaStateColor.of(ctx, s, "open") ?: ctx.theme.activeColor("valve")
                val closedColor = HaStateColor.of(ctx, s, "closed") ?: ctx.theme.stateInactiveColor
                var first = true
                for (b in valveButtons) {
                    val shown = supports(s, b.bit)
                    b.box.visibility = if (shown) VISIBLE else GONE
                    if (!shown) continue
                    b.box.layoutParams = (b.box.layoutParams as LinearLayout.LayoutParams).apply {
                        marginStart = if (first) 0 else ctx.px(12f)
                    }
                    first = false
                    val enabled = when (b.bit) {
                        ValveLogic.CLOSE -> ValveLogic.canClose(s)
                        ValveLogic.OPEN -> ValveLogic.canOpen(s)
                        else -> ValveLogic.canStop(s)
                    }
                    val activeColor = when {
                        b.bit == ValveLogic.CLOSE && isClosed -> closedColor
                        b.bit == ValveLogic.OPEN && isOpen -> openColor
                        else -> null
                    }
                    b.box.contentDescription = b.label()
                    b.box.isEnabled = enabled
                    b.box.isClickable = enabled
                    val fill = b.box.background as GradientDrawable
                    if (activeColor != null) {
                        fill.setColor(activeColor)
                        b.icon.setIcon(b.iconName, Color.WHITE)
                    } else {
                        fill.setColor(inkOpacity(ctx.featureDisabled, 0.2f))
                        b.icon.setIcon(b.iconName, if (enabled) ctx.primaryInk else ctx.featureDisabledText)
                    }
                }
            } else {
                paintSwitch(isOpen, s)
            }
        }
    }

    return holder
}
