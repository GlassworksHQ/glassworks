/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.model.text
import org.json.JSONObject

/**
 * Shared per-entity cache and live subscription for extended entity registry entries
 * (a scoped stream, or `config/entity_registry/get` refreshed on registry events and reconnect).
 *
 * Multiple tile features referencing the same entity (for example `cover-position-favorite` and
 * `cover-tilt-favorite` on one tile, or several tiles for the same cover/valve) share a single
 * subscription for the whole [VitroSession]. Main thread.
 */
internal class EntityRegistryEntries(private val session: VitroSession) {
    private class Slot {
        var loaded = false
        var inFlight = false
        var generation = 0
        var entry: JSONObject? = null
        val listeners = LinkedHashSet<(JSONObject?) -> Unit>()
    }

    private val entries = RegistryStreams(session) { it }

    val calendarColors = RegistryStreams(session) { entry ->
        entry?.optJSONObject("options")?.optJSONObject("calendar")?.opt("color") as? String
    }

    // Never keep the alarm entry or its code in the shared cache.
    val alarmDefaults = RegistryStreams(session) { entry ->
        val code = entry?.optJSONObject("options")?.optJSONObject("alarm_control_panel")?.opt("default_code")
        code is String && code.isNotEmpty()
    }

    private val slots = HashMap<String, Slot>()
    private var eventUnsub: (() -> Unit)? = null
    private var connUnsub: (() -> Unit)? = null

    /**
     * Watches [entityId]'s extended registry entry and delivers it (or null if absent/failed) to
     * [onEntry] on the main thread, now when already cached and on every subsequent update.
     * Returns an unsubscribe handle; when the last watcher leaves, the session subscriptions stop.
     */
    fun watch(entityId: String, onEntry: (JSONObject?) -> Unit): () -> Unit =
        entries.watch(listOf(entityId), { onEntry(it[entityId]) }) { watchLegacy(entityId, onEntry) }

    private fun watchLegacy(entityId: String, onEntry: (JSONObject?) -> Unit): () -> Unit {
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
                val action = data.text("action").orEmpty()
                val entityId = data.text("entity_id").orEmpty()
                val oldEntityId = data.text("old_entity_id").orEmpty()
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
        session.callWs(req) { ok, result, error ->
            session.main.post {
                if (slots[entityId] !== slot || slot.generation != gen) return@post
                slot.inFlight = false
                // A failed fallback read cannot clear an earlier snapshot. Wait for a change or reconnect.
                val entry = (result as? JSONObject)?.takeIf { ok }
                if (entry == null && error?.text("code") != "not_found" &&
                    HaRelease.hasReported(HaChange.REGISTRY_STREAMS, session.haConfig())) return@post
                slot.loaded = true
                slot.entry = entry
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
