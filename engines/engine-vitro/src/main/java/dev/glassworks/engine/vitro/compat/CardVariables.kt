/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.compat

import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.theme.ThemeResolver

/** Which of a `card_mod` sheet's variables do nothing on the card they're set on ([VitroSupport.CARD_VARIABLE_READERS]). */
internal object CardVariables {
    private val SET = Regex("""--(ha-[a-z0-9-]+)\s*:""")

    /** A title's variables: a subtitle has its own, which Vitro doesn't read. */
    private const val HEADING_TITLE = "ha-heading-card-title-"

    /** Cards whose own rows come from an entities card when they name no `card`. */
    private val HOLDS_ENTITIES = setOf("custom:auto-entities", "entity-filter")

    /** The variables Vitro knows that [css], a sheet of [card]'s own, sets where neither it nor a card in it reads them. */
    fun unread(card: CardConfig, css: String): List<String> {
        if ("--ha-" !in css || passesOn(card)) return emptyList()
        val subtitle = card.raw.text("heading_style") == "subtitle"
        return SET.findAll(ThemeResolver.stripCssComments(css)).map { it.groupValues[1] }.distinct().filter { name ->
            val readers = VitroSupport.CARD_VARIABLE_READERS.entries.firstOrNull { name.startsWith(it.key) }?.value
            name in VitroSupport.CARD_VARIABLES && readers != null && (card.type !in readers || (subtitle && name.startsWith(HEADING_TITLE)))
        }.toList()
    }

    private fun passesOn(card: CardConfig): Boolean =
        card.type in CardRouter.CONTAINER_TYPES || card.type in HOLDS_ENTITIES || card.raw.has("card") || card.raw.has("cards")
}
