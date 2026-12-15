/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.jsTruthy
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.VitroAccess
import org.json.JSONObject
import kotlin.math.abs

/** more-info-switch, more-info-input_boolean and more-info-siren share ha-state-control-toggle (20261125.1). */
internal object MoreInfoTogglePresenter : MoreInfoPresenter {
    override val domains = setOf("switch", "input_boolean", "siren")
    override val padding = MoreInfoPadding.CONTENT

    override fun mount(host: MoreInfoHost, entityId: String, initial: EntityState?): MoreInfoBinding =
        MoreInfoToggle(host, entityId).also { MoreInfoFlex.mount(host, it) }
}

private class MoreInfoToggle(private val host: MoreInfoHost, private val entityId: String) :
    LinearLayout(host.ctx.context), MoreInfoBinding {
    private val ctx = host.ctx
    private val domain = entityId.substringBefore('.')
    private val siren = domain == "siren"
    private val iconOn = if (siren) "mdi:volume-high" else "mdi:power"
    private val iconOff = if (siren) "mdi:volume-off" else "mdi:power-off"
    private val header = MoreInfoStateHeader(ctx)
    private val control = HaStateControlToggle(host, entityId, iconOn, iconOff)
    private val more = if (!siren) null else HaButton(ctx, accent = false, small = true).apply {
        setLabel(HaText.ui("ui.components.siren.more_controls"))
        setOnGuardedClick {
            if (!host.isDismissed && advanced(ctx.store[entityId])) {
                host.inFrontend(entityId, "info", "More Info: siren tones, volume and duration in Home Assistant")
            }
        }
    }

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        addView(header, MATCH_PARENT, WRAP_CONTENT)
        MoreInfoFlex.addGap(this)
        addView(control, ctx.px(130f), host.controlHeightPx)
        host.onResize { control.layoutParams = control.layoutParams.apply { height = host.controlHeightPx } }
        more?.let { addView(it, LayoutParams(WRAP_CONTENT, ctx.px(32f)).apply { topMargin = ctx.px(24f) }) }
        MoreInfoFlex.addGap(this)
    }

    override fun bind(state: EntityState?) {
        header.bind(state, MoreInfoStateHeader.stateOf(state, ctx.now()))
        control.bind(state)
        more?.visibility = if (advanced(state)) VISIBLE else GONE
    }

    // SirenEntityFeature. Even an empty array is truthy in more-info-siren.
    private fun advanced(state: EntityState?) = state != null &&
        (state.supports(VOLUME or DURATION) || state.supports(TONES) && jsTruthy(state.attributes["available_tones"]))

    private companion object {
        const val TONES = 4
        const val VOLUME = 8
        const val DURATION = 16
    }
}

/** HA's ha-state-control-toggle, shared by switches, helpers, sirens, on/off lights and fans without speeds.
 * Unknown and assumed states use independent commands, including when the requested state is already active.
 */
internal class HaStateControlToggle(
    private val host: MoreInfoHost,
    private val entityId: String,
    private val iconOn: String,
    private val iconOff: String,
) : LinearLayout(host.ctx.context) {
    private val ctx = host.ctx
    private val domain = entityId.substringBefore('.')
    // ha-state-control-toggle._callService routes group commands through homeassistant.
    private val serviceDomain = if (domain == "group") "homeassistant" else domain
    private val toggle = HaControlSwitchView(ctx, iconOn, iconOff)
    private val turnOn = command(true)
    private val turnOff = command(false)
    private val buttons = LinearLayout(context).apply {
        orientation = VERTICAL
        val gap = ctx.px(6f)
        setPadding(gap, gap, gap, gap)
        addView(turnOn, LayoutParams(MATCH_PARENT, 0, 1f).apply { bottomMargin = gap })
        addView(turnOff, LayoutParams(MATCH_PARENT, 0, 1f))
    }

    init {
        orientation = VERTICAL
        addView(toggle, MATCH_PARENT, MATCH_PARENT)
        addView(buttons, MATCH_PARENT, MATCH_PARENT)
        VitroAccess.role(toggle, A11yRole.SWITCH) { ctx.store[entityId]?.state == "on" }
        toggle.onToggle = { on ->
            val state = ctx.store[entityId]
            if (isShown && !host.isDismissed && state != null && state.state != "unavailable" && !explicit(state)) {
                host.optimisticToggle(entityId, serviceDomain, on)
            }
        }
        toggle.setOnKeyListener { _, key, event ->
            if (key == KeyEvent.KEYCODE_ENTER || key == KeyEvent.KEYCODE_SPACE) {
                if (event.action == KeyEvent.ACTION_DOWN) toggle.performClick()
                return@setOnKeyListener true
            }
            if (key != KeyEvent.KEYCODE_DPAD_UP && key != KeyEvent.KEYCODE_DPAD_DOWN) return@setOnKeyListener false
            val on = key == KeyEvent.KEYCODE_DPAD_UP
            if (event.action == KeyEvent.ACTION_DOWN && on != (ctx.store[entityId]?.state == "on")) toggle.onToggle?.invoke(on)
            true
        }
        gestures()
    }

    // ha-control-switch uses Hammer's vertical Swipe, Tap and Press (on release). A swipe sets a direction even when already there.
    private fun gestures() {
        var x = 0f
        var y = 0f
        var single = false
        toggle.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    view.parent.requestDisallowInterceptTouchEvent(true)
                    single = true
                    x = event.x
                    y = event.y
                }
                MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> single = false
                MotionEvent.ACTION_UP -> {
                    if (!single) return@setOnTouchListener true
                    val dx = abs(event.x - x)
                    val dy = event.y - y
                    val elapsed = event.eventTime - event.downTime
                    if (abs(dy) > dx && abs(dy) > 10 * ctx.dp && abs(dy) > 0.3f * elapsed * ctx.dp) {
                        toggle.onToggle?.invoke(dy < 0)
                    } else if (dx < 9 * ctx.dp && abs(dy) < 9 * ctx.dp) {
                        view.performClick()
                    }
                }
            }
            true
        }
    }

    private fun command(on: Boolean): HaControlButton {
        val label = HaText.ui(if (on) "ui.card.common.turn_on" else "ui.card.common.turn_off")
        return HaControlButton(ctx, if (on) iconOn else iconOff, label, 36f, 24f).apply {
            setOnGuardedClick {
                val state = ctx.store[entityId] ?: return@setOnGuardedClick
                if (!isShown || host.isDismissed || state.state == "unavailable" || !explicit(state)) return@setOnGuardedClick
                ctx.callService(serviceDomain, if (on) "turn_on" else "turn_off", JSONObject().put("entity_id", entityId), null)
            }
        }
    }

    fun bind(state: EntityState?) {
        val pair = state != null && explicit(state)
        val enabled = state != null && state.state != "unavailable"
        toggle.visibility = if (pair) GONE else VISIBLE
        buttons.visibility = if (pair) VISIBLE else GONE
        val on = state?.let { HaStateColor.of(ctx, it, "on") } ?: ctx.theme.activeColor(domain)
        val off = state?.let { HaStateColor.of(ctx, it, "off") } ?: disabledColor(ctx)
        toggle.bind(state?.state == "on", on, off, enabled)
        turnOn.isEnabled = enabled
        turnOff.isEnabled = enabled
        turnOn.setActiveColor(on.takeIf { state?.state == "on" })
        turnOff.setActiveColor(off.takeIf { state?.state == "off" })
    }

    private fun explicit(state: EntityState) = state.state == "unknown" || jsTruthy(state.attributes["assumed_state"])
}
