/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.view.View.GONE
import android.view.View.VISIBLE
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.text
import org.json.JSONObject

/**
 * One of HA's mode features on `HuiModeSelectCardFeatureBase` (frontend 20261125.5): the [domain]'s [attribute] it sets
 * through [service], its list of modes [modes] (the config's list has the same name unless [configKey] says otherwise),
 * the `supported_features` [bit] the entity must have (none: any entity of the domain), and the dropdown's slot icon
 * [slotIcon]. With [order] the entity's state is the mode, and its modes sort by it, reversed.
 */
internal class ModeSelectFeature(
    val domain: String,
    val attribute: String,
    val modes: String,
    val bit: Int?,
    val slotIcon: String,
    val configKey: String = modes,
    val defaultStyle: String = "dropdown",
    val service: String = "set_$attribute",
    val order: List<String>? = null,
    val label: String? = null,
    /** `_allowIconsStyle` and `_showDropdownOptionIcons`: without, always a dropdown, with the slot icon and none on its modes. */
    val icons: Boolean = true,
)

/** `OPERATION_MODES` (`data/water_heater.ts`). */
internal val WATER_HEATER_MODE_ORDER = listOf("electric", "gas", "heat_pump", "eco", "performance", "high_demand", "off")

/** HA's four climate attribute mode features (#3342), the humidifier's modes and the water heater's by type. */
internal val MODE_SELECT_FEATURES = mapOf(
    "climate-fan-modes" to ModeSelectFeature("climate", "fan_mode", "fan_modes", 8, "mdi:fan"),
    "climate-preset-modes" to ModeSelectFeature("climate", "preset_mode", "preset_modes", 16, "mdi:tune-variant"),
    "climate-swing-modes" to ModeSelectFeature("climate", "swing_mode", "swing_modes", 32, "mdi:arrow-oscillating"),
    "climate-swing-horizontal-modes" to
        ModeSelectFeature("climate", "swing_horizontal_mode", "swing_horizontal_modes", 512, "mdi:arrow-oscillating"),
    "water-heater-operation-modes" to ModeSelectFeature(
        "water_heater", "operation_mode", "operation_list", null, "mdi:water-boiler", configKey = "operation_modes",
        defaultStyle = "icons", order = WATER_HEATER_MODE_ORDER, label = "ui.card.water_heater.mode",
    ),
    "humidifier-modes" to ModeSelectFeature("humidifier", "mode", "available_modes", 1, "mdi:tune-variant", configKey = "modes"),
    "vacuum-fan-speed" to ModeSelectFeature("vacuum", "fan_speed", "fan_speed_list", 32, "mdi:fan", configKey = "fan_speeds", icons = false),
)

/**
 * `HuiModeSelectCardFeatureBase` for [f], shown for an entity of its domain that supports it:
 * - The modes are `filterModes` of the entity's list and the configured one, each named by
 *   `formatEntityAttributeValue`.
 * - `style: icons` is `ha-control-select`, which shows each mode's attribute icon (`ha-attribute-icon`) without its
 *   name, in the feature color (a water heater's in its state color, `_controlSelectStyle`).
 * - Any other style is the default dropdown (`ha-control-select-menu`, label hidden). It shows the current value's
 *   name when that value is one of the modes. The icon slot shows the value's attribute icon (none for a value
 *   without one), or the slot icon while the entity has no value. Each listed mode has its icon.
 * - A pick calls the feature's service, and HA's state follows it.
 */
