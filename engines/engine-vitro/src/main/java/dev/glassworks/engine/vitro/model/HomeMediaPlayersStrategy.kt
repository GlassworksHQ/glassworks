/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import org.json.JSONObject

/** HA frontend 20261125.1 (Apache-2.0), `strategies/home/home-media-players-view-strategy.ts`. */
internal object HomeMediaPlayersStrategy {
    /** Keep HA's state order within each area. The summary counts playing entities, but this view shows all players. */
    fun generate(inputs: HomeOverviewStrategy.Inputs): JSONObject {
        val reg = inputs.registries
        val filters = HomeSummaries.MEDIA_PLAYERS.map {
            HomeEntityFilters.filter(it.entityFilter, reg, inputs.deviceClass, inputs::hasState)
        }
        val ids = HomeEntityFilters.findEntities(inputs.entityIds, filters)
        return HomeAreaSections(
            areas = inputs.ui("ui.panel.lovelace.strategy.home.areas"),
            otherAreas = inputs.ui("ui.panel.lovelace.strategy.home.other_areas"),
            devices = inputs.ui("ui.panel.lovelace.strategy.home_media_players.media_players"),
            otherDevices = inputs.ui("ui.panel.lovelace.strategy.home_media_players.other_media_players"),
        ).view(reg, ids, areaPath = { "areas-$it" }) { id ->
            JSONObject().put("type", "media-control").put("entity", id)
        }
    }
}
