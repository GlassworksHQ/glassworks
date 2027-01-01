/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext

/**
 * Native `custom:mushroom-alarm-control-panel-card` (Mushroom 5.3.0): the alarm's state with HA's icon for it, and
 * one button for each of `states:` while disarmed, or a single Disarm button otherwise; without `states` no buttons
 * at all. An unavailable alarm keeps its button, disabled. A button whose service needs a code (arming with
 * `code_arm_required`, disarming with a `code_format`) asks for it first, unless the entity's registry options hold a
 * default code, as Mushroom's `_onTap` does.
 */
class MushroomAlarmControlPanelCardView(ctx: VitroCardContext, config: CardConfig) : MushroomShellCardView(ctx, config) {
    /** `shouldPulse`: the shape fades out and back; made with the first state that has it pulse. */
    internal var pulse: MushroomSpin? = null
        private set
    private val states = stringList(config.raw, "states").filter { it in BUTTON_ICONS }
    private val row = if (states.isNotEmpty()) controlRow() else null
    private val requests = eid?.takeIf { row != null }?.let { id ->
        // Mushroom checks code_arm_required for arming even when there is no code_format.
        AlarmModeRequests(ctx, id, card = true, needsCode = { s, mode ->
            if (mode == "disarmed") AlarmModes.needsCode(s, mode) else s.attributes["code_arm_required"] == true
        }) { s, mode ->
            if (s.state == "disarmed") mode in states else mode == "disarmed"
        }
    }
    // Mushroom has one icon per button, with no label.
    private val armButtons = states.associateWith { st ->
        mushroomButton(BUTTON_ICONS.getValue(st), armName(st)) { requests?.pick(st) }
    }
    private val disarmButton = if (row != null) mushroomButton("mdi:shield-off", haUi("ui.card.alarm_control_panel.disarm", "Disarm")) { requests?.pick("disarmed") } else null

    init {
        row?.let { r ->
            armButtons.values.forEach { addCell(r, it) }
            disarmButton?.let { addCell(r, it) }
        }
        requests?.let { request ->
            renewing { request.followCard() }
            // renderShell handles a missing alarm without calling render.
            observe(checkNotNull(eid)) { request.onState(it) }
        }
        start()
    }

    override fun render(s: EntityState?) {
        val state = s?.state.orEmpty()
        // Mushroom's color for the state ([mushroomAlarmColor]). The icon is HA's for it.
        setShape(MdiIcons.resolveIconName(null, s).takeIf { s != null } ?: "mdi:shield", mushroomAlarmColor(ctx, state), s != null)
        // The pulse is mushroom-shape-icon's: a picture (mushroom-shape-avatar) stands still.
        val pulses = mushroomAlarmPulses(state) && pictureOf(s) == null
        if (pulses && pulse == null) pulse = MushroomSpin(shape, paused).also { it.play(IconMotion.PULSE) }
        pulse?.on = pulses
        setSecondary(s?.formattedState() ?: "…")
        val disarmed = state == "disarmed"
        armButtons.values.forEach { it.visibility = if (disarmed) VISIBLE else GONE }
        disarmButton?.visibility = if (disarmed) GONE else VISIBLE
        // `.disabled=${!isAvailable}`: only an unavailable alarm's button is disabled.
        val enabled = AlarmModes.available(s)
        (armButtons.values + listOfNotNull(disarmButton)).forEach { setMushroomButtonEnabled(it, enabled) }
    }

    override fun onNotFound() {
        pulse?.on = false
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
        /** What TalkBack says of a button that arms: HA's words in another language. In English ours, as HA's "Custom bypass" doesn't say that it arms. */
        fun armName(state: String): String {
            val english = "Arm " + state.removePrefix("armed_").replace('_', ' ')
            return if (HaText.language?.startsWith("en") != false) english else haUi(ARM_KEYS.getValue(state), english)
        }

        val ARM_KEYS = mapOf(
            "armed_home" to "ui.card.alarm_control_panel.arm_home",
            "armed_away" to "ui.card.alarm_control_panel.arm_away",
            "armed_night" to "ui.card.alarm_control_panel.arm_night",
            "armed_vacation" to "ui.card.alarm_control_panel.arm_vacation",
            "armed_custom_bypass" to "ui.card.alarm_control_panel.arm_custom_bypass",
        )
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
