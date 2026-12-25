/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.OpenWindows
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject

/**
 * Native `custom:mushroom-alarm-control-panel-card` (Mushroom 5.3.0): the alarm's state with HA's icon for it, and
 * one button for each of `states:` while disarmed, or a single Disarm button otherwise; without `states` no buttons
 * at all. An unavailable alarm keeps its button, disabled. A button whose service needs a code (arming with
 * `code_arm_required`, disarming with a `code_format`) asks for it first, unless the entity's registry options hold a
 * default code, as Mushroom's `_onTap` does.
 */
class MushroomAlarmControlPanelCardView(ctx: VitroCardContext, config: CardConfig) : MushroomShellCardView(ctx, config) {
    /** `shouldPulse`: the shape fades out and back; made with the first state that has it pulse. */
    internal var pulse: MushroomPulse? = null
        private set
    private val states = stringList(config.raw, "states").filter { it in BUTTON_ICONS }
    private val row = if (states.isNotEmpty()) controlRow() else null
    // Mushroom's buttons: one icon each (its `_n` map), no label.
    private val armButtons = states.associateWith { st ->
        mushroomButton(BUTTON_ICONS.getValue(st), "Arm " + st.removePrefix("armed_").replace('_', ' ')) { tap(st) }
    }
    private val disarmButton = if (row != null) mushroomButton("mdi:shield-off", "Disarm") { tap("disarmed") } else null

    init {
        row?.let { r ->
            armButtons.values.forEach { addCell(r, it) }
            disarmButton?.let { addCell(r, it) }
        }
        start()
    }

    /** Mushroom's `_onTap`: the mode's service, with a code when the alarm needs one and has no default code. */
    private fun tap(mode: String) {
        val id = eid ?: return
        val s = ctx.store[id] ?: return
        val service = if (mode == "disarmed") "alarm_disarm" else "alarm_${mode.replace("armed_", "arm_")}"
        fun send(code: String?) {
            val data = JSONObject().put("entity_id", id)
            if (code != null) data.put("code", code)
            ctx.callService("alarm_control_panel", service, data, null)
        }
        val disarm = mode == "disarmed"
        val needsCode = if (disarm) s.attributes["code_format"] != null else s.attributes["code_arm_required"] == true
        if (!needsCode) return send(null)
        val home = HaConfirmDialog.home
        val over = OpenWindows.spot(ctx.context)
        ctx.callWs(JSONObject().put("type", "config/entity_registry/get").put("entity_id", id)) { ok, result, _ ->
            val defaultCode = (result as? JSONObject)?.optJSONObject("options")?.optJSONObject("alarm_control_panel")
                ?.opt("default_code")?.takeIf { ok && it != JSONObject.NULL && it.toString().isNotEmpty() }
            ctx.main.post {
                // Another Home Assistant or sign-in since: the press was for the last one's alarm (#3934).
                if (home != HaConfirmDialog.home) return@post
                if (defaultCode != null) send(null)
                else HaCodeDialog.ask(
                    ctx,
                    codeFormat = s.attributes["code_format"]?.toString(),
                    title = if (disarm) HaText.ui("ui.card.alarm_control_panel.disarm") else HaText.ui("ui.card.alarm_control_panel.arm"),
                    over = over,
                ) { code -> send(code) }
            }
        }
    }

    override fun render(s: EntityState?) {
        val state = s?.state.orEmpty()
        // Mushroom's color for the state ([mushroomAlarmColor]). The icon is HA's for it.
        setShape(MdiIcons.resolveIconName(null, s).takeIf { s != null } ?: "mdi:shield", mushroomAlarmColor(ctx, state), s != null)
        val pulses = mushroomAlarmPulses(state)
        if (pulses && pulse == null) pulse = MushroomPulse(shape)
        pulse?.on = pulses
        setSecondary(s?.formattedState() ?: "…")
        val disarmed = state == "disarmed"
        armButtons.values.forEach { it.visibility = if (disarmed) VISIBLE else GONE }
        disarmButton?.visibility = if (disarmed) GONE else VISIBLE
        // `.disabled=${!isAvailable}`: only an unavailable alarm's button is disabled.
        val enabled = state != "unavailable"
        (armButtons.values + listOfNotNull(disarmButton)).forEach { setMushroomButtonEnabled(it, enabled) }
    }

    override fun onPausedChanged(paused: Boolean) {
        super.onPausedChanged(paused)
        pulse?.paused = paused
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        pulse?.sync()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        pulse?.sync()
    }

    private companion object {
        val BUTTON_ICONS = mapOf(
            "armed_home" to "mdi:home",
            "armed_away" to "mdi:lock",
            "armed_night" to "mdi:moon-waning-crescent",
            "armed_vacation" to "mdi:airplane",
            "armed_custom_bypass" to "mdi:shield",
        )
    }
}

// ---------------------------------------------------------------------------------------------------------------
// custom:mushroom-vacuum-card
// ---------------------------------------------------------------------------------------------------------------

internal object MushroomAlarmControlPanelCardSpec : CardSpec(
    type = "custom:mushroom-alarm-control-panel-card",
    build = { MushroomAlarmControlPanelCardView(ctx, card) },
    masonry = MushroomBaseSizes.MASONRY,
    gridMinimums = MushroomBaseSizes.GRID_MINIMUMS,
    gridDefaults = MushroomBaseSizes.GRID_DEFAULTS,
    emptyWithoutEntity = true,
)
