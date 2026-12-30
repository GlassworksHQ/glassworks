/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.Gravity
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.MoreInfoKind
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.jsTruthy
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.VitroAccess
import org.json.JSONObject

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
                host.inFrontend(entityId, MoreInfoKind.SIREN_CONTROLS.key, "More Info: siren tones, volume and duration in Home Assistant")
            }
        }
    }

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        addView(header, MATCH_PARENT, WRAP_CONTENT)
        MoreInfoFlex.addGap(this)
        addView(control, MATCH_PARENT, host.controlHeightPx)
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
) : ViewGroup(host.ctx.context) {
    private val ctx = host.ctx
    private val domain = entityId.substringBefore('.')
    // ha-state-control-toggle._callService routes group commands through homeassistant.
    private val serviceDomain = if (domain == "group") "homeassistant" else domain
    private val cover = domain == "cover"
    private val onState = if (cover) "open" else "on"
    private val offState = if (cover) "closed" else "off"

    // ha-state-control-cover-toggle keeps the switch up while moving in either direction.
    private fun checked(state: EntityState?) = state?.state == onState ||
        cover && (state?.state == "opening" || state?.state == "closing")

    /**
     * ha-control-switch flips itself before HA answers, and a cover's reported position stays "on" all the way down.
     * So the asked position shows, and the next tap flips that, until what HA reports changes sides.
     */
    private var asked: Boolean? = null
    private var reported: Boolean? = null
    private var askedCount = 0

    /** The cover was seen moving the way that was asked. From then on, any other way or end is its own. */
    private var askedMoves = false

    /** What the cover did when a later tap turned a request around: left from the request before, so no answer yet. */
    private var leftover: EntityState? = null

    private fun shown(state: EntityState?) = asked ?: checked(state)

    private fun askCover(on: Boolean) {
        leftover = if (asked != null) ctx.store[entityId] else null
        askedMoves = false
        asked = on
        val count = ++askedCount
        bind(ctx.store[entityId])
        ctx.callServiceThen("cover", if (on) "open_cover" else "close_cover", JSONObject().put("entity_id", entityId), null) { ok ->
            // HA leaves a refused switch where it was put. Ours goes back, unless a later tap asked again.
            if (!ok && count == askedCount && !host.isDismissed) {
                asked = null
                bind(ctx.store[entityId])
            }
        }
    }

    /**
     * A garage door that hits something opens again by itself, and `closing`, `opening` and `open` are all "on". HA's
     * switch then keeps saying closed. A state from before the asked movement can still arrive late and changes nothing.
     */
    private fun followAsked(state: EntityState?) {
        val on = asked ?: return
        if (state === leftover) return
        when (state?.state) {
            if (on) "opening" else "closing" -> askedMoves = true
            if (on) onState else offState -> Unit
            else -> if (askedMoves) asked = null
        }
    }

    private fun send(on: Boolean) {
        val service = if (cover) {
            if (on) "open_cover" else "close_cover"
        } else if (on) "turn_on" else "turn_off"
        ctx.callService(serviceDomain, service, JSONObject().put("entity_id", entityId), null)
    }
    private val toggle = HaControlSwitchView(ctx, iconOn, iconOff)
    private val turnOn = command(true)
    private val turnOff = command(false)
    private val track = ctx.px(130f)
    private val gap = ctx.px(6f)
    private val cancelSwitchGesture: () -> Unit

    init {
        addView(toggle)
        addView(turnOn)
        addView(turnOff)
        VitroAccess.role(toggle, A11yRole.SWITCH) { shown(ctx.store[entityId]) }
        toggle.onToggle = { on ->
            val state = ctx.store[entityId]
            if (isShown && !host.isDismissed && state != null && state.state != "unavailable" && !isExplicitToggle(state)) {
                if (cover) askCover(on) else host.optimisticToggle(entityId, serviceDomain, on)
            }
        }
        installControlSwitchKeys(
            toggle,
            vertical = true,
            reversed = true,
            arrows = true,
            isChecked = { shown(ctx.store[entityId]) },
        ) { on -> toggle.onToggle?.invoke(on) }
        cancelSwitchGesture = installControlSwitchGestures(
            toggle,
            ctx.dp,
            vertical = true,
            reversed = true,
            tapToken = { shown(ctx.store[entityId]) },
        ) { on ->
            toggle.onToggle?.invoke(on)
        }
    }

    // state-control-styles.ts: center the 130px column, then snap its edges and the
    // flex split independently. Android weights give an odd pixel to the last button.
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        fun exact(px: Int) = MeasureSpec.makeMeasureSpec(px.coerceAtLeast(0), MeasureSpec.EXACTLY)
        if (toggle.visibility == VISIBLE) {
            toggle.measure(exact(track), exact(measuredHeight))
        } else {
            val width = exact(track - 2 * gap)
            val available = measuredHeight - 3 * gap
            turnOn.measure(width, exact((available + 1) / 2))
            turnOff.measure(width, exact(available / 2))
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val x = Math.round((width - track) / 2f)
        if (toggle.visibility == VISIBLE) {
            toggle.layout(x, 0, x + track, height)
        } else {
            val half = (height - 3 * gap) / 2f
            place(turnOn, x + gap, gap, gap + half / 2)
            place(turnOff, x + gap, height - gap - turnOff.measuredHeight, height - gap - half / 2)
        }
    }

    // Center the SVG in the original flex box, before rounding the button's own bounds.
    private fun place(button: HaControlButton, x: Int, y: Int, center: Float) {
        button.layout(x, y, x + button.measuredWidth, y + button.measuredHeight)
        val icon = button.iconView
        icon.offsetTopAndBottom(Math.round(center - icon.height / 2f) - y - icon.top)
    }

    private fun command(on: Boolean): HaControlButton {
        val label = if (cover) HaText.ui(if (on) "ui.card.cover.open_cover" else "ui.card.cover.close_cover")
            else HaText.ui(if (on) "ui.card.common.turn_on" else "ui.card.common.turn_off")
        return HaControlButton(ctx, if (on) iconOn else iconOff, label, 36f, 24f).apply {
            setOnGuardedClick {
                val state = ctx.store[entityId] ?: return@setOnGuardedClick
                if (!isShown || host.isDismissed || state.state == "unavailable" || !isExplicitToggle(state)) return@setOnGuardedClick
                send(on)
            }
        }
    }

    fun bind(state: EntityState?) {
        val pair = state != null && isExplicitToggle(state)
        val enabled = state != null && state.state != "unavailable"
        if (!enabled || pair) cancelSwitchGesture()
        val isOn = checked(state)
        if (isOn != reported || !enabled || pair) asked = null
        reported = isOn
        followAsked(state)
        toggle.visibility = if (pair) GONE else VISIBLE
        turnOn.visibility = if (pair) VISIBLE else GONE
        turnOff.visibility = turnOn.visibility
        val on = state?.let { HaStateColor.of(ctx, it, onState) } ?: ctx.theme.activeColor(domain)
        val off = state?.let { HaStateColor.of(ctx, it, offState) } ?: disabledColor(ctx)
        if (cover) toggle.contentDescription = if (shown(state)) turnOff.contentDescription else turnOn.contentDescription
        toggle.bind(shown(state), on, off, enabled)
        turnOn.isEnabled = enabled
        turnOff.isEnabled = enabled
        turnOn.setActiveColor(on.takeIf { isOn })
        turnOff.setActiveColor(off.takeIf { state?.state == offState })
    }
}
