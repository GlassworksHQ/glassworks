/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket.setup

import org.json.JSONArray
import org.json.JSONObject

/**
 * What a dashboard's first view looks like from afar: its headings, and its cards by kind, size and name. Read from its
 * Lovelace config, which holds no states, so there's no reading, picture or token in it, and it's only ever in memory.
 * Pure.
 */
internal class DashboardOutline(val items: List<Item>, val views: Int) {
    enum class Kind { HEADING, TILE, GRAPH, LIST, PICTURE, TEXT }

    /** What a card is about, for its color and icon. */
    enum class About { LIGHT, COVER, CLIMATE, MEDIA, LOCK, SWITCH, POWER, CAMERA, WEATHER, PERSON, OTHER }

    /** [wide]: the whole width of a phone, not half. [rows]: the names in a [Kind.LIST]. */
    class Item(val kind: Kind, val name: String = "", val about: About = About.OTHER, val wide: Boolean = true, val rows: List<String> = emptyList())

    companion object {
        /** More than fits on any phone's first screen. */
        const val MAX_ITEMS = 24
        private const val MAX_DEPTH = 6
        private const val MAX_NAME = 60

        /** One Home Assistant makes up itself (a strategy), or one that couldn't be read: rooms, lights and a graph. */
        val GENERIC = DashboardOutline(
            listOf(
                Item(Kind.HEADING), Item(Kind.TILE, about = About.LIGHT, wide = false), Item(Kind.TILE, about = About.LIGHT, wide = false),
                Item(Kind.TILE, about = About.COVER, wide = false), Item(Kind.TILE, about = About.MEDIA, wide = false),
                Item(Kind.HEADING), Item(Kind.TILE, about = About.LOCK), Item(Kind.TILE, about = About.CLIMATE), Item(Kind.GRAPH),
                Item(Kind.HEADING), Item(Kind.TILE, about = About.SWITCH, wide = false), Item(Kind.TILE, about = About.POWER, wide = false),
            ),
            views = 0,
        )

        fun of(config: JSONObject?): DashboardOutline {
            val views = config?.optJSONArray("views") ?: return GENERIC
            val shown = (0 until views.length()).mapNotNull(views::optJSONObject).filter { !it.optBoolean("subview") }
            val first = shown.firstOrNull() ?: return GENERIC
            val out = ArrayList<Item>()
            val sections = first.optJSONArray("sections")
            if (sections != null) {
                for (i in 0 until sections.length()) {
                    val section = sections.optJSONObject(i) ?: continue
                    section.text("title")?.let { out.put(Item(Kind.HEADING, it)) }
                    section.optJSONArray("cards")?.let { cards(it, inGrid = true, 0, out) }
                }
            } else {
                first.optJSONArray("cards")?.let { cards(it, inGrid = false, 0, out) }
            }
            return if (out.isEmpty()) GENERIC else DashboardOutline(out, shown.size)
        }

        private fun MutableList<Item>.put(item: Item) { if (size < MAX_ITEMS) add(item) }

        private fun cards(cards: JSONArray, inGrid: Boolean, depth: Int, out: MutableList<Item>, half: Boolean = false) {
            if (depth > MAX_DEPTH) return
            for (i in 0 until cards.length()) {
                if (out.size >= MAX_ITEMS) return
                card(cards.optJSONObject(i) ?: continue, inGrid, depth, out, half)
            }
        }

        private fun card(c: JSONObject, inGrid: Boolean, depth: Int, out: MutableList<Item>, half: Boolean) {
            val type = c.optString("type").removePrefix("custom:")
            val inside = c.optJSONArray("cards")
            if (inside != null) {
                c.text("title")?.let { out.put(Item(Kind.HEADING, it)) }
                val columns = if (type == "horizontal-stack") inside.length() else if (type == "grid") c.optInt("columns", 3) else 1
                return cards(inside, inGrid, depth + 1, out, half = columns > 1)
            }
            c.optJSONObject("card")?.let { return card(it, inGrid, depth + 1, out, half) }
            val entity = c.text("entity")
            val about = about(entity, type)
            val name = c.text("name") ?: c.text("title") ?: c.text("heading") ?: entity?.let(::named) ?: ""
            when {
                type == "heading" -> out.put(Item(Kind.HEADING, name))
                type in LISTS -> out.put(Item(Kind.LIST, c.text("title").orEmpty(), about, rows = rows(c)))
                type == "markdown" -> out.put(Item(Kind.TEXT, c.text("title").orEmpty()))
                type.startsWith("picture") || type == "map" || type == "iframe" || "camera" in type || type == "webrtc-camera" ->
                    out.put(Item(Kind.PICTURE, name, if (about == About.OTHER && "picture" in type) About.OTHER else about))
                "graph" in type || "chart" in type || type.startsWith("energy") || type.startsWith("statistic") || type == "sensor" ->
                    out.put(Item(Kind.GRAPH, name, about))
                else -> out.put(Item(Kind.TILE, name, about, wide = wide(c, inGrid, half)))
            }
        }

        /** A sections view has 12 columns, and a tile takes 6 unless it says so. */
        private fun wide(c: JSONObject, inGrid: Boolean, half: Boolean): Boolean {
            if (!inGrid) return !half
            val columns = c.optJSONObject("grid_options")?.opt("columns") ?: c.optJSONObject("layout_options")?.opt("grid_columns")?.let { if (it is Int) it * 3 else it }
            return when (columns) {
                is Number -> columns.toInt() > 6
                "full" -> true
                else -> !half && c.optString("type") !in HALF_IN_GRID
            }
        }

        private fun rows(c: JSONObject): List<String> {
            val entities = c.optJSONArray("entities") ?: return List(3) { "" }
            return (0 until entities.length()).mapNotNull { i ->
                when (val e = entities.opt(i)) {
                    is String -> named(e)
                    is JSONObject -> e.text("name") ?: e.text("entity")?.let(::named)
                    else -> null
                }
            }.take(MAX_ROWS).ifEmpty { List(3) { "" } }
        }

        private fun about(entity: String?, type: String): About = when (entity?.substringBefore('.')) {
            "light" -> About.LIGHT
            "cover", "valve" -> About.COVER
            "climate", "water_heater", "humidifier", "fan" -> About.CLIMATE
            "media_player", "remote" -> About.MEDIA
            "lock", "alarm_control_panel" -> About.LOCK
            "switch", "input_boolean", "automation", "script", "scene", "button", "input_button" -> About.SWITCH
            "camera", "image" -> About.CAMERA
            "weather", "sun" -> About.WEATHER
            "person", "device_tracker", "zone" -> About.PERSON
            else -> when {
                "weather" in type -> About.WEATHER
                "light" in type -> About.LIGHT
                "thermostat" in type || "climate" in type -> About.CLIMATE
                "media" in type -> About.MEDIA
                "energy" in type || "power" in type -> About.POWER
                "person" in type -> About.PERSON
                else -> About.OTHER
            }
        }

        /** "light.reading_lamp" as Home Assistant names one without a name: "Reading lamp". */
        internal fun named(entity: String): String =
            entity.substringAfter('.').replace('_', ' ').trim().replaceFirstChar(Char::uppercase).take(MAX_NAME)

        /** Plain words only: a template, or Home Assistant's list of name parts, isn't something to show. */
        private fun JSONObject.text(key: String): String? =
            (opt(key) as? String)?.trim()?.takeIf { it.isNotEmpty() && "{{" !in it && "{%" !in it && "[[" !in it }?.take(MAX_NAME)

        private const val MAX_ROWS = 4
        private val LISTS = setOf("entities", "logbook", "todo-list", "shopping-list", "calendar", "entity-filter", "area-list")
        private val HALF_IN_GRID = setOf("tile", "button", "entity", "gauge", "sensor", "light", "custom:mushroom-light-card", "custom:mushroom-entity-card",
            "custom:mushroom-template-card", "custom:mushroom-cover-card", "custom:mushroom-chips-card", "custom:button-card")
    }
}
