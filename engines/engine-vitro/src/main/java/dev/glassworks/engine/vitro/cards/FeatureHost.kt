/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject

/**
 * What a card feature needs from the card it sits in, so the tile's features also draw on the thermostat's and the
 * humidifier's card: the card's context, `--feature-color` ([color]), the binders the card runs on each state
 * ([featureBinders]), and the card's own subscriptions ([renew], ended on detach and made again when it comes back).
 */
internal class FeatureHost(
    val ctx: VitroCardContext,
    val featureBinders: MutableList<(EntityState?) -> Unit>,
    private val color: (EntityState?) -> Int,
    private val renew: (subscribe: () -> (() -> Unit)) -> Unit,
) {
    fun featureColor(s: EntityState?): Int = color(s)
    fun renewingSubscription(subscribe: () -> (() -> Unit)) = renew(subscribe)
}

/**
 * The feature of [type] a climate, water heater or humidifier has, for any card that shows HA's card features, or null
 * for another type. The view hides itself (GONE) while the entity doesn't support it, as HA's feature renders nothing.
 */
internal fun FeatureHost.buildClimateFeature(type: String, cfg: JSONObject, entityId: String): View? = when (type) {
    "climate-hvac-modes" -> buildClimateHvacModesFeature(cfg, entityId)
    in MODE_SELECT_FEATURES -> buildModeSelectFeature(MODE_SELECT_FEATURES.getValue(type), cfg, entityId)
    "target-temperature" -> buildTargetTemperatureFeature(cfg, entityId)
    "target-humidity" -> buildTargetHumidityFeature(cfg, entityId)
    "humidifier-toggle" -> buildHumidifierToggleFeature(entityId)
    else -> null
}

/** The tile (and Mushroom's template card) as its features' host. */
internal val TileCardView.featureHost: FeatureHost
    get() = FeatureHost(cardContext, featureBinders, { featureColor(it) }, { renewingSubscription(it) })
