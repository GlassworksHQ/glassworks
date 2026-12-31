/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import org.json.JSONArray
import org.json.JSONObject

/**
 * HA's subscribeEntityRegistryEntries. Share a stream while anyone needs the same set of ids.
 * Keep only what [read] extracts. A new connection starts with a complete snapshot, then Core
 * sends only changes, including explicit nulls for entries it removed. Main thread.
 */
internal class RegistryStreams<T>(private val session: VitroSession, private val read: (JSONObject?) -> T) {
    private val streams = mutableMapOf<List<String>, Stream>()

    fun watch(ids: List<String>, changed: (Map<String, T>) -> Unit, fallback: () -> () -> Unit): () -> Unit {
        if (!HaRelease.hasReported(HaChange.REGISTRY_STREAMS, session.haConfig())) return fallback()
        val key = ids.distinct().sorted()
        val stream = streams.getOrPut(key) { Stream(key) }
        var stopFallback: (() -> Unit)? = null
        val listener: (Map<String, T>?) -> Unit = { values ->
            if (values != null) changed(values) else stopFallback = fallback()
        }
        stream.listeners += listener
        if (stream.refused) listener(null)
        else if (session.haConnected() && stream.epoch == session.haConnectionEpoch()) stream.last?.let(changed)
        return {
            if (stream.listeners.remove(listener)) {
                stopFallback?.invoke()
                if (stream.listeners.isEmpty()) {
                    streams.remove(key)
                    if (!stream.refused) stream.stop()
                }
            }
        }
    }

    private inner class Stream(private val ids: List<String>) {
        val listeners = mutableSetOf<(Map<String, T>?) -> Unit>()
        // A second alarm card must not take an old connection's answer as confirmation.
        var epoch = 0L
        var last: Map<String, T>? = null
        var refused = false
        val stop = session.subscribeWsFresh(
            { JSONObject().put("type", "config/entity_registry/subscribe_entries").put("entity_ids", JSONArray(ids)) },
            { event, first ->
                val connection = session.haConnectionEpoch()
                session.main.post {
                    if (connection == session.haConnectionEpoch() && session.haConnected()) receive(event, first)
                }
            },
            { session.main.post { receive(null, false) } },
        )

        private fun receive(event: JSONObject?, first: Boolean) {
            if (streams[ids] !== this || refused) return
            val values = event?.let { update(it, first) }
            refused = values == null
            if (refused) stop()
            epoch = session.haConnectionEpoch()
            last = values
            for (listener in listeners.toList()) if (listener in listeners) listener(values)
        }

        // A missing key in a patch means unchanged. Only an explicit null removes a setting.
        private fun update(event: JSONObject, first: Boolean): Map<String, T>? {
            val values = if (first) mutableMapOf<String, T>() else last.orEmpty().toMutableMap()
            for (id in ids) {
                if (!event.has(id)) continue
                val entry = event.optJSONObject(id)
                if (entry == null && !event.isNull(id)) return null
                values[id] = read(entry)
            }
            return values.takeIf { it.size == ids.size }
        }
    }
}
