/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import dev.glassworks.engine.vitro.compat.VitroSupport
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.CardModStyle
import dev.glassworks.engine.vitro.theme.ThemeResolver

/** Direct children of `custom:mod-card` that have no `ha-card` of their own (HA skips `hui-card`, so card-mod ignores them). */
private val NO_HA_CARD_MOD_CHILD_TYPES = VitroSupport.STACK_TYPES + setOf(
    "entity-filter", "custom:swipe-card", "custom:layout-card", "custom:auto-entities", "custom:mushroom-empty-card",
)

/**
 * The card_mod of [card] that styles it and hands its custom properties down, in the variables around it.
 *
 * Inside custom:mod-card, HA creates the direct child via createCardElement with no hui-card wrapper, so any direct
 * child without its own ha-card (stacks, swipe-card, layout-card, auto-entities, mushroom-empty-card) has its own
 * card_mod ignored by card-mod (only cards with their own ha-card keep it): [inModCard].
 * The compare card has none either, wherever it is: its card_mod's `ha-card { }` matches nothing.
 */
internal fun cardModAround(card: CardConfig, vars: Map<String, String>, inModCard: Boolean): CardModStyle =
    if (inModCard && card.type in NO_HA_CARD_MOD_CHILD_TYPES || card.type == "energy-compare") CardModStyle()
    else ThemeResolver.cardStyleForLayout(card.raw, vars)
