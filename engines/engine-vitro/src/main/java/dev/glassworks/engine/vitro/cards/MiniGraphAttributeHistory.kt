/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.HistoryPoint
import dev.glassworks.engine.vitro.data.HistoryReads
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject

/**
 * One entity's graphed attributes share a history response. Unlike the card's ordinary states, they need every
 * update and every row's attributes (main.js:945–978,1010–1018). Read long windows one day at a time so a week
 * of thermostat data doesn't have to fit in one JSON tree. Only numbers and times leave the socket thread.
 */
internal class MiniGraphAttributeHistory(
    private val id: String,
    val indices: List<Int>,
    private val mg: MiniGraphConfig,
    private val texts: MiniGraphStates,
) {
    private var fetchedAt = 0L

    fun read(
        ctx: VitroCardContext,
        end: Long,
        previous: Array<List<HistoryPoint>?>,
        wanted: () -> Boolean,
        done: (Map<Int, List<HistoryPoint>>) -> Unit,
    ) {
        val now = ctx.now()
        val windowEnd = end / 1000 * 1000
        val start = windowEnd - mg.hours.toLong() * HOUR
        // Re-read the last minute for changes the recorder hadn't committed yet. The cached prefix ends
        // just before that overlap. Restart after a clock jump or when cache is disabled.
        val resume = if (mg.cache && fetchedAt in start..now) maxOf(start, fetchedAt - 60_000L) else start
        val points = indices.associateWith { MiniGraphAttributePoints() }
        fun next(from: Long) {
            val until = minOf(from + DAY, windowEnd)
            val last = until == windowEnd
            // The recorder includes a synthetic initial row. On a continuation ask from one second earlier,
            // discard that row and keep even an actual attribute change at the exact boundary.
            val queryStart = if (from == start) from else from - 1000L
            val queryEnd = if (last && mg.groupBy != "date" && mg.groupBy != "hour") until + 60_000L else until
            val msg = HistoryReads.command(listOf(id), queryStart, queryEnd, attributes = true)
            ctx.callWs(msg) { ok, result, _ ->
                if (!ok || result !is JSONObject) return@callWs
                val rows = result.optJSONArray(id)
                for ((i, out) in points) {
                    if (from == resume && resume > start) {
                        // Carry the opening state forward to the moving window's left edge (main.js:922–931).
                        out.resume(previous[i] as? MiniGraphAttributePoints, start, resume)
                    }
                    val path = mg.entities[i].attribute!!
                    for (r in 0 until (rows?.length() ?: 0)) {
                        val row = rows?.optJSONObject(r) ?: continue
                        val time = HistoryReads.pointTime(row)
                        if (time * 1000 < from || !last && time * 1000 >= until) continue
                        val value = path.read(row.optJSONObject("a") ?: row.optJSONObject("attributes"))
                        texts.addAttribute(out, time, value)
                    }
                }
                ctx.main.post {
                    if (wanted()) {
                        if (last) {
                            fetchedAt = now / 1000 * 1000
                            done(points)
                        } else next(until)
                    }
                }
            }
        }
        next(resume)
    }

    private companion object {
        const val HOUR = 3_600_000L
        const val DAY = 24 * HOUR
    }
}

/**
 * An attribute like "20,5" has a graph value (20), a label (20.5), but no Number for comparison or averaging.
 * Store only those exceptional labels alongside the points. No attribute objects or strings escape the read.
 */
internal class MiniGraphAttributePoints : ArrayList<HistoryPoint>() {
    private val labels = java.util.IdentityHashMap<HistoryPoint, Double>(0)

    fun append(point: HistoryPoint, label: Double?) {
        add(point)
        if (label != null) labels[point] = label
    }

    fun number(point: HistoryPoint): Double =
        if (labels.containsKey(point)) Double.NaN else MiniGraphStates.plain(point.value)

    fun display(point: HistoryPoint) = labels[point]?.let { point.copy(value = it) } ?: point

    fun resume(previous: MiniGraphAttributePoints?, start: Long, until: Long) {
        if (previous == null) return
        for (p in previous) {
            if (p.epochSec * 1000 >= until) break
            if (p.epochSec * 1000 <= start) {
                clear()
                labels.clear()
                append(p.copy(epochSec = start / 1000.0), previous.labels[p])
            } else append(p, previous.labels[p])
        }
    }
}
