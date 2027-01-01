/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.compat

import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.energy.EnergyResources
import dev.glassworks.engine.vitro.energy.EnergyTotals
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.model.text
import org.json.JSONObject

/**
 * A card type on none of Vitro's lists is one HA doesn't have either, and both draw HA's error card
 * ([VitroSupport.isUnknownBuiltIn]). On a Home Assistant newer than those lists it may be a new card: HA's page draws
 * the view, and shows the card or its own error.
 */
internal object NewerCards {
    /**
     * Options a newer frontend reads that [NativeOptions.withoutUnread] still drops. List only options that change
     * the result, and remove each as its renderer catches up. Nested options already go through the strict schema.
     */
    private class Option(val since: HaChange, val type: String, val key: String, val active: (Any) -> Boolean = { true })

    private val pending = listOf("gas-total", "water-total").map {
        // Home Assistant has no rate for any other, and shows its error.
        Option(HaChange.ENERGY_RESOURCES, it, "resource") { value -> value as? String !in EnergyTotals.METERS }
    }

    /** What [NativeOptions] lists as native but Vitro only draws from a release on: before it, HA's page keeps the view. */
    private val newKeys = listOf("hidden_entities", "hide_empty").map { Option(HaChange.HOME_SUMMARY_FILTERS, "home-summary", it) }
    private val newTypes = listOf(
        "energy-heat-graph", "energy-resource-graph", "heat-sankey", "energy-resource-sankey", "energy-resource-flow-sankey",
        "gas-devices-graph", "gas-devices-detail-graph", "water-devices-graph", "water-devices-detail-graph", "heat-devices-graph", "heat-devices-detail-graph",
    ).associateWith { HaChange.ENERGY_RESOURCES } + ("timer-list" to HaChange.TIMER_LIST)
    private val newFeatures = mapOf("time-set" to HaChange.TILE_TIME_SET, "timer-progress" to HaChange.TILE_TIMER_PROGRESS)

    fun decision(view: ViewConfig, haConfig: JSONObject?, energy: EnergyResources? = null): WebFallback.Decision? {
        val check = checkFor(haConfig, energy) ?: return null
        for (badge in view.badges) {
            // A badge 2027.1 added, which has to name a meter Home Assistant has a rate for.
            if (badge.type == "energy-rate-total" && EnergyTotals.meterOf(badge.type, badge.raw.opt("resource"), haConfig ?: JSONObject()) == null) return WebFallback.unsupportedCard(badge.type)
            check.settings(badge)?.let { return it }
        }
        return CardRouter.viewRoots(view).firstNotNullOfOrNull { root ->
            check.find(root.card)?.copy(position = CompatChecker.position(root))
        }
    }

    /** Why a pop-up with [content] opens in Home Assistant's frontend: closed, it isn't part of its view ([decision]). */
    fun popUpReason(content: List<CardConfig>, haConfig: JSONObject?, energy: EnergyResources? = null): String? {
        val check = checkFor(haConfig, energy) ?: return null
        return content.firstNotNullOfOrNull(check::find)?.reason
    }

    // The card type list can catch up before every option has a renderer.
    private fun checkFor(haConfig: JSONObject?, energy: EnergyResources?): Check? {
        val version = HaRelease.knownVersion(haConfig) ?: return null
        val types = HaRelease.isPastLists(haConfig)
        val options = pending.filter { HaRelease.has(it.since, version) } + newKeys.filterNot { HaRelease.has(it.since, version) }
        fun before(added: Map<String, HaChange>) = added.filterValues { !HaRelease.has(it, version) }.keys
        val features = before(newFeatures)
        val missing = before(newTypes)
        return if (types || options.isNotEmpty() || features.isNotEmpty() || missing.isNotEmpty() || energy != null) Check(types, options, features, missing, energy) else null
    }

    private class Check(val types: Boolean, val options: List<Option>, val features: Set<String>, val missing: Set<String>, val energy: EnergyResources?) {
        fun find(card: CardConfig): WebFallback.Decision? {
            if (card.drawsNothing) return null
            if (card.type in missing || types && VitroSupport.isUnknownBuiltIn(card.type)) return WebFallback.unsupportedCard(card.type)
            return settings(card) ?: CardRouter.producedCards(card, perEntity = false).firstNotNullOfOrNull { find(it.value) }
        }

        fun settings(card: CardConfig): WebFallback.Decision? {
            if (energy?.affects(card) == true) return WebFallback.unsupportedCard(card.type)
            if (features.isNotEmpty()) card.raw.optJSONArray("features")?.let { list ->
                for (i in 0 until list.length()) {
                    val type = list.optJSONObject(i)?.text("type")?.takeIf { it in features } ?: continue
                    return WebFallback.Decision(NativeOptions.unsupportedFeature(card.type, type), card.type)
                }
            }
            for (option in options) {
                if (option.type != card.type) continue
                // False and empty content hide a line. Only a missing or null value leaves the legacy option in charge.
                val value = card.source.opt(option.key) ?: continue
                if (value != JSONObject.NULL && option.active(value)) {
                    return WebFallback.Decision(NativeOptions.unsupportedKey(card.type, option.key), card.type)
                }
            }
            return null
        }
    }
}
