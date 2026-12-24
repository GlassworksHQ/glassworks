/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.isUnanswered
import dev.glassworks.engine.vitro.model.OriginalStatesStrategy.encodeURIComponent
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject

/** The stored traces by context id (`trace/contexts`): where a run's "View trace" goes. */
internal class LogbookTraces private constructor(private val paths: Map<String, String>) {
    /** `computeTraceLink`: every entry of a run shares its context, so an effect finds its cause's trace too. */
    fun of(contextId: String?): String? = paths[contextId]

    /**
     * `computeRunTraceLink`: an automation and the scripts it calls share their context, so a run row that names its own
     * run (Home Assistant 2026.12) goes to that one. Only while its context has a stored trace.
     */
    fun ofRun(row: LogbookEntry): String? {
        val shared = of(row.contextId) ?: return null
        return if (row.domain != null && row.itemId != null && row.runId != null) path(row.domain, row.itemId, row.runId) else shared
    }

    companion object {
        val NONE = LogbookTraces(emptyMap())

        fun parse(result: JSONObject): LogbookTraces {
            val paths = HashMap<String, String>()
            for (context in result.keys()) {
                val o = result.optJSONObject(context) ?: continue
                val domain = o.opt("domain") as? String ?: continue
                val itemId = o.opt("item_id") as? String ?: continue
                val runId = o.opt("run_id") as? String ?: continue
                paths[context] = path(domain, itemId, runId)
            }
            return LogbookTraces(paths)
        }

        /** `getTraceUrl`. */
        private fun path(domain: String, itemId: String, runId: String): String =
            "/config/" + domain + "/trace/" + encodeURIComponent(itemId) + "?run_id=" + runId
    }
}

/**
 * What HA's logbook detail dialog reads about [entry] while it's open (`dialog-logbook-detail.ts`, frontend 20261125.5):
 * what led to it ([chain]), the state before it ([previousState]) and the runs' traces. [changed] runs when any of it is
 * there. Main thread. HA shows the chain and the state together, once it has both; here each comes when it's there.
 *
 * Nobody waits forever: what hasn't come [WAIT_MS] after [start] is [slow], and the state before counts as not known. A
 * chain that comes later still shows; a state doesn't, as the line would change under a reader's eyes.
 *
 * Reading ends with [stop]: nothing is asked after it, and an answer still on its way is dropped. So is one from a
 * connection that ended; what's missing is asked again on the next. (HA shows its error then, and stays without.)
 *
 * [traces] are an administrator's: Home Assistant refuses anyone else, whom HA's page doesn't ask for them
 * (`ha-logbook.ts`). HA reads them with the logbook, for every row; here only an opened entry does. A refusal is no
 * error, the links are just not there.
 */
internal class LogbookDetailLoad(
    private val ctx: VitroCardContext,
    private val entry: LogbookEntry,
    private val users: HaLogbook.Users,
    private val changed: () -> Unit,
) {
    /** Null while it's read. */
    var chain: LogbookChain? = null
        private set

    /** Home Assistant couldn't say what led to the entry: [chain] is only what the entry itself tells. */
    var failed = false
        private set

    /** The state [entry]'s entity had right before it; null when that isn't known. */
    var previousState: String? = null
        private set

    /** Whether [previousState] is settled, known or not: the entry's state isn't shown before, so it never changes. */
    var stateSettled = entry.entityId == null || entry.state == null || !HaLogbook.loaded(ctx.haConfig(), "history")
        private set

    /** Nothing has said yet what led to the entry, and it has taken too long. */
    var slow = false
        private set

    var traces = LogbookTraces.NONE
        private set

    private var tracesRead = !ctx.haUser().optBoolean("is_admin", false)
    private var running = false

    /** Which reading an answer belongs to: another one began, or the connection or the dialog went, when it differs. */
    private var generation = 0
    private var connection: (() -> Unit)? = null
    private var states: (() -> Unit)? = null
    private val tooLong = Runnable {
        slow = chain == null
        val unsettled = !stateSettled
        stateSettled = true
        if (slow || unsettled) changed()
    }

    fun start() {
        if (running) return
        running = true
        ctx.main.postDelayed(tooLong, WAIT_MS)
        connection = ctx.watchConnection { up ->
            ctx.main.post {
                if (!running) return@post
                drop()
                if (up) read()
            }
        }
        read()
    }

    fun stop() {
        running = false
        ctx.main.removeCallbacks(tooLong)
        drop()
        connection?.invoke()
        connection = null
    }

    private fun drop() {
        generation++
        states?.invoke()
        states = null
    }

    private fun read() {
        val gen = generation
        if (chain == null) readChain(gen)
        if (!stateSettled) readPreviousState(gen)
        if (!tracesRead) readTraces(gen)
    }

    /** `_fetchChain`. */
    private fun readChain(gen: Int) {
        var refused = false
        fun resolve(fetch: (LogbookQuery, (List<LogbookEntry>) -> Unit) -> Unit) =
            LogbookChainResolver(users, { ctx.store[it] }, { ids, then -> whenNamed(gen, ids, then) }, fetch).resolve(entry) {
                chain = it
                failed = refused
                slow = false
                changed()
            }
        val withoutFetching = { _: LogbookQuery, then: (List<LogbookEntry>) -> Unit -> then(emptyList()) }
        if (!HaLogbook.loaded(ctx.haConfig())) return resolve(withoutFetching)
        resolve { query, then ->
            ask(gen, query.request()) { result ->
                if (result is JSONArray) return@ask then(LogbookCardView.parseInOrder(result))
                refused = true
                resolve(withoutFetching)
            }
        }
    }

    /**
     * Runs [then] with the entities a cause is named by in the store. One that came too late for it may be a cause the
     * chain was left without: it's read again then, over the one that shows.
     */
    private fun whenNamed(gen: Int, ids: Set<String>, then: () -> Unit) {
        states?.invoke()
        states = ctx.session.withStates(ids, { if (gen == generation) then() }, { if (gen == generation) readChain(gen) })
    }

    /** `_fetchPreviousState`: the feed can be filtered or partly loaded, so the state before comes from the history. */
    private fun readPreviousState(gen: Int) {
        val end = (entry.whenSec * 1000).toLong()
        val message = JSONObject().put("type", "history/history_during_period")
            .put("start_time", LogbookCardView.isoMillis(end - 1)).put("end_time", LogbookCardView.isoMillis(end))
            .put("minimal_response", true).put("no_attributes", true).put("entity_ids", JSONArray().put(entry.entityId))
        ask(gen, message) { result ->
            if (stateSettled) return@ask
            previousState = (result as? JSONObject)?.optJSONArray(entry.entityId.orEmpty())?.optJSONObject(0)?.opt("s") as? String
            stateSettled = true
            changed()
        }
    }

    private fun readTraces(gen: Int) = ask(gen, JSONObject().put("type", "trace/contexts")) { result ->
        tracesRead = true
        if (result !is JSONObject || result.length() == 0) return@ask
        traces = LogbookTraces.parse(result)
        changed()
    }

    /** [answered] on the main thread with the result, null when Home Assistant refused; not at all without a connection. */
    private fun ask(gen: Int, message: JSONObject, answered: (Any?) -> Unit) = ctx.callWs(message) { ok, result, error ->
        ctx.main.post {
            if (gen != generation) return@post
            if (!ok && error.isUnanswered()) return@post
            answered(result.takeIf { ok })
        }
    }

    companion object {
        /** How long a reader looks at a spinner. */
        const val WAIT_MS = 10_000L
    }
}
