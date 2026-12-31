/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.ui.HaGridSize

internal object MushroomEntityCardSpec : CardSpec(
    type = "custom:mushroom-entity-card",
    build = { if (mushroomOnTile(card.raw)) TileCardView(ctx, card) else MushroomEntityCardView(ctx, card) },
    masonry = MushroomBaseSizes.MASONRY,
    gridMinimums = MushroomBaseSizes.GRID_MINIMUMS,
    gridDefaults = MushroomBaseSizes.GRID_DEFAULTS,
    emptyWithoutEntity = true,
)

internal object TileCardSpec : CardSpec(
    type = "tile",
    // hui-tile-card's setConfig throws without an entity, and HA shows its error card in the tile's place.
    configError = { if (entity == null) "Specify an entity" else null },
    build = { TileCardView(ctx, card) },
    // hui-tile-card's getCardSize: 1, one more when vertical, and the feature rows below the info.
    masonry = MasonrySize.Static {
        1 + (if (raw.optBoolean("vertical", false)) 1 else 0) +
            HaGridSize.tileFeatureLayout(raw).second
    },
    // hui-tile-card's getGridOptions: `min_columns` 6 (12 with inline features, 3 when vertical) and `min_rows`
    // its own rows, so a smaller `grid_options` is clamped up to them.
    gridMinimums = {
        val (inline, rows) = tileFeatureLayout(card.raw)
        val vertical = card.raw.optBoolean("vertical", false)
        HaGridSize(if (vertical) 3 else if (inline) 12 else 6, 1 + rows + if (vertical) 1 else 0)
    },
    gridDefaults = {
        val vertical = raw.optBoolean("vertical", false)
        // Inline, the first feature sits beside the info; the others go below in up to two columns. HA's
        // `columns` stays 6, and its `min_columns` of 12 clamps it ([minimums]).
        val (_, featureRows) = tileFeatureLayout(raw)
        HaGridSize(6, 1 + featureRows + if (vertical) 1 else 0)
    },
    fullHeight = true,
)
