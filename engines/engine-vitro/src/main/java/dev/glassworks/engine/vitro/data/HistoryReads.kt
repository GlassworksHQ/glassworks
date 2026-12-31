/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import org.json.JSONArray
import org.json.JSONObject

/** The numeric histories a card graphs, read whole over [transport]: [HaDashboardClient.fetchHistory] and [HaDashboardClient.fetchHistoryUntil]. */
internal class HistoryReads(private val transport: HaWsTransport) {
    /**
     * Fetches numeric history points for [entityIds] from [startMs] to [endMs], once, with
     * `history/history_during_period`: the whole window in one answer. (`history/stream`'s first event can leave out
     * a change the recorder hasn't committed yet, which only a later catch-up event carries.) A failed request calls
     * nothing back.
     */
    fun fetch(entityIds: List<String>, startMs: Long, endMs: Long, onPoints: (Map<String, List<HistoryPoint>>) -> Unit) =
        read(entityIds, startMs, endMs, { id ->
            val numericOnly = id.startsWith("sensor.") || id.startsWith("number.") || id.startsWith("input_number.")
            fun(state: String): Double? = state.toDoubleOrNull() ?: if (!numericOnly) parseBinaryState(state) else null
        }, onPoints)

    /** [fetch] for one entity whose states [value] reads, null leaving one out; no states at all give an empty list. */
    fun fetchStates(entityId: String, startMs: Long, endMs: Long, value: (String) -> Double?, onPoints: (List<HistoryPoint>) -> Unit) =
        read(listOf(entityId), startMs, endMs, { value }) { onPoints(it[entityId].orEmpty()) }

    private fun read(entityIds: List<String>, startMs: Long, endMs: Long, valueOf: (id: String) -> (String) -> Double?, onPoints: (Map<String, List<HistoryPoint>>) -> Unit) {
        if (entityIds.isEmpty()) return
        val msg = command(entityIds, startMs, endMs, attributes = false)
        transport.request(msg) { res ->
            if (!res.optBoolean("success", false)) return@request
            val statesObj = res.optJSONObject("result") ?: return@request
            val out = LinkedHashMap<String, List<HistoryPoint>>()
            val keys = statesObj.keys()
            while (keys.hasNext()) {
                val eid = keys.next()
                val arr = statesObj.optJSONArray(eid) ?: continue
                val pts = ArrayList<HistoryPoint>(arr.length())
                val valueIn = valueOf(eid)
                for (i in 0 until arr.length()) {
                    val p = arr.optJSONObject(i) ?: continue
                    val raw = if (p.has("s")) p.opt("s") else p.opt("state")
                    val text = raw?.toString()?.trim().orEmpty()
                    val value = valueIn(text)
                    if (value != null) pts += HistoryPoint(pointTime(p), value)
                }
                if (pts.isNotEmpty()) out[eid] = pts
            }
            onPoints(out)
        }
    }

    private fun parseBinaryState(state: String): Double? = when (state.lowercase(java.util.Locale.ROOT)) {
        "on", "open", "opening", "home", "unlocked", "playing", "heating", "cooling", "active", "detected", "true" -> 1.0
        "off", "closed", "closing", "not_home", "away", "locked", "idle", "paused", "standby", "clear", "false" -> 0.0
        else -> null
    }

    companion object {
        fun command(entityIds: List<String>, startMs: Long, endMs: Long, attributes: Boolean) = JSONObject()
            .put("type", "history/history_during_period")
            .put("entity_ids", JSONArray(entityIds))
            .put("start_time", formatIsoUtc(startMs))
            .put("end_time", formatIsoUtc(endMs))
            .put("minimal_response", !attributes)
            .put("no_attributes", !attributes)
            .put("significant_changes_only", false)

        private val timeKeys = arrayOf("lu", "last_updated", "lc", "last_changed")

        /** Time of a history point: `lu`/`lc` (compressed, epoch seconds) or `last_updated`/`last_changed` (ISO or epoch). */
        fun pointTime(p: JSONObject): Double {
            for (key in timeKeys) {
                val t = EntityStore.parseTimestamp(p.opt(key))
                if (t > 0.0) return t
            }
            return 0.0
        }

        private fun formatIsoUtc(epochMs: Long): String {
            val fmt = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US)
            fmt.timeZone = java.util.TimeZone.getTimeZone("UTC")
            return fmt.format(java.util.Date(epochMs))
        }
    }
}
