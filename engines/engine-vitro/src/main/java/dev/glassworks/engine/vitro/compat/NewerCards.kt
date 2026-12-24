/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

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
