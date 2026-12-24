/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.EntityState
import org.json.JSONArray
import org.json.JSONObject

/** One read of the logbook (`getLogbookDataFromServer`): by [entityId] or by [contextId], up to now without an end. */
internal data class LogbookQuery(val startMs: Long, val endMs: Long? = null, val entityId: String? = null, val contextId: String? = null) {
    fun request(): JSONObject = JSONObject().put("type", "logbook/get_events")
        .put("start_time", LogbookCardView.isoMillis(startMs))
        .apply {
            if (endMs != null) put("end_time", LogbookCardView.isoMillis(endMs))
            if (entityId != null) put("entity_ids", JSONArray().put(entityId))
            if (contextId != null) put("context_id", contextId)
        }
}

/**
 * What led to a logbook entry, as HA's logbook detail dialog tells it (`LogbookChain`, logbook-chain-resolver.ts,
 * frontend 20261125.5; 2026.10's and 2026.11's are the same).
 */
internal class LogbookChain(
    /** The rows of the entry's run, oldest first; the entry alone when no run was found. */
    val rows: List<LogbookEntry>,
    /** The first automation or script of [rows]. */
    val runRow: LogbookEntry?,
    /** The causes shown above the run, topmost first. */
    val origins: List<HaLogbook.Cause>,
    /** The run the entry names when its own row couldn't be found. */
    val syntheticRun: HaLogbook.Cause?,
    /** The state change that set off a state trigger in [origins]. */
    val triggerRow: LogbookEntry?,
) {
    /** Nothing is known to have caused the entry: `ha-logbook-chain` says so instead of drawing a chain. */
    val noKnownCause: Boolean get() = origins.isEmpty() && runRow == null && syntheticRun == null && rows.size <= 1

    /**
     * `ha-logbook-chain`'s `visibleRows`: every row of [subject]'s entity, and the runs recorded before the first of
     * them. What else the run did, and the runs it started later, caused nothing here.
     */
    fun visibleRows(subject: LogbookEntry): List<LogbookEntry> {
        fun isSubject(row: LogbookEntry) = if (subject.entityId != null) row.entityId == subject.entityId else row.isSameAs(subject)
        val first = rows.indexOfFirst(::isSubject)
        return rows.filterIndexed { i, row -> isSubject(row) || (row.isRun() && (first == -1 || i < first)) }
    }
}

/** `isRunRow`: the acting automation or script; every other row is an effect. */
internal fun LogbookEntry.isRun(): Boolean = HaLogbook.category(this) == "automation"

/** `isSameLogbookEntry`: two reads of one entry. The feed's copy and the fetched one differ in their context. */
internal fun LogbookEntry.isSameAs(other: LogbookEntry): Boolean =
    whenSec == other.whenSec && entityId == other.entityId && state == other.state && message == other.message && name == other.name

/**
 * `resolveLogbookChain`. [fetch] reads the logbook and never answers when it fails; [named] runs its block once the
 * states of the given entities are there: HA's page has every state, and names its causes (or leaves one out) by them.
 */
