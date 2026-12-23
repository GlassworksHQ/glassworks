/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.truthyText
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt
import dev.glassworks.engine.vitro.ui.HaGridSize

/**
 * HA 2026's `toggle-group` card (`hui-toggle-group-card`): no card surface, the power icon (on its disc, in the first
 * on entity's state color or the card's `color`, else `--state-inactive-color`) turns all its entities on when none is
 * on, else all off, in one call to the first entity's domain; the title (or the count) and the count under it.
 */
class ToggleGroupCardView(ctx: VitroCardContext, private val config: CardConfig) :
    HaTileLikeCardView(ctx, config.raw.optBoolean("vertical", false)) {
    private val entities: List<String> = config.raw.optJSONArray("entities")?.let { arr ->
        (0 until arr.length()).mapNotNull { i ->
            when (val e = arr.opt(i)) {
                is String -> e.takeIf { it.isNotBlank() }
                is JSONObject -> e.truthyText("entity")
                else -> null
            }
        }
    }.orEmpty()

    // Its row's margins lay the container out (below), so its lines keep the box the row gives them.
    override val containerLinesExact: Boolean get() = false

    init {
        // `background: none; border: none; box-shadow: none`. The tile container still sits a `--ha-card-border-width`
        // out from the card's edges (`margin: calc(-1 * var(--ha-card-border-width, 1px))`), the border gone or not.
        dropSurface()
        elevation = 0f
        val out = -(ctx.theme.cardBorderWidthDp * ctx.dp).roundToInt()
        (row.layoutParams as LayoutParams).setMargins(out, out, out, out)
        iconFrame.isClickable = true
        applyHaRipple(iconFrame, 999f, ctx.theme.dark)
        VitroAccess.role(iconFrame, A11yRole.BUTTON)
        iconFrame.setGuardedClickListener { toggle() }
        entities.distinct().forEach { id -> observe(id) { render() } }
        render()
    }

    private fun onEntities(): List<EntityState> = entities.mapNotNull { ctx.store[it] }.filter { it.isActive }

    private fun render() {
        val on = onEntities()
        val total = entities.size
        val label = when (on.size) {
            0 -> haUi("ui.card.toggle-group.all_off", "All off")
            total -> haUi("ui.card.toggle-group.all_on", "All on")
            else -> haUi("ui.card.toggle-group.some_on", "{on_count} of {total_count} on", "on_count" to on.size, "total_count" to total)
        }
        val title = config.raw.truthyText("title")
        setLines(title ?: label, if (title != null) label else null)
        val color = if (on.isEmpty()) null else HaStateColor.cssColor(ctx, config.raw.truthyText("color"))
            ?: HaStateColor.of(ctx, on.first())
        paintIcon("mdi:power", color ?: ctx.theme.stateInactiveColor, withDisc = true)
        val turnOn = on.isEmpty()
        iconFrame.contentDescription = when {
            title != null -> EntityRowSupport.turnLabel(title, turnOn)
            else -> if (turnOn) haUi("ui.card.toggle-group.turn_all_on", "Turn all on") else haUi("ui.card.toggle-group.turn_all_off", "Turn all off")
        }
    }

    private fun toggle() {
        val first = entities.firstOrNull() ?: return
        val domain = first.substringBefore('.')
        val service = toggleAction(domain, onEntities().isEmpty())
        ctx.callService(domain, service, JSONObject().put("entity_id", JSONArray(entities)), null)
    }

    companion object {
        /** HA's `getToggleAction`: the domain's own on and off services, else `turn_on` / `turn_off`. */
        fun toggleAction(domain: String, on: Boolean): String {
            val special = mapOf(
                "button" to ("press" to null), "input_button" to ("press" to null), "scene" to ("turn_on" to null),
                "cover" to ("open_cover" to "close_cover"), "lock" to ("unlock" to "lock"),
                "valve" to ("open_valve" to "close_valve"),
            )[domain]
            return if (special != null) (if (on) special.first else special.second ?: special.first) else if (on) "turn_on" else "turn_off"
        }

        /**
         * HA's `turnOnOffEntities` (the entities card's header switch): the calls that turn [states] [on], leaving out what is
         * already, each a domain, its service and the ids. All in one `homeassistant` call but those whose domain has a
         * command of its own: a valve isn't turned on, it's opened.
         */
        fun callsFor(states: List<EntityState>, on: Boolean): List<Triple<String, String, List<String>>> =
            states.filter { (it.state in STATES_OFF) == on }
                .groupBy({ if (toggleAction(it.domain, true) != "turn_on") it.domain else "homeassistant" }, { it.entityId })
                .map { (domain, ids) -> Triple(domain, toggleAction(domain, on), ids) }

        private val STATES_OFF = setOf("closed", "locked", "off")
    }
}

// ---------------------------------------------------------------------------------------------
// shortcut
// ---------------------------------------------------------------------------------------------

internal object ToggleGroupCardSpec : CardSpec(
    type = "toggle-group",
    build = {
        if ((card.raw.optJSONArray("entities")?.length() ?: 0) > 0) ToggleGroupCardView(ctx, card)
            else HaErrorCardView(ctx, "Entities are required")
    },
    masonry = MasonrySize.Static { if (raw.optBoolean("vertical", false)) 2 else 1 },
    // hui-toggle-group-card, hui-shortcut-card, hui-alert-card: one row, two vertical.
    gridDefaults = { HaGridSize(6, if (raw.optBoolean("vertical", false)) 2 else 1) },
    // hui-toggle-group-card's `getGridOptions`: at least 6 columns and a row, or 3 and two vertical.
    gridMinimums = { if (raw.optBoolean("vertical", false)) HaGridSize(3, 2) else HaGridSize(6, 1) },
    // Its own `ha-card { height: 100% }`, which a card pinned with card-mod's `position: fixed` resolves against the
    // viewport (a grid cell already stretches every card).
    fullHeight = true,
)