internal fun FeatureHost.buildModeSelectFeature(f: ModeSelectFeature, cfg: JSONObject?, entityId: String): View {
    val style = if (f.icons) cfg?.text("style") ?: f.defaultStyle else "dropdown"
    // `filterModes` keeps a configured mode only when the entity lists it (`includes`, strict), so a non-text one never shows.
    val configured = cfg?.optJSONArray(f.configKey)?.let { a -> (0 until a.length()).mapNotNull { a.opt(it) as? String } }

    fun shown(s: EntityState?) = s != null && s.domain == f.domain && (f.bit == null || s.supports(f.bit))
    fun value(s: EntityState): String? =
        if (f.order != null) s.state else s.attributes[f.attribute]?.toString()?.takeIf { it.isNotEmpty() }
    fun modes(s: EntityState): List<String> {
        val listed = (s.attributes[f.modes] as? List<*>)?.mapNotNull { it?.toString() }.orEmpty()
        return filterModes(if (f.order != null) sortedModes(listed, f.order).reversed() else listed, configured)
    }
    fun name(s: EntityState, mode: String) =
        if (f.order != null) HaDisplay.stateLabel(s.copy(state = mode)) ?: mode
        else HaStateDisplay.attributeValue(s, f.attribute, mode, ctx.haConfig())
    fun label(s: EntityState) = f.label?.let { HaText.ui(it) }?.ifEmpty { null } ?: HaDisplay.attributeName(s, f.attribute)
    fun icon(s: EntityState, mode: String) = HaDisplay.attributeIcon(s, f.attribute, mode)

    fun pick(mode: String) {
        val cur = ctx.store[entityId] ?: return
        // A menu left open while the entity went unavailable, lost the feature or dropped the mode sends nothing: only
        // what it offers now. An `unknown` entity still takes a pick, as HA's enabled menu does.
        if (cur.state == "unavailable" || !shown(cur) || mode !in modes(cur)) return
        if (mode.isEmpty() || mode == value(cur)) return
        ctx.callOptimistic(
            cur.copy(state = if (f.order != null) mode else cur.state, attributes = cur.attributes + (f.attribute to mode)),
            f.domain,
            f.service,
            JSONObject().put("entity_id", entityId).put(f.attribute, mode),
        )
    }

    if (style == "icons") {
        val select = HaControlSelect(ctx, guardTap = true)
        var shownOptions: List<Triple<String, String?, String>>? = null
        featureBinders += { s ->
            select.visibility = if (shown(s)) VISIBLE else GONE
            if (s != null && shown(s)) {
                val options = modes(s).map { Triple(it, icon(s, it), name(s, it)) }
                if (options != shownOptions) {
                    shownOptions = options
                    select.setOptions(options.map { (mode, glyph, label) -> HaControlSelect.Option(mode, glyph, null, label, haIcon = true) { v -> pick(v) } })
                }
                select.contentDescription = label(s)
                val color = if (f.order != null) HaStateColor.of(ctx, s) ?: featureColor(s) else featureColor(s)
                select.bind(value(s), color, s.state == "unavailable", background = ctx.featureDisabled)
            }
        }
        return select
    }

    val menu = buildSelectMenuControl(ctx, hasLeadingIcon = true, label = "") { anchor ->
        val cur = ctx.store[entityId] ?: return@buildSelectMenuControl
        if (cur.state == "unavailable") return@buildSelectMenuControl
        anchor.showOptions(ctx.theme, modes(cur).map { it to name(cur, it) }, value(cur), { if (f.icons) icon(cur, it) else null }, ::pick)
    }
    featureBinders += { s ->
        menu.box.visibility = if (shown(s)) VISIBLE else GONE
        if (s != null && shown(s)) {
            val current = value(s)
            val glyph = if (current == null || !f.icons) f.slotIcon else icon(s, current)
            menu.box.contentDescription = label(s)
            menu.bind(ctx, if (current != null && current in modes(s)) name(s, current) else "", s.state == "unavailable", glyph)
            // An empty `.icon` keeps the 10 px gap after it, so the value starts 20 px in, as with no icon at all.
            menu.leadingIcon?.visibility = if (glyph != null) VISIBLE else GONE
            menu.box.setPaddingRelative(ctx.px(if (glyph != null) 10f else 20f), 0, ctx.px(10f), 0)
        }
    }
    return menu.box
}

/**
 * [modes] sorted as HA's compare functions sort them (`order[a] - order[b]`), stable. A mode HA doesn't list compares
 * as NaN there, which a sort takes as equal, so it stays where it is among its neighbors.
 */
internal fun sortedModes(modes: List<String>, order: List<String>): List<String> {
    val out = ArrayList<String>(modes.size)
    for (m in modes) {
        val rank = order.indexOf(m)
        var at = out.size
        while (rank >= 0 && at > 0 && order.indexOf(out[at - 1]) > rank) at--
        out.add(at, m)
    }
    return out
}
