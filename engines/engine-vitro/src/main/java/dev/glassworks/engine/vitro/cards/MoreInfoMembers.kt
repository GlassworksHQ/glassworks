/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * The members section of HA's More Info dialog (#1894): a group's or a scene's members as tiles, under the dialog's
 * control (`more-info-content.ts`, frontend 20261125.5, `_getEntityMemberIds` and `_entitiesSectionConfig`).
 */
internal object MoreInfoMembers {
    /** HA's light dialog's main controls (`light-main-control-changed`), which pick the members' tile feature. */
    const val BRIGHTNESS = "brightness"
    const val COLOR = "color"
    const val COLOR_TEMP = "color_temp"

    private const val COVER_SET_POSITION = 4
    private val BRIGHTNESS_MODES = setOf("brightness", "color_temp", "hs", "xy", "rgb", "rgbw", "rgbww", "white")
    private val COLOR_MODES = setOf("hs", "xy", "rgb", "rgbw", "rgbww")

    /**
     * HA's `_getEntityMemberIds`: none for a legacy `group.*` (its own dialog lists them), else `computeGroupMemberIds`
     * without the hidden ones. HA reads the registry entry's `capabilities.group_entities` first, then the state's
     * `group_entities`, then its `entity_id`; HA core writes the first two from one list in the same state write
     * (`Entity._async_calculate_state`, a capability attribute), so the state's attributes are enough here.
     */
    fun memberIds(entityId: String, s: EntityState?): List<String>? {
        if (entityId.substringBefore('.') == "group" || s == null) return null
        val ids = s.attributes["group_entities"]?.takeUnless { it == JSONObject.NULL } ?: s.attributes["entity_id"]
        val list = when (ids) {
            is List<*> -> ids.map { it.toString() }
            is JSONArray -> (0 until ids.length()).map { ids.opt(it).toString() }
            else -> return null
        }
        return list.filter { HaDisplay.registry[it]?.hidden != true }
    }

    /**
     * HA's `_entitiesSectionConfig`: one tile per member with a state, full width, its feature inline. A tile names the
     * device when the members' devices differ, and the entity when their names differ or they share one device; it
     * shows the area beside the state when their areas differ.
     */
    fun tiles(ids: List<String>, mainControl: String, store: EntityStore): List<JSONObject> {
        class Info(val id: String, val name: String?, val area: String?, val device: String?)
        val infos = ids.mapNotNull { id ->
            if (HaDisplay.registry[id]?.hidden == true) return@mapNotNull null
            val s = store[id] ?: return@mapNotNull null
            Info(id, HaDisplay.nameParts(id, s.friendlyName ?: id).entity, HaDisplay.areaOf(id), HaDisplay.registry[id]?.deviceId)
        }
        val sameName = infos.map { it.name }.toSet().size == 1
        val sameArea = infos.map { it.area }.toSet().size == 1
        val sameDevice = infos.map { it.device }.toSet().size == 1
        val name = JSONArray()
        if (!sameDevice) name.put(JSONObject().put("type", "device"))
        if (!sameName || sameDevice) name.put(JSONObject().put("type", "entity"))
        val stateContent = JSONArray().put("state")
        if (!sameArea) stateContent.put("area_name")
        return infos.map { info ->
            val features = JSONArray()
            feature(store[info.id], mainControl)?.let { features.put(JSONObject().put("type", it)) }
            JSONObject().put("type", "tile").put("entity", info.id).put("name", name).put("state_content", stateContent)
                .put("features_position", "inline").put("features", features)
                .put("grid_options", JSONObject().put("columns", 12))
        }
    }

    /**
     * The feature HA gives a member's tile: a cover's position, else the light's control for [mainControl]. The tile
     * doesn't draw `light-color` yet (#1899): until it does, those members show no control in color mode.
     */
    fun feature(s: EntityState?, mainControl: String): String? {
        s ?: return null
        val modes = colorModes(s)
        return when {
            s.domain == "cover" && s.supports(COVER_SET_POSITION) -> "cover-position"
            s.domain != "light" -> null
            mainControl == COLOR && modes.any { it in COLOR_MODES } -> "light-color"
            mainControl == COLOR_TEMP && "color_temp" in modes -> "light-color-temp"
            modes.any { it in BRIGHTNESS_MODES } -> "light-brightness"
            else -> null
        }
    }

    private fun colorModes(s: EntityState): List<String> = when (val v = s.attributes["supported_color_modes"]) {
        is List<*> -> v.mapNotNull { it?.toString() }
        is JSONArray -> (0 until v.length()).map { v.optString(it) }
        else -> emptyList()
    }
}

/**
 * The members section's view: hui-section's grid (`hui-grid-section.ts`) of one-row tiles, 16 px under the control
 * (`more-info-content`'s `hui-section { margin-top: var(--ha-space-4) }`), `--ha-section-grid-row-gap` apart and
 * `--ha-section-grid-row-height` tall. Its tiles are made again only when their configs change: HA memoizes the section's
 * config on the member list and the light's main control.
 */
internal class MoreInfoMembersView(private val ctx: VitroCardContext, private val entityId: String) : LinearLayout(ctx.context) {
    private var shown: String? = null

    /** The light dialog's main control ([MoreInfoMembers.BRIGHTNESS] until the dialog switches it). */
    var mainControl: String = MoreInfoMembers.BRIGHTNESS
        set(value) {
            field = value
            bind(ctx.store[entityId])
        }

    init {
        orientation = VERTICAL
        visibility = GONE
    }

    /** The tiles for [s], the group's state now. */
    fun bind(s: EntityState?) {
        val tiles = MoreInfoMembers.memberIds(entityId, s)?.let { MoreInfoMembers.tiles(it, mainControl, ctx.store) }.orEmpty()
        val key = tiles.joinToString("\n")
        if (key == shown) return
        shown = key
        removeAllViews()
        visibility = if (tiles.isEmpty()) GONE else VISIBLE
        val vars = ctx.theme.vars
        val gap = ctx.px(ThemeResolver.parseDimensionDp(vars["ha-section-grid-row-gap"], 8f))
        val row = ctx.px(ThemeResolver.parseDimensionDp(vars["ha-section-grid-row-height"], 56f))
        tiles.forEachIndexed { i, raw ->
            addView(TileCardView(ctx, CardConfig(type = "tile", raw = raw)), LayoutParams(LayoutParams.MATCH_PARENT, row).apply {
                if (i > 0) topMargin = gap
            })
        }
    }
}
