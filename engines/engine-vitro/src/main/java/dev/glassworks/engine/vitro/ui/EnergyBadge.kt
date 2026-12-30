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
import dev.glassworks.engine.vitro.energy.EnergyPrefs
import dev.glassworks.engine.vitro.energy.EnergyTotals
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.truthyText

/**
 * HA's `hui-power-total-badge`, `hui-gas-total-badge` and `hui-water-total-badge` (frontend 20261125.5): what the home uses now,
 * by the sensors in its energy settings ([EnergyTotals]). A tap does nothing. Until the settings are there, and when Home
 * Assistant doesn't give them, there's an empty badge: no pill, but still one of the row's, with the gap beside it.
 */
internal class EnergyBadge(ctx: VitroCardContext, private val badge: CardConfig, private val kind: Kind) : BadgePill(ctx) {
    internal enum class Kind(val type: String, val sources: Set<String>, val icon: String, val label: String) {
        POWER("power-total", EnergyTotals.POWER, "mdi:home-lightning-bolt", "ui.panel.lovelace.cards.energy.power_total_title"),
        GAS("gas-total", EnergyTotals.GAS, "mdi:fire", "ui.panel.lovelace.cards.energy.gas_total_title"),
        WATER("water-total", EnergyTotals.WATER, "mdi:water", "ui.panel.lovelace.cards.energy.water_total_title"),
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
        val text = if (kind == Kind.POWER) EnergyTotals.powerText(EnergyTotals.power(p, read, january), HaLocale.current)
            else EnergyTotals.flowText(EnergyTotals.flow(p, kind.sources, read), HaLocale.current)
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
        fun of(badge: CardConfig, ctx: VitroCardContext): EnergyBadge? = Kind.entries.firstOrNull { it.type == badge.type }?.let { EnergyBadge(ctx, badge, it) }
    }
}
