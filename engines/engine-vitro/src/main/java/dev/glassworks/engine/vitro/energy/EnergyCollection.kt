/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.energy

import dev.glassworks.engine.vitro.data.HomeOverviewRead
import dev.glassworks.engine.vitro.data.isUnanswered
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
 * HA drops a fetch when one of its reads fails, and tries at the next hour's. Here everyone who doesn't show what the
 * failed read is for has the rest at once ([EnergyData.missing]), and it's asked again by itself ([RETRY_MS], #3635).
 *
 * Vitro reads the energy statistics, and the rest ([EnergyPart]) once a subscriber shows it. Everything runs on
 * [scheduler]'s thread (the page's main thread); [callWs] answers on any.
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
    savedPreset: String? = null,
    /** Whether a type's sources are one, as kept (`localStorage`'s `energy-combine-sources-…`); null: nobody has chosen. */
    savedCombine: Boolean? = null,
    /** False from a card that doesn't ask what's kept: the first that does tells it, and the period stays. */
    private var knowsSaved: Boolean = true,
    /** HA's real-time Now tab starts the day before the first hourly statistic arrives. */
    private val midnightRollover: Boolean = false,
    private val haConfig: () -> JSONObject? = { null },
    /** Runs its block, on any thread, whenever Home Assistant's config has come. The result ends it. */
    private val watchConfig: (onChange: () -> Unit) -> () -> Unit = { { } },
) {
    /** Runs a function on the collection's thread after a delay; the result cancels it. */
    fun interface Scheduler {
        fun schedule(delayMs: Long, run: () -> Unit): () -> Unit
    }

    /** The kept choices the collection last knew of ([follow], [noteSaved]). */
    private var savedPreset: String? = savedPreset
    private var savedCombine: Boolean? = savedCombine

    /** The period's start and end (epoch ms). */
    var start: Long = 0L
        private set
    var end: Long? = null
        private set

    /** Let the view check the settings before it draws anything from their legacy lists. Null: Home Assistant has none. */
    internal var onPreferences: ((EnergyPrefs?) -> Unit)? = null

    /** The preferences once read (`energy/get_prefs`); null before, and again for a Home Assistant without them. */
    var prefs: EnergyPrefs? = null
        private set

    /**
     * Whether the next fetch reads [prefs] again. HA keeps them until the page is loaded again, which a wall panel's never
     * is: here a new connection reads them again, and so does the first subscriber after a teardown.
     */
    private var prefsStale = false
    private var prefsGeneration = 0

    /** The data last handed out. */
    var state: EnergyData? = null
        private set

    private class Subscriber(val parts: Set<EnergyPart>, val onData: (EnergyData) -> Unit) {
        /** The [selectionRevision] it last had all its parts for. */
        var whole: Int? = null
    }

    private val subscribers = ArrayList<Subscriber>()

    /** Every part a subscriber shows, and those the fetch on its way asks for (null: it hasn't got that far). */
    private val wanted: Set<EnergyPart> get() = if (isActive) subscribers.flatMapTo(LinkedHashSet()) { it.parts } else lastWanted

    /** What the last subscriber to leave showed: a fetch on its way reads that and no more. */
    private var lastWanted: Set<EnergyPart> = emptySet()
    private var pendingParts: Set<EnergyPart>? = null
    private var revision = 0
    private var pendingRevision: Int? = null
    private var selectionRevision = 0
    private var publishedSelectionRevision: Int? = null

    /** What the period is compared with ([setCompare]). */
    var compare: CompareMode = CompareMode.NONE
        private set

    /** Whether a type's sources are one, for the cards that don't say so themselves (HA's `combineSources`). */
    var combineSources: Boolean? = savedCombine
        private set

    /** `setCombineSources`: the data the collection has is handed out again, and nothing is asked for. */
    fun setCombineSources(combine: Boolean) {
        combineSources = combine
        val data = state ?: return
        // Another period's data on its way takes it along.
        if (publishedSelectionRevision == selectionRevision) publish(data)
    }

    /** `setDefaultCombineSources`: [combine], unless it's been chosen. */
    fun setDefaultCombineSources(combine: Boolean) {
        if (combineSources == null) setCombineSources(combine)
    }

    /** What the cards write of Home Assistant's config, and as it was in the data last handed out. */
    private fun written(): List<Any?> = haConfig().let { listOf(it?.opt("currency"), it?.opt("location_name")) }
    private var published: List<Any?>? = null

    /** Another currency or name for the home: HA's cards follow its config, so these draw again what they have. */
    private fun followWritten() {
        val data = state ?: return
        if (published != written() && publishedSelectionRevision == selectionRevision) publish(data)
    }

    private fun publish(data: EnergyData) {
        published = written()
        data.combineSources = combineSources.takeIf { data.combinable }
        state = data
        for (s in subscribers.toList()) hand(s, data)
    }

    private fun hand(s: Subscriber, data: EnergyData) {
        // A card that asked for more than this has waits for its own fetch, as a new one does.
        if (!data.parts.containsAll(s.parts)) return
        // One that shows what's missing keeps what it has for this period, an hour old at most, until it's here.
        if (s.parts.none { it in data.missing }) s.whole = publishedSelectionRevision else if (s.whole == publishedSelectionRevision) return
        s.onData(data)
    }

    /** What was refused is asked again after a while: how often it has been by now, and the wait for the next time. */
    private var retries = 0
    private var retryTimeout: (() -> Unit)? = null

    private fun endRetry() {
        retryTimeout?.invoke()
        retryTimeout = null
    }

    private fun retryLater(again: () -> Unit) {
        endRetry()
        if (!isActive) return
        retryTimeout = scheduler.schedule(RETRY_MS[retries.coerceAtMost(RETRY_MS.lastIndex)]) {
            retryTimeout = null
            retries++
            again()
        }
    }

    /** True while the period follows today (HA's `followLiveDay`), rather than a date set by hand or another preset. */
    private var followLiveDay = savedPreset == null || savedPreset == EnergyRanges.Preset.TODAY.key
    private var refreshTimeout: (() -> Unit)? = null
    private var updatePeriodTimeout: (() -> Unit)? = null
    private var connection: (() -> Unit)? = null
    private var configWatch: (() -> Unit)? = null

    /** The calendar a period that nobody has picked yet was worked out in, and when; null once one is picked. */
    private var startedIn: List<Any>? = calendarKey()
    private var startedAt = now()

    init {
        startFrom(startedAt)
    }

    private fun calendarKey(): List<Any> = zones().let { listOf(it.option, it.server, it.local, firstWeekday()) }

    private fun startFrom(n: Long) {
        // The saved preset, whole days; today, or yesterday before today's first statistic, without one. A preset HA
        // doesn't know is today too, but doesn't follow it (`calcDateRange`'s last line).
        val z = zones()
        val preset = EnergyRanges.Preset.of(savedPreset) ?: EnergyRanges.Preset.TODAY
        val first = if (followLiveDay && EnergyPeriod.shouldFallbackToYesterday(midnightRollover, n, z)) EnergyRanges.Preset.YESTERDAY else preset
        val r = EnergyRanges.wholeDays(EnergyRanges.preset(first, n, z, firstWeekday()), z)
        start = r.start
        end = r.end
    }

    /**
     * What's kept is [preset] and [combine] now (null: nothing is). Another one than this last knew of was picked in HA's page,
     * whose own collection starts from it when that page loads; this one outlives the visit, and takes it on. True when the
     * period is another now, which a subscriber or [refresh] has to fetch.
     */
    fun follow(preset: String?, combine: Boolean?): Boolean {
        val known = knowsSaved
        knowsSaved = true
        if (combine != null && combine != savedCombine) {
            savedCombine = combine
            if (known) setCombineSources(combine) else setDefaultCombineSources(combine)
        }
        if (preset == null || preset == savedPreset) return false
        savedPreset = preset
        if (!known) return false
        followLiveDay = preset == EnergyRanges.Preset.TODAY.key
        startedIn = calendarKey()
        startedAt = now()
        val before = start to end
        startFrom(startedAt)
        if (followLiveDay && isActive) scheduleUpdatePeriod() else clearUpdatePeriodTimeout()
        if (before == start to end) return false
        revision++
        selectionRevision++
        return true
    }

    /** [preset] was picked here and kept, so [follow] has nothing to do for it. */
    fun noteSaved(preset: String) { savedPreset = preset }

    /** As [noteSaved], for whether a type's sources are one. */
    fun noteSaved(combine: Boolean) { savedCombine = combine }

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
     * Whether the settings are another release's, and nobody is reading them again yet. The numbers made from them stay up
     * until there are new ones: the meters are the same.
     */
    private fun outdated(): Boolean =
        prefs?.fits(haConfig()) == false && !(pendingRevision == revision && pendingParts == null)

    /** Home Assistant refused the settings, as before it has loaded `energy`, and has loaded it now. */
    private fun unread(): Boolean =
        prefs == null && state == null && pendingRevision != revision && haConfig()?.let { HomeOverviewRead.loaded(it, "energy") } == true

    /** Fresh preferences read by the Energy panel: update open collections when settings changed. */
    fun applyPrefs(next: EnergyPrefs) {
        // Even unchanged settings confirm the panel's answer over an older read on reconnect.
        prefsGeneration++
        prefsStale = false
        val current = prefs
        if (current != null && current.sameAs(next)) return
        prefs = next
        if (current == null && state == null && pendingRevision == revision) return
        revision++
        selectionRevision++
        if (isActive) refresh()
    }

    /**
     * HA's `subscribe`: [subscriber] gets the data, now if the collection has it for its period and again on every
     * fetch, until the returned handle is called. The first subscriber starts the fetching. Data without a part the
     * subscriber shows is read again, for everyone. It shows [show] and, with [energy], the energy itself: a badge of the
     * power right now reads the settings alone.
     */
    fun subscribe(show: Set<EnergyPart> = emptySet(), energy: Boolean = true, onData: (EnergyData) -> Unit): () -> Unit {
        val parts = if (energy) show + EnergyPart.ENERGY else show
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
                // What was missing isn't asked for while no one shows it.
                if (state?.missing?.isNotEmpty() == true) refresh()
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
                // Without anyone subscribed the next one to come checks for itself.
                configWatch = watchConfig {
                    scheduler.schedule(0) { if (isActive) { if (outdated() || unread()) refresh() else followWritten() } }
                }
                refresh()
            }
        }
        // The data the collection has, on the next turn (`setTimeout(…, 0)`), if it's for its period: a card attached
        // while a new period loads gets none.
        var done = false
        if (state != null) scheduler.schedule(0) {
            if (!done && publishedSelectionRevision == selectionRevision) state?.let { hand(subscriber, it) }
        }
        val fits = state?.let { publishedSelectionRevision == selectionRevision && it.parts.containsAll(parts) } == true
        val coming = pendingRevision == revision && pendingParts?.containsAll(parts) != false
        // Refused settings are asked again after their wait, not by every card.
        if (!fits && !coming || outdated() && retryTimeout == null) refresh()
        if (refreshTimeout == null) scheduleHourlyRefresh()
        return {
            if (!done) {
                done = true
                subscribers -= subscriber
                if (subscribers.isEmpty()) {
                    lastWanted = parts
                    endRetry()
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
        configWatch?.invoke()
        configWatch = null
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

        /** How long after a refusal it's asked again, one after the other, then always the last. */
        val RETRY_MS = longArrayOf(30_000L, 120_000L, 600_000L)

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
        endRetry()
        refused = false
        fun finish(data: EnergyData?) {
            if (pendingRevision == requestRevision) pendingRevision = null
            if (requestRevision != revision) return
            // Without a connection nobody refused: the next one asks for all of it.
            if (data == null) return if (refused) retryLater(::refresh) else Unit
            if (data.missing.isEmpty() && prefs?.fits(haConfig()) != false) retries = 0
            publishedSelectionRevision = requestSelection
            publish(data)
        }
        fun withPrefs(p: EnergyPrefs, notFound: Boolean) {
            if (!notFound && requestRevision == revision) scheduleHourlyRefresh()
            val parts = wanted
            if (requestRevision == revision) pendingParts = parts
            if (notFound) finish(EnergyData(periodStart, periodEnd, p, EnergyInfo.EMPTY, emptyMap(), emptyMap(), parts = EnergyPart.entries.toSet()))
            // Nobody shows more than what the settings say: no statistics are read.
            else if (parts.isEmpty()) finish(EnergyData(periodStart, periodEnd, p, EnergyInfo.EMPTY, emptyMap(), emptyMap()))
            else fetchData(Fetch(p, periodStart, periodEnd, parts, mode, EnergyRanges.compared(mode, periodStart, periodEnd, now(), zones())), { requestRevision == revision }) { data ->
                // The statistics failed, but not the settings: who shows those alone has them (Home Assistant's badges stay empty then).
                if (data == null && requestRevision == revision) {
                    val said = EnergyData(periodStart, periodEnd, p, EnergyInfo.EMPTY, emptyMap(), emptyMap())
                    for (s in subscribers.toList()) if (s.parts.isEmpty()) s.onData(said)
                }
                finish(data)
            }
        }
        val known = prefs
        if (known != null && !prefsStale && known.fits(haConfig())) return withPrefs(known, false)
        val requestedPrefs = prefsGeneration
        callWs(EnergyRequests.prefs()) { ok, result, error ->
            scheduler.schedule(0) {
                val latest = prefs
                when {
                    requestRevision != revision -> finish(null)
                    // The first load still needs statistics. Continue with the settings the panel supplied.
                    requestedPrefs != prefsGeneration && latest != null -> withPrefs(latest, false)
                    ok -> {
                        val p = EnergyPrefs.parse(result as? JSONObject, haConfig())
                        // Preferences don't depend on the period.
                        prefs = p
                        prefsStale = false
                        onPreferences?.invoke(p)
                        withPrefs(p, false)
                    }
                    error?.optString("code") == "not_found" -> {
                        prefs = null
                        onPreferences?.invoke(null)
                        withPrefs(EnergyPrefs.EMPTY, true)
                    }
                    // Home Assistant is still starting, say: those it had, until a fetch can read them again.
                    known != null -> {
                        withPrefs(known, false)
                        if (!known.fits(haConfig())) retryLater(::refresh)
                    }
                    // HA's refresh throws: nothing is handed out, and the next fetch tries again. A Home Assistant
                    // without energy settings doesn't know the question.
                    else -> {
                        refused = !error.isUnanswered() && error?.optString("code") != "unknown_command"
                        finish(null)
                    }
                }
            }
        }
    }

    /** What a fetch is for. */
    private class Fetch(val prefs: EnergyPrefs, val start: Long, val end: Long?, val parts: Set<EnergyPart>, val mode: CompareMode, val compared: EnergyRange?)

    /**
     * `getEnergyData(options, prefs, start, end, compare)`, its energy statistics: `energy/info`, the statistics' metadata,
     * then each energy statistic's change over the period, in kWh (gas in its own volume unit), by the period HA
     * suggests for the range, and with them what its parts ask for. Null when one of the reads failed.
     */
    private fun fetchData(fetch: Fetch, live: () -> Boolean, done: (EnergyData?) -> Unit) {
        ask(EnergyRequests.info(), done) { infoResult ->
            val info = EnergyInfo(infoResult as? JSONObject ?: JSONObject())
            val all = EnergyRequests.metadataIds(fetch.prefs, info)
            if (all.isEmpty()) return@ask withMetadata(fetch, info, emptyMap(), live, done)
            ask(EnergyRequests.metadata(all), done) { result ->
                val list = result as? JSONArray ?: JSONArray()
                val meta = LinkedHashMap<String, JSONObject>()
                for (i in 0 until list.length()) list.optJSONObject(i)?.let { m -> (m.opt("statistic_id") as? String)?.let { meta[it] = m } }
                withMetadata(fetch, info, meta, live, done)
            }
        }
    }

    /** Sends [msg] and hands its answer on, on the collection's thread; a refused one ends the fetch ([failed]). */
    private fun ask(msg: JSONObject, failed: (EnergyData?) -> Unit, then: (Any?) -> Unit) = ask(msg, failed, { it }, then)

    /** The same, with the answer [read] on the thread it came on: a year's statistics are thousands of rows. */
    private fun <T> ask(msg: JSONObject, failed: (EnergyData?) -> Unit, read: (Any?) -> T, then: (T) -> Unit) = callWs(msg) { ok, result, error ->
        val answer = if (ok) read(result) else null
        scheduler.schedule(0) {
            @Suppress("UNCHECKED_CAST")
            if (ok) then(answer as T) else {
                if (!error.isUnanswered()) refused = true
                failed(null)
            }
        }
    }

    /** Home Assistant answered one of this fetch's questions with an error. */
    private var refused = false

    private fun withMetadata(fetch: Fetch, info: EnergyInfo, meta: Map<String, JSONObject>, live: () -> Boolean, done: (EnergyData?) -> Unit) {
        // Replaced by a newer fetch meanwhile: its answer would be dropped, and its wait mustn't end the newer one's.
        if (!live()) return done(null)
        val prefs = fetch.prefs
        val parts = fetch.parts
        val signals = if (EnergyPart.FOSSIL in parts) co2Entities() else emptyList()
        val meters = prefs.sources.filter { it.type == "gas" && EnergyPart.GAS in parts || it.type == "water" && EnergyPart.WATER in parts }.mapNotNull { it.stat("stat_energy_from") } +
            (if (EnergyPart.GAS in parts) prefs.deviceConsumptionGas.mapNotNull { it.statConsumption } else emptyList()) +
            (if (prefs.byResource && EnergyPart.WATER in parts) prefs.deviceConsumptionWater.mapNotNull { it.statConsumption } else emptyList())
        val named = if (EnergyPart.NAMES in parts) EnergyRequests.metadataIds(prefs, info).filterNotNull() else emptyList()
        // A statistic of no entity (`energy:gas_total`) has no state to wait for.
        val states = (signals + (meters + named).filter { ENTITY_ID.matches(it) }).toSet()
        val go = { readStatistics(fetch, info, meta, signals.firstOrNull { stateUnit(it) == "%" }, live, done) }
        endWait()
        if (states.isEmpty()) go() else statesWait = withStates(states, go) {
            // Read without them: once more now that they're here, rather than at the next hour's.
            statesWait = null
            if (isActive) refresh()
        }
    }

    /** What one of `getEnergyData`'s statistics requests is for. */
    private enum class Read { NOW, COMPARED, HOURLY_POWER }

    /** One of them: the part it's read for, without which that part is missing. */
    private class Reading(
        val part: EnergyPart,
        val into: Read,
        val msg: JSONObject,
        val replaces: List<String> = emptyList(),
    )

    /**
     * `getEnergyData`'s requests that go out together, and the data once every one of them has answered, without the parts
     * that were refused. Those are asked again on their own, and the data is handed out once more with them. Without
     * the energy itself there is no data.
     */
    private fun readStatistics(fetch: Fetch, info: EnergyInfo, meta: Map<String, JSONObject>, co2: String?, live: () -> Boolean, done: (EnergyData?) -> Unit) {
        val prefs = fetch.prefs
        val parts = fetch.parts
        val z = zones()
        val period = EnergyPeriod.suggestedPeriod(fetch.start, fetch.end, z.local, now())
        // `getStatisticsRange`: HA's own calendar for days and months; hours and 5 minutes as they are.
        fun shift(t: Long, by: String) = if (by == "5minute" || by == "hour") t else EnergyPeriod.shiftToServerTimeZone(t, z)
        val gasUnit = EnergyRequests.gasUnit(prefs, meta, stateUnit, metricLength())
        val waterUnit = if (EnergyPart.WATER in parts) EnergyRequests.waterUnit(prefs, meta, stateUnit, metricLength()) else null
        fun changes(range: Pair<Long, Long?>, ids: List<String?>, units: Map<String, String?>) =
            EnergyRequests.statistics(shift(range.first, period), range.second?.let { shift(it, period) }, ids, period, units, listOf("change"))

        // In HA's order. A later statistics answer replaces the same statistic's of an earlier one (`{...a, ...b}`).
        val reads = ArrayList<Reading>()
        fun ofRange(to: Read, part: EnergyPart) = if (to == Read.COMPARED) EnergyPart.COMPARE else part
        val batches = if (prefs.byResource) ResourceStatistics.batches(prefs, info, gasUnit, waterUnit) else null
        val energyIds = if (batches == null) EnergyStatIds.referencedStatisticIds(prefs, info, EnergyRequests.ENERGY_TYPES) else emptyList()
        val gasIds = if (batches != null || EnergyPart.GAS !in parts || gasUnit !in EnergyRequests.ENERGY_UNITS || gasUnit == "kWh") emptyList()
            else (prefs.sources.filter { it.type == "gas" }.map { it.stat("stat_energy_from") } + prefs.deviceConsumptionGas.map { it.statConsumption }).distinct()
        val waterIds = if (batches == null && EnergyPart.WATER in parts) EnergyStatIds.referencedStatisticIds(prefs, info, listOf("water")) else emptyList()
        fun energy(to: Read, range: Pair<Long, Long?>) {
            for (batch in batches.orEmpty()) {
                reads += Reading(ofRange(to, batch.part), to, changes(range, batch.ids.toList(), batch.units))
            }
            if (energyIds.isNotEmpty()) reads += Reading(ofRange(to, EnergyPart.ENERGY), to, changes(range, energyIds, mapOf("energy" to "kWh", "volume" to gasUnit.takeIf { it in EnergyRequests.VOLUME_UNITS })))
            if (gasIds.isNotEmpty()) reads += Reading(ofRange(to, EnergyPart.GAS), to, changes(range, gasIds, mapOf("energy" to gasUnit)), replaces = gasIds.filterNotNull())
        }
        fun water(to: Read, range: Pair<Long, Long?>) {
            if (waterIds.isNotEmpty()) reads += Reading(ofRange(to, EnergyPart.WATER), to, changes(range, waterIds, mapOf("volume" to waterUnit)))
        }
        val whole = fetch.start to fetch.end
        energy(Read.NOW, whole)
        val powerIds = if (EnergyPart.POWER in parts) EnergyStatIds.referencedStatisticIdsPower(prefs) else emptyList()
        if (powerIds.isNotEmpty()) {
            val fine = EnergyPeriod.suggestedPeriod(fetch.start, fetch.end, z.local, now(), fine = true)
            fun power(by: String) = EnergyRequests.statistics(shift(fetch.start, by), fetch.end?.let { shift(it, by) }, powerIds, by, mapOf("power" to "kW"), listOf("mean"))
            reads += Reading(EnergyPart.POWER, Read.NOW, power(fine))
            // Home Assistant forgets its 5-minute statistics after some days: the hours fill in what came before them.
            if (fine == "5minute") reads += Reading(EnergyPart.POWER, Read.HOURLY_POWER, power("hour"))
        }
        water(Read.NOW, whole)
        fetch.compared?.takeIf { EnergyPart.COMPARE in parts }?.let {
            energy(Read.COMPARED, it.start to it.end)
            water(Read.COMPARED, it.start to it.end)
        }
        val fossilAt = if (co2 != null) reads.size else -1
        if (co2 != null) {
            val grid = prefs.sources.filter { it.type == "grid" }.mapNotNull { it.stat("stat_energy_from")?.takeIf(String::isNotEmpty) }
            reads += Reading(EnergyPart.FOSSIL, Read.NOW, EnergyRequests.fossil(shift(fetch.start, period), fetch.end?.let { shift(it, period) }, grid, co2, period))
        }
        val answers = arrayOfNulls<Map<String, List<StatisticValue>>>(reads.size)
        var fossil: Map<String, Double>? = null
        val failed = LinkedHashSet<Int>()
        var left = 0
        fun answered(what: Read): Map<String, List<StatisticValue>> {
            val out = LinkedHashMap<String, List<StatisticValue>>()
            for ((i, read) in reads.withIndex()) if (read.into == what) {
                // A missing gas row in MJ or MWh must never leave the earlier kWh value on the chart.
                for (id in read.replaces) out.remove(id)
                answers[i]?.let { out += it }
            }
            return out
        }
        fun data(missing: Set<EnergyPart>) = EnergyData(
            fetch.start, fetch.end, prefs, info, backfilled(answered(Read.NOW), answered(Read.HOURLY_POWER)), meta, gasUnit, parts, waterUnit, co2, fossil,
            if (fetch.compared == null) CompareMode.NONE else fetch.mode, fetch.compared,
            if (fetch.compared != null && EnergyPart.COMPARE in parts && EnergyPart.COMPARE !in missing) answered(Read.COMPARED) else null, missing,
        )
        if (reads.isEmpty()) return done(data(emptySet()))
        fun send(which: List<Int>) {
            val before = failed.size
            failed.clear()
            left = which.size
            fun one() {
                if (--left > 0) return
                val missing = failed.mapTo(LinkedHashSet()) { reads[it].part }
                // Overtaken, or without the energy: the whole fetch goes, and [refresh] says when the next one is.
                if (!live() || EnergyPart.ENERGY in missing) return done(null)
                if (failed.isNotEmpty() && refused) {
                    val again = failed.toList()
                    // Settings of another release are read again first: what's missing depends on them.
                    if (fetch.prefs.fits(haConfig())) retryLater { if (live()) send(again) } else retryLater(::refresh)
                }
                // Refused once more: everyone has what there is.
                if (before == 0 || failed.size < before) done(data(missing))
            }
            for (i in which) {
                fun <T> read(parse: (JSONObject) -> T, take: (T) -> Unit) =
                    ask(reads[i].msg, { failed += i; one() }, { parse(it as? JSONObject ?: JSONObject()) }) { take(it); one() }
                if (i == fossilAt) read({ a -> a.keys().asSequence().associateWith { (a.opt(it) as? Number)?.toDouble() ?: 0.0 } }) { fossil = it }
                else read(StatisticValue::parseAll) { answers[i] = it }
            }
        }
        send(reads.indices.toList())
    }

    /** Each power statistic's hours before its first 5 minutes, or all of them when it has none, in [stats]. */
    private fun backfilled(stats: Map<String, List<StatisticValue>>, hourly: Map<String, List<StatisticValue>>): Map<String, List<StatisticValue>> {
        if (hourly.isEmpty()) return stats
        return stats + hourly.mapValues { (id, hours) ->
            val fine = stats[id].orEmpty()
            if (fine.isEmpty()) hours else hours.takeWhile { it.end <= fine[0].start } + fine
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
        val (liveStart, liveEnd) = EnergyPeriod.liveDayPeriod(midnightRollover, n, zones(), start)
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
        val next = EnergyPeriod.nextPeriodStart(midnightRollover, at, zones(), start)
        updatePeriodTimeout = scheduler.schedule(maxOf(0L, next - at)) {
            updatePeriodTimeout = null
            if (applyLiveDayPeriod(now())) refresh()
            scheduleUpdatePeriod()
        }
    }
}
