/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.view.View.GONE
import android.view.View.VISIBLE
import dev.glassworks.engine.vitro.data.HaDisplay
import org.json.JSONObject
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * HA's `hui-valve-position-card-feature` (identical across HA 2026.10, 2026.11, and 2026.12):
 * inverted `ha-control-slider` (`show-handle`, 0..100, step 1) calling `valve.set_valve_position`.
 */
internal fun TileCardView.buildValvePositionFeature(entityId: String): View {
    val ctx = cardContext
    val slider = HaHorizontalSliderView(ctx, ctx.theme.activeColor("valve"), haGeometry = true, inverted = true) { frac ->
        val cur = ctx.store[entityId]
        if (cur == null || cur.state == "unavailable" || cur.domain != "valve" || !supports(cur, ValveLogic.SET_POSITION)) {
            return@HaHorizontalSliderView
        }
        val pos = (frac * 100f).roundToInt().coerceIn(0, 100)
        val payload = JSONObject().put("entity_id", entityId).put("position", pos)
        if (cur.state == "unknown") {
            // Do not propose a position or state on an unknown valve: proposing 0/100 greys out Close/Open while HA leaves both enabled.
            ctx.callService("valve", "set_valve_position", payload, null)
            return@HaHorizontalSliderView
        }
        val moving = if (pos > 0 && cur.state == "closed") "opening" else null
        ctx.callOptimistic(
            ctx.proposed(entityId, moving, "current_position" to pos),
            "valve",
            "set_valve_position",
            payload,
        )
    }.apply {
        showHandle = true
        keepBar = true
    }

    featureBinders += { s ->
        val supported = s != null && s.domain == "valve" && supports(s, ValveLogic.SET_POSITION)
        slider.visibility = if (supported) VISIBLE else GONE
        if (s != null && supported) {
            val color = featureCssColor() ?: ValveLogic.positionColor(this, s)
            slider.setAccentColor(color)
            slider.inactiveColor = color
            slider.isEnabled = s.state != "unavailable"
            slider.contentDescription = HaDisplay.attributeName(s, "current_position")
            val pos = if (HaStateActive.of(s)) {
                val raw = s.attributes["current_position"]
                if (raw == null) 0.0 else jsFiniteNumber(raw) ?: 0.0
            } else {
                0.0
            }
            slider.setValue(max(floor(pos + 0.5).toInt(), 0).coerceAtMost(100) / 100f, active = true)
        }
    }
    return slider
}
