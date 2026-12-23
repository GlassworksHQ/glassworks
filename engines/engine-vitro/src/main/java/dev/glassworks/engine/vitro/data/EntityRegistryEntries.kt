/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import dev.glassworks.engine.vitro.ui.VitroSession
import org.json.JSONObject

/**
 * Shared per-entity cache and live subscription for extended entity registry entries
 * (`config/entity_registry/get`, refreshed on `entity_registry_updated` and reconnect).
 *
 * Multiple tile features referencing the same entity (for example `cover-position-favorite` and
 * `cover-tilt-favorite` on one tile, or several tiles for the same cover/valve) share a single
 * `config/entity_registry/get` request and a single `entity_registry_updated` subscription for the
 * whole [VitroSession]. Main thread.
 */
internal class EntityRegistryEntries(private val session: VitroSession) {
    private class Slot {
        var loaded = false
        var inFlight = false
        var generation = 0
        var entry: JSONObject? = null
        val listeners = LinkedHashSet<(JSONObject?) -> Unit>()
    }

    private val slots = HashMap<String, Slot>()
    private var eventUnsub: (() -> Unit)? = null
    private var connUnsub: (() -> Unit)? = null

    /**
     * Watches [entityId]'s extended registry entry and delivers it (or null if absent/failed) to
     * [onEntry] on the main thread, now when already cached and on every subsequent update.
     * Returns an unsubscribe handle; when the last watcher leaves, the session subscriptions stop.
     */
    fun watch(entityId: String, onEntry: (JSONObject?) -> Unit): () -> Unit {
        val slot = slots.getOrPut(entityId) { Slot() }
        val wasEmpty = slots.size == 1 && slot.listeners.isEmpty()
        slot.listeners.add(onEntry)
        if (wasEmpty) startSessionWatchers()

        if (slot.loaded) {
            onEntry(slot.entry)
        } else if (!slot.inFlight) {
            fetch(entityId, slot)
        }

        return {
            slot.listeners.remove(onEntry)
            if (slot.listeners.isEmpty()) {
                slot.generation++
                slots.remove(entityId)
                if (slots.isEmpty()) stopSessionWatchers()
            }
        }
    }

    private fun startSessionWatchers() {
        if (eventUnsub == null) {
            val msg = JSONObject()
                .put("type", "subscribe_events")
                .put("event_type", "entity_registry_updated")
            eventUnsub = session.subscribeWs(msg, { ev ->
                val data = ev.optJSONObject("data") ?: ev
                val action = data.optString("action", "")
                val entityId = data.optString("entity_id", "")
                val oldEntityId = data.optString("old_entity_id", "")
                session.main.post {
                    handleRegistryEvent(action, entityId, oldEntityId)
                }
            }, { _ -> })
        }
        if (connUnsub == null) {
            connUnsub = session.watchConnection { up ->
                if (up) {
                    session.main.post {
                        for ((id, slot) in slots.toList()) {
                            if (slots[id] === slot && slot.listeners.isNotEmpty()) {
                                fetch(id, slot)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun stopSessionWatchers() {
        eventUnsub?.invoke()
        eventUnsub = null
        connUnsub?.invoke()
        connUnsub = null
    }

    private fun handleRegistryEvent(action: String, entityId: String, oldEntityId: String) {
        if (oldEntityId.isNotEmpty() && oldEntityId != entityId) {
            slots[oldEntityId]?.let { slot ->
                slot.generation++
                slot.inFlight = false
                slot.loaded = true
                slot.entry = null
                notify(slot)
            }
        }
        val slot = slots[entityId] ?: return
        if (action == "remove") {
            slot.generation++
            slot.inFlight = false
            slot.loaded = true
            slot.entry = null
            notify(slot)
        } else {
            fetch(entityId, slot)
        }
    }

    private fun fetch(entityId: String, slot: Slot) {
        val gen = ++slot.generation
        slot.inFlight = true
        val req = JSONObject()
            .put("type", "config/entity_registry/get")
            .put("entity_id", entityId)
        session.callWs(req) { ok, result, _ ->
            session.main.post {
                if (slots[entityId] !== slot || slot.generation != gen) return@post
                slot.inFlight = false
                slot.loaded = true
                slot.entry = (result as? JSONObject)?.takeIf { ok }
                notify(slot)
            }
        }
    }

    private fun notify(slot: Slot) {
        val snapshot = slot.listeners.toList()
        val value = slot.entry
        for (listener in snapshot) {
            if (listener in slot.listeners) listener(value)
        }
    }
}