internal class LogbookChainResolver(
    private val users: HaLogbook.Users,
    private val store: (String) -> EntityState?,
    private val named: (ids: Set<String>, then: () -> Unit) -> Unit = { _, then -> then() },
    private val fetch: (query: LogbookQuery, then: (List<LogbookEntry>) -> Unit) -> Unit,
) {
    fun resolve(entry: LogbookEntry, done: (LogbookChain) -> Unit) = rowsOf(entry) { found ->
        val fetched = found.ifEmpty { listOf(entry) }
        val run = fetched.firstOrNull { it.isRun() }
        // The feed's copy of a run says which service call started it, which the fetched one never does.
        val clicked = run != null && run.isSameAs(entry)
        val runRow = if (clicked) entry else run
        val rows = if (clicked) fetched.map { if (it === run) entry else it } else fetched
        named((HaLogbook.namedIn(entry) + runRow?.let(HaLogbook::namedIn).orEmpty()).toSet()) {
            val origins = ArrayList<HaLogbook.Cause>()
            val synthetic = if (runRow != null) {
                addRunOrigins(entry, runRow, origins)
                null
            } else {
                addOrigins(entry, origins)
            }
            triggerRow(origins, (runRow ?: entry).whenSec) { done(LogbookChain(rows, runRow, origins, synthetic, it)) }
        }
    }

    private fun addRunOrigins(entry: LogbookEntry, runRow: LogbookEntry, origins: MutableList<HaLogbook.Cause>) {
        // `computeLogbookCause`: the user over the context.
        val cause = HaLogbook.userCause(runRow, users) ?: HaLogbook.contextCause(runRow, store)
        // A run is its own context's origin and comes without the user its effects carry: the entry tells who it was.
        if (cause?.type != "user" && !entry.isSameAs(runRow)) HaLogbook.userCause(entry, users)?.let(origins::add)
        cause?.let(origins::add)
    }

    /** The causes the entry itself tells; the run among them, if it's one, is given back to stand in for the run's row. */
    private fun addOrigins(entry: LogbookEntry, origins: MutableList<HaLogbook.Cause>): HaLogbook.Cause? {
        val user = HaLogbook.userCause(entry, users)
        val context = HaLogbook.contextCause(entry, store)
        val run = context?.takeIf { it.type == "automation" || it.type == "script" }
        (user ?: context.takeIf { run == null })?.let(origins::add)
        return run
    }

    private fun rowsOf(entry: LogbookEntry, then: (List<LogbookEntry>) -> Unit) = when {
        entry.contextId != null -> fetch(LogbookQuery(lookback(entry.whenSec), contextId = entry.contextId), then)
        entry.contextEntityId != null -> rowsByRunsOf(entry.contextEntityId, entry, then)
        else -> then(emptyList())
    }

    /**
     * `resolveRowsByContextEntity`: an effect's row names the automation or script but not the run, so the last runs of it
     * before the entry are tried, newest first, until one has the entry among its rows.
     */
    private fun rowsByRunsOf(entityId: String, entry: LogbookEntry, then: (List<LogbookEntry>) -> Unit) =
        fetch(LogbookQuery(lookback(entry.whenSec), justAfter(entry.whenSec), entityId = entityId)) { rows ->
            val runs = rows.filter { it.contextId != null && it.whenSec <= entry.whenSec + WHEN_EPSILON }
                .sortedByDescending { it.whenSec }.take(MAX_RUN_CANDIDATES)
            tryRuns(runs, entry, then)
        }

    private fun tryRuns(runs: List<LogbookEntry>, entry: LogbookEntry, then: (List<LogbookEntry>) -> Unit) {
        val run = runs.firstOrNull() ?: return then(emptyList())
        fetch(LogbookQuery(lookback(entry.whenSec), contextId = run.contextId)) { rows ->
            if (rows.any { it.isSameAs(entry) }) then(rows) else tryRuns(runs.drop(1), entry, then)
        }
    }

    /** `resolveTriggerRow`: the last state the trigger's entity took up to [beforeSec]. */
    private fun triggerRow(origins: List<HaLogbook.Cause>, beforeSec: Double, then: (LogbookEntry?) -> Unit) {
        val entityId = origins.firstOrNull { it.type == "state" && it.entityId != null }?.entityId ?: return then(null)
        fetch(LogbookQuery(lookback(beforeSec), justAfter(beforeSec), entityId = entityId)) { rows ->
            then(rows.lastOrNull { it.state != null && it.whenSec <= beforeSec + WHEN_EPSILON })
        }
    }

    private companion object {
        /** A run's start isn't known, and a script with a delay can start long before the entry. */
        const val LOOKBACK_MS = 24 * 60 * 60 * 1000L
        const val WHEN_EPSILON = .001
        const val MAX_RUN_CANDIDATES = 3

        fun lookback(sec: Double): Long = (sec * 1000 - LOOKBACK_MS).toLong()
        fun justAfter(sec: Double): Long = (sec * 1000 + 1000).toLong()
    }
}
