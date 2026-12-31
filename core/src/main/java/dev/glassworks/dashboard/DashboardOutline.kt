/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.dashboard

import org.json.JSONArray
import org.json.JSONObject

/**
 * What a dashboard's first view looks like from afar: its headings, and its cards by kind, size and name, in the groups they
 * stand in. Read from its Lovelace config, which holds no states, so there's no reading, picture or token in it, and it's only
 * ever in memory. Setup draws it on a wall panel and in Pocket ([OutlineArt]). Two that look alike are equal. Pure.
 */
data class DashboardOutline(
    val groups: List<Group>,
    /** How many views the dashboard has for this person, 0 when nobody can tell. */
    val views: Int,
    val form: Form = Form.SECTIONS,
    /** A sections view's own limit (`max_columns`). */
    val most: Int = MOST_COLUMNS,
) {
    /** How the view puts its groups: sections side by side, cards under the shortest column, one card alone, or a column beside the rest. */
    enum class Form { SECTIONS, MASONRY, PANEL, SIDEBAR }

    enum class Kind { HEADING, TILE, GRAPH, LIST, PICTURE, TEXT, DIAL, WEATHER, MEDIA, ROOM, BLANK }

    /** What a card is about, for its color and icon. */
    enum class About { LIGHT, COVER, CLIMATE, MEDIA, LOCK, SWITCH, POWER, CAMERA, WEATHER, PERSON, OTHER }

    /** [columns]: how much of a section's width it takes, of 12 for each column the section spans; [FULL], all of it. [rows]: the names in a [Kind.LIST]. */
    data class Item(val kind: Kind, val name: String = "", val about: About = About.OTHER, val columns: Int = FULL, val rows: List<String> = emptyList()) {
        val wide get() = columns > COLUMNS / 2
    }

    /** A section, or a card of a masonry view with what's stacked in it. [span]: as many columns of the view as it wants. */
    data class Group(val items: List<Item>, val span: Int = 1)

    val items: List<Item> get() = groups.flatMap { it.items }

    companion object {
        /** More than fits on any first screen. */
        const val MAX_ITEMS = 48
        /** No one section takes the room of the others. */
        const val MAX_IN_GROUP = 24
        const val MAX_GROUPS = 12
        const val MOST_COLUMNS = 4
        const val COLUMNS = 12
        const val FULL = 99
        private const val MAX_DEPTH = 6
        /** Cards looked at, whether or not they're drawn. */
        private const val MAX_CARDS = 256
        private const val MAX_NAME = 60
        private const val MAX_ROWS = 4
        /** Cards left of a view with some left out, for it to still look like that view. */
        private const val ENOUGH = 2

        /** For one Home Assistant makes up itself, or one that couldn't be read: cards that say nothing about what's on them. */
        val STAND_IN = DashboardOutline(
            List(4) { i -> Group(listOf(Item(Kind.HEADING)) + List(6) { Item(Kind.BLANK, columns = if ((i + it) % 5 == 4) FULL else COLUMNS / 2) }) }, views = 0,
        )

        /** Null for a config without views to read, or nothing in the first one: [STAND_IN] stands for it. */
        fun of(config: JSONObject?, viewer: Viewer = Viewer()): DashboardOutline? {
            if (config == null || config.has("strategy")) return null
            val views = objects(config.optJSONArray("views")).filter { !it.optBoolean("subview") && viewer.opens(it) }
            val first = views.firstOrNull()?.takeIf { !it.has("strategy") } ?: return null
            return Reader(viewer).read(first, views.size)
        }

        /** Home Assistant's own Home, from what it keeps of the house: its rooms, floor by floor. Null without any. */
        fun ofRooms(areas: JSONArray?, floors: JSONArray?): DashboardOutline? {
            val rooms = objects(areas, MAX_CARDS)
            val levels = objects(floors, MAX_CARDS)
            fun group(name: String, of: List<JSONObject>) = of.takeIf { it.isNotEmpty() }?.let { those ->
                Group((listOf(Item(Kind.HEADING, name)) + those.map { Item(Kind.ROOM, it.text("name").orEmpty(), columns = COLUMNS / 3) }).take(MAX_IN_GROUP), span = 3)
            }
            val alone = levels.size + (if (rooms.any { it.text("floor_id") == null }) 1 else 0) <= 1
            val groups = levels.mapNotNull { f -> group(if (alone) "" else f.text("name").orEmpty(), rooms.filter { it.text("floor_id") == f.text("floor_id") }) } +
                listOfNotNull(group("", rooms.filter { it.text("floor_id") == null }))
            return if (groups.isEmpty()) null else DashboardOutline(groups.take(MAX_GROUPS), views = 0, most = 3)
        }

        private fun objects(a: JSONArray?, most: Int = MAX_CARDS): List<JSONObject> =
            if (a == null) emptyList() else (0 until minOf(a.length(), most)).mapNotNull(a::optJSONObject)

        /** "light.reading_lamp" as Home Assistant names one without a name: "Reading lamp". */
        internal fun named(entity: String): String =
            entity.substringAfter('.').replace('_', ' ').trim().replaceFirstChar(Char::uppercase).take(MAX_NAME)

        /** Plain words only: a template, or Home Assistant's list of name parts, isn't something to show. */
        private fun JSONObject.text(key: String): String? =
            (opt(key) as? String)?.trim()?.takeIf { it.isNotEmpty() && "{{" !in it && "{%" !in it && "[[" !in it }?.take(MAX_NAME)

        private val LISTS = setOf("entities", "glance", "logbook", "todo-list", "shopping-list", "calendar", "area-list")
        private val DIALS = setOf("thermostat", "humidifier", "gauge")
        /** What takes half a section unless it says so. */
        private val HALF = setOf("tile", "button", "entity", "gauge", "sensor", "light", "mushroom-light-card", "mushroom-entity-card",
            "mushroom-template-card", "mushroom-cover-card", "mushroom-climate-card", "mushroom-media-player-card", "button-card")
    }

    private class Reader(private val viewer: Viewer) {
        private var left = MAX_CARDS
        private var room = MAX_ITEMS
        /** Something isn't drawn, as nobody can tell whether it shows now. */
        private var unsure = false

        fun read(view: JSONObject, views: Int): DashboardOutline? {
            val type = view.optString("type")
            val sections = view.optJSONArray("sections")
            val cards = objects(view.optJSONArray("cards"))
            val groups = when {
                sections != null -> objects(sections, MAX_CARDS).mapNotNull(::section)
                type == "sidebar" -> {
                    val (beside, main) = cards.partition { it.optJSONObject("view_layout")?.optString("position") == "sidebar" }
                    listOf(main, beside).map { part -> Group(part.flatMap { group { card(it, false, 0) } }.take(MAX_IN_GROUP)) }
                }
                else -> cards.take(if (type == "panel") 1 else cards.size).mapNotNull { c -> group { card(c, false, 0) }.takeIf { it.isNotEmpty() }?.let { Group(it) } }
            }.take(MAX_GROUPS)
            val drawn = groups.sumOf { g -> g.items.count { it.kind != Kind.HEADING } }
            if (groups.all { it.items.isEmpty() } || unsure && drawn < ENOUGH) return null
            val form = when {
                sections != null -> Form.SECTIONS
                type == "panel" -> Form.PANEL
                type == "sidebar" && groups[1].items.isNotEmpty() -> Form.SIDEBAR
                else -> Form.MASONRY
            }
            return DashboardOutline(groups, views, form, view.optInt("max_columns", MOST_COLUMNS).coerceIn(1, MOST_COLUMNS))
        }

        private fun section(s: JSONObject): Group? {
            if (s.has("strategy")) { unsure = true; return null }
            if (!shows(s)) return null
            val before = unsure
            unsure = false
            val items = group {
                s.text("title")?.let { put(Item(Kind.HEADING, it)) }
                for (c in objects(s.optJSONArray("cards"))) card(c, true, 0)
            }
            val hollow = unsure && items.none { it.kind != Kind.HEADING }
            unsure = unsure || before
            // A heading over cards that may not be there says too much.
            return if (items.isEmpty() || hollow) null else Group(items, s.optInt("column_span", 1).coerceIn(1, MOST_COLUMNS))
        }

        private var out = ArrayList<Item>()
        private fun group(fill: () -> Unit): List<Item> { out = ArrayList(); fill(); return out }
        private fun put(item: Item) { if (room > 0 && out.size < MAX_IN_GROUP) { room--; out.add(item) } }

        private fun shows(o: JSONObject): Boolean = when (viewer.sees(o)) { true -> true; false -> false; null -> { unsure = true; false } }

        private fun card(c: JSONObject, inGrid: Boolean, depth: Int, share: Int = 1) {
            if (depth > MAX_DEPTH || left <= 0 || room <= 0 || out.size >= MAX_IN_GROUP) return
            left--
            if (!shows(c)) return
            val type = c.optString("type").removePrefix("custom:")
            // Which entities it has, and whether it shows at all, hangs on their states.
            if (type == "entity-filter") { unsure = true; return }
            val inside = c.optJSONArray("cards")
            if (inside != null) {
                c.text("title")?.let { put(Item(Kind.HEADING, it)) }
                val columns = if (type == "horizontal-stack") inside.length() else if (type == "grid") c.optInt("columns", 3) else 1
                return objects(inside).forEach { card(it, inGrid, depth + 1, share * columns.coerceIn(1, 4)) }
            }
            c.optJSONObject("card")?.let { return card(it, inGrid, depth + 1, share) }
            val entity = c.text("entity")
            val about = about(entity, type)
            val name = c.text("name") ?: c.text("title") ?: c.text("heading") ?: (entity ?: c.text("area"))?.let(::named) ?: ""
            fun add(kind: Kind) = put(Item(kind, name, about, columns(c, type, inGrid, share)))
            when {
                type.isEmpty() || "chips" in type -> Unit
                type == "heading" || "title" in type -> put(Item(Kind.HEADING, name))
                type in LISTS -> put(Item(Kind.LIST, c.text("title").orEmpty(), about, columns(c, type, inGrid, share), rows(c)))
                type == "markdown" || "clock" in type && "weather" !in type -> put(Item(Kind.TEXT, c.text("title").orEmpty(), columns = columns(c, type, inGrid, share)))
                "mushroom" in type -> add(Kind.TILE)
                type == "area" -> add(if (c.optString("display_type") in setOf("compact", "icon")) Kind.TILE else Kind.PICTURE)
                type.startsWith("picture") || type == "map" || type == "iframe" || "camera" in type -> add(Kind.PICTURE)
                "graph" in type || "chart" in type || type.startsWith("energy") || type.startsWith("statistic") || type == "sensor" -> add(Kind.GRAPH)
                type in DIALS || "climate" in type || "thermostat" in type -> add(Kind.DIAL)
                "weather" in type -> add(Kind.WEATHER)
                "media" in type -> add(Kind.MEDIA)
                else -> add(Kind.TILE)
            }
        }

        /** A section has 12 columns for each one it spans. A tile takes 6 unless it says so, and most others 12. [share]: as many stand beside each other in its stack. */
        private fun columns(c: JSONObject, type: String, inGrid: Boolean, share: Int): Int {
            if (share > 1) return maxOf(COLUMNS / share, 3)
            if (!inGrid) return FULL
            val wants = c.optJSONObject("grid_options")?.opt("columns") ?: c.optJSONObject("layout_options")?.opt("grid_columns")?.let { if (it is Number) it.toDouble() * 3 else it }
            return when (wants) {
                is Number -> wants.toInt().coerceIn(2, COLUMNS * MOST_COLUMNS)
                "full" -> FULL
                else -> if (type in HALF) COLUMNS / 2 else COLUMNS
            }
        }

        private fun rows(c: JSONObject): List<String> {
            val entities = c.optJSONArray("entities") ?: return List(3) { "" }
            return (0 until minOf(entities.length(), MAX_CARDS)).asSequence().mapNotNull { i ->
                when (val e = entities.opt(i)) {
                    is String -> named(e)
                    is JSONObject -> if (viewer.sees(e) != true) null else e.text("name") ?: e.text("entity")?.let(::named)
                    else -> null
                }
            }.take(MAX_ROWS).toList().ifEmpty { List(3) { "" } }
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
    }
}

/**
 * Who looks, and on how large a screen (CSS px, as Home Assistant's page has them; 0: not known). What Home Assistant shows only
 * to someone, or only on some screens, can be told from that; what hangs on a state can't, as no states are read. Pure.
 */
class Viewer(private val userId: String? = null, private val width: Int = 0, private val height: Int = 0) {
    /** HA's hui-root._isVisible. A restricted view needs a known user on its list. */
    fun opens(view: JSONObject): Boolean = !view.has("visible") || when (val rule = view.opt("visible")) {
        true -> true
        is JSONArray -> userId != null && (0 until rule.length()).any { rule.optJSONObject(it)?.opt("user") == userId }
        else -> false
    }

    /** Whether a card or section shows, by its `visibility` and a conditional's `conditions`. Null: only its states would tell. */
    fun sees(o: JSONObject): Boolean? = both(all(o.opt("visibility")), all(o.opt("conditions").takeIf { o.optString("type") == "conditional" }))

    private fun both(a: Boolean?, b: Boolean?): Boolean? = if (a == false || b == false) false else if (a == null || b == null) null else true

    private fun all(list: Any?, depth: Int = 0): Boolean? {
        if (list == null || list == JSONObject.NULL) return true
        val a = list as? JSONArray ?: return null
        return (0 until a.length()).fold(true as Boolean?) { so, i -> both(so, holds(a.opt(i), depth)) }
    }

    private fun holds(c: Any?, depth: Int): Boolean? {
        if (c !is JSONObject || depth > 8) return null
        fun any(inner: JSONArray): Boolean? {
            val each = (0 until inner.length()).map { holds(inner.opt(it), depth + 1) }
            return if (true in each) true else if (null in each) null else false
        }
        return when (c.optString("condition")) {
            "user" -> c.optJSONArray("users")?.let { u -> userId?.let { id -> (0 until u.length()).any { u.opt(it) == id } } }
            "screen" -> media(c.optString("media_query"))
            "and", "or", "not" -> {
                // A group without conditions holds, whichever it is. They're a list, or one by itself.
                if (!c.has("conditions")) return true
                val inner = when (val those = c.opt("conditions")) { is JSONArray -> those; is JSONObject -> JSONArray().put(those); else -> return null }
                when (c.optString("condition")) { "and" -> all(inner, depth + 1); "or" -> any(inner); else -> any(inner)?.not() }
            }
            else -> null
        }
    }

    /** Only widths, heights and which way up it is: what Home Assistant's own editor writes. */
    private fun media(query: String): Boolean? {
        if (width <= 0 || height <= 0 || query.isBlank() || query.length > MAX_QUERY) return null
        val any = query.split(',').map { one ->
            one.trim().split(Regex("\\s+and\\s+")).fold(true as Boolean?) { so, part ->
                val m = FEATURE.matchEntire(part.trim())
                val (name, value) = m?.destructured ?: return@fold both(so, if (part.trim() in setOf("all", "screen")) true else null)
                val n = value.removeSuffix("px").trim().toFloatOrNull()
                both(so, when (name) {
                    "min-width" -> n?.let { width >= it }
                    "max-width" -> n?.let { width <= it }
                    "min-height" -> n?.let { height >= it }
                    "max-height" -> n?.let { height <= it }
                    "orientation" -> when (value) { "portrait" -> height >= width; "landscape" -> width > height; else -> null }
                    else -> null
                })
            }
        }
        return if (true in any) true else if (null in any) null else false
    }

    private companion object {
        /** Many times what the editor writes; matching takes the square of the length. */
        const val MAX_QUERY = 200
        val FEATURE = Regex("""\(\s*([a-z-]+)\s*:\s*([^)]+?)\s*\)""")
    }
}
