/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.HaStringCompare
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import java.net.URI
import java.net.URLDecoder
import java.util.Locale

/** ha-panel-todo replaces the query on every choice, including the first. Leave other URL actions to HA. */
internal data class TodoRoute(val entity: String?, val add: Boolean) {
    companion object {
        fun parse(url: String): TodoRoute? = runCatching {
            val uri = URI(url)
            if (uri.rawPath !in listOf("/todo", "/todo/") || uri.rawFragment != null) return null
            val params = mutableMapOf<String, String>()
            for (part in uri.rawQuery.orEmpty().split('&')) {
                if (part.isEmpty()) continue
                val key = URLDecoder.decode(part.substringBefore('='), "UTF-8")
                if (key != "entity_id" && key != "add_item" || key in params) return null
                params[key] = URLDecoder.decode(part.substringAfter('=', ""), "UTF-8")
            }
            val id = params["entity_id"]?.takeIf { it.isNotEmpty() }
            if (id != null && (!id.startsWith("todo.") || !HaDashboardClient.isValidEntityId(id))) return null
            TodoRoute(id, params["add_item"] == "true")
        }.getOrNull()
    }
}

internal fun VitroView.showTodoPanel(url: String, frontend: (String) -> Unit, moved: (String) -> Unit): Boolean {
    val route = TodoRoute.parse(url) ?: return false
    val ctx = cardContext(headerTheme(), viewIndex = -1) ?: return false
    if (HaText.ui("panel.todo").isEmpty() || HaText.ui("ui.panel.lovelace.cards.todo-list.add_item").isEmpty()) return false
    mountPanel(TodoPanelView(ctx, route, frontend, moved))
    return true
}

internal data class TodoChoice(val id: String, val name: String, val icon: String)

internal fun VitroCardContext.todoName(state: EntityState): String =
    if (HaRelease.has(HaChange.DEFAULT_NAME_FROM_REGISTRY, haConfig())) state.displayName else state.friendlyName

/** The entity IDs in HA's `get_states` answer that start with [prefix], a domain and its dot. */
internal fun stateIds(states: JSONArray, prefix: String): Set<String> = buildSet {
    for (i in 0 until states.length()) {
        val id = states.optJSONObject(i)?.opt("entity_id") as? String ?: continue
        if (id.startsWith(prefix) && HaDashboardClient.isValidEntityId(id)) add(id)
    }
}

/**
 * data/todo.ts getTodoLists(..., false). An explicitly selected list need not be in this picker. [gone]: lists Home
 * Assistant no longer has, which an earlier dashboard left in the store.
 */
internal fun VitroCardContext.todoChoices(gone: Map<String, EntityState> = emptyMap()): List<TodoChoice> {
    val compare = HaStringCompare(Locale.forLanguageTag(HaLocale.current.language))
    return store.orderedIds().asSequence().filter { it.startsWith("todo.") && HaDisplay.registry[it]?.hidden != true }
        .mapNotNull { store[it] }.filter { it !== gone[it.entityId] && it.state != "unavailable" }
        .map { TodoChoice(it.entityId, todoName(it), MdiIcons.resolveIconName(null, it)) }
        .sortedWith(compareBy(compare) { it.name }).toList()
}
