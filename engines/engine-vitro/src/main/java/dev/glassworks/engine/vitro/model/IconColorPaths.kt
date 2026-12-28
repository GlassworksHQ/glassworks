/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import dev.glassworks.engine.vitro.compat.WebFallback

internal class IconColorPaths(view: ViewConfig) {
    class Path(val cards: List<CardConfig>, val colors: Map<String, String>)
    val fixed = ArrayList<Path>()
    val generated = ArrayList<Path>()

    init {
        fun walk(path: List<CardConfig>, dynamic: Boolean) {
            val card = path.last()
            val parent = path.getOrNull(path.size - 2)
            val rows = parent?.takeIf { it.type == WebFallback.AUTO_ENTITIES && AutoEntitiesConfig.generatedParam(it.raw) == "entities" }
            val colors = card.ownIconColors(rows)
            if (colors.isNotEmpty()) (if (dynamic) generated else fixed).add(Path(path, colors))
            val matched = dynamic || card.type == WebFallback.AUTO_ENTITIES
            for (child in CardRouter.producedCards(card, perEntity = false)) walk(path + child.value, matched)
        }
        for (root in CardRouter.viewRoots(view)) walk(listOf(root.card), false)
    }
}

/** With [source], include every possible rule, even one with no matches. Otherwise read only real rows. */
internal fun CardConfig.ownIconColors(source: CardConfig? = null): Map<String, String> {
    if (type != "entities" && !(type == "glance" && raw.defaultOn("show_icon"))) return emptyMap()
    val default = EntityRowConfig.explicitStateColor(raw)
    if (source == null && default !is RowStateColor.Custom) {
        val items = raw.optJSONArray("entities") ?: return emptyMap()
        if ((0 until items.length()).none { i ->
                val row = items.optJSONObject(i)
                row != null && (row.has("color") || row.has("row"))
            }) return emptyMap()
    }
    val colors = mutableMapOf<String, String>()
    fun record(value: RowStateColor?) {
        if (value is RowStateColor.Custom) colors[value.value] = type
    }
    fun row(item: EntityRowConfig) {
        record(item.stateColor ?: default)
        item.inner?.let(::row)
    }
    (source ?: this).entities().forEach(::row)
    if (source != null) {
        val rules = source.raw.optJSONObject("filter")?.optJSONArray("include")
        if (rules != null) for (i in 0 until rules.length()) {
            val rule = rules.optJSONObject(i)
            val options = if (rule != null && !rule.isNull("type")) rule else rule?.optJSONObject("options")
            record(options?.let(EntityRowConfig::explicitStateColor) ?: default)
            options?.optJSONObject("row")?.let { EntityRowConfig.parse(it)?.let(::row) }
        }
    }
    return colors
}
