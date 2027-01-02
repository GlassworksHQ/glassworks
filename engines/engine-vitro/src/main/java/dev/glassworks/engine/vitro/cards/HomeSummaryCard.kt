/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.HomeOverviewRead
import dev.glassworks.engine.vitro.energy.EnergyData
import dev.glassworks.engine.vitro.energy.EnergySums
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.HomeSummaries
import dev.glassworks.engine.vitro.model.actionOf
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.bindHoldAction
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.engine.vitro.ui.whileShown
import org.json.JSONObject

/**
 * HA 2026's `home-summary` card (`hui-home-summary-card.ts`), the summaries of HA's Home dashboard: a tile of the
 * summary's icon in its color (`HOME_SUMMARIES_ICONS`, `_COLORS`), its label ([HomeSummaries.label]) and what it says
 * of the home now ([HomeSummaries.state]), worked out again as states and HA's registries change. The `alerts`
 * summary washes the card in its red at 30% (`ha-card.alert::before`). The whole card runs its actions, and is a
 * button only when it has one. `energy` says today's energy use: it reads a collection of its own
 * ([dev.glassworks.engine.vitro.energy.EnergyCollection], [ENERGY_COLLECTION_KEY]) for today while the card is attached, and shows HA's skeleton of a line until the collection's first data (`secondaryLoading`).
 */
