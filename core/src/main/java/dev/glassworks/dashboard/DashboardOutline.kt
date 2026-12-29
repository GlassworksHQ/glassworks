/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */
package dev.glassworks.dashboard

import org.json.JSONArray
import org.json.JSONObject

/**
 * What a dashboard's opening view looks like from afar: up to three columns of cards, a letter each. Read from the
 * configuration the app has anyway while setup asks which dashboard opens; nothing of what the cards show is in it.
 */
object DashboardOutline {
    const val TILE = 'o'
    const val PAIR = '2'
    const val GRAPH = 'g'
    const val DIAL = 'd'
    const val WEATHER = 'w'
    const val MEDIA = 'm'
    const val PICTURE = 'p'
    const val LIST = 'e'

    private const val COLUMNS = 3
    private const val MOST = 6
    private const val MAX_DEPTH = 12
    private const val MAX_OBJECTS = 128
    private const val SYMBOLS = "$TILE$PAIR$GRAPH$DIAL$WEATHER$MEDIA$PICTURE$LIST"

    internal fun valid(columns: List<String>) = columns.size in 1..COLUMNS &&
        columns.all { it.length in 1..MOST && it.all { kind -> kind in SYMBOLS } }

    /** Null where the configuration doesn't list its cards: one Home Assistant makes by itself. */
    fun of(config: JSONObject, userId: String? = null): List<String>? {
        if (config.has("strategy")) return null
        val views = config.optJSONArray("views") ?: return null
        val view = objects(views).firstOrNull { !it.optBoolean("subview") && visible(it, userId) } ?: return null
        if (view.has("strategy")) return null
        val reader = Reader()
        val sections = view.optJSONArray("sections")?.let(::objects).orEmpty().filter { !it.has("strategy") }
        val columns = if (sections.isNotEmpty()) {
            val of = sections.map { s -> paired(objects(s.optJSONArray("cards")).flatMap { reader.kinds(it) }) }.filter { it.isNotEmpty() }
            List(minOf(COLUMNS, of.size)) { c -> of.filterIndexed { i, _ -> i % COLUMNS == c }.joinToString("") }
        } else spread(objects(view.optJSONArray("cards")).map { reader.kinds(it) }.filter { it.isNotEmpty() })
        return columns.map { it.take(MOST) }.filter { it.isNotEmpty() }.takeIf { it.isNotEmpty() }
    }

    /** HA's hui-root._isVisible. A restricted view needs a known user on its list. */
    private fun visible(view: JSONObject, userId: String?): Boolean = !view.has("visible") || when (val rule = view.opt("visible")) {
        true -> true
        is JSONArray -> userId != null && (0 until rule.length()).any { rule.optJSONObject(it)?.opt("user") == userId }
        else -> false
    }

    private fun objects(a: JSONArray?): List<JSONObject> = if (a == null) emptyList() else (0 until minOf(a.length(), MAX_OBJECTS)).mapNotNull(a::optJSONObject)

    /** Each card under the shortest column, as Home Assistant's masonry has them. */
    private fun spread(cards: List<List<Char>>): List<String> {
        val columns = List(COLUMNS) { StringBuilder() }
        val tall = FloatArray(COLUMNS)
        for (card in cards) {
            val c = tall.indices.minByOrNull { tall[it] }!!
            columns[c].append(card.joinToString(""))
            tall[c] += card.sumOf { high(it).toDouble() }.toFloat()
        }
        return columns.map { it.toString() }
    }

    /** Small tiles share a row in a section. */
    private fun paired(kinds: List<Char>): String = kinds.joinToString("").replace("$TILE$TILE", "$PAIR")

    /** How tall one is, against a tile. */
    fun high(kind: Char): Float = when (kind) {
        GRAPH, LIST -> 2f
        DIAL, PICTURE -> 2.5f
        WEATHER, MEDIA -> 1.5f
        else -> 1f
    }

    private class Reader {
        private var remaining = MAX_OBJECTS

        fun kinds(card: JSONObject, depth: Int = 0): List<Char> {
            if (depth >= MAX_DEPTH || remaining <= 0) return emptyList()
            remaining--
            val type = (card.opt("type") as? String)?.removePrefix("custom:") ?: return emptyList()
            if (type == "conditional") return card.optJSONObject("card")?.let { kinds(it, depth + 1) }.orEmpty()
            if (type == "vertical-stack" || type == "horizontal-stack" || type == "grid") {
                val children = objects(card.optJSONArray("cards")).flatMap { kinds(it, depth + 1) }
                return if (type != "vertical-stack" && children.all { it == TILE }) paired(children).toList() else children
            }
            return symbol(type)
        }
    }

    private fun symbol(type: String): List<Char> {
        return when {
            type.isEmpty() || "heading" in type || "title" in type || "chips" in type -> emptyList()
            "graph" in type || "chart" in type || type.startsWith("energy") || type == "sensor" -> listOf(GRAPH)
            type == "thermostat" || type == "gauge" || type == "humidifier" || "climate" in type -> listOf(DIAL)
            "weather" in type || "clock" in type -> listOf(WEATHER)
            "media" in type -> listOf(MEDIA)
            "picture" in type || "camera" in type || type == "map" || type == "iframe" || type == "area" -> listOf(PICTURE)
            type == "entities" || type == "glance" || type == "logbook" || "list" in type || type == "calendar" || type == "markdown" -> listOf(LIST)
            else -> listOf(TILE)
        }
    }
}
