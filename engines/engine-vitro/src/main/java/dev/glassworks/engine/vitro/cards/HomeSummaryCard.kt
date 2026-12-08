/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.HomeSummaries
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.bindHoldAction
import dev.glassworks.engine.vitro.ui.setGuardedClickListener

/**
 * HA 2026's `home-summary` card (`hui-home-summary-card.ts`), the summaries of HA's Home dashboard: a tile of the
 * summary's icon in its color (`HOME_SUMMARIES_ICONS`, `_COLORS`), its label ([HomeSummaries.label]) and what it says
 * of the home now ([HomeSummaries.state]), worked out again as states and HA's registries change. The `alerts`
 * summary washes the card in its red at 30% (`ha-card.alert::before`). The whole card runs its actions, and is a
 * button only when it has one. `energy` goes to HA's frontend (native-options.json).
 */
class HomeSummaryCardView(ctx: VitroCardContext, private val config: CardConfig) :
    HaTileLikeCardView(ctx, config.raw.optBoolean("vertical", false)) {
    private val raw = config.raw
    private val summary = raw.optString("summary", "")
    private val alerts = HomeSummaries.alertEntities(raw.optJSONArray("alert_entities"))
    private val label = HomeSummaries.label(summary) { HaText.ui(it) }

    init {
        val color = HaStateColor.cssColor(ctx, HomeSummaries.COLORS[summary]) ?: ctx.theme.secondaryTextColor
        // A summary HA doesn't know (none set) has no icon (`HOME_SUMMARIES_ICONS[summary]` is undefined): its place stays.
        val icon = HomeSummaries.ICONS[summary]
        if (icon != null) paintIcon(icon, color, withDisc = false) else iconView.visibility = INVISIBLE
        if (summary == "alerts") {
            // `ha-card.alert::before { inset: 0; background-color: var(--ha-alert-color); opacity: 0.3 }`.
            val border = borderPx(ctx.theme.cardBorderWidthDp, ctx.dp)
            val wash = GradientDrawable().apply {
                cornerRadius = (ctx.theme.cardBorderRadiusDp * ctx.dp - border).coerceAtLeast(0f)
                setColor(color)
            }
            addView(View(ctx.context).apply { background = wash; alpha = 0.3f; isClickable = false; isFocusable = false }, 0,
                LayoutParams(MATCH_PARENT, MATCH_PARENT).apply { setMargins(border, border, border, border) })
        }
        val tap = ActionConfig.parse(raw.optJSONObject("tap_action"), "none")
        val hold = ActionConfig.parse(raw.optJSONObject("hold_action"), "none")
        val doubleTap = ActionConfig.doubleTap(raw)
        if (tap.action != "none" || hold.action != "none" || doubleTap != null) {
            isClickable = true
            applyHaRipple(this, ctx.theme.cardBorderRadiusDp * ctx.dp, ctx.theme.dark)
            setGuardedClickListener { ctx.performAction(tap, null) }
            bindHoldAction(hold, null)
            bindDoubleTapAction(doubleTap, null)
            VitroAccess.role(this, A11yRole.BUTTON)
        }
        // Subscribed before the first read, so a change between the two isn't missed: it queues a render.
        // Any state it counts: queued as an entity's change is, so a hidden card waits and a burst renders once.
        observeAny(::concerns) { render() }
        // HA's registries (areas, hidden entities, categories) land after the states: the store renotifies then.
        // Its first call is the card's first render, after the subscription above.
        observe(EntityStore.DISPLAY_KEY) { render() }
    }

    /**
     * Whether a change to [entityId] can change what [HomeSummaries.state] says: the entities it reads, no others (a
     * summary that says nothing of the states, energy's or an unknown one, none). The registries changing is
     * [EntityStore.DISPLAY_KEY]'s.
     */
    private fun concerns(entityId: String): Boolean = when (summary) {
        "light" -> entityId.startsWith("light.")
        "media_players" -> entityId.startsWith("media_player.")
        "persons" -> entityId.startsWith("person.")
        // Each area's temperature sensor.
        "climate" -> HaDisplay.areas.values.any { it.temperatureEntityId == entityId }
        "maintenance" -> entityId.startsWith("sensor.") || entityId.startsWith("binary_sensor.")
        "alerts" -> alerts.any { it.entity == entityId }
        // The locks and alarm panels it counts, and the alert entities its warnings come from.
        "security" -> entityId.startsWith("lock.") || entityId.startsWith("alarm_control_panel.") || alerts.any { it.entity == entityId }
        else -> false
    }

    private fun render() {
        val src = HomeSummaries.Sources(ctx.store.ordered(), HaDisplay.registry, HaDisplay.areas.values)
        afterRead?.invoke()
        val state = HomeSummaries.state(
            summary, alerts, src,
            localize = { key, count -> if (count == null) HaText.ui(key) else HaText.ui(key, "count" to count) },
            formatDegrees = { HaFormat.formatNumber(it, options = HaFormat.NumberOptions(1, 1)) },
        )
        // ha-tile-info draws no secondary line for an empty one.
        setLines(label, state.ifEmpty { null })
        // Read out as it's drawn: the label and what it says of the home ("Lights, 2 on"), kept up with it.
        contentDescription = listOf(label, state).filter { it.isNotEmpty() }.joinToString(", ")
    }

    internal companion object {
        /** Tests: runs once each render has read the store, as a change arriving just after the read would. */
        @Volatile var afterRead: (() -> Unit)? = null
    }
}

internal object HomeSummaryCardSpec : CardSpec(
    type = "home-summary",
    build = { HomeSummaryCardView(ctx, card) },
    // `getCardSize`: 1, 2 vertical.
    masonry = MasonrySize.Static { if (raw.optBoolean("vertical", false)) 2 else 1 },
    // `getGridOptions`: 6 columns, a row (two vertical), at least 6 columns (3 vertical) and its rows.
    gridDefaults = { HaGridSize(6, if (raw.optBoolean("vertical", false)) 2 else 1) },
    gridMinimums = { if (raw.optBoolean("vertical", false)) HaGridSize(3, 2) else HaGridSize(6, 1) },
)
