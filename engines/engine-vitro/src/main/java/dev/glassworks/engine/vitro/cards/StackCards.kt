/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import org.json.JSONArray

// HA's stacks, grid and conditional card: VitroView builds them (it owns their gaps and padding).

/** What HA's stacks and its grid say of a config without a list of cards. */
private const val NO_CARDS = "Invalid configuration"

internal object ConditionalCardSpec : CardSpec(
    type = "conditional",
    build = { conditional() },
    masonry = MasonrySize.Live { card.childCards.firstOrNull()?.let { of(it) } ?: 1.0 },
    // hui-conditional-base's validateConfig, then the card.
    configError = { conditionsError(raw) ?: if (!truthy("card")) "No card configured" else null },
)

internal object GridCardSpec : CardSpec(
    type = "grid",
    build = { grid() },
    masonry = MasonrySize.Live {
        val cols = card.gridColumns()
        val title = if (titled()) 1.0 else 0.0
        if (raw.optBoolean("square", true)) {
            val rowHeight = when (cols) { 1 -> 5.0; 2 -> 3.0; 3 -> 2.0; else -> 1.0 }
            val n = card.childCards.size
            val rows = (n.toDouble() / cols).coerceAtLeast(1.0)
            (if (revisedEstimates) kotlin.math.ceil(rows) else rows) * rowHeight + title
        } else {
            title + card.childCards.chunked(cols).sumOf { row -> row.maxOf { of(it) } }
        }
    },
    // hui-stack-card's setConfig (hui-grid-card is one).
    configError = { if (raw.opt("cards") !is JSONArray) NO_CARDS else null },
)

internal object HorizontalStackCardSpec : CardSpec(
    type = "horizontal-stack",
    build = { horizontalStack() },
    masonry = MasonrySize.Live { card.childCards.maxOfOrNull { of(it) } ?: 0.0 },
    // hui-stack-card's setConfig (hui-grid-card is one).
    configError = { if (raw.opt("cards") !is JSONArray) NO_CARDS else null },
)

internal object VerticalStackCardSpec : CardSpec(
    type = "vertical-stack",
    build = { verticalStack() },
    masonry = MasonrySize.Live { card.childCards.sumOf { of(it) } },
    // hui-stack-card's setConfig (hui-grid-card is one).
    configError = { if (raw.opt("cards") !is JSONArray) NO_CARDS else null },
)
