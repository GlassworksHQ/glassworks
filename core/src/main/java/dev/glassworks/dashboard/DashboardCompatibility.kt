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
            planner?.let { HaAuth.checkDashboards(session, paths, it, current, publish) }
        },
    )

    /** Picker label to browser card count, -1 for HA's frontend. Missing means unchecked, including HA's root redirect. */
    fun results(dashboards: List<Dashboard>): Map<String, Int> =
        if (planner == null) emptyMap() else checks.results(dashboards)

    /** What each dashboard's opening view looks like, by its path: it comes with the check, from the same configuration. */
    private val outlines = java.util.concurrent.ConcurrentHashMap<String, List<String>>()

    internal fun looks(path: String, outline: List<String>?) { if (outline != null) outlines[path] = outline else outlines.remove(path) }

    /** By picker label, for those that were read. */
    fun outlines(dashboards: List<Dashboard>): Map<String, List<String>> =
        buildMap { for ((label, d) in DashboardOptions.labels(dashboards)) outlines[d.urlPath]?.let { put(label, it) } }

    internal fun clear() { checks.clear(); outlines.clear() }
}

internal data class DashboardSession(val auth: StoredAuth, val epoch: Long)

internal class CompatibilityChecks(
    private val session: () -> DashboardSession?,
    private val clock: () -> Long = System::nanoTime,
    private val request: (DashboardSession, List<String>, current: () -> Boolean, publish: (String, Int) -> Unit) -> Unit,
) {
    private class Batch(val owner: DashboardSession, val paths: List<String>, var lastPoll: Long) {
        val counts = mutableMapOf<String, Int>()
        fun reusable(session: DashboardSession, requested: List<String>, now: Long) =
            owner == session && paths == requested && now - lastPoll <= IDLE_NS
    }

    @Volatile private var batch: Batch? = null

    @Synchronized fun clear() { batch = null }

    fun results(dashboards: List<Dashboard>): Map<String, Int> {
        val owner = session() ?: run { clear(); return emptyMap() }
        val occurrences = dashboards.groupingBy { it.urlPath }.eachCount()
        val paths = occurrences.filter { (path, count) ->
            count == 1 && path != "lovelace" && path.matches(PATH)
        }.keys.take(MAX_DASHBOARDS).sorted()
        if (paths.isEmpty()) {
            clear()
            return emptyMap()
        }
        var start: Batch? = null
        val answer = synchronized(this) {
            val previous = batch
            val now = clock()
            if (previous == null || !previous.reusable(owner, paths, now)) {
                val next = Batch(owner, paths, now)
                batch = next
                start = next
                emptyMap()
            } else {
                previous.lastPoll = now
                buildMap {
                    for ((label, dashboard) in DashboardOptions.labels(dashboards)) previous.counts[dashboard.urlPath]?.let { put(label, it) }
                }
            }
        }
        start?.let { next ->
            request(owner, paths, { batch === next && session() == owner }) { path, count ->
                synchronized(this) { if (batch === next) next.counts[path] = count }
            }
        }
        return answer
    }

    private companion object {
        const val IDLE_NS = 60_000_000_000L
        const val MAX_DASHBOARDS = 16
        val PATH = Regex("[a-zA-Z0-9_-]{1,100}")
    }
}
