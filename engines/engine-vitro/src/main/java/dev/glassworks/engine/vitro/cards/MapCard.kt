/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.ui.HaGridSize

// HA's map and distribution cards: HA's frontend draws them, and Vitro sizes them in HA's layouts.

internal object DistributionCardSpec : CardSpec(
    type = "distribution",
    // As the map: HA's frontend draws it. hui-distribution-card's getGridOptions: 12 columns, rows for its content.
    build = null,
    gridMinimums = { HaGridSize(3, null) },
)

internal object MapCardSpec : CardSpec(
    type = "map",
    // Vitro never builds it: an island or HA's frontend draws it, and Vitro sizes it.
    build = null,
    // hui-map-card's getGridOptions, until the card's web view has given its own answer.
    gridDefaults = { HaGridSize(null, 4) },
    gridMinimums = { HaGridSize(6, 2) },
    fullHeight = true,
    heavy = { true },
)
