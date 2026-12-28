/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import dev.glassworks.engine.vitro.data.EntityState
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

    // Cached active update.* count and person avatar lookup so toggle/switch layouts never scan view.store.all().
    private val cacheLock = Any()
    private val activeUpdates = HashSet<String>()
    private val dirtyUpdateIds = HashSet<String>()
    private var updatesNeedFullScan = true
    private var cachedAvatarUserId: String? = null
    private var cachedAvatarPicture: String? = null
    private var avatarDirty = true
    internal var avatarScans = 0
        private set

    private var cachedPrefsInput: Array<Any?>? = null
    private var cachedPrefs: SidebarPreferences? = null

    val notifications get() = notices.size

    val problems: Int
        get() = repairs + updateProblemCount()

    fun preferences(storage: JSONObject?): SidebarPreferences {
        val prev = cachedPrefsInput
        val existing = cachedPrefs
        if (existing != null && prev != null && prev[0] === settings && prev[1] == user && prev[2] == system && prev[3] === storage) {
            return existing
        }
        return SidebarPreferences.read(settings, user, system, storage).also {
            cachedPrefsInput = arrayOf(settings, user, system, storage)
            cachedPrefs = it
        }
    }

    /** Cached `person.*` entity_picture for [userId], invalidated only when a person entity or display registry changes. */
    fun avatarPicture(userId: String?): String? {
        if (userId == null) return null
        synchronized(cacheLock) {
            if (!avatarDirty && cachedAvatarUserId == userId) return cachedAvatarPicture
            avatarScans++
            val pic = view.store.all().values.firstOrNull {
                it.entityId.startsWith("person.") && it.attributes["user_id"] == userId
            }?.entityPicture
            cachedAvatarUserId = userId
            cachedAvatarPicture = pic
            avatarDirty = false
            return pic
        }
    }

    private fun isActiveUpdate(state: EntityState): Boolean =
        state.entityId.startsWith("update.") &&
            state.state == "on" &&
            HaDisplay.registry[state.entityId]?.hidden != true &&
            ((state.attributes["supported_features"] as? Number)?.toInt() ?: 0) and 1 != 0

    private fun updateProblemCount(): Int {
        if (!admin) return 0
        synchronized(cacheLock) {
            if (updatesNeedFullScan) {
                activeUpdates.clear()
                dirtyUpdateIds.clear()
                for (state in view.store.all().values) {
                    if (isActiveUpdate(state)) activeUpdates += state.entityId
                }
                updatesNeedFullScan = false
            } else if (dirtyUpdateIds.isNotEmpty()) {
                for (id in dirtyUpdateIds) {
                    val state = view.store[id]
                    if (state != null && isActiveUpdate(state)) activeUpdates += id else activeUpdates -= id
                }
                dirtyUpdateIds.clear()
            }
            return activeUpdates.size
        }
    }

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
        stops += view.store.subscribeAny { ids ->
            var personTouched = false
            var updateTouched = false
            synchronized(cacheLock) {
                for (id in ids) {
                    if (id.startsWith("person.")) {
                        personTouched = true
                        avatarDirty = true
                    } else if (admin && id.startsWith("update.")) {
                        updateTouched = true
                        if (!updatesNeedFullScan) dirtyUpdateIds += id
                    }
                }
            }
            if (personTouched || updateTouched) {
                post {
                    if (personTouched) {
                        changed()
                    } else {
                        val before = synchronized(cacheLock) { activeUpdates.size }
                        val after = updateProblemCount()
                        if (after != before) changed()
                    }
                }
            }
        }
        // Registry-only changes don't reach subscribeAny. A new person or a hidden
        // update can change the avatar or Settings count without changing state.
        stops += view.store.subscribe(EntityStore.DISPLAY_KEY) {
            synchronized(cacheLock) {
                updatesNeedFullScan = true
                avatarDirty = true
            }
            post { watchEntities(); changed() }
        }
        updateProblemCount()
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
