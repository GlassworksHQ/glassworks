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
        return CardRouter.viewRoots(view).firstNotNullOfOrNull { root ->
            unknownIn(root.card)?.let { WebFallback.unsupportedCard(it, CompatChecker.position(root)) }
        }
    }

    /** Why a pop-up with [content] opens in Home Assistant's frontend: closed, it isn't part of its view ([decision]). */
    fun popUpReason(content: List<CardConfig>, haConfig: JSONObject?): String? {
        if (!HaRelease.isPastLists(haConfig)) return null
        return content.firstNotNullOfOrNull(::unknownIn)?.let { WebFallback.unsupportedCard(it).reason }
    }

    private fun unknownIn(card: CardConfig): String? = when {
        card.drawsNothing -> null
        VitroSupport.isUnknownBuiltIn(card.type) -> card.type
        else -> CardRouter.producedCards(card, perEntity = false).firstNotNullOfOrNull { unknownIn(it.value) }
    }
}