class HomeSummaryCardView(ctx: VitroCardContext, private val config: CardConfig) :
    HaTileLikeCardView(ctx, config.raw.optBoolean("vertical", false)) {
    private val raw = config.raw
    private val summary = raw.optString("summary", "")
    private val filtered = HaRelease.has(HaChange.HOME_SUMMARY_FILTERS, ctx.haConfig())
    private val hidden = if (filtered) HomeSummaries.ids(raw.optJSONArray("hidden_entities")) else emptySet()
    private val hideEmpty = filtered && raw.optBoolean("hide_empty", false)
    private var storage: Set<String>? = if (filtered && summary == "maintenance") null else emptySet()
    private var storageRead = 0
    private val alerts = HomeSummaries.alertEntities(raw.optJSONArray("alert_entities"))
    private val label = HomeSummaries.label(summary) { HaText.ui(it) }

    /** What the maintenance summary last went by ([HomeSummaries.maintenanceEntities]). Read on the store's thread. */
    @Volatile private var counted: Set<String> = emptySet()

    /** The `alerts` summary's; null in any other. */
    private var wash: AlertWash? = null

    init {
        fun summaryColor() = HaStateColor.cssColor(ctx, HomeSummaries.COLORS[summary]) ?: ctx.secondaryInk
        val color = summaryColor()
        ctx.onColors(iconView) {
            iconView.tintColor = summaryColor()
            wash?.color = iconView.tintColor
        }
        // A summary HA doesn't know (none set) has no icon (`HOME_SUMMARIES_ICONS[summary]` is undefined): its place stays.
        val icon = HomeSummaries.ICONS[summary]
        if (icon != null) paintIcon(icon, color, withDisc = false) else iconView.visibility = INVISIBLE
        if (summary == "alerts") {
            // `ha-card.alert::before { inset: 0; background-color: var(--ha-alert-color); opacity: 0.3 }`.
            wash = AlertWash(ctx.context).also {
                it.color = color
                it.alpha = 0.3f
                addView(it, 0, LayoutParams(MATCH_PARENT, MATCH_PARENT))
            }
            shapeWash()
        }
        val tap = ActionConfig.parse(raw.actionOf("tap_action"), "none")
        val hold = ActionConfig.parse(raw.actionOf("hold_action"), "none")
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

    private fun shapeWash() = wash?.fitInside(drawnBorderSides, cardTheme.cardBorderRadiusDp * ctx.dp) ?: Unit

    override fun onCardModApplied(mod: dev.glassworks.engine.vitro.theme.CardModStyle) = shapeWash()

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
        // Not every sensor of the home, some of which change each second (#4654).
        "maintenance" -> HomeSummaries.concernsMaintenance(entityId, ctx.store[entityId], counted)
        "alerts" -> alerts.any { it.entity == entityId }
        // The locks and alarm panels it counts, and the alert entities its warnings come from.
        "security" -> entityId.startsWith("lock.") || entityId.startsWith("alarm_control_panel.") || alerts.any { it.entity == entityId }
        else -> false
    }

    /** The energy summary's data (HA's `_energyData`): null until its collection hands it. */
    private var energy: EnergyData? = null

    /** The energy summary's subscription to its collection, while attached. */
    private var energySubscription: (() -> Unit)? = null

    /** Waits for Home Assistant's config ([startEnergy]) while it isn't read yet. */
    private var configWatch: (() -> Unit)? = null

    /** Ends what the card asks Home Assistant for as it shows; null while detached. */
    private var follow: (() -> Unit)? = null
    private var shelveWatch: (() -> Unit)? = null
    private var unshelveWatch: (() -> Unit)? = null

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // Only as the card shows ([CardAsks]): a prepared view asks Home Assistant for nothing until it opens. Not by
        // `isShown`: with `hide_empty` the card itself is hidden until the answer is in.
        follow?.invoke()
        follow = ctx.whileShown.hold {
            if (filtered && summary == "maintenance" && failure == null) readStorage()
            if (!paused || !ctx.whileShown.isShelved) followEnergy()
            return@hold ::stopEnergy
        }
        shelveWatch?.invoke()
        shelveWatch = ctx.whileShown.onShelved {
            // Also stop an energy summary card that was already scrolled off-screen (paused == true) when shelved.
            if (summary == "energy") stopEnergy()
        }
        unshelveWatch?.invoke()
        unshelveWatch = ctx.whileShown.onUnshelved {
            if (filtered && summary == "maintenance" && failure == null && ctx.whileShown.now) readStorage()
        }
    }

    override fun onPausedChanged(paused: Boolean) {
        super.onPausedChanged(paused)
        if (summary != "energy" || failure != null) return
        if (paused && ctx.whileShown.isShelved) {
            stopEnergy()
        } else if (!paused && isAttachedToWindow && ctx.whileShown.now) {
            followEnergy()
        }
    }

    private fun followEnergy() {
        // A failed card is HA's error card: it reads nothing. Only the energy summary reads the collection, so a home
        // without one asks Home Assistant for no energy data.
        if (summary != "energy" || failure != null || energySubscription != null) return
        // HA's controller subscribes once it has `hass.config`: the day's bounds are in its zone. The watcher comes first,
        // then the check, so a config that lands in between still starts it ([startEnergy] starts once).
        if (configWatch == null) {
            configWatch = ctx.session.watchConfig { config ->
                ctx.main.post { if (configWatch != null && isAttachedToWindow && config.has("time_zone")) startEnergy() }
            }
        }
        if (ctx.haConfig().has("time_zone")) startEnergy()
    }

    private fun readStorage() {
        val mine = ++storageRead
        if (!HomeOverviewRead.loaded(ctx.haConfig(), "energy")) {
            storage = emptySet()
            render()
            return
        }
        ctx.callWs(JSONObject().put("type", "energy/get_prefs")) { ok, result, _ ->
            ctx.main.post {
                if (mine != storageRead || failure != null) return@post
                storage = HomeSummaries.homeBatteries(if (ok) result as? JSONObject else null)
                render()
            }
        }
    }

    private fun startEnergy() {
        configWatch?.invoke()
        configWatch = null
        if (failure != null || energySubscription != null) return
        val collection = ctx.session.energyCollection(ENERGY_COLLECTION_KEY)
        // `beforeSubscribe`: always today's energy.
        val (start, end) = collection.todayPeriod()
        collection.setPeriod(start, end)
        energySubscription = collection.subscribe { data -> energy = data; render() }
    }

    override fun onDetachedFromWindow() {
        storageRead++
        shelveWatch?.invoke()
        shelveWatch = null
        unshelveWatch?.invoke()
        unshelveWatch = null
        follow?.invoke()
        follow = null
        stopEnergy()
        super.onDetachedFromWindow()
    }

    override fun onCardFailed() {
        stopEnergy()
        super.onCardFailed()
    }

    private fun stopEnergy() {
        configWatch?.invoke()
        configWatch = null
        energySubscription?.invoke()
        energySubscription = null
    }

    private fun render() {
        val src = HomeSummaries.Sources.now(ctx.store)
        // First: one that joins from here on is one of its classes, and is told.
        if (summary == "maintenance") counted = HomeSummaries.maintenanceEntities(src)
        val loading = summary == "energy" && energy == null
        val state = if (storage == null) "" else if (summary == "energy") {
            // `formatConsumptionShort(locale, consumption.total.used_total, "kWh")`; HA's skeleton until the data is there.
            energy?.let { EnergySums.formatConsumptionShort(HaLocale.current, it.usedTotal(), "kWh") } ?: ""
        } else {
            HomeSummaries.state(
                summary, alerts, src,
                exclusions = if (filtered) HomeSummaries.Exclusions(hidden, storage.orEmpty()) else null,
                localize = { key, count -> if (count == null) HaText.ui(key) else HaText.ui(key, "count" to count) },
                formatDegrees = { HaFormat.formatNumber(it, options = HaFormat.NumberOptions(1, 1)) },
            )
        }
        if (hideEmpty) {
            val show = if (state.isEmpty()) GONE else VISIBLE
            if (visibility != show) {
                visibility = show
                generateSequence(parent) { it.parent }.filterIsInstance<HaGridLayout>().firstOrNull()?.childVisibilityChanged(snap = true)
            }
        }
        afterRead?.invoke()
        // ha-tile-info draws no secondary line for an empty one.
        setLines(label, state.ifEmpty { null }, loading)
        // Read out as it's drawn: the label and what it says of the home ("Lights, 2 on"), kept up with it.
        contentDescription = listOf(label, state).filter { it.isNotEmpty() }.joinToString(", ")
    }

    internal companion object {
        /**
         * The summaries' own collection, always today's. HA's is `energy_home_dashboard`, which an energy card can name too:
         * a period picked there would show that period's energy as today's (#4057). No card can name this one ([EnergyFeed.key]).
         */
        const val ENERGY_COLLECTION_KEY = "home-summary"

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
    // tileCardStyle: `ha-card { height: 100% }`, which a card pinned with card-mod's `position: fixed` resolves against
    // the viewport (a grid cell already stretches every card).
    fullHeight = true,
)
