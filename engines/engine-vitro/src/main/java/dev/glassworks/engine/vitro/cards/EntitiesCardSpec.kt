/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.compat.IgnoredKeys
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.HaGridSize
import org.json.JSONArray

/** An entities card with this many rows or more takes long to make (its spec's `heavy`). */
private const val HEAVY_ENTITY_ROWS = 10

internal object EntitiesCardSpec : CardSpec(
    type = "entities",
    build = { EntitiesCardView(ctx, card, cardBuilder = childBuilder) },
    // hui-entities-card's getCardSize: 2 for a title or the header toggle, its rows (at least 1), the header and
    // footer's.
    masonry = MasonrySize.Static {
        val rows = raw.optJSONArray("entities")?.length() ?: 0
        (if (raw.text("title") != null || showHeaderToggle(raw)) 2 else 0) + rows.coerceAtLeast(1) + headerFooter()
    },
    // hui-entities-card's getGridOptions: 12 columns, at least 3, and rows for its content.
    gridMinimums = { HaGridSize(3, null) },
    fullHeight = true,
    heavy = { card -> (card.raw.optJSONArray("entities")?.length() ?: 0) >= HEAVY_ENTITY_ROWS },
    optionCheck = { IgnoredKeys.confirmationNotes(raw, notes) },
    configError = configError@{
        val e = raw.opt("entities") as? JSONArray ?: return@configError "Entities must be specified"
        processConfigEntities(e)
    },
)
