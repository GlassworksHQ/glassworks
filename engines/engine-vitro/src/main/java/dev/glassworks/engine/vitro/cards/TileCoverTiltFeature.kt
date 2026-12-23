/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.view.View.GONE
import android.view.View.VISIBLE
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import org.json.JSONObject

/**
 * HA's `hui-cover-tilt-card-feature` (identical across HA 2026.10, 2026.11, and 2026.12;
 * `canOpenTilt` / `canCloseTilt` honor custom tilt endpoints from HA 2026.12 via [HaChange.COVER_BUTTONS]):
 * an `ha-control-button-group` of Open Tilt, Stop Tilt, and Close Tilt buttons for `cover` entities
 * supporting `OPEN_TILT` or `CLOSE_TILT`.
 */
internal fun TileCardView.buildCoverTiltFeature(entityId: String): View {
    val ctx = cardContext
    val group = ButtonGroup(ctx, guardTap = true)
    featureBinders += { s ->
        val supported = s != null &&
            s.domain == "cover" &&
            (s.supports(CoverFeatures.OPEN_TILT) || s.supports(CoverFeatures.CLOSE_TILT))
        group.visibility = if (supported) VISIBLE else GONE
        if (s != null && supported) {
            val modern = HaRelease.has(HaChange.COVER_BUTTONS, ctx.haConfig())
            val buttons = ArrayList<GroupButton>(3)
            if (s.supports(CoverFeatures.OPEN_TILT)) {
                buttons += GroupButton(
                    key = "open_tilt",
                    icon = "mdi:arrow-top-right",
                    label = HaText.ui("ui.card.cover.open_tilt_cover"),
                    disabled = !CoverLogic.canOpenTilt(s, modern),
                ) {
                    val cur = ctx.store[entityId] ?: return@GroupButton
                    if (cur.domain != "cover" || !cur.supports(CoverFeatures.OPEN_TILT)) return@GroupButton
                    if (!CoverLogic.canOpenTilt(cur, HaRelease.has(HaChange.COVER_BUTTONS, ctx.haConfig()))) return@GroupButton
                    ctx.callService("cover", "open_cover_tilt", JSONObject().put("entity_id", entityId), null)
                }
            }
            if (s.supports(CoverFeatures.STOP_TILT)) {
                buttons += GroupButton(
                    key = "stop_tilt",
                    icon = "mdi:stop",
                    label = HaText.ui("ui.card.cover.stop_cover"),
                    disabled = !CoverLogic.canStop(s),
                ) {
                    val cur = ctx.store[entityId] ?: return@GroupButton
                    if (cur.domain != "cover" || !cur.supports(CoverFeatures.STOP_TILT) || !CoverLogic.canStop(cur)) return@GroupButton
                    ctx.callService("cover", "stop_cover_tilt", JSONObject().put("entity_id", entityId), null)
                }
            }
            if (s.supports(CoverFeatures.CLOSE_TILT)) {
                buttons += GroupButton(
                    key = "close_tilt",
                    icon = "mdi:arrow-bottom-left",
                    label = HaText.ui("ui.card.cover.close_tilt_cover"),
                    disabled = !CoverLogic.canCloseTilt(s, modern),
                ) {
                    val cur = ctx.store[entityId] ?: return@GroupButton
                    if (cur.domain != "cover" || !cur.supports(CoverFeatures.CLOSE_TILT)) return@GroupButton
                    if (!CoverLogic.canCloseTilt(cur, HaRelease.has(HaChange.COVER_BUTTONS, ctx.haConfig()))) return@GroupButton
                    ctx.callService("cover", "close_cover_tilt", JSONObject().put("entity_id", entityId), null)
                }
            }
            group.bind(buttons)
        }
    }
    return group
}
