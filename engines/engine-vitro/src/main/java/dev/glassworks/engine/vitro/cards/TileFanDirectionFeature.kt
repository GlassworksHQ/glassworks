/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.view.View.GONE
import android.view.View.VISIBLE
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import org.json.JSONObject

private const val FAN_DIRECTION_BIT = 4
private val FAN_DIRECTIONS = listOf("forward", "reverse")

/**
 * HA's `hui-fan-direction-card-feature` (identical across HA 2026.10, 2026.11, and 2026.12):
 * `HuiModeSelectCardFeatureBase` with default `style: "icons"`, options `["forward", "reverse"]`,
 * attribute icons via `HaDisplay.attributeIcon(s, "direction", dir)`, calling `fan.set_direction`.
 */
internal fun TileCardView.buildFanDirectionFeature(entityId: String): View {
    val ctx = cardContext
    val select = HaControlSelect(ctx, guardTap = true)
    var shownOptions: List<Triple<String, String?, String>>? = null

    fun directionLabel(dir: String): String = when (dir) {
        "forward" -> HaText.ui("ui.card.fan.forward")
        else -> HaText.ui("ui.card.fan.reverse")
    }

    fun pick(dir: String) {
        val cur = ctx.store[entityId] ?: return
        if (cur.state == "unavailable" || cur.domain != "fan" || !cur.supports(FAN_DIRECTION_BIT)) return
        val current = cur.attributes["direction"]?.toString()?.takeIf { it.isNotEmpty() }
        if (dir == current || dir !in FAN_DIRECTIONS) return
        ctx.callOptimistic(
            cur.copy(attributes = cur.attributes + ("direction" to dir)),
            "fan",
            "set_direction",
            JSONObject().put("entity_id", entityId).put("direction", dir),
        )
    }

    featureBinders += { s: EntityState? ->
        val supported = s != null && s.domain == "fan" && s.supports(FAN_DIRECTION_BIT)
        select.visibility = if (supported) VISIBLE else GONE
        if (s != null && supported) {
            val groupAttr = HaRelease.has(HaChange.GROUP_ATTRIBUTE_VALUES, ctx.haConfig())
            val options = FAN_DIRECTIONS.map { dir ->
                Triple(dir, HaDisplay.attributeIcon(s, "direction", dir, groupAttr), directionLabel(dir))
            }
            if (options != shownOptions) {
                shownOptions = options
                select.setOptions(
                    options.map { (dir, glyph, label) ->
                        HaControlSelect.Option(dir, glyph, null, label, haIcon = true) { v -> pick(v) }
                    },
                )
            }
            val current = s.attributes["direction"]?.toString()?.takeIf { it.isNotEmpty() }
            select.contentDescription = HaDisplay.attributeName(s, "direction")
            select.bind(current, featureColor(s), s.state == "unavailable", background = disabledColor(ctx))
        }
    }

    return select
}
