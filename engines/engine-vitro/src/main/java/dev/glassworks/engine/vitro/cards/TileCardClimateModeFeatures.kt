/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.view.View.GONE
import android.view.View.VISIBLE
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.text
import org.json.JSONObject

/**
 * One of HA's climate attribute mode features (frontend 20261125.5, `hui-climate-<kind>-modes-card-feature.ts` on
 * `HuiModeSelectCardFeatureBase`): the climate [attribute] it sets, its list of modes [modes], the
 * `ClimateEntityFeature` [bit] the climate must support, and the dropdown's slot icon [slotIcon].
 */
internal class ClimateModeFeature(val attribute: String, val modes: String, val bit: Int, val slotIcon: String)

/** HA's four climate attribute mode features by type (#3342). */
internal val CLIMATE_MODE_FEATURES = mapOf(
    "climate-fan-modes" to ClimateModeFeature("fan_mode", "fan_modes", 8, "mdi:fan"),
    "climate-preset-modes" to ClimateModeFeature("preset_mode", "preset_modes", 16, "mdi:tune-variant"),
    "climate-swing-modes" to ClimateModeFeature("swing_mode", "swing_modes", 32, "mdi:arrow-oscillating"),
    "climate-swing-horizontal-modes" to
        ClimateModeFeature("swing_horizontal_mode", "swing_horizontal_modes", 512, "mdi:arrow-oscillating"),
)

/**
 * `HuiModeSelectCardFeatureBase` for [f], shown for a climate that supports it:
 * - The modes are `filterModes` of the entity's list and the configured one, each named by
 *   `formatEntityAttributeValue`.
 * - `style: icons` is `ha-control-select`, which shows each mode's attribute icon (`ha-attribute-icon`) without its
 *   name, in the feature color.
 * - Any other style is the default dropdown (`ha-control-select-menu`, label hidden). It shows the current value's
 *   name when that value is one of the modes. The icon slot shows the value's attribute icon (none for a value
 *   without one), or the slot icon while the climate has no value. Each listed mode has its icon.
 * - A pick calls `climate.set_<attribute>`, and HA's state follows it.
 */
internal fun TileCardView.buildClimateModeFeature(f: ClimateModeFeature, cfg: JSONObject?, entityId: String): View {
    val ctx = cardContext
    val style = cfg?.text("style") ?: "dropdown"
    // `filterModes` keeps a configured mode only when the entity lists it (`includes`, strict), so a non-text one never shows.
    val configured = cfg?.optJSONArray(f.modes)?.let { a -> (0 until a.length()).mapNotNull { a.opt(it) as? String } }

    fun shown(s: EntityState?) = s != null && s.domain == "climate" && s.supports(f.bit)
    fun value(s: EntityState): String? = s.attributes[f.attribute]?.toString()?.takeIf { it.isNotEmpty() }
    fun modes(s: EntityState) = filterModes((s.attributes[f.modes] as? List<*>)?.mapNotNull { it?.toString() }.orEmpty(), configured)
    fun name(s: EntityState, mode: String) = HaStateDisplay.attributeValue(s, f.attribute, mode, ctx.haConfig())
    fun icon(s: EntityState, mode: String) = HaDisplay.attributeIcon(s, f.attribute, mode)

    fun pick(mode: String) {
        val cur = ctx.store[entityId] ?: return
        // A menu left open while the climate went unavailable, lost the feature or dropped the mode sends nothing: only
        // what it offers now. An `unknown` climate still takes a pick, as HA's enabled menu does.
        if (cur.state == "unavailable" || !shown(cur) || mode !in modes(cur)) return
        if (mode.isEmpty() || mode == value(cur)) return
        ctx.callOptimistic(
            cur.copy(attributes = cur.attributes + (f.attribute to mode)),
            "climate",
            "set_${f.attribute}",
            JSONObject().put("entity_id", entityId).put(f.attribute, mode),
        )
    }

    if (style == "icons") {
        val select = HaControlSelect(ctx)
        var shownOptions: List<Triple<String, String?, String>>? = null
        featureBinders += { s ->
            select.visibility = if (shown(s)) VISIBLE else GONE
            if (s != null && shown(s)) {
                val options = modes(s).map { Triple(it, icon(s, it), name(s, it)) }
                if (options != shownOptions) {
                    shownOptions = options
                    select.setOptions(options.map { (mode, glyph, label) -> HaControlSelect.Option(mode, glyph, null, label) { v -> pick(v) } })
                }
                select.contentDescription = HaDisplay.attributeName(s, f.attribute)
                select.bind(value(s), featureColor(s), s.state == "unavailable", background = disabledColor(ctx))
            }
        }
        return select
    }

    val menu = buildSelectMenuControl(ctx, hasLeadingIcon = true, label = "") { anchor ->
        val cur = ctx.store[entityId] ?: return@buildSelectMenuControl
        if (cur.state == "unavailable") return@buildSelectMenuControl
        anchor.showOptions(ctx.theme, modes(cur).map { it to name(cur, it) }, value(cur), { icon(cur, it) }, ::pick)
    }
    featureBinders += { s ->
        menu.box.visibility = if (shown(s)) VISIBLE else GONE
        if (s != null && shown(s)) {
            val current = value(s)
            val glyph = if (current == null) f.slotIcon else icon(s, current)
            menu.box.contentDescription = HaDisplay.attributeName(s, f.attribute)
            menu.bind(ctx, if (current != null && current in modes(s)) name(s, current) else "", s.state == "unavailable", glyph)
            // An empty `.icon` keeps the 10 px gap after it, so the value starts 20 px in, as with no icon at all.
            menu.leadingIcon?.visibility = if (glyph != null) VISIBLE else GONE
            menu.box.setPaddingRelative(ctx.px(if (glyph != null) 10f else 20f), 0, ctx.px(10f), 0)
        }
    }
    return menu.box
}
