/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.compat

import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.theme.CssLength
import dev.glassworks.engine.vitro.theme.CssRadiusReader
import dev.glassworks.engine.vitro.theme.CssShadow
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.theme.isBorderMathFunction
import java.util.Locale

/** Which of a `card_mod` sheet's variables do nothing on the card they're set on ([VitroSupport.CARD_VARIABLE_READERS]). */
internal object CardVariables {
    private val SET = Regex("""--(ha-[a-z0-9-]+)\s*:""")

    /** A heading reads a title's variables or a subtitle's, by its `heading_style`. */
    private const val HEADING_TITLE = "ha-heading-card-title-"
    private const val HEADING_SUBTITLE = "ha-heading-card-subtitle-"

    /** Cards whose own rows come from an entities card when they name no `card`. */
    private val HOLDS_ENTITIES = setOf("custom:auto-entities", "entity-filter")

    /** The variables Vitro knows that [css], a sheet of [card]'s own, sets where neither it nor a card in it reads them. */
    fun unread(card: CardConfig, css: String): List<String> {
        if ("--ha-" !in css || passesOn(card)) return emptyList()
        val otherStyle = if (card.raw.text("heading_style") == "subtitle") HEADING_TITLE else HEADING_SUBTITLE
        return SET.findAll(ThemeResolver.stripCssComments(css)).map { it.groupValues[1] }.distinct().filter { name ->
            val readers = VitroSupport.CARD_VARIABLE_READERS.entries.firstOrNull { name.startsWith(it.key) }?.value
            name in VitroSupport.CARD_VARIABLES && readers != null && (card.type !in readers || name.startsWith(otherStyle))
        }.toList()
    }

    /** Whether Vitro can't draw [value] of one of `ha-card`'s own (a viewport length, a shadow only a browser works out): the theme's stays. */
    fun undrawnShape(name: String, value: String): Boolean = when (name) {
        "--ha-card-border-radius" -> CssRadiusReader(value, CssLength.HA_ROOT_FONT_PX).let { it.read() != null && it.unread }
        "--ha-card-border-width" -> if (isBorderMathFunction(value.lowercase(Locale.ROOT))) {
            '%' in value || CssRadiusReader.length(value, CssLength.HA_ROOT_FONT_PX)?.isNaN() == true
        } else ODD_LENGTH.containsMatchIn(value)
        "--ha-card-box-shadow" -> CssShadow.kind(value) == CssShadow.Kind.BROWSER
        else -> false
    }

    private val ODD_LENGTH = Regex("""^[^"'].*[%/]|^[^"']\S*\s+\S|^[^"'a-z]*\d(?!px|r?em|[\d.])[a-z]""")

    private fun passesOn(card: CardConfig): Boolean =
        card.type in CardRouter.CONTAINER_TYPES || card.type in HOLDS_ENTITIES || card.raw.has("card") || card.raw.has("cards")
}
