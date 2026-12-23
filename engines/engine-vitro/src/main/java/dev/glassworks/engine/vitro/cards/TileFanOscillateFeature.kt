/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.view.View.GONE
import android.view.View.VISIBLE
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.truthy
import org.json.JSONObject

private const val FAN_OSCILLATE_BIT = 2

/**
 * HA's `hui-fan-oscillate-card-feature` (identical across HA 2026.10, 2026.11, and 2026.12):
 * `ha-control-select` (`hide-option-label`) with options `"no"` (`mdi:arrow-oscillating-off`) and
 * `"yes"` (`mdi:arrow-oscillating`), `--control-select-color: stateColorCss(stateObj)`, calling
 * `fan.oscillate` with `{entity_id, oscillating: boolean}`.
 */
internal fun TileCardView.buildFanOscillateFeature(entityId: String): View {
    val ctx = cardContext
    val select = HaControlSelect(ctx, guardTap = true)
    var initialized = false

    fun pick(value: String) {
        val cur = ctx.store[entityId] ?: return
        if (cur.state == "unavailable" || cur.domain != "fan" || !cur.supports(FAN_OSCILLATE_BIT)) return
        val shouldOscillate = value == "yes"
        val currentRaw = cur.attributes["oscillating"]
        if (currentRaw is Boolean && shouldOscillate == currentRaw) return
        ctx.callOptimistic(
            cur.copy(attributes = cur.attributes + ("oscillating" to shouldOscillate)),
            "fan",
            "oscillate",
            JSONObject().put("entity_id", entityId).put("oscillating", shouldOscillate),
        )
    }

    featureBinders += { s: EntityState? ->
        val supported = s != null && s.domain == "fan" && s.supports(FAN_OSCILLATE_BIT)
        select.visibility = if (supported) VISIBLE else GONE
        if (s != null && supported) {
            if (!initialized) {
                initialized = true
                select.setOptions(
                    listOf(
                        HaControlSelect.Option(
                            value = "no",
                            icon = "mdi:arrow-oscillating-off",
                            label = null,
                            ariaLabel = HaText.ui("ui.common.no"),
                        ) { v -> pick(v) },
                        HaControlSelect.Option(
                            value = "yes",
                            icon = "mdi:arrow-oscillating",
                            label = null,
                            ariaLabel = HaText.ui("ui.common.yes"),
                        ) { v -> pick(v) },
                    ),
                )
            }
            val current = if (truthy(s.attributes["oscillating"])) "yes" else "no"
            val color = HaStateColor.of(ctx, s) ?: featureColor(s)
            select.contentDescription = HaText.ui("ui.card.fan.oscillate")
            select.bind(current, color, s.state == "unavailable", background = disabledColor(ctx))
        }
    }

    return select
}
