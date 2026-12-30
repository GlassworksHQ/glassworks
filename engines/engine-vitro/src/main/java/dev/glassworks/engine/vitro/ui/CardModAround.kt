/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import dev.glassworks.engine.vitro.compat.VitroSupport
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.HaConfigErrors
import dev.glassworks.engine.vitro.theme.CardModStyle
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeResolver
import org.json.JSONObject

/** Direct children of `custom:mod-card` that have no `ha-card` of their own (HA skips `hui-card`, so card-mod ignores them). */
private val NO_HA_CARD_MOD_CHILD_TYPES = VitroSupport.STACK_TYPES + setOf(
    "entity-filter", "custom:swipe-card", "custom:layout-card", "custom:auto-entities", "custom:mushroom-empty-card",
)

/** `EXCLUDED_CARDS` (card-mod 4.2.1, patch/hui-card.ts): card-mod leaves these alone. The card inside has its own. */
private val CARD_MOD_SKIPS = setOf("conditional", "entity-filter")

/** Whether card-mod styles [card], by its own `card_mod` or the theme's. The compare card has no `ha-card`. */
internal fun cardModStyles(card: CardConfig): Boolean = card.type !in CARD_MOD_SKIPS && card.type != "energy-compare"

/**
 * This card without its `card_mod` when HA refuses its config, else null. card-mod reads the config of the element
 * hui-card made (`element._config`, patch/hui-card.ts), and an error card's is `{type: "error", message}`: what
 * the card sets for itself isn't there, only the theme's own card-mod styles. A `padding` left no room for its words.
 */
internal fun CardConfig.asRefused(): CardConfig? {
    if (!raw.has("card_mod") || HaConfigErrors.of(this) == null) return null
    val bare = JSONObject()
    for (key in raw.keys()) if (key != "card_mod") bare.put(key, raw.opt(key))
    return copy(raw = bare)
}

/**
 * The card_mod of [card] that styles it and hands its custom properties down, in the variables around it, under [theme].
 *
 * Inside custom:mod-card, HA creates the direct child via createCardElement with no hui-card wrapper, so any direct
 * child without its own ha-card (stacks, swipe-card, layout-card, auto-entities, mushroom-empty-card) has its own
 * card_mod ignored by card-mod (only cards with their own ha-card keep it): [inModCard].
 */
internal fun cardModAround(card: CardConfig, theme: ResolvedTheme, vars: Map<String, String>, inModCard: Boolean): CardModStyle =
    if (cardModReaches(card, inModCard)) ThemeResolver.cardStyleForLayout(card.raw, vars, theme) else CardModStyle()

/** [card]'s own style while it has a template for Home Assistant to answer: until then the card is built without all of it ([cardModUntilAnswered]). */
internal fun templatedCardMod(card: CardConfig, inModCard: Boolean): String? =
    ThemeResolver.cardModStyleString(card.raw.optJSONObject("card_mod"))?.takeIf { ("{{" in it || "{%" in it) && cardModReaches(card, inModCard) }

/** What styles [card] until its template is answered: the theme's `card-mod-card` alone. */
internal fun cardModUntilAnswered(card: CardConfig, ctx: VitroCardContext): CardModStyle =
    ThemeResolver.cardStyleForLayout(card.raw, ctx.styleVars(), ctx.theme, css = null)

/** Whether [cardModAround] styles [card] at all. */
internal fun cardModReaches(card: CardConfig, inModCard: Boolean): Boolean =
    cardModStyles(card) && !(inModCard && card.type in NO_HA_CARD_MOD_CHILD_TYPES)
