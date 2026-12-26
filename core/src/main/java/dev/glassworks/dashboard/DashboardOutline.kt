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

    /** Null where the configuration doesn't list its cards: one Home Assistant makes by itself. */
    fun of(config: JSONObject): List<String>? {
        val views = config.optJSONArray("views") ?: return null
        val view = objects(views).firstOrNull { !it.optBoolean("subview") } ?: return null
        val sections = view.optJSONArray("sections")?.let(::objects).orEmpty().filter { !it.has("strategy") }
        val columns = if (sections.isNotEmpty()) {
            val of = sections.map { s -> paired(objects(s.optJSONArray("cards")).flatMap(::kinds)) }.filter { it.isNotEmpty() }
            List(minOf(COLUMNS, of.size)) { c -> of.filterIndexed { i, _ -> i % COLUMNS == c }.joinToString("") }
        } else spread(objects(view.optJSONArray("cards")).map(::kinds).filter { it.isNotEmpty() })
        return columns.map { it.take(MOST) }.filter { it.isNotEmpty() }.takeIf { it.isNotEmpty() }
    }

    private fun objects(a: JSONArray?): List<JSONObject> = if (a == null) emptyList() else (0 until a.length()).mapNotNull(a::optJSONObject)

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

    private fun kinds(card: JSONObject): List<Char> {
        val type = card.optString("type").removePrefix("custom:")
        return when {
            type == "vertical-stack" -> objects(card.optJSONArray("cards")).flatMap(::kinds)
            type == "horizontal-stack" || type == "grid" -> objects(card.optJSONArray("cards")).flatMap(::kinds).let { k -> if (k.all { it == TILE }) paired(k).toList() else k }
            type == "conditional" -> card.optJSONObject("card")?.let(::kinds).orEmpty()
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
