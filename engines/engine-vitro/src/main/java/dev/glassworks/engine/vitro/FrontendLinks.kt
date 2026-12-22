/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.ViewConfig

/**
 * Links that open in Home Assistant's frontend even when Vitro draws their view: Bubble Card pop-up fragments (#3456).
 */
internal object FrontendLinks {
    private const val BUBBLE_CARD = "custom:bubble-card"
    private const val POP_UP = "pop-up"

    /** Why Labs says HA's frontend shows the view while a Bubble Card pop-up is open. */
    const val POP_UP_REASON = "a Bubble Card pop-up"

    /** The raw `#…` fragment of [url], or null when absent or bare `#` (`location.hash` is empty). */
    fun fragmentOf(url: String): String? {
        val i = url.indexOf('#')
        return if (i >= 0 && i + 1 < url.length) url.substring(i) else null
    }

    /** [url] without its `#…` fragment. */
    fun withoutFragment(url: String): String = url.substringBefore('#')

    /**
     * True when [url]'s fragment opens a Bubble Card pop-up on [view] and the dashboard loads Bubble Card ([scripts]).
     * Bubble Card 3.4.3 registers each pop-up by its raw `hash` string and matches `location.hash` verbatim (leading `#`,
     * raw percent-encoding, case-sensitive; missing or empty `hash` never registers).
     */
    fun opensPopUp(url: String?, view: ViewConfig, scripts: IslandScripts): Boolean {
        val hash = url?.let(::fragmentOf) ?: return false
        if (!scripts.provides(BUBBLE_CARD)) return false
        return CardRouter.viewRoots(view).any { hasPopUp(it.card, hash) }
    }

    private fun hasPopUp(card: CardConfig, hash: String): Boolean {
        if (card.type == BUBBLE_CARD &&
            (card.raw.opt("card_type") as? String) == POP_UP &&
            (card.raw.opt("hash") as? String) == hash
        ) return true
        return CardRouter.producedCards(card).any { hasPopUp(it.value, hash) }
    }
}
