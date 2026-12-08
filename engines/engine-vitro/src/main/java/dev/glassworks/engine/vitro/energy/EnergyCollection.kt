/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.energy

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDateTime

/**
 * HA's energy collection (`getEnergyDataCollection`, src/data/energy.ts, frontend 20261125.1): one per connection and
 * [key] (HA's `connection._energy_<key>`), shared by every card that reads it, fetching the energy data for its period
 * and handing it to each subscriber. While anyone subscribes it fetches again at 20 past every hour while the period
 * hasn't ended (Home Assistant makes the hour's statistics then), when its live day rolls over, and on every new
 * connection; a fetch a newer one has overtaken is dropped.
 *
 * Vitro reads the energy statistics; power, water, compare and fossil data, which only HA's energy dashboard draws, are
 * left for it. Everything runs on [scheduler]'s thread (the page's main thread); [callWs] answers on any.
 */
class EnergyCollection(
    val key: String,
    private val callWs: (msg: JSONObject, done: (success: Boolean, result: Any?, error: JSONObject?) -> Unit) -> Unit,
    private val watchConnection: (onChange: (connected: Boolean) -> Unit) -> () -> Unit,
    private val zones: () -> EnergyZones,
    /** The wall clock, ms since the epoch: HA's `new Date()`. */
    private val now: () -> Long,
    private val scheduler: Scheduler,
    /** A state's `unit_of_measurement` (`hass.states[id].attributes`), for the gas unit; null without one. */
    private val stateUnit: (String) -> String? = { null },
    /** Whether Home Assistant's unit system measures length in km (`hass.config.unit_system.length`). */
    private val metricLength: () -> Boolean = { true },
) {
    /** Runs a function on the collection's thread after a delay; the result cancels it. */
    fun interface Scheduler {
        fun schedule(delayMs: Long, run: () -> Unit): () -> Unit
    }

    /** The period's start and end (epoch ms). */
    var start: Long
        private set
    var end: Long?
        private set

    /** The preferences once read (`energy/get_prefs`); null before, and again for a Home Assistant without them. */
    var prefs: EnergyPrefs? = null
        private set

    /** The data last handed out. */
    var state: EnergyData? = null
        private set

    private val subscribers = ArrayList<(EnergyData) -> Unit>()
    private var revision = 0
    private var pendingRevision: Int? = null
    private var selectionRevision = 0
    private var publishedSelectionRevision: Int? = null

    /** True while the period follows today (HA's `followLiveDay`), rather than a date set by hand. */
    private var followLiveDay = true
    private var refreshTimeout: (() -> Unit)? = null
    private var updatePeriodTimeout: (() -> Unit)? = null
    private var connection: (() -> Unit)? = null

    init {
        // Today, or yesterday before today's first statistic (HA's default period, `today`).
        val n = now()
        val z = zones()
        val day = if (EnergyPeriod.shouldFallbackToYesterday(false, n, z)) EnergyPeriod.addDays(n, -1, z.calc) else n
        start = EnergyPeriod.startOfDay(day, z.calc)
        end = EnergyPeriod.endOfDay(day, z.calc)
    }

    /** Whether anyone subscribes (HA's `isActive`). */
    val isActive: Boolean get() = subscribers.isNotEmpty()

    /**
     * HA's `setPeriod(start, end)`: a new period drops any fetch on its way and data published for the old one. A
     * period that is today follows the live day from then on.
     */
    fun setPeriod(newStart: Long, newEnd: Long?) {
        if (start != newStart || end != newEnd) {
            revision++
            selectionRevision++
        }
        clearUpdatePeriodTimeout()
        start = newStart
        end = newEnd
        val n = now()
        val z = zones().calc
        followLiveDay = start == EnergyPeriod.startOfDay(n, z) && end == EnergyPeriod.endOfDay(n, z)
        if (followLiveDay) scheduleUpdatePeriod()
    }

    /** Today's start and end, as HA's `calcDate(new Date(), startOfDay/endOfDay, locale, config)` give them. */
    fun todayPeriod(): Pair<Long, Long> {
        val n = now()
        val z = zones().calc
        return EnergyPeriod.startOfDay(n, z) to EnergyPeriod.endOfDay(n, z)
    }

    /** HA's `clearPrefs`: the preferences are read again by the next fetch. */
    fun clearPrefs() {
        revision++
        selectionRevision++
        prefs = null
    }

    /**
     * HA's `subscribe`: [subscriber] gets the data, now if the collection has it for its period and again on every
     * fetch, until the returned handle is called. The first subscriber starts the fetching.
     */
    fun subscribe(subscriber: (EnergyData) -> Unit): () -> Unit {
        if (followLiveDay) {
            applyLiveDayPeriod(now())
            scheduleUpdatePeriod()
        }
        val cold = subscribers.isEmpty()
        subscribers += subscriber
        if (cold) {
            val pending = teardown
            if (pending != null) {
                // `getCollection`: back within its grace, the subscription it kept, and no fetch for it.
                pending()
                teardown = null
            } else {
                // The collection's own subscription (`getCollection`): a fetch now and on every new connection; a
                // connection lost while its grace runs ends it at once (`handleDisconnect`).
                connection = watchConnection { connected ->
                    scheduler.schedule(0) {
                        if (connected) {
                            if (connection != null) refresh()
                        } else {
                            teardown?.let { it(); teardown = null; tearDown() }
                        }
                    }
                }
                refresh()
            }
        }
        // The data the collection has, on the next turn (`setTimeout(…, 0)`), if it's for its period: a card attached
        // while a new period loads gets none.
        var done = false
        if (state != null) scheduler.schedule(0) { if (!done) state?.takeIf { publishedSelectionRevision == selectionRevision }?.let(subscriber) }
        if ((state == null || publishedSelectionRevision != selectionRevision) && pendingRevision != revision) refresh()
        if (refreshTimeout == null) scheduleHourlyRefresh()
        return {
            if (!done) {
                done = true
                subscribers -= subscriber
                if (subscribers.isEmpty()) {
                    refreshTimeout?.invoke()
                    refreshTimeout = null
                    clearUpdatePeriodTimeout()
                    // `getCollection` keeps its subscription a while after the last subscriber (`UNSUB_GRACE_PERIOD`).
                    teardown = scheduler.schedule(UNSUB_GRACE_MS) { teardown = null; tearDown() }
                }
            }
        }
    }

    /** Ends the collection's subscription after its grace ([UNSUB_GRACE_MS]); null while none is pending. */
    private var teardown: (() -> Unit)? = null

    /**
     * `getCollection`'s `teardownUpdateSubscription`, with the energy collection's own: no fetch on a new connection, a
     * fetch on its way is no one's, and the data goes (`store.clearState()`), so the next subscriber waits for a new one.
     */
    private fun tearDown() {
        connection?.invoke()
        connection = null
        revision++
        state = null
    }

    companion object {
        /** home-assistant-js-websocket 9.9.0's `UNSUB_GRACE_PERIOD`: how long a collection outlives its last subscriber. */
        const val UNSUB_GRACE_MS = 5_000L
    }

    /** HA's `refresh`: the preferences (once), then the data for the period, handed to every subscriber. */
    fun refresh() {
        val requestRevision = ++revision
        pendingRevision = requestRevision
        val requestSelection = selectionRevision
        val periodStart = start
        val periodEnd = end
        fun finish(data: EnergyData?) {
            if (pendingRevision == requestRevision) pendingRevision = null
            if (data == null || requestRevision != revision) return
            publishedSelectionRevision = requestSelection
            state = data
            for (s in subscribers.toList()) s(data)
        }
        fun withPrefs(p: EnergyPrefs, notFound: Boolean) {
            if (!notFound && requestRevision == revision) scheduleHourlyRefresh()
            if (notFound) finish(EnergyData(periodStart, periodEnd, p, EnergyInfo.EMPTY, emptyMap(), emptyMap()))
            else fetchData(p, periodStart, periodEnd) { finish(it) }
        }
        val known = prefs
        if (known != null) return withPrefs(known, false)
        callWs(EnergyRequests.prefs()) { ok, result, error ->
            scheduler.schedule(0) {
                when {
                    ok -> {
                        val p = EnergyPrefs.parse(result as? JSONObject)
                        // Preferences don't depend on the period.
                        prefs = p
                        withPrefs(p, false)
                    }
                    error?.optString("code") == "not_found" -> withPrefs(EnergyPrefs.EMPTY, true)
                    // HA's refresh throws: nothing is handed out, and the next fetch tries again.
                    else -> finish(null)
                }
            }
        }
    }

    /**
     * `getEnergyData(options, prefs, start, end)`, its energy statistics: `energy/info`, the statistics' metadata,
     * then each energy statistic's change over the period, in kWh (gas in its own volume unit), by the period HA
     * suggests for the range. Null when one of the reads failed.
     */
    private fun fetchData(prefs: EnergyPrefs, start: Long, end: Long?, done: (EnergyData?) -> Unit) {
        callWs(EnergyRequests.info()) { ok, result, _ ->
            scheduler.schedule(0) {
                if (!ok) return@schedule done(null)
                val info = EnergyInfo(result as? JSONObject ?: JSONObject())
                val all = EnergyRequests.metadataIds(prefs, info)
                val energyIds = EnergyStatIds.referencedStatisticIds(prefs, info, EnergyRequests.ENERGY_TYPES)
                val withMeta = { meta: Map<String, JSONObject> ->
                    val z = zones()
                    val period = EnergyPeriod.suggestedPeriod(start, end, z.local, now())
                    // `getStatisticsRange`: HA's own calendar for days and months; hours and 5 minutes as they are.
                    val shift = { t: Long -> if (period == "5minute" || period == "hour") t else EnergyPeriod.shiftToServerTimeZone(t, z) }
                    val gasUnit = EnergyRequests.gasUnit(prefs, meta, stateUnit, metricLength())
                    val units = mapOf("energy" to "kWh", "volume" to gasUnit.takeIf { it in EnergyRequests.VOLUME_UNITS })
                    if (energyIds.isEmpty()) {
                        done(EnergyData(start, end, prefs, info, emptyMap(), meta, gasUnit))
                    } else {
                        callWs(EnergyRequests.statistics(shift(start), end?.let(shift), energyIds, period, units, listOf("change"))) { sOk, sResult, _ ->
                            scheduler.schedule(0) {
                                if (!sOk) done(null)
                                else done(EnergyData(start, end, prefs, info, StatisticValue.parseAll(sResult as? JSONObject), meta, gasUnit))
                            }
                        }
                    }
                }
                if (all.isEmpty()) return@schedule withMeta(emptyMap())
                callWs(EnergyRequests.metadata(all)) { mOk, mResult, _ ->
                    scheduler.schedule(0) {
                        if (!mOk) return@schedule done(null)
                        val list = mResult as? JSONArray ?: JSONArray()
                        val meta = LinkedHashMap<String, JSONObject>()
                        for (i in 0 until list.length()) list.optJSONObject(i)?.let { m -> (m.opt("statistic_id") as? String)?.let { meta[it] = m } }
                        withMeta(meta)
                    }
                }
            }
        }
    }

    /**
     * HA's `scheduleHourlyRefresh`: while anyone subscribes and the period hasn't ended, a fetch at 20 past the hour (the
     * next one if it's already past), on the browser's clock.
     */
    private fun scheduleHourlyRefresh() {
        refreshTimeout?.invoke()
        refreshTimeout = null
        val n = now()
        val periodEnd = end
        if (!isActive || (periodEnd != null && periodEnd <= n)) return
        val local = zones().local
        var next = LocalDateTime.ofInstant(Instant.ofEpochMilli(n), local)
        if (next.minute >= 20) next = next.plusHours(1)
        next = next.withMinute(20).withSecond(0).withNano(0)
        // HA's `setMinutes(20)` takes the earlier of a repeated wall time: in a fall-back's second hour that one has
        // passed, and HA's timer fires at once, again and again until it comes round. The 20 past still to come instead.
        val zoned = java.time.ZonedDateTime.ofLocal(next, local, null)
        var at = zoned.toInstant().toEpochMilli()
        if (at <= n) at = zoned.withLaterOffsetAtOverlap().toInstant().toEpochMilli()
        at = maxOf(at, n + 1)
        refreshTimeout = scheduler.schedule(maxOf(0L, at - n)) {
            refreshTimeout = null
            refresh()
        }
    }

    /** HA's `applyLiveDayPeriod`: true when the live day moved the period. */
    private fun applyLiveDayPeriod(n: Long): Boolean {
        val (liveStart, liveEnd) = EnergyPeriod.liveDayPeriod(false, n, zones(), start)
        val changed = start != liveStart || end != liveEnd
        if (changed) {
            revision++
            selectionRevision++
        }
        start = liveStart
        end = liveEnd
        return changed
    }

    private fun clearUpdatePeriodTimeout() {
        updatePeriodTimeout?.invoke()
        updatePeriodTimeout = null
    }

    /** HA's `scheduleUpdatePeriod`: at the day's rollover, the live day again, and a fetch if it moved. */
    private fun scheduleUpdatePeriod() {
        clearUpdatePeriodTimeout()
        val at = now()
        val next = EnergyPeriod.nextPeriodStart(false, at, zones(), start)
        updatePeriodTimeout = scheduler.schedule(maxOf(0L, next - at)) {
            updatePeriodTimeout = null
            if (applyLiveDayPeriod(now())) refresh()
            scheduleUpdatePeriod()
        }
    }
}
