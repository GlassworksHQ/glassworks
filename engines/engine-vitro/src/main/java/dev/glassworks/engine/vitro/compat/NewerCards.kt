/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.compat

import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.model.truthy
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

    private val pending = listOf(
        Option(HaChange.TILE_CONTENT, "tile", "primary"),
        Option(HaChange.TILE_CONTENT, "tile", "secondary"),
        Option(HaChange.EMPTY_STATE_PLACEHOLDER, "empty-state", "placeholder", ::truthy),
    )

    fun decision(view: ViewConfig, haConfig: JSONObject?): WebFallback.Decision? {
        val check = checkFor(haConfig) ?: return null
        return CardRouter.viewRoots(view).firstNotNullOfOrNull { root ->
            check.find(root.card)?.copy(position = CompatChecker.position(root))
        }
    }

    /** Why a pop-up with [content] opens in Home Assistant's frontend: closed, it isn't part of its view ([decision]). */
    fun popUpReason(content: List<CardConfig>, haConfig: JSONObject?): String? {
        val check = checkFor(haConfig) ?: return null
        return content.firstNotNullOfOrNull(check::find)?.reason
    }

    // The card type list can catch up before every option has a renderer.
    private fun checkFor(haConfig: JSONObject?): Check? {
        val version = HaRelease.knownVersion(haConfig) ?: return null
        val types = HaRelease.isPastLists(haConfig)
        val options = pending.filter { HaRelease.has(it.since, version) }
        return if (types || options.isNotEmpty()) Check(types, options) else null
    }

    private class Check(val types: Boolean, val options: List<Option>) {
        fun find(card: CardConfig): WebFallback.Decision? {
            if (card.drawsNothing) return null
            if (types && VitroSupport.isUnknownBuiltIn(card.type)) return WebFallback.unsupportedCard(card.type)
            for (option in options) {
                if (option.type != card.type) continue
                // False and empty content hide a line. Only a missing or null value leaves the legacy option in charge.
                val value = card.source.opt(option.key) ?: continue
                if (value != JSONObject.NULL && option.active(value)) {
                    return WebFallback.Decision("`${card.type}` `${option.key}` isn't drawn natively", card.type)
                }
            }
            return CardRouter.producedCards(card, perEntity = false).firstNotNullOfOrNull { find(it.value) }
        }
    }
}
