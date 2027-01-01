/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.widget.FrameLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.i18n.Catalog

private val T = Catalog("vitro")

/**
 * Native `custom:mushroom-vacuum-card` (Mushroom 5.3.0): the state under the name, and the buttons of `commands:` the
 * vacuum has ([BUTTONS]), in Mushroom's order whatever the config's.
 */
class MushroomVacuumCardView(ctx: VitroCardContext, config: CardConfig) : MushroomShellCardView(ctx, config) {
    /**
     * One of `VACUUM_BUTTONS` (`controls/vacuum-commands-control.ts`): shown for its command when the vacuum has all of
     * [needs] and none of [without], in the states [shown] says, and disabled in those [dead] says.
     */
    private class Command(
        val command: String,
        val icon: String,
        val service: String,
        val label: () -> String,
        val needs: Int,
        val without: Int = 0,
        val shown: (EntityState) -> Boolean = { true },
        val dead: (EntityState) -> Boolean = { false },
    )

    private val iconAnimation = config.raw.optBoolean("icon_animation", false)

    private val buttons: List<Pair<Command, FrameLayout>> = stringList(config.raw, "commands").let { commands ->
        BUTTONS.filter { it.command in commands }.map { c -> c to mushroomButton(c.icon, c.label()) { call("vacuum", c.service) } }
    }

    init {
        if (buttons.isNotEmpty()) controlRow().let { row -> buttons.forEach { (_, b) -> addCell(row, b) } }
        start()
    }

    override fun render(s: EntityState?) {
        // Mushroom: HA's icon for the entity (its own `icon` first), teal (--rgb-state-vacuum) while active, the
        // disabled look otherwise; HA's state label under the name ("Docked").
        val icon = MdiIcons.resolveIconName(null, s).takeIf { s != null } ?: "mdi:robot-vacuum"
        if (s != null && mushroomActive(s)) setShape(icon, mushroomVacuumColor(ctx), true) else setShapeDisabled(icon)
        // Mushroom's stylesheet gives the `cleaning` class the `returning` motion and `returning` none (vacuum-card.ts, a
        // slip: `.cleaning` stands there twice). Here each state has the motion Mushroom made for it.
        moveIcon(when {
            !iconAnimation || s == null -> null
            cleaning(s) -> IconMotion.CLEANING
            s.state == "returning" -> IconMotion.RETURNING
            else -> null
        })
        setSecondary(s?.formattedState() ?: "…")
        for ((c, button) in buttons) {
            val shown = s != null && (c.needs == 0 || supportsAll(s, c.needs)) && !supports(s, c.without) && c.shown(s)
            button.visibility = if (shown) VISIBLE else GONE
            if (s != null) setMushroomButtonEnabled(button, s.state != "unavailable" && !c.dead(s))
        }
        // Mushroom's `isCommandsControlVisible`: with no button to show, no actions block at all. Shown empty, its 12 px
        // bottom padding took the height the state item centers in, and cut the state line ("Docked") at the card's edge.
        controls.visibility = if (buttons.any { it.second.visibility == VISIBLE }) VISIBLE else GONE
    }

    private companion object {
        /** `VacuumEntityFeature`. */
        const val TURN_ON = 1
        const val TURN_OFF = 2
        const val PAUSE = 4
        const val STOP = 8
        const val RETURN_HOME = 16
        const val LOCATE = 512
        const val CLEAN_SPOT = 1024
        const val START = 8192

        fun supportsAll(s: EntityState, bits: Int) = ((s.attributes["supported_features"] as? Number)?.toInt() ?: 0) and bits == bits

        fun cleaning(s: EntityState) = s.state == "cleaning" || s.state == "on"

        private val power = { T("vitro.power") }
        private val play = { haUi("ui.dialogs.more_info_control.vacuum.start", "Start") }

        val BUTTONS = listOf(
            Command("on_off", "mdi:power", "turn_on", power, TURN_ON, shown = { !mushroomActive(it) }),
            Command("on_off", "mdi:power", "turn_off", power, TURN_OFF, shown = { mushroomActive(it) }),
            Command("start_pause", "mdi:play", "start", play, START, shown = { !cleaning(it) }),
            Command("start_pause", "mdi:pause", "pause", { haUi("ui.dialogs.more_info_control.vacuum.pause", "Pause") }, START or PAUSE, shown = { cleaning(it) }),
            // A vacuum that can't start has one button for both.
            Command("start_pause", "mdi:play-pause", "start_pause", play, PAUSE, without = START),
            Command("stop", "mdi:stop", "stop", { haUi("ui.dialogs.more_info_control.vacuum.stop", "Stop") }, STOP, dead = { it.state in setOf("docked", "off", "idle", "returning") }),
            Command("clean_spot", "mdi:target-variant", "clean_spot", { haUi("ui.dialogs.more_info_control.vacuum.clean_spot", "Clean spot") }, CLEAN_SPOT),
            Command("locate", "mdi:map-marker", "locate", { haUi("ui.dialogs.more_info_control.vacuum.locate", "Locate") }, LOCATE, dead = { it.state == "returning" }),
            Command("return_home", "mdi:home-map-marker", "return_to_base", { haUi("ui.dialogs.more_info_control.vacuum.return_home", "Return home") }, RETURN_HOME),
        )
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
