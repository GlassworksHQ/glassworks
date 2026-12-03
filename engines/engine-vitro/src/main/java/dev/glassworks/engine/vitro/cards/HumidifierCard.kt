/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.VitroCardContext

/**
 * Native HA `humidifier` card (`hui-humidifier-card`): laid out as the thermostat card (a title row, the 262 px dial
 * with `−` / `+` in its opening, the ⋮ for more-info), with HA's humidity control in the dial
 * ([ThermostatDialView.humidifier]). HA draws a bar under it only for `features`, which fall back to HA's frontend.
 */
class HumidifierCardView(ctx: VitroCardContext, config: CardConfig) : ThermostatCardView(ctx, config)

// ---------------------------------------------------------------------------------------------
// logbook
// ---------------------------------------------------------------------------------------------
