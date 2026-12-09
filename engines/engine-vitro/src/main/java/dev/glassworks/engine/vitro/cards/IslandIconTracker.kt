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

    /** True from detach until re-attach's `seedInitialStates` + [noteDisplayGen] completes atomically (#1771). */
    private var resyncPending = false

    fun seed(send: (JSONObject) -> Unit, icons: HashMap<String, String?>) {
        sentIcons[send] = icons
    }

    fun markResyncPending(pending: Boolean) {
        resyncPending = pending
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
