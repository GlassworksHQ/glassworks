/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import org.json.JSONObject

/**
 * Per-socket resolved-icon tracker for [WebIslandBridge] (#1719). All methods run under the bridge's `seedLock`.
 *
 * Tracks the last icon sent for every entity each open socket holds, so a display-data settle (`EntityStore.DISPLAY_KEY`)
 * diffs icons and sends only the entities whose resolved icon changed: `{type: "icons", icons: {...}}` without
 * `toHassJson()` for pages that announced `caps.icons`, or a minimal `{type: "patch", states, icons}` for older pages.
 */
internal class IslandIconTracker(initialDisplayGen: Int = 0) {
    private val sentIcons = HashMap<(JSONObject) -> Unit, HashMap<String, String?>>()
    private val iconsCapable = HashSet<(JSONObject) -> Unit>()
    private var lastDisplayGen = initialDisplayGen

    /** True from detach until re-attach's resync completes atomically (#1771). */
    var resyncPending = false
        private set
    private var detachFinished = -1L
    private var detachOrder = -1L

    fun seed(send: (JSONObject) -> Unit, icons: HashMap<String, String?>) {
        sentIcons[send] = icons
    }

    fun markResyncPending(pending: Boolean) {
        resyncPending = pending
        if (pending) {
            detachFinished = -1L
            detachOrder = -1L
        }
    }

    /** Records the store's completed-dispatch and order counters before detach unsubscribes. */
    fun markResyncPending(store: EntityStore) {
        resyncPending = true
        detachFinished = store.dispatchesFinished.get()
        detachOrder = store.orderVersion
    }

    /** True if any state dispatch or order change occurred (or was in flight) across detach -> attach. */
    fun resyncNeeded(store: EntityStore): Boolean =
        detachFinished < 0L || store.updatesReceived.get() != detachFinished || store.orderVersion != detachOrder

    fun finishWithoutReseed(senders: Collection<(JSONObject) -> Unit>, store: EntityStore, iconOf: (EntityState) -> String?) {
        resyncPending = false
        catchUp(senders, store, iconOf)
    }

    fun noteDisplayGen(gen: Int) {
        lastDisplayGen = gen
        resyncPending = false
    }

    fun onDisplay(senders: Collection<(JSONObject) -> Unit>, store: EntityStore, iconOf: (EntityState) -> String?) {
        if (resyncPending) return
        lastDisplayGen = store.displayGeneration
        if (senders.isNotEmpty()) sendChanged(senders, store, iconOf)
    }

    fun catchUp(senders: Collection<(JSONObject) -> Unit>, store: EntityStore, iconOf: (EntityState) -> String?) {
        if (resyncPending) return
        val gen = store.displayGeneration
        if (gen == lastDisplayGen) return
        lastDisplayGen = gen
        if (senders.isNotEmpty()) sendChanged(senders, store, iconOf)
    }

    fun markCapable(send: (JSONObject) -> Unit) {
        iconsCapable += send
    }

    fun record(send: (JSONObject) -> Unit, entityId: String, icon: String?) {
        sentIcons[send]?.put(entityId, icon)
    }

    fun recordAll(senders: Collection<(JSONObject) -> Unit>, entityId: String, removed: Boolean, icon: String?) {
        for (send in senders) {
            val known = sentIcons[send] ?: continue
            if (removed) known.remove(entityId) else known[entityId] = icon
        }
    }

    fun forget(send: (JSONObject) -> Unit) {
        sentIcons.remove(send)
        iconsCapable.remove(send)
    }

    fun clear() {
        sentIcons.clear()
        iconsCapable.clear()
        resyncPending = false
    }

    fun sendChanged(
        senders: Collection<(JSONObject) -> Unit>,
        store: EntityStore,
        iconOf: (EntityState) -> String?,
    ) {
        for (send in senders) {
            val known = sentIcons[send] ?: continue
            val capable = send in iconsCapable
            var changedIcons: JSONObject? = null
            var changedStates: JSONObject? = null
            for (entry in known.entries) {
                val eid = entry.key
                val state = store[eid] ?: continue
                val nextIcon = iconOf(state)
                if (nextIcon == entry.value) continue
                entry.setValue(nextIcon)
                (changedIcons ?: JSONObject().also { changedIcons = it }).put(eid, nextIcon ?: JSONObject.NULL)
                if (!capable) (changedStates ?: JSONObject().also { changedStates = it }).put(eid, state.toHassJson())
            }
            val icons = changedIcons ?: continue
            if (capable) {
                send(JSONObject().put("type", "icons").put("icons", icons))
            } else {
                send(JSONObject().put("type", "patch").put("states", changedStates).put("icons", icons))
            }
        }
    }
}

/** Caches the last auth token and raw [JSONObject] user reference sent over an island bridge (#1613). */
internal class IslandAuthCache {
    private var sentToken: String? = null
    private var sentRawUser: JSONObject? = null
    private var sentUserObj: JSONObject? = null
    private var sentUser: String? = null

    fun initial(token: String, rawUser: JSONObject): JSONObject {
        val user = WebIslandPage.islandUser(rawUser)
        sentToken = token; sentRawUser = rawUser; sentUserObj = user; sentUser = user?.toString()
        return JSONObject().put("type", "auth").put("token", token).put("user", user ?: JSONObject.NULL)
    }

    fun ifChanged(token: String, rawUser: JSONObject): JSONObject? {
        if (token == sentToken && rawUser === sentRawUser) return null
        val user = if (rawUser === sentRawUser) sentUserObj else WebIslandPage.islandUser(rawUser)
        val text = if (rawUser === sentRawUser) sentUser else user?.toString()
        sentRawUser = rawUser; sentUserObj = user
        if (token == sentToken && text == sentUser) return null
        sentToken = token; sentUser = text
        return JSONObject().put("type", "auth").put("token", token).put("user", user ?: JSONObject.NULL)
    }
}
