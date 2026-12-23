/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaRelease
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
    fun tiles(ids: List<String>, mainControl: String, store: EntityStore, memberColor: Boolean = true): List<JSONObject> {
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
            feature(store[info.id], mainControl, memberColor)?.let { features.put(JSONObject().put("type", it)) }
            JSONObject().put("type", "tile").put("entity", info.id).put("name", name).put("state_content", stateContent)
                .put("features_position", "inline").put("features", features)
                .put("grid_options", JSONObject().put("columns", 12))
        }
    }

    /** The feature HA gives a member's tile for the dialog's current control. Without [memberColor], a light has none in color mode. */
    fun feature(s: EntityState?, mainControl: String, memberColor: Boolean = true): String? {
        s ?: return null
        val modes = colorModes(s)
        return when {
            s.domain == "cover" && s.supports(COVER_SET_POSITION) -> "cover-position"
            s.domain != "light" -> null
            mainControl == COLOR && !memberColor -> null
            mainControl == COLOR && modes.any { it in LIGHT_COLOR_MODES } -> "light-color"
            mainControl == COLOR_TEMP && "color_temp" in modes -> "light-color-temp"
            modes.any { it in BRIGHTNESS_MODES } -> "light-brightness"
            else -> null
        }
    }

    private fun colorModes(s: EntityState): List<String> = when (val v = s.attributes["supported_color_modes"]) {
        is List<*> -> v.mapNotNull { it?.toString() }
        is JSONArray -> (0 until v.length()).mapNotNull { v.opt(it)?.toString() }
        else -> emptyList()
    }

    /** `light-main-control-changed`: the light dialog's [mode] as the members' main control (more-info-content). */
    fun controlOf(mode: LightMode): String = when (mode) {
        LightMode.BRIGHTNESS -> BRIGHTNESS
        LightMode.COLOR -> COLOR
        LightMode.TEMP -> COLOR_TEMP
    }
}

/**
 * [mounted] with more-info-content's members section after it in [body] (#1894): a group's or a scene's members as
 * tiles ([MoreInfoMembers]), inside HA's `.content` (24 px sides, whatever the dialog's own padding), shown while it has
 * members. [showing] is told the
 * section, then null once it's released.
 */
internal fun withMembersSection(
    ctx: VitroCardContext,
    body: LinearLayout,
    entityId: String,
    mounted: MoreInfoBinding,
    showing: (MoreInfoMembersView?) -> Unit,
): MoreInfoBinding {
    val section = MoreInfoMembersView(ctx, entityId)
    showing(section)
    body.addView(section, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        topMargin = ctx.px(16f)
        val side = (ctx.px(24f) - body.paddingLeft).coerceAtLeast(0)
        marginStart = side
        marginEnd = side
    })
    return object : MoreInfoBinding {
        override fun bind(state: EntityState?) {
            mounted.bind(state)
            section.bind(state)
        }

        override fun onReconnected() = mounted.onReconnected()

        override fun release() {
            mounted.release()
            section.release()
            showing(null)
        }
    }
}

/**
 * The members section's view: hui-section's grid (`hui-grid-section.ts`) of one-row tiles, 16 px under the control
 * (`more-info-content`'s `hui-section { margin-top: var(--ha-space-4) }`), `--ha-section-grid-row-gap` apart and
 * `--ha-section-grid-row-height` tall. Its tiles are made again only when their configs change: HA memoizes the section's
 * config on the member list and the light's main control. Each tile follows its own member's state; the section also
 * follows the listed members (a member whose state arrives, or whose features change), until it leaves the window.
 */
internal class MoreInfoMembersView(private val ctx: VitroCardContext, private val entityId: String) : LinearLayout(ctx.context) {
    private var shown: String? = null

    /** The listed members' subscriptions, by entity id. */
    private val subs = HashMap<String, () -> Unit>()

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
        val ids = MoreInfoMembers.memberIds(entityId, s).orEmpty()
        follow(ids)
        val tiles = MoreInfoMembers.tiles(ids, mainControl, ctx.store, HaRelease.has(HaChange.LIGHT_GROUP_MEMBER_COLOR, ctx.haConfig()))
        val key = tiles.joinToString("\n")
        if (key == shown) return
        shown = key
        removeAllViews()
        visibility = if (tiles.isEmpty()) GONE else VISIBLE
        val vars = ctx.theme.vars
        val gap = ctx.px(ThemeResolver.parseDimensionDp(vars["ha-section-grid-row-gap"], 8f))
        val row = ctx.px(ThemeResolver.parseDimensionDp(vars["ha-section-grid-row-height"], 56f))
        val gridCtx = VitroCardContext(ctx.session, ctx.scope.forChild(ctx.scope.cardVars, "grid"))
        tiles.forEachIndexed { i, raw ->
            addView(TileCardView(gridCtx, CardConfig(type = "tile", raw = raw)), LayoutParams(LayoutParams.MATCH_PARENT, row).apply {
                if (i > 0) topMargin = gap
            })
        }
    }

    /** Home Assistant is asked for the members the dashboard doesn't follow, all at once, until [release] (#3701). */
    private var ending: (() -> Unit)? = null
    private var asked: Set<String> = emptySet()

    /** A bind is on its way: a large group's states come together, and draw once. */
    private var binding = false

    /**
     * Follows [ids]' states (the store calls from any thread): each change binds the section again on the main thread. A
     * member that is a group is a tile like any other; its own members wait until it's opened.
     */
    private fun follow(ids: List<String>) {
        val wanted = ids.toSet()
        if (wanted != asked) {
            // The new ones first, so that a member in both lists stays.
            val before = ending
            asked = wanted
            ending = if (wanted.isEmpty()) null else ctx.session.followWhile(wanted)
            before?.invoke()
        }
        subs.keys.filter { it !in wanted }.forEach { subs.remove(it)?.invoke() }
        for (id in wanted) {
            if (id in subs) continue
            subs[id] = ctx.store.subscribe(id) { _ -> ctx.main.post(::changed) }
        }
    }

    private fun changed() {
        if (binding || subs.isEmpty()) return
        binding = true
        ctx.main.post {
            binding = false
            if (subs.isNotEmpty()) bind(ctx.store[entityId])
        }
    }

    /** Stops following the members (the section is removed, or the sheet draws its body again). */
    fun release() {
        subs.values.forEach { it() }
        subs.clear()
        asked = emptySet()
        ending?.invoke()
        ending = null
    }

    override fun onDetachedFromWindow() {
        release()
        super.onDetachedFromWindow()
    }
}
