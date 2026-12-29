/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import dev.glassworks.engine.vitro.island.VitroIslandServer
import dev.glassworks.engine.vitro.model.HaStringCompare
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** ha-sidebar.ts:computePanels and data/panel.ts, frontend 20261125.1. */
internal data class SidebarPanel(
    val path: String, val title: String, val icon: String?, val dashboard: Boolean,
    val admin: Boolean, val show: Boolean, val defaultVisible: Boolean, val configured: Boolean,
) {
    fun label(): String = when (path) {
        "marketplace" -> "Marketplace"
        else -> HaText.ui("panel.$title").ifEmpty { title }
    }

    companion object {
        private val stock = mapOf(
            "calendar" to "calendar", "energy" to "lightning-bolt", "history" to "chart-box",
            "logbook" to "format-list-bulleted-type", "map" to "map", "media-browser" to "play-box-multiple",
            "todo" to "clipboard-list",
        )
        private val fixed = setOf("config", "profile", "notfound")
        private val builtIn = listOf("energy", "map", "logbook", "history")

        fun of(path: String, panel: JSONObject): SidebarPanel? {
            if (path in fixed || path.isBlank() || path.any { it in "\\?#" }) return null
            if ('/' in path && (path.split('/').any { it.isBlank() } || !VitroIslandServer.safePath("/$path"))) return null
            val icon = (panel.opt("icon") as? String)?.takeIf { it.isNotEmpty() } ?: stock[path]?.let { "mdi:$it" }
            return SidebarPanel(path, panel.opt("title") as? String ?: "", icon, panel.opt("component_name") == "lovelace",
                panel.optBoolean("require_admin"), panel.opt("show_in_sidebar") != false,
                panel.opt("default_visible") != false, panel.optJSONObject("config") != null)
        }

        fun visible(panels: List<SidebarPanel>, admin: Boolean, prefs: SidebarPreferences, nested: Boolean = false): List<SidebarPanel> {
            val home = if (prefs.home == "lovelace" && panels.none { it.path == "lovelace" && it.configured }) "home" else prefs.home
            val names = HaStringCompare(Locale.forLanguageTag(HaLocale.current.language))
            fun rank(path: String, list: List<String>) = list.indexOf(path).takeIf { it >= 0 } ?: Int.MAX_VALUE
            return panels.filter { p ->
                (nested || '/' !in p.path) && (admin || !p.admin) && (p.path == home || (p.title.isNotEmpty() && p.show && p.path !in prefs.hidden &&
                    (p.defaultVisible || p.path in prefs.order)))
            }.sortedWith(compareBy<SidebarPanel> { rank(it.path, prefs.order) }.thenBy { it.path != home }
                .thenBy { !it.dashboard }.thenBy { if (it.dashboard) 0 else rank(it.path, builtIn) }
                .thenComparator { a, b -> names.compare(a.title, b.title) })
        }

        /** getSelectedPanelUrlPath: match whole segments among the listed panels, then fall back to the first segment. */
        fun selected(path: String, nested: List<String>): String = nested.fold(path.substringBefore('/')) { best, candidate ->
            if (candidate.length > best.length && (path == candidate || path.startsWith("$candidate/"))) candidate else best
        }
    }
}

internal data class SidebarPreferences(val order: List<String>, val hidden: List<String>, val home: String) {
    companion object {
        fun read(sidebar: JSONObject?, user: String?, system: String?, storage: JSONObject?): SidebarPreferences {
            fun list(key: String, legacy: String): List<String> {
                val array = sidebar?.optJSONArray(key) ?: runCatching { JSONArray(storage?.optString(legacy).orEmpty()) }.getOrNull()
                    ?: return emptyList()
                return (0 until array.length()).mapNotNull { array.opt(it) as? String }
            }
            val home = listOf(user, system, storage?.optString("defaultPanel")?.trim('"')).firstOrNull { !it.isNullOrBlank() }
            return SidebarPreferences(list("panelOrder", "sidebarPanelOrder"), list("hiddenPanels", "sidebarHiddenPanels"), home ?: "home")
        }
    }
}
