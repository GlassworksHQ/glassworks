/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import org.json.JSONArray
import org.json.JSONObject
import dev.glassworks.engine.vitro.model.EntityFilterConfig
import dev.glassworks.engine.vitro.model.LovelaceParser

internal object EntityFilterCardSpec : CardSpec(
    type = "entity-filter",
    // HA wraps the passing entities in its inner card (an entities card by default): its title and toggle.
    build = { EntitiesCardView(ctx, EntityFilterConfig.innerCard(card), card.raw) },
    // hui-entity-filter-card's setConfig makes its card as `{type: "entities", entities: [], ...config.card}`, and
    // gives it the entities that pass the filter only once it's on the page: HA's layouts weigh it empty.
    masonry = MasonrySize.Live {
        // Settled, the card has updated on the page and holds the entities that pass its filter
        // ([EntityFilterConfig.settledCard]); one that never did (inside a container that isn't on the page,
        // or hidden itself) still holds its empty card.
        val inner = if (innerStateless) {
            JSONObject().put("type", "entities").put("entities", JSONArray()).also { inner ->
                raw.optJSONObject("card")?.let { c -> c.keys().forEach { k -> inner.put(k, c.get(k)) } }
            }.let(LovelaceParser::parseCard)
        } else {
            EntityFilterConfig.settledCard(card) { id -> state(LovelaceParser.parseCard(JSONObject().put("type", "entity").put("entity", id))) }
        }
        size(inner, state, shown, stateless)
    },
    configError = { entityFilterError(raw) },
)
