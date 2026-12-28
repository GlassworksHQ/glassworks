/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import org.json.JSONArray
import org.json.JSONObject

/**
 * The entities a card's config names when Vitro doesn't know its schema (a custom card's, an island's): what
 * [CardRouter.scanReferencedEntities] subscribes and what an island page is seeded with. Out of LovelaceModel.kt for its
 * file ratchet (VitroGodFileRatchetTest).
 */
internal object ConfigEntities {
    /** A string that names an entity, not a file: `island.js`, `cover.jpg` and the like are no entities. */
    private fun entityNotFile(v: String): Boolean =
        CardRouter.isEntityId(v) && !v.startsWith("http") && !v.endsWith(".js") && !v.endsWith(".png") && !v.endsWith(".jpg") && !v.endsWith(".svg")

    /**
     * Every entity a custom card's config names, without knowing its schema: each string that is an entity id, each
     * key that is one (a per-entity map: `{"sensor.x": "red"}`), and each entity id a template inside a string names
     * ([templateEntities]). `type`, `icon` and the navigation and image keys are never entities.
     */
    fun scan(v: Any?, out: MutableSet<String>) {
        when (v) {
            is String -> if (entityNotFile(v)) out += v else if (v.indexOf('.') >= 0) templateEntities(v, out)
            is JSONArray -> for (i in 0 until v.length()) scan(v.opt(i), out)
            is JSONObject -> {
                val keys = v.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    if (k == "type" || k == "icon" || k == "navigation_path" || k == "url_path" || k == "image") continue
                    if (entityNotFile(k)) out += k
                    scan(v.opt(k), out)
                }
            }
        }
    }

    /**
     * The entities the actions in a card's config name themselves (HA's handleAction, `actionConfig.entity || config.entity`:
     * More Info of another entity than the card's), which the sheet reads from the store. Any `…_action` of the card and
     * of what it holds: rows, badges, elements, a header or footer, a tile's icon, an area's image. A card inside it
     * (`cards`, `card`) has its own walk. Trimmed as ActionConfig.parse reads it.
     */
    fun actionTargets(v: Any?, out: MutableSet<String>) {
        when (v) {
            is JSONArray -> for (i in 0 until v.length()) actionTargets(v.opt(i), out)
            is JSONObject -> for (k in v.keys()) {
                if (k == "cards" || k == "card") continue
                val value = v.opt(k)
                if (!k.endsWith("_action")) actionTargets(value, out)
                else ((value as? JSONObject)?.opt("entity") as? String)?.trim()?.takeIf { CardRouter.isEntityId(it) }?.let { out += it }
            }
        }
    }

    /**
     * The entity ids a template inside [s] names: a button-card JS template's `states['sensor.x']`, an apexcharts
     * `data_generator`'s `hass.states["sensor.x"]`, Jinja's `states('sensor.x')`, `is_state("sensor.x", …)` and
     * `states.sensor.x`. An id counts when it is quoted on both sides (`'`, `"` or a backtick) or follows `states.`, so
     * a template's own names (`this._config`, `entity.state`, `x.y`) never reach the entity subscription. Scanned by
     * hand at each dot, as [CardRouter.isEntityId] is: no pattern match per string.
     */
    fun templateEntities(s: String, out: MutableSet<String>) {
        fun word(c: Char) = c in 'a'..'z' || c in '0'..'9' || c == '_'
        var dot = s.indexOf('.')
        while (dot >= 0) {
            var start = dot
            while (start > 0 && word(s[start - 1])) start--
            var end = dot + 1
            while (end < s.length && word(s[end])) end++
            if (end - start > 2) {
                val before = if (start > 0) s[start - 1] else ' '
                val after = if (end < s.length) s[end] else ' '
                val quoted = (before == '\'' || before == '"' || before == '`') && after == before
                val dotted = start >= 7 && s.regionMatches(start - 7, "states.", 0, 7) && (start == 7 || !word(s[start - 8]))
                if (quoted || dotted) {
                    val id = s.substring(start, end)
                    if (entityNotFile(id)) out += id
                }
            }
            dot = s.indexOf('.', dot + 1)
        }
    }
}
