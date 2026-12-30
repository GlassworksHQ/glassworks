/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.view.View
import dev.glassworks.engine.vitro.cards.EnergyFeed
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.energy.EnergyData
import dev.glassworks.engine.vitro.energy.EnergyPowerGraph
import dev.glassworks.engine.vitro.energy.EnergyPrefs
import dev.glassworks.engine.vitro.energy.EnergyTotals
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.truthyText

/**
 * HA's `hui-power-total-badge`, `hui-gas-total-badge`, `hui-water-total-badge` (frontend 20261125.5) and, since 2027.1,
 * `hui-energy-rate-total-badge`, which names its resource (20261223.0): what the home uses now,
 * by the sensors in its energy settings ([EnergyTotals]). A tap does nothing. Until the settings are there, and when Home
 * Assistant doesn't give them, there's an empty badge: no pill, but still one of the row's, with the gap beside it.
 */
internal class EnergyBadge(ctx: VitroCardContext, private val badge: CardConfig, private val kind: Kind) : BadgePill(ctx) {
    internal enum class Kind(val type: String, val sources: Set<String>, val icon: String, val label: String) {
        POWER("power-total", EnergyTotals.POWER, "mdi:home-lightning-bolt", "ui.panel.lovelace.cards.energy.power_total_title"),
        GAS("gas-total", EnergyTotals.GAS, "mdi:fire", "ui.panel.lovelace.cards.energy.gas_total_title"),
        WATER("water-total", EnergyTotals.WATER, "mdi:water", "ui.panel.lovelace.cards.energy.water_total_title"),
        HEAT("energy-rate-total", EnergyTotals.HEAT, "mdi:radiator", "ui.panel.lovelace.cards.energy." + "heat_total_title"), // Not in the pinned frontend's words yet.
    }

    // A badge that fails on its data mustn't keep the collection's cards from theirs.
    private val feed = EnergyFeed(ctx, EnergyFeed.key(ctx, badge), energy = false) { d -> runGuarded("energy") { show(d) } }
    private val january = HaRelease.has(HaChange.ENERGY_RESOURCES, ctx.haConfig())
    private var prefs: EnergyPrefs? = null

    /** The sensors it follows, and what ends that. */
    private var sensors: Set<String> = emptySet()
    private val follows = ArrayList<() -> Unit>()
    private val pillLook = background

    init {
        // `--badge-color`.
        val color = when (kind) {
            Kind.POWER -> ctx.theme.color("primary-color")
            Kind.GAS -> ctx.theme.color("energy-gas-color")
            Kind.WATER -> ctx.theme.color("energy-water-color")
            Kind.HEAT -> ctx.theme.color("energy-heat-color")
        }
        icon.setIcon(kind.icon, color)
        blank()
    }

    private fun blank() {
        place(iconShown = false, textShown = false)
        background = null
        minimumWidth = 0
        minimumHeight = 0
    }

    private fun show(d: EnergyData) {
        prefs = d.prefs
        val now = EnergyTotals.sensors(d.prefs, kind.sources)
        if (now == sensors && follows.isNotEmpty()) return draw()
        unfollow()
        sensors = now
        // Home Assistant's page has every state from the start: here the first number waits for the ones it's made of.
        var there = false
        follows += ctx.session.withStates(now, { there = true; draw() }, { draw() })
        follows += pageStates(ctx).follow(now, draw = { if (there) draw() })
    }

    private fun unfollow() {
        follows.forEach { it() }
        follows.clear()
        sensors = emptySet()
    }

    private fun draw() {
        val p = prefs ?: return
        val read = { id: String -> ctx.store[id]?.let { EnergyTotals.Reading(it.state, it.attributes["unit_of_measurement"] as? String) } }
        val text = when (kind) {
            Kind.POWER -> EnergyTotals.powerText(EnergyTotals.power(p, read, january), HaLocale.current)
            Kind.HEAT -> EnergyPowerGraph.short(EnergyTotals.metered(p, kind.sources, read), HaLocale.current)
            else -> EnergyTotals.flowText(EnergyTotals.flow(p, kind.sources, read), HaLocale.current)
        }
        if (background == null) {
            background = pillLook
            minimumWidth = pillSizePx
            minimumHeight = pillSizePx
            nameLine(badge.raw.truthyText("title") ?: HaText.ui(kind.label))
            place(iconShown = true, textShown = true)
        }
        if (state.text.toString() != text) state.text = text
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        follow()
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (isAttachedToWindow) follow()
    }

    private fun follow() = if (isShown) feed.start() else stop()

    private fun stop() {
        feed.stop()
        unfollow()
    }

    companion object {
        /** The energy badge [badge] is, or null for any other. */
        fun of(badge: CardConfig, ctx: VitroCardContext): EnergyBadge? = kind(badge, ctx.haConfig())?.let { EnergyBadge(ctx, badge, it) }

        /** The meters a badge can name since 2027.1 (`resource`), whatever its type. */
        val RESOURCES = mapOf("gas" to Kind.GAS, "water" to Kind.WATER, "heat" to Kind.HEAT)

        /** What [badge] shows. A `resource` counts from 2027.1, and one HA has no rate for is its error ([NewerCards]). */
        fun kind(badge: CardConfig, haConfig: org.json.JSONObject): Kind? {
            if (badge.type == Kind.POWER.type) return Kind.POWER
            val own = when (badge.type) { Kind.GAS.type -> Kind.GAS; Kind.WATER.type -> Kind.WATER; Kind.HEAT.type -> null; else -> return null }
            if (!HaRelease.has(HaChange.ENERGY_RESOURCES, haConfig)) return own
            val named = badge.raw.opt("resource")
            return if (named == null || named == org.json.JSONObject.NULL) own else RESOURCES[named as? String]
        }
    }
}
