/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.energy

import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDateTime

/**
 * HA's energy collection (`getEnergyDataCollection`, src/data/energy.ts, frontend 20261125.1): one per connection and
 * [key] (HA's `connection._energy_<key>`), shared by every card that reads it, fetching the energy data for its period
 * and handing it to each subscriber. While anyone subscribes it fetches again at 20 past every hour while the period
 * hasn't ended (Home Assistant makes the hour's statistics then), when its live day rolls over, and on every new
 * connection; a fetch a newer one has overtaken is dropped.
 *
 * Vitro reads the energy statistics, and gas, water and fossil data ([EnergyPart]) once a subscriber shows them; power
 * and compare, which only HA's energy dashboard draws, are left for it. Everything runs on [scheduler]'s thread (the page's main thread); [callWs] answers on any.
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
    /**
     * Runs its block once the page has the states of the given entities (or knows there are none), as HA's always has
     * every state: the meters' units and the CO2 signal are read from them. After a while it runs without the ones that
     * haven't come, and `late` runs once they all have. The result ends the wait.
     */
    private val withStates: (ids: Set<String>, then: () -> Unit, late: () -> Unit) -> () -> Unit = { _, then, _ -> then(); { } },
    /** The CO2 signal integration's entities (`hass.entities`, platform `co2signal`), in the registry's order. */
    private val co2Entities: () -> List<String> = { emptyList() },
    /** The user's first day of the week (`firstWeekdayIndex`), for the presets by week. */
    private val firstWeekday: () -> DayOfWeek = { DayOfWeek.MONDAY },
    /** The preset the period starts from (`localStorage`'s `energy-default-period-…`), by HA's key; null: today. */
    private val savedPreset: String? = null,
) {
    /** Runs a function on the collection's thread after a delay; the result cancels it. */
    fun interface Scheduler {
        fun schedule(delayMs: Long, run: () -> Unit): () -> Unit
    }

    /** The period's start and end (epoch ms). */
    var start: Long = 0L
        private set
    var end: Long? = null
        private set

    /** The preferences once read (`energy/get_prefs`); null before, and again for a Home Assistant without them. */
    var prefs: EnergyPrefs? = null
        private set

    /**
     * Whether the next fetch reads [prefs] again. HA keeps them until the page is loaded again, which a wall panel's never
     * is: here a new connection reads them again, and so does the first subscriber after a teardown.
     */
    private var prefsStale = false

    /** The data last handed out. */
    var state: EnergyData? = null
        private set

    private class Subscriber(val parts: Set<EnergyPart>, val onData: (EnergyData) -> Unit)

    private val subscribers = ArrayList<Subscriber>()

    /** Every part a subscriber shows, and those the fetch on its way asks for (null: it hasn't got that far). */
    private val wanted: Set<EnergyPart> get() = subscribers.flatMapTo(LinkedHashSet()) { it.parts }
    private var pendingParts: Set<EnergyPart>? = null
    private var revision = 0
    private var pendingRevision: Int? = null
    private var selectionRevision = 0
    private var publishedSelectionRevision: Int? = null

    /** What the period is compared with ([setCompare]). */
    var compare: CompareMode = CompareMode.NONE
        private set

    /** True while the period follows today (HA's `followLiveDay`), rather than a date set by hand or another preset. */
    private var followLiveDay = savedPreset == null || savedPreset == EnergyRanges.Preset.TODAY.key
    private var refreshTimeout: (() -> Unit)? = null
    private var updatePeriodTimeout: (() -> Unit)? = null
    private var connection: (() -> Unit)? = null

    /** The calendar a period that nobody has picked yet was worked out in, and when; null once one is picked. */
    private var startedIn: List<Any>? = calendarKey()
    private val startedAt = now()

    init {
        startFrom(startedAt)
    }

    private fun calendarKey(): List<Any> = zones().let { listOf(it.option, it.server, it.local, firstWeekday()) }

    private fun startFrom(n: Long) {
        // The saved preset, whole days; today, or yesterday before today's first statistic, without one. A preset HA
        // doesn't know is today too, but doesn't follow it (`calcDateRange`'s last line).
        val z = zones()
        val preset = EnergyRanges.Preset.of(savedPreset) ?: EnergyRanges.Preset.TODAY
        val first = if (followLiveDay && EnergyPeriod.shouldFallbackToYesterday(false, n, z)) EnergyRanges.Preset.YESTERDAY else preset
        val r = EnergyRanges.wholeDays(EnergyRanges.preset(first, n, z, firstWeekday()), z)
        start = r.start
        end = r.end
    }

    /** Whether anyone subscribes (HA's `isActive`). */
    val isActive: Boolean get() = subscribers.isNotEmpty()

    /**
     * HA's `setPeriod(start, end)`: a new period drops any fetch on its way and data published for the old one. A
     * period that is today follows the live day from then on.
     */
    fun setPeriod(newStart: Long, newEnd: Long?) {
        startedIn = null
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

    /** HA's `setCompare`: another comparison drops any fetch on its way and the data published without it. */
    fun setCompare(mode: CompareMode) {
        if (compare == mode) return
        revision++
        selectionRevision++
        compare = mode
    }

    /** The user's calendar the period's dates are of, for a card that moves it ([EnergyRanges]). */
    fun calendar(): Pair<EnergyZones, DayOfWeek> = zones() to firstWeekday()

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
     * fetch, until the returned handle is called. The first subscriber starts the fetching. Data without a part the
     * subscriber shows ([parts]) is read again, for everyone.
     */
    fun subscribe(parts: Set<EnergyPart> = emptySet(), onData: (EnergyData) -> Unit): () -> Unit {
        val subscriber = Subscriber(parts, onData)
        // HA's page has the user's settings before its first card; here they can come after it, and every card is built
        // again for them: a week that started before its first day was known starts over.
        val calendar = calendarKey()
        if (!followLiveDay && startedIn != null && startedIn != calendar) {
            startedIn = calendar
            val before = start to end
            startFrom(startedAt)
            if (before != start to end) {
                revision++
                selectionRevision++
            }
        }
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
                            if (connection != null) {
                                prefsStale = true
                                refresh()
                            }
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
        if (state != null) scheduler.schedule(0) {
            if (!done) state?.takeIf { publishedSelectionRevision == selectionRevision && it.parts.containsAll(parts) }?.let(onData)
        }
        val fits = state?.let { publishedSelectionRevision == selectionRevision && it.parts.containsAll(parts) } == true
        val coming = pendingRevision == revision && pendingParts?.containsAll(parts) != false
        if (!fits && !coming) refresh()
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
        prefs = null
        endWait()
    }

    /** Ends the wait for states ([withStates]) of a fetch that's done with or replaced. */
    private var statesWait: (() -> Unit)? = null

    private fun endWait() {
        statesWait?.invoke()
        statesWait = null
    }

    companion object {
        /** home-assistant-js-websocket 9.9.0's `UNSUB_GRACE_PERIOD`: how long a collection outlives its last subscriber. */
        const val UNSUB_GRACE_MS = 5_000L

        private val ENTITY_ID = Regex("[a-z0-9_]+\\.[a-z0-9_]+")
    }

    /** HA's `refresh`: the preferences (once a connection), then the data for the period, handed to every subscriber. */
    fun refresh() {
        val requestRevision = ++revision
        pendingRevision = requestRevision
        pendingParts = null
        val requestSelection = selectionRevision
        val periodStart = start
        val periodEnd = end
        val mode = compare
        fun finish(data: EnergyData?) {
            if (pendingRevision == requestRevision) pendingRevision = null
            if (data == null || requestRevision != revision) return
            publishedSelectionRevision = requestSelection
            state = data
            for (s in subscribers.toList()) s.onData(data)
        }
        fun withPrefs(p: EnergyPrefs, notFound: Boolean) {
            if (!notFound && requestRevision == revision) scheduleHourlyRefresh()
            val parts = wanted
            if (requestRevision == revision) pendingParts = parts
            if (notFound) finish(EnergyData(periodStart, periodEnd, p, EnergyInfo.EMPTY, emptyMap(), emptyMap(), parts = EnergyPart.entries.toSet()))
            else fetchData(p, periodStart, periodEnd, parts, { requestRevision == revision }) { d ->
                finish(d?.comparedWith(mode, EnergyRanges.compared(mode, periodStart, periodEnd, now(), zones())))
            }
        }
        val known = prefs
        if (known != null && !prefsStale) return withPrefs(known, false)
        callWs(EnergyRequests.prefs()) { ok, result, error ->
            scheduler.schedule(0) {
                when {
                    ok -> {
                        val p = EnergyPrefs.parse(result as? JSONObject)
                        // Preferences don't depend on the period.
                        prefs = p
                        prefsStale = false
                        withPrefs(p, false)
                    }
                    error?.optString("code") == "not_found" -> {
                        prefs = null
                        withPrefs(EnergyPrefs.EMPTY, true)
                    }
                    // Home Assistant is still starting, say: those it had, until a fetch can read them again.
                    known != null -> withPrefs(known, false)
                    // HA's refresh throws: nothing is handed out, and the next fetch tries again.
                    else -> finish(null)
                }
            }
        }
    }

    /**
     * `getEnergyData(options, prefs, start, end)`, its energy statistics: `energy/info`, the statistics' metadata,
     * then each energy statistic's change over the period, in kWh (gas in its own volume unit), by the period HA
     * suggests for the range, and with them what [parts] asks for. Null when one of the reads failed.
     */
    private fun fetchData(prefs: EnergyPrefs, start: Long, end: Long?, parts: Set<EnergyPart>, live: () -> Boolean, done: (EnergyData?) -> Unit) {
        ask(EnergyRequests.info(), done) { infoResult ->
            val info = EnergyInfo(infoResult as? JSONObject ?: JSONObject())
            val all = EnergyRequests.metadataIds(prefs, info)
            if (all.isEmpty()) return@ask withMetadata(prefs, info, emptyMap(), start, end, parts, live, done)
            ask(EnergyRequests.metadata(all), done) { result ->
                val list = result as? JSONArray ?: JSONArray()
                val meta = LinkedHashMap<String, JSONObject>()
                for (i in 0 until list.length()) list.optJSONObject(i)?.let { m -> (m.opt("statistic_id") as? String)?.let { meta[it] = m } }
                withMetadata(prefs, info, meta, start, end, parts, live, done)
            }
        }
    }

    /** Sends [msg] and hands its answer on, on the collection's thread; a refused one ends the fetch ([failed]). */
    private fun ask(msg: JSONObject, failed: (EnergyData?) -> Unit, then: (Any?) -> Unit) = ask(msg, failed, { it }, then)

    /** The same, with the answer [read] on the thread it came on: a year's statistics are thousands of rows. */
    private fun <T> ask(msg: JSONObject, failed: (EnergyData?) -> Unit, read: (Any?) -> T, then: (T) -> Unit) = callWs(msg) { ok, result, _ ->
        val answer = if (ok) read(result) else null
        scheduler.schedule(0) {
            @Suppress("UNCHECKED_CAST")
            if (ok) then(answer as T) else failed(null)
        }
    }

    private fun withMetadata(
        prefs: EnergyPrefs, info: EnergyInfo, meta: Map<String, JSONObject>, start: Long, end: Long?, parts: Set<EnergyPart>, live: () -> Boolean, done: (EnergyData?) -> Unit,
    ) {
        // Replaced by a newer fetch meanwhile: its answer would be dropped, and its wait mustn't end the newer one's.
        if (!live()) return done(null)
        val signals = if (EnergyPart.FOSSIL in parts) co2Entities() else emptyList()
        val meters = prefs.sources.filter { it.type == "gas" && EnergyPart.GAS in parts || it.type == "water" && EnergyPart.WATER in parts }.mapNotNull { it.stat("stat_energy_from") } +
            (if (EnergyPart.GAS in parts) prefs.deviceConsumptionGas.mapNotNull { it.statConsumption } else emptyList())
        // A statistic of no entity (`energy:gas_total`) has no state to wait for.
        val states = (signals + meters.filter { ENTITY_ID.matches(it) }).toSet()
        val go = { readStatistics(prefs, info, meta, start, end, parts, signals.firstOrNull { stateUnit(it) == "%" }, done) }
        endWait()
        if (states.isEmpty()) go() else statesWait = withStates(states, go) {
            // Read without them: once more now that they're here, rather than at the next hour's.
            statesWait = null
            if (isActive) refresh()
        }
    }

    /** `getEnergyData`'s requests that go out together, and the data once every one of them has answered. */
    private fun readStatistics(
        prefs: EnergyPrefs, info: EnergyInfo, meta: Map<String, JSONObject>, start: Long, end: Long?, parts: Set<EnergyPart>, co2: String?, done: (EnergyData?) -> Unit,
    ) {
        val z = zones()
        val period = EnergyPeriod.suggestedPeriod(start, end, z.local, now())
        // `getStatisticsRange`: HA's own calendar for days and months; hours and 5 minutes as they are.
        val shift = { t: Long -> if (period == "5minute" || period == "hour") t else EnergyPeriod.shiftToServerTimeZone(t, z) }
        val from = shift(start)
        val to = end?.let(shift)
        val gasUnit = EnergyRequests.gasUnit(prefs, meta, stateUnit, metricLength())
        val waterUnit = if (EnergyPart.WATER in parts) EnergyRequests.waterUnit(prefs, meta, stateUnit, metricLength()) else null
        fun statistics(ids: List<String?>, units: Map<String, String?>) = EnergyRequests.statistics(from, to, ids, period, units, listOf("change"))

        // In HA's order. A later statistics answer replaces the same statistic's of an earlier one (`{...a, ...b}`).
        val reads = ArrayList<JSONObject>()
        val energyIds = EnergyStatIds.referencedStatisticIds(prefs, info, EnergyRequests.ENERGY_TYPES)
        if (energyIds.isNotEmpty()) reads += statistics(energyIds, mapOf("energy" to "kWh", "volume" to gasUnit.takeIf { it in EnergyRequests.VOLUME_UNITS }))
        if (EnergyPart.GAS in parts && gasUnit in EnergyRequests.ENERGY_UNITS && gasUnit != "kWh") {
            val gasIds = (prefs.sources.filter { it.type == "gas" }.map { it.stat("stat_energy_from") } + prefs.deviceConsumptionGas.map { it.statConsumption }).distinct()
            if (gasIds.isNotEmpty()) reads += statistics(gasIds, mapOf("energy" to gasUnit))
        }
        val waterIds = if (EnergyPart.WATER in parts) EnergyStatIds.referencedStatisticIds(prefs, info, listOf("water")) else emptyList()
        if (waterIds.isNotEmpty()) reads += statistics(waterIds, mapOf("volume" to waterUnit))
        val fossilAt = if (co2 != null) reads.size else -1
        if (co2 != null) {
            val grid = prefs.sources.filter { it.type == "grid" }.mapNotNull { it.stat("stat_energy_from")?.takeIf(String::isNotEmpty) }
            reads += EnergyRequests.fossil(from, to, grid, co2, period)
        }
        val answers = arrayOfNulls<Map<String, List<StatisticValue>>>(reads.size)
        var fossil: Map<String, Double>? = null
        var left = reads.size
        var ended = false
        fun finish() {
            val stats = LinkedHashMap<String, List<StatisticValue>>()
            for (a in answers) if (a != null) stats += a
            done(EnergyData(start, end, prefs, info, stats, meta, gasUnit, parts, waterUnit, co2, fossil))
        }
        if (reads.isEmpty()) return finish()
        reads.forEachIndexed { i, msg ->
            fun <T> read(parse: (JSONObject) -> T, take: (T) -> Unit) =
                ask(msg, { if (!ended) { ended = true; done(null) } }, { parse(it as? JSONObject ?: JSONObject()) }) { answer ->
                    take(answer)
                    if (--left == 0 && !ended) finish()
                }
            if (i == fossilAt) read({ a -> a.keys().asSequence().associateWith { (a.opt(it) as? Number)?.toDouble() ?: 0.0 } }) { fossil = it }
            else read(StatisticValue::parseAll) { answers[i] = it }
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
