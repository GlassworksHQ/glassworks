/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext

/**
 * Native `custom:mushroom-vacuum-card`: status and battery, with a button per `commands:` entry (`on_off`,
 * `start_pause`, `stop`, `locate`, `clean_spot`, `return_home`).
 */
class MushroomVacuumCardView(ctx: VitroCardContext, config: CardConfig) : MushroomShellCardView(ctx, config) {
    private val commands = stringList(config.raw, "commands").distinct()
    private val startPauseIcon = MdiIconView(ctx.context)
    private var startPause: View? = null

    init {
        if (commands.isNotEmpty()) {
            val row = controlRow()
            for (c in commands) when (c) {
                "on_off" -> addCell(row, mushroomButton("mdi:power", "Power") {
                    call("vacuum", if (current()?.state == "off") "turn_on" else "turn_off")
                })
                "start_pause" -> addCell(row, mushroomButton("mdi:play", "Start") {
                    call("vacuum", if (current()?.state == "cleaning") "pause" else "start")
                }.also { b ->
                    b.removeAllViews()
                    b.addView(startPauseIcon, FrameLayout.LayoutParams(controlIconPx, controlIconPx, Gravity.CENTER))
                    startPause = b
                })
                "stop" -> addCell(row, mushroomButton("mdi:stop", "Stop") { call("vacuum", "stop") })
                "locate" -> addCell(row, mushroomButton("mdi:map-marker", "Locate") { call("vacuum", "locate") })
                "clean_spot" -> addCell(row, mushroomButton(iconOr("mdi:target-variant", "mdi:broom"), "Clean spot") { call("vacuum", "clean_spot") })
                "return_home" -> addCell(row, mushroomButton("mdi:home-map-marker".let { iconOr(it, "mdi:home") }, "Return home") {
                    call("vacuum", "return_to_base")
                })
            }
        }
        start()
    }

    private fun current(): EntityState? = eid?.let { ctx.store[it] }

    override fun render(s: EntityState?) {
        val active = s?.isActive == true
        // Mushroom: HA's icon for the entity (its own `icon` first), teal (--rgb-state-vacuum) while active, the
        // disabled look otherwise; HA's state label under the name ("Docked").
        val icon = MdiIcons.resolveIconName(null, s).takeIf { s != null } ?: "mdi:robot-vacuum"
        if (active) setShape(icon, TEAL, true) else setShapeDisabled(icon)
        setSecondary(s?.formattedState() ?: "…")
        val cleaning = s?.state == "cleaning"
        startPauseIcon.setIcon(if (cleaning) "mdi:pause" else "mdi:play", ctx.theme.primaryTextColor)
        startPause?.contentDescription = if (cleaning) "Pause" else "Start"
        // Mushroom's `isCommandsControlVisible`: no `commands`, no actions block at all. Shown empty, its 12 px bottom
        // padding took the height the state item centers in, and cut the state line ("Docked") at the card's edge.
        controls.visibility = if (commands.isEmpty() || s == null || s.isUnavailable) GONE else VISIBLE
    }

    private companion object {
        val TEAL = 0xFF009688.toInt()
    }
}

// ---------------------------------------------------------------------------------------------------------------
// custom:mushroom-humidifier-card
// ---------------------------------------------------------------------------------------------------------------

internal object MushroomVacuumCardSpec : CardSpec(
    type = "custom:mushroom-vacuum-card",
    build = { MushroomVacuumCardView(ctx, card) },
    masonry = MushroomBaseSizes.MASONRY,
    gridMinimums = MushroomBaseSizes.GRID_MINIMUMS,
    gridDefaults = MushroomBaseSizes.GRID_DEFAULTS,
    emptyWithoutEntity = true,
)
