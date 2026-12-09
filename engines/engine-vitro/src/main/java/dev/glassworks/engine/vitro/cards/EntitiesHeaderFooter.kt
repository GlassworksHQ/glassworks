/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.HaConfigErrors
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject

/** An entities card's `header` and `footer` (#861): HA's buttons header and footer, drawn natively. */
internal object EntitiesHeaderFooter {
    /**
     * [col], the card's title and `#states`, with [raw]'s buttons `header` above it and `footer` below, and the height
     * the card gives it: `ha-card` is a column whose `#states` takes the height left (`flex: 1`), so a card stretched
     * taller keeps its footer at the bottom. Without either, [col] itself, as tall as its content.
     */
    fun around(ctx: VitroCardContext, raw: JSONObject, col: View, observe: (String, (EntityState?) -> Unit) -> Unit): Pair<View, Int> {
        val header = raw.optJSONObject("header")?.let { buttonsHeaderFooter(ctx, it, footer = false, observe) }
        val footer = raw.optJSONObject("footer")?.let { buttonsHeaderFooter(ctx, it, footer = true, observe) }
        if (header == null && footer == null) return col to WRAP_CONTENT
        val card = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL }
        header?.let { card.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }
        card.addView(col, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        // `.footer { margin-top: -16px }`: its divider's 16 px margin stands in for `#states`' bottom padding.
        footer?.let { card.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = -ctx.px(16f) }) }
        return card to MATCH_PARENT
    }

    /**
     * `hui-buttons-header-footer` (frontend 20261125.1), an entities card's `header` or `footer` of `type: buttons`:
     * `hui-buttons-base` across the whole card (12 px in), 16 px from the card's edge and 8 px from the divider that
     * parts it from the rows: a 1 px `--divider-color` line, 16 px from the rows (`margin: 16px 0`, the header's
     * `margin-top: 0`). Its setConfig gives each entity a tap that toggles (a scene's calls `scene.turn_on`, over a
     * configured one too) and a hold that opens more-info. Null for anything else: those cards stay in HA's.
     */
    fun buttonsHeaderFooter(
        ctx: VitroCardContext,
        config: JSONObject,
        footer: Boolean,
        observe: (String, (EntityState?) -> Unit) -> Unit,
    ): View? {
        if (config.optString("type") != "buttons") return null
        val arr = config.opt("entities") as? JSONArray ?: return null
        if (HaConfigErrors.processConfigEntities(arr) != null) return null
        val buttons = ArrayList<JSONObject>(arr.length())
        for (i in 0 until arr.length()) {
            val given = when (val e = arr.opt(i)) {
                is String -> JSONObject().put("entity", e)
                is JSONObject -> e
                else -> return null
            }
            val entity = given.optString("entity", "")
            val conf = JSONObject()
                .put("tap_action", JSONObject().put("action", "toggle"))
                .put("hold_action", JSONObject().put("action", "more-info"))
            given.keys().forEach { k -> conf.put(k, given.get(k)) }
            // An action given as null replaces the default, and handleAction opens More Info for no action.
            for (k in listOf("tap_action", "hold_action")) if (given.has(k) && given.isNull(k)) conf.put(k, JSONObject().put("action", "more-info"))
            if (entity.substringBefore('.', "") == "scene") {
                conf.put("tap_action", JSONObject().put("action", "call-service").put("service", "scene.turn_on")
                    .put("target", JSONObject().put("entity_id", entity)))
            }
            buttons += conf
        }
        val chips = SpecialRows.buttonsBase(ctx, buttons, observe, side = 12f, top = if (footer) 8f else 16f, bottom = if (footer) 16f else 8f)
        val divider = View(ctx.context).apply { setBackgroundColor(ctx.theme.dividerColor) }
        return FractionalColumn(ctx.context).apply {
            if (footer) {
                addView(divider, LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(1f)).apply { topMargin = ctx.px(16f); bottomMargin = ctx.px(16f) })
                addView(chips, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            } else {
                addView(chips, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                addView(divider, LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(1f)).apply { bottomMargin = ctx.px(16f) })
            }
        }
    }
}
