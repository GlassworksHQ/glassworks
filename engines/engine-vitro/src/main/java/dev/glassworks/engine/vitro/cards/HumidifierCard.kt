/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.HaGridSize

/**
 * Native HA `humidifier` card (`hui-humidifier-card`): laid out as the thermostat card (a title row, the 262 px dial
 * with `−` / `+` in its opening, the ⋮ for more-info), with HA's humidity control in the dial
 * ([ThermostatDialView.humidifier]). HA draws a bar under it only for `features`, which fall back to HA's frontend.
 */
class HumidifierCardView(ctx: VitroCardContext, config: CardConfig) : ThermostatCardView(ctx, config)

// ---------------------------------------------------------------------------------------------
// logbook
// ---------------------------------------------------------------------------------------------

internal object HumidifierCardSpec : CardSpec(
    type = "humidifier",
    build = { HumidifierCardView(ctx, card) },
    masonry = MasonrySize.Static { 7 },
    gridMinimums = { HaGridSize(6, 2 + featureRows(card.raw)) },
    // hui-thermostat-card's and hui-humidifier-card's getGridOptions: 12 columns, 5 rows (and two thirds of
    // a row per feature, rounded up).
    gridDefaults = { HaGridSize(12, 5 + featureRows(raw)) },
    fullHeight = true,
    configError = { inDomain("humidifier", message = "Specify an entity from within the humidifier domain") },
)
