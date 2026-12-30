/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.dashboard

import android.content.Context
import dev.glassworks.auth.HaAuth
import dev.glassworks.auth.StoredAuth
import org.json.JSONArray
import org.json.JSONObject

/** The frame supplies Vitro's config-only planner, even when its browser draws the dashboard. */
fun interface DashboardPlanner {
    fun openingView(context: Context, origin: String, userId: String, resources: JSONArray, config: JSONObject): Int?
}

object DashboardCompatibility {
    @Volatile var planner: DashboardPlanner? = null

    private val checks = CompatibilityChecks(
        session = { HaAuth.dashboardSession() },
        request = { session, paths, current, publish ->
            HaAuth.checkDashboards(session, paths, planner, current, publish)
        },
    )

    internal fun results(dashboards: List<Dashboard>, firstDashboard: Int? = null): Map<String, DashboardCheck> =
        checks.results(dashboards, firstDashboard)

    internal fun clear() = checks.clear()
}

/** A failed compatibility estimate does not invalidate a readable opening view, or vice versa. */
internal data class DashboardCheck(val count: Int?, val outline: List<String>?)
internal data class DashboardSession(val auth: StoredAuth, val epoch: Long)

internal class CompatibilityChecks(
    private val session: () -> DashboardSession?,
    private val clock: () -> Long = System::nanoTime,
    private val request: (DashboardSession, List<String>, current: () -> Boolean, publish: (String, DashboardCheck) -> Unit) -> Unit,
) {
    private class Batch(val owner: DashboardSession, val first: Int, val paths: List<String>, var lastPoll: Long) {
        val answers = mutableMapOf<String, DashboardCheck>()
    }

    @Volatile private var batch: Batch? = null

    @Synchronized fun clear() { batch = null }

    /** [firstDashboard] is a picker index, including Default. Polling without a hint keeps the last visible window. */
    fun results(dashboards: List<Dashboard>, firstDashboard: Int? = null): Map<String, DashboardCheck> {
        val owner = session() ?: run { clear(); return emptyMap() }
        val occurrences = dashboards.groupingBy { it.urlPath }.eachCount()
        val eligible = occurrences.filter { (path, count) -> count == 1 && path != "lovelace" && PATH.matches(path) }.keys
        if (eligible.isEmpty()) {
            clear()
            return emptyMap()
        }
        val visible = firstDashboard?.takeIf { it in 0..dashboards.size }?.let { index ->
            dashboards.asSequence().take((index - 1).coerceAtLeast(0)).count { it.urlPath in eligible }
        }
        var start: Batch? = null
        val answer = synchronized(this) {
            val now = clock()
            val previous = batch?.takeIf { it.owner == owner && now - it.lastPoll <= IDLE_NS }
            // Keep half a window ahead so a scroll by one row doesn't open another socket.
            val first = (visible?.let { it / STRIDE * STRIDE } ?: previous?.first ?: 0)
                .coerceAtMost((eligible.size - MAX_DASHBOARDS).coerceAtLeast(0))
            val paths = eligible.asSequence().drop(first).take(MAX_DASHBOARDS).toList()
            val current = if (previous != null && previous.paths.size == paths.size && previous.paths.containsAll(paths)) {
                previous.lastPoll = now
                previous
            } else {
                val next = Batch(owner, first, paths, now)
                previous?.answers?.forEach { (path, value) -> if (path in paths) next.answers[path] = value }
                batch = next
                start = next
                next
            }
            buildMap {
                for ((label, d) in DashboardOptions.labels(dashboards)) current.answers[d.urlPath]?.let { put(label, it) }
            }
        }
        start?.let { next ->
            val offset = (visible ?: next.first) - next.first
            val pending = (next.paths.drop(offset) + next.paths.take(offset)).filterNot { it in next.answers }
            if (pending.isNotEmpty()) request(owner, pending, { batch === next && session() == owner }) { path, result ->
                synchronized(this) { if (batch === next && path in next.paths) next.answers[path] = result }
            }
        }
        return answer
    }

    companion object {
        private const val IDLE_NS = 60_000_000_000L
        const val MAX_DASHBOARDS = 16
        private const val STRIDE = MAX_DASHBOARDS / 2
        private val PATH = Regex("[a-zA-Z0-9_-]{1,100}")
    }
}
