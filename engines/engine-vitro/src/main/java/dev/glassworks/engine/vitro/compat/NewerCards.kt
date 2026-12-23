/* SPDX-License-Identifier: MIT
 *
 * Home Assistant's error card for Vitro's native views. This is Glassworks' own code, not a port: it was split out of
 * the MIT-licensed file that ports weather-card and swipe-card (now LegacyWeatherCard.kt and SwipeCard.kt) and keeps
 * that licence. The licence text is in LICENSES/MIT.txt. */

package dev.glassworks.engine.vitro.compat

import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.ViewConfig
import org.json.JSONObject

/**
 * A card type on none of Vitro's lists is one HA doesn't have either, and both draw HA's error card
 * ([VitroSupport.isUnknownBuiltIn]). On a Home Assistant newer than those lists it may be a new card: HA's page draws
 * the view, and shows the card or its own error.
 */
internal object NewerCards {
    fun decision(view: ViewConfig, haConfig: JSONObject?): WebFallback.Decision? {
        if (!HaRelease.isPastLists(haConfig)) return null
        fun walk(card: CardConfig): String? = card.type.takeIf(VitroSupport::isUnknownBuiltIn)
            ?: CardRouter.producedCards(card, perEntity = false).firstNotNullOfOrNull { walk(it.value) }
        return CardRouter.viewRoots(view).firstNotNullOfOrNull { root ->
            walk(root.card)?.let { WebFallback.unsupportedCard(it, CompatChecker.position(root)) }
        }
    }
}
