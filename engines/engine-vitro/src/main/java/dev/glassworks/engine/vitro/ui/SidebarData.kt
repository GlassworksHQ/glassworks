/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.SidebarPreferences
import org.json.JSONObject

/** The subscriptions of one mounted ha-sidebar. All deliveries are checked again on the UI thread. */
internal class SidebarData(
    private val view: VitroView, private val session: VitroSession, private val admin: Boolean,
    private val changed: () -> Unit,
) {
    private val stops = mutableListOf<() -> Unit>()
    private var live = true
    private var settings: JSONObject? = null
    var waitingForSettings = true
        private set
    private var user: String? = null
    private var system: String? = null
    private val notices = mutableSetOf<String>()
    private var repairs = 0
    private var request = 0
    val notifications get() = notices.size
    val problems get() = repairs + view.store.all().values.count { state ->
        state.entityId.startsWith("update.") && state.state == "on" && HaDisplay.registry[state.entityId]?.hidden != true &&
            ((state.attributes["supported_features"] as? Number)?.toInt() ?: 0) and 1 != 0
    }
    fun preferences(storage: JSONObject?) = SidebarPreferences.read(settings, user, system, storage)

    private fun post(block: () -> Unit) {
        view.mainHandler.post { if (live && view.session === session) block() }
    }

    private fun data(key: String, scope: String, apply: (JSONObject?) -> Unit) {
        stops += session.subscribeWs(JSONObject().put("type", "frontend/subscribe_" + scope + "_data").put("key", key),
            { event -> post { apply(event.optJSONObject("value")); changed() } },
            { post { if (key == "sidebar" && waitingForSettings) { apply(null); changed() } } })
    }

    fun start() {
        data("sidebar", "user") {
            settings = it
            waitingForSettings = false
        }
        data("core", "user") { user = it?.opt("default_panel") as? String }
        data("core", "system") { system = it?.opt("default_panel") as? String }
        stops += session.subscribeWsFresh({ JSONObject().put("type", "persistent_notification/subscribe") }, { event, first ->
            post {
                if (first) notices.clear()
                val entries = event.optJSONObject("notifications") ?: return@post
                for (id in entries.keys()) if (event.opt("type") == "removed") notices.remove(id) else notices.add(id)
                changed()
            }
        }, { post { notices.clear(); changed() } })
        if (admin) {
            stops += session.subscribeWs(JSONObject().put("type", "subscribe_events").put("event_type", "repairs_issue_registry_updated"),
                { post { fetchIssues() } }, {})
            fetchIssues()
        }
        stops += view.store.subscribeAny { ids -> if (ids.any(::interested)) post(changed) }
        // Registry-only changes don't reach subscribeAny. A new person or a hidden
        // update can change the avatar or Settings count without changing state.
        stops += view.store.subscribe(EntityStore.DISPLAY_KEY) { post { watchEntities(); changed() } }
        watchEntities()
    }

    private fun interested(id: String) = id.startsWith("person.") || (admin && id.startsWith("update."))

    private fun watchEntities() {
        // A cached state says nothing about the next dashboard's subscriptions.
        view.sidebar.follow(HaDisplay.registry.keys.filterTo(linkedSetOf(), ::interested))
    }

    fun connectionRestored() {
        // subscribe_events only reports future changes. Recover issues opened while disconnected.
        if (admin) fetchIssues()
    }

    private fun fetchIssues() {
        val mine = ++request
        session.callWs(JSONObject().put("type", "repairs/list_issues")) { ok, result, _ ->
            val issues = (result as? JSONObject)?.optJSONArray("issues")
            if (ok && issues != null) post {
                if (mine != request) return@post
                repairs = (0 until issues.length()).count { issues.optJSONObject(it)?.optBoolean("ignored") == false }
                changed()
            }
        }
    }

    fun stop() {
        live = false
        stops.forEach { it() }
        stops.clear()
    }
}
