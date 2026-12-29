/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.energy.CompareMode
import dev.glassworks.engine.vitro.energy.EnergyCollection
import dev.glassworks.engine.vitro.energy.EnergyData
import dev.glassworks.engine.vitro.energy.EnergyPart
import dev.glassworks.engine.vitro.energy.EnergyPrefs
import dev.glassworks.engine.vitro.energy.EnergyRange
import dev.glassworks.engine.vitro.energy.EnergyZones
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

/**
 * HA's energy collection (`getEnergyDataCollection`, src/data/energy.ts, frontend 20261125.1) as Vitro runs it: HA's
 * requests in HA's order and shape, one fetch for every subscriber, the fetch again at 20 past the hour, at the day's
 * rollover and on a new connection, and none once no one subscribes. A virtual clock and scheduler drive it; the
 * statistics are made up.
 */
class EnergyCollectionTest {
    private val berlin = ZoneId.of("Europe/Berlin")
    private var clock = ms("2026-11-12T15:08:00Z")

    private class Task(val at: Long, val run: () -> Unit) { var cancelled = false }

    private val tasks = ArrayList<Task>()
    private val scheduler = EnergyCollection.Scheduler { delay, run ->
        val t = Task(clock + delay, run)
        tasks += t
        ({ t.cancelled = true })
    }

    private fun ms(iso: String) = Instant.parse(iso).toEpochMilli()

    /** Runs every task due by [until] in time order, the clock following them, then sets the clock to [until]. */
    private fun advanceTo(until: Long) {
        var runs = 0
        while (true) {
            if (++runs > 500) throw AssertionError("tasks keep coming due: a fetch storm")
            val next = tasks.filter { !it.cancelled && it.at <= until }.minByOrNull { it.at } ?: break
            tasks -= next
            clock = maxOf(clock, next.at)
            next.run()
        }
        clock = until
    }

    private fun runDue() = advanceTo(clock)

    private val calls = ArrayList<JSONObject>()
    private val held = ArrayList<Pair<JSONObject, (Boolean, Any?, JSONObject?) -> Unit>>()
    private var hold = false
    private var failInfo = false
    private var prefsNotFound = false
    private var prefsFail = false

    /** The grid's meters in the energy settings. */
    private var grids = listOf("sensor.grid_in")

    private fun answer(msg: JSONObject, done: (Boolean, Any?, JSONObject?) -> Unit) {
        when (msg.getString("type")) {
            "energy/get_prefs" ->
                if (prefsNotFound) done(false, null, JSONObject().put("code", "not_found"))
                else if (prefsFail) done(false, null, JSONObject().put("code", "unknown_command"))
                else done(true, JSONObject().put("energy_sources", JSONArray(grids.map { JSONObject().put("type", "grid").put("stat_energy_from", it)
                    .put("stat_energy_to", JSONObject.NULL).put("stat_cost", JSONObject.NULL) }))
                    .put("device_consumption", JSONArray()).put("device_consumption_water", JSONArray()).put("device_consumption_gas", JSONArray()), null)
            "energy/info" -> if (failInfo) done(false, null, JSONObject().put("code", "unknown_error"))
                else done(true, JSONObject().put("cost_sensors", JSONObject()).put("solar_forecast_domains", JSONArray()), null)
            "recorder/get_statistics_metadata" -> done(true, JSONArray().put(JSONObject().put("statistic_id", "sensor.grid_in")
                .put("statistics_unit_of_measurement", "kWh").put("unit_class", "energy")), null)
            "recorder/statistics_during_period" -> {
                val start = Instant.parse(msg.getString("start_time")).toEpochMilli()
                done(true, JSONObject().put("sensor.grid_in", JSONArray()
                    .put(JSONObject().put("start", start).put("end", start + 3_600_000).put("change", 1.25))
                    .put(JSONObject().put("start", start + 3_600_000).put("end", start + 7_200_000).put("change", 0.5))), null)
            }
            else -> done(false, null, JSONObject().put("code", "unknown_command"))
        }
    }

    private val callWs: (JSONObject, (Boolean, Any?, JSONObject?) -> Unit) -> Unit = { msg, done ->
        calls += msg
        if (hold) held += msg to done else answer(msg, done)
    }

    private fun release() {
        hold = false
        val now = held.toList()
        held.clear()
        for ((m, d) in now) { answer(m, d); runDue() }
    }

    private var onConnection: ((Boolean) -> Unit)? = null
    private val watchConnection: ((Boolean) -> Unit) -> () -> Unit = { f -> onConnection = f; { onConnection = null } }

    private fun collection(savedPreset: String? = null) = EnergyCollection(
        "energy_home_dashboard", callWs, watchConnection, { EnergyZones("server", berlin, berlin) }, { clock }, scheduler, savedPreset = savedPreset,
    )

    private fun types() = calls.map { it.getString("type") }
    private fun statisticsCalls() = calls.filter { it.getString("type") == "recorder/statistics_during_period" }

    @Test fun aSubscriberGetsTodaysEnergyFromHAsRequestsInHAsOrderAndShape() {
        val c = collection()
        val got = ArrayList<EnergyData>()
        c.subscribe { got += it }
        runDue()
        assertEquals(listOf("energy/get_prefs", "energy/info", "recorder/get_statistics_metadata", "recorder/statistics_during_period"), types())
        assertEquals(JSONArray().put("sensor.grid_in").toString(), calls[2].getJSONArray("statistic_ids").toString())
        // Today in Home Assistant's zone, by the hour, in kWh (gas in the metric system's m³, as HA asks even without gas).
        val stats = statisticsCalls().single()
        assertEquals("2026-11-11T23:00:00.000Z", stats.getString("start_time"))
        assertEquals("2026-11-12T22:59:59.999Z", stats.getString("end_time"))
        assertEquals("hour", stats.getString("period"))
        val units = stats.getJSONObject("units")
        assertEquals(setOf("energy", "volume"), units.keys().asSequence().toSet())
        assertEquals("kWh", units.getString("energy"))
        assertEquals("m³", units.getString("volume"))
        assertEquals("""["change"]""", stats.getJSONArray("types").toString())
        assertEquals(1.75, got.single().usedTotal(), 1e-9)
    }

    @Test fun aComparisonIsAnotherFetchAndSaysWhatItsWith() {
        val c = collection()
        val got = ArrayList<EnergyData>()
        c.subscribe { got += it }
        runDue()
        assertEquals(CompareMode.NONE to null, got.single().let { it.compareMode to it.compared })
        c.setCompare(CompareMode.PREVIOUS)
        // Until its data comes, a card that attaches gets none: what's there is without the comparison.
        val late = ArrayList<EnergyData>()
        hold = true
        c.refresh()
        c.subscribe { late += it }
        runDue()
        assertEquals(1 to 0, got.size to late.size)
        release()
        runDue()
        val yesterday = EnergyRange(ms("2026-11-10T23:00:00Z"), ms("2026-11-11T22:59:59.999Z"))
        assertEquals(CompareMode.PREVIOUS to yesterday, got.last().let { it.compareMode to it.compared })
        assertEquals(1, late.size)
        c.setCompare(CompareMode.YOY)
        c.refresh()
        runDue()
        assertEquals(EnergyRange(ms("2025-11-11T23:00:00Z"), ms("2025-11-12T22:59:59.999Z")), got.last().compared)
        c.setCompare(CompareMode.NONE)
        c.refresh()
        runDue()
        assertNull(got.last().compared)
    }

    @Test fun whetherSourcesAreOneIsHandedOutAgainWithoutAFetch() {
        // Two meters of one type: with a single one there's nothing to combine.
        for (two in listOf(true, false)) {
            grids = if (two) listOf("sensor.grid_in", "sensor.grid_night") else listOf("sensor.grid_in")
            val c = collection()
            val got = ArrayList<Boolean?>()
            c.subscribe { got += it.combineSources }
            runDue()
            val asked = calls.size
            c.setDefaultCombineSources(false)
            c.setCombineSources(true)
            // Chosen by now: the default is no one's.
            c.setDefaultCombineSources(false)
            assertEquals(if (two) listOf(null, false, true) else listOf(null, null, null), got)
            assertEquals("nothing is asked for", asked, calls.size)
            // A period on its way takes the choice along: the old one's data isn't said again.
            hold = true
            c.setPeriod(ms("2026-11-10T23:00:00Z"), ms("2026-11-11T22:59:59.999Z"))
            c.refresh()
            c.setCombineSources(false)
            assertEquals(3, got.size)
            release()
            runDue()
            assertEquals(if (two) false else null, got.last())
            tasks.clear()
        }
    }

    /** A gas chart that joins a page waits for its own fetch, also when a choice hands the old data out again (#3678). */
    @Test fun aCardThatAskedForMoreGetsNoDataWithoutIt() {
        grids = listOf("sensor.grid_in", "sensor.grid_night")
        val c = collection()
        val plain = ArrayList<EnergyData>()
        c.subscribe { plain += it }
        runDue()
        hold = true
        val gas = ArrayList<EnergyData>()
        c.subscribe(setOf(EnergyPart.GAS)) { gas += it }
        c.setCombineSources(true)
        assertEquals("the page's other cards have it at once", true, plain.last().combineSources)
        assertEquals("nothing yet", 0, gas.size)
        hold = false
        release()
        runDue()
        assertTrue("then with its part, and the choice", gas.isNotEmpty() && gas.all { EnergyPart.GAS in it.parts } && gas.last().combineSources == true)
        tasks.clear()
    }

    @Test fun aCollectionStartsFromTheSavedPreset() {
        fun period(preset: String?) = collection(preset).let { it.start to it.end }
        fun days(first: String, last: String) = ms("${first}T23:00:00Z") to ms("${last}T22:59:59.999Z")
        assertEquals(days("2026-11-11", "2026-11-12"), period(null))
        assertEquals(days("2026-11-10", "2026-11-11"), period("yesterday"))
        assertEquals(days("2026-11-08", "2026-11-15"), period("this_week"))
        assertEquals("the whole days the last 7 touch", days("2026-11-04", "2026-11-12"), period("now-7d"))
        assertEquals("one HA doesn't know", days("2026-11-11", "2026-11-12"), period("last_fortnight"))
        // Before today's first statistic today's data is empty: `today` alone shows yesterday until then.
        clock = ms("2026-11-11T23:30:00Z")
        assertEquals(days("2026-11-10", "2026-11-11"), period("today"))
        assertEquals(days("2026-11-08", "2026-11-15"), period("this_week"))
        // And only today moves on at the day's end.
        clock = ms("2026-11-12T15:08:00Z")
        for ((preset, moves) in listOf("today" to true, "this_week" to false)) {
            val c = collection(preset)
            c.subscribe { }
            val before = c.start
            advanceTo(clock + 24 * 3_600_000L)
            assertEquals(preset, moves, c.start != before)
            clock = ms("2026-11-12T15:08:00Z")
            tasks.clear()
        }
    }

    /** The user's settings can come after the first card, which is then built again: HA's page has them before it. */
    @Test fun aSavedWeekStartsOverWhenItsFirstDayWasNotKnownYet() {
        var weekday = java.time.DayOfWeek.MONDAY
        var zones = EnergyZones("local", berlin, berlin)
        fun of(preset: String?) = EnergyCollection("energy_home_dashboard", callWs, watchConnection, { zones }, { clock }, scheduler, firstWeekday = { weekday }, savedPreset = preset)
        val week = of("this_week")
        val today = of(null)
        val picked = of("this_week").also { it.setPeriod(ms("2026-11-01T23:00:00Z"), ms("2026-11-08T22:59:59.999Z")) }
        val got = ArrayList<EnergyData>()
        val first = week.subscribe { got += it }
        runDue()
        assertEquals(ms("2026-11-08T23:00:00Z"), got.last().start)
        weekday = java.time.DayOfWeek.SUNDAY
        zones = EnergyZones("server", java.time.ZoneId.of("America/New_York"), berlin)
        first()
        val asked = statisticsCalls().size
        week.subscribe { got += it }
        runDue()
        assertEquals("Sunday's midnight in New York", ms("2026-11-08T05:00:00Z"), got.last().start)
        assertEquals(1, statisticsCalls().size - asked)
        week.subscribe { }
        runDue()
        assertEquals("once", 1, statisticsCalls().size - asked)
        today.subscribe { }
        assertEquals("today follows the day as before", ms("2026-11-12T05:00:00Z"), today.start)
        picked.subscribe { }
        assertEquals("one picked by hand stays", ms("2026-11-01T23:00:00Z"), picked.start)
    }

    /** A year of a home's statistics is thousands of rows: they're read where they arrive, not on the page's thread. */
    @Test fun theAnswersRowsAreReadOnTheThreadTheyComeOn() {
        val read = ArrayList<String>()
        val rows = object : JSONObject() {
            override fun keys(): MutableIterator<String> { read += Thread.currentThread().name; return super.keys() }
        }.apply { put("sensor.grid_in", JSONArray().put(JSONObject().put("start", clock - 3_600_000L).put("end", clock).put("change", 2.5))) }
        val ws: (JSONObject, (Boolean, Any?, JSONObject?) -> Unit) -> Unit = { msg, done ->
            if (msg.getString("type") != "recorder/statistics_during_period") callWs(msg, done)
            else Thread({ done(true, rows, null) }, "socket").run { start(); join() }
        }
        val c = EnergyCollection("energy_home_dashboard", ws, watchConnection, { EnergyZones("server", berlin, berlin) }, { clock }, scheduler)
        val got = ArrayList<EnergyData>()
        c.subscribe { got += it }
        runDue()
        assertEquals(2.5, got.single().usedTotal(), 1e-9)
        assertEquals(listOf("socket"), read.distinct())
    }

    @Test fun aHomeAssistantWithoutEnergyPreferencesIsAskedNothingMore() {
        prefsNotFound = true
        val c = collection()
        val got = ArrayList<EnergyData>()
        c.subscribe { got += it }
        runDue()
        assertEquals(listOf("energy/get_prefs"), types())
        assertEquals(0.0, got.single().usedTotal(), 0.0)
    }

    @Test fun twoSubscribersShareOneFetch() {
        val c = collection()
        val a = ArrayList<EnergyData>()
        val b = ArrayList<EnergyData>()
        c.subscribe { a += it }
        runDue()
        c.subscribe { b += it }
        runDue()
        assertEquals(1, statisticsCalls().size)
        assertEquals("the second gets the data the collection has", 1, b.size)
    }

    @Test fun itFetchesAgainAtTwentyPastTheHourAndStopsWithItsLastSubscriber() {
        val c = collection()
        val unsubscribe = c.subscribe {}
        runDue()
        advanceTo(ms("2026-11-12T15:19:59Z"))
        assertEquals(1, statisticsCalls().size)
        advanceTo(ms("2026-11-12T15:20:00Z"))
        assertEquals("again at 20 past", 2, statisticsCalls().size)
        assertEquals("the preferences are read once", 1, types().count { it == "energy/get_prefs" })
        advanceTo(ms("2026-11-12T16:20:00Z"))
        assertEquals(3, statisticsCalls().size)
        unsubscribe()
        assertFalse(c.isActive)
        // Within `getCollection`'s grace its subscription stays: a new connection still fetches.
        advanceTo(clock + 1_000)
        val inGrace = statisticsCalls().size
        onConnection!!.invoke(true)
        runDue()
        assertEquals(inGrace + 1, statisticsCalls().size)
        // After it, nothing listens and nothing is asked.
        advanceTo(clock + EnergyCollection.UNSUB_GRACE_MS)
        assertNull("no connection watch after the grace", onConnection)
        val before = calls.size
        advanceTo(ms("2026-11-13T12:00:00Z"))
        assertEquals("nothing once no one subscribes", before, calls.size)
    }

    private fun nowTab() = EnergyCollection(
        "energy_dashboard_now", callWs, watchConnection, { EnergyZones("server", berlin, berlin) }, { clock }, scheduler,
        midnightRollover = true,
    )

    @Test fun nowRollsAtBothMidnightsOfTheDayBerlinChangesToWinterTime() {
        clock = ms("2026-10-24T21:59:59Z")
        val live = nowTab()
        live.subscribe {}
        runDue()
        val start = ms("2026-10-24T22:00:00Z")
        val next = ms("2026-10-25T23:00:00Z")
        advanceTo(start)
        assertEquals(start to next - 1, live.start to live.end)
        assertEquals("2026-10-24T22:00:00.000Z", statisticsCalls().last().getString("start_time"))
        assertEquals("opening Now just after midnight also starts today", start, nowTab().start)
        assertTrue("dated collections still show yesterday", collection().start < start)
        advanceTo(next - 1)
        assertEquals(start, live.start)
        advanceTo(next)
        assertEquals(next, live.start)
        assertEquals("2026-10-25T23:00:00.000Z", statisticsCalls().last().getString("start_time"))
    }

    @Test fun aHistoricalPeriodAndComparisonSurviveALongVisitToNow() {
        clock = ms("2026-11-12T22:59:59Z") // One second before midnight in Berlin.
        val dated = collection()
        val leave = dated.subscribe {}
        runDue()
        val historical = ms("2026-09-02T22:00:00Z")
        dated.setPeriod(historical, ms("2026-09-03T21:59:59.999Z"))
        dated.setCompare(CompareMode.PREVIOUS)
        dated.refresh()
        runDue()
        leave()
        val live = nowTab()
        val leaveNow = live.subscribe {}
        advanceTo(clock + EnergyCollection.UNSUB_GRACE_MS + 1)
        assertNull(dated.state)
        assertEquals("Now follows midnight before the first statistic", ms("2026-11-12T23:00:00Z"), live.start)
        assertEquals(CompareMode.NONE, live.compare)
        leaveNow()
        val back = ArrayList<EnergyData>()
        dated.subscribe { back += it }
        runDue()
        assertEquals(historical, back.single().start)
        assertEquals(CompareMode.PREVIOUS, back.single().compareMode)
    }

    @Test fun panelPreferencesOvertakeTheFirstReadWithoutLosingTheFirstStatistics() {
        val c = collection()
        val seen = ArrayList<EnergyData>()
        hold = true
        c.subscribe { seen += it }
        assertEquals(listOf("energy/get_prefs"), types())
        c.applyPrefs(EnergyPrefs.parse(JSONObject("""{"energy_sources":[{"type":"grid","stat_energy_from":"sensor.new_grid"}]}""")))
        release()
        assertEquals("sensor.new_grid", seen.single().prefs.sources.single().stat("stat_energy_from"))
        assertEquals("""["sensor.new_grid"]""", statisticsCalls().single().getJSONArray("statistic_ids").toString())
        assertEquals(seen.single().prefs, c.prefs)
    }

    @Test fun confirmedPanelPreferencesOutliveAnOlderNotFoundOnReconnect() {
        val c = collection()
        val seen = ArrayList<EnergyData>()
        c.subscribe { seen += it }
        runDue()
        val current = seen.single().prefs
        hold = true
        onConnection!!.invoke(true)
        runDue()
        assertEquals("energy/get_prefs", held.single().first.getString("type"))
        c.applyPrefs(current)
        prefsNotFound = true
        release()
        assertEquals(current, c.prefs)
        assertEquals(current, seen.last().prefs)
        assertEquals(2, statisticsCalls().size)
    }

    @Test fun applyPrefsRefreshesOnlyWhenPreferencesActuallyChange() {
        val c = nowTab()
        val seen = ArrayList<EnergyData>()
        val leave = c.subscribe(setOf(EnergyPart.POWER)) { seen += it }
        runDue()
        val initial = seen.single().prefs
        val before = calls.size
        // Same settings with reordered keys do not refetch.
        val reordered = EnergyPrefs.parse(JSONObject().put("device_consumption_gas", org.json.JSONArray())
            .put("device_consumption_water", org.json.JSONArray()).put("device_consumption", org.json.JSONArray())
            .put("energy_sources", initial.raw.getJSONArray("energy_sources")))
        c.applyPrefs(reordered)
        runDue()
        assertEquals("unchanged prefs do not refetch", before, calls.size)
        // A changed power sensor refreshes immediately while active.
        val replaced = EnergyPrefs.parse(JSONObject("""{"energy_sources":[{"type":"grid","stat_energy_from":"sensor.import","stat_rate":"sensor.power_2"}],"device_consumption":[],"device_consumption_water":[],"device_consumption_gas":[]}"""))
        c.applyPrefs(replaced)
        runDue()
        assertEquals(2, seen.size)
        assertEquals("sensor.power_2", seen.last().prefs.sources.single().stat("stat_rate"))
        // An inactive collection within grace drops its stale cache and fetches with the new prefs on return.
        leave()
        val third = EnergyPrefs.parse(JSONObject("""{"energy_sources":[{"type":"grid","stat_energy_from":"sensor.import","stat_rate":"sensor.power_3"}],"device_consumption":[],"device_consumption_water":[],"device_consumption_gas":[]}"""))
        val whileAway = calls.size
        c.applyPrefs(third)
        runDue()
        assertEquals("inactive collection does not fetch while away", whileAway, calls.size)
        val back = ArrayList<EnergyData>()
        c.subscribe(setOf(EnergyPart.POWER)) { back += it }
        runDue()
        assertEquals("sensor.power_3", back.single().prefs.sources.single().stat("stat_rate"))
    }

    @Test fun theLiveDayRollsOverAnHourAfterMidnight() {
        clock = ms("2026-11-12T22:30:00Z") // 23:30 in Berlin
        val c = collection()
        c.subscribe {}
        runDue()
        advanceTo(ms("2026-11-12T23:59:00Z")) // 00:59: still yesterday
        assertEquals("2026-11-11T23:00:00.000Z", statisticsCalls().last().getString("start_time"))
        advanceTo(ms("2026-11-13T00:00:00Z")) // 01:00: today's first statistic exists
        assertEquals("2026-11-12T23:00:00.000Z", statisticsCalls().last().getString("start_time"))
        assertEquals("2026-11-13T22:59:59.999Z", statisticsCalls().last().getString("end_time"))
    }

    @Test fun inTheRepeatedHourOfAFallBackTheNextFetchIsAtTheTwentyPastStillToCome() {
        // 02:10 CET on Berlin's fall-back day, the second time 02:10 comes round: 02:20 CEST is already past.
        clock = ms("2026-10-25T01:10:00Z")
        val c = collection()
        c.subscribe {}
        runDue()
        assertEquals(1, statisticsCalls().size)
        advanceTo(ms("2026-10-25T01:19:59Z"))
        assertEquals("nothing before 02:20 CET", 1, statisticsCalls().size)
        advanceTo(ms("2026-10-25T01:20:00Z"))
        assertEquals(2, statisticsCalls().size)
    }

    @Test fun aSubscriberWithinTheGraceGetsTheDataKeptAndOneAfterItWaitsForANewFetch() {
        val c = collection()
        val first = c.subscribe {}
        runDue()
        first()
        advanceTo(clock + 4_000)
        val got = ArrayList<EnergyData>()
        val again = c.subscribe { got += it }
        runDue()
        assertEquals("the data kept, and no fetch", 1 to 1, statisticsCalls().size to got.size)
        again()
        advanceTo(clock + EnergyCollection.UNSUB_GRACE_MS)
        assertNull("after the grace the data is gone (store.clearState())", c.state)
        hold = true
        val later = ArrayList<EnergyData>()
        c.subscribe { later += it }
        runDue()
        assertTrue("nothing until the new fetch", later.isEmpty())
        release()
        runDue()
        assertEquals(1, later.size)
    }

    @Test fun aConnectionLostDuringTheGraceEndsItAtOnce() {
        val c = collection()
        val unsubscribe = c.subscribe {}
        runDue()
        unsubscribe()
        advanceTo(clock + 1_000)
        onConnection!!.invoke(false)
        runDue()
        assertNull("torn down at once (getCollection's handleDisconnect)", onConnection)
        assertNull(c.state)
    }

    @Test fun aNewConnectionFetchesAgain() {
        val c = collection()
        c.subscribe {}
        runDue()
        onConnection?.invoke(false)
        runDue()
        assertEquals(1, statisticsCalls().size)
        onConnection?.invoke(true)
        runDue()
        assertEquals(2, statisticsCalls().size)
    }

    /** A wall panel's page is never loaded again: the settings changed in Home Assistant come with a new connection. */
    @Test fun changedEnergySettingsAreReadOnANewConnectionAndAfterATeardown() {
        fun meters() = statisticsCalls().map { it.getJSONArray("statistic_ids").getString(0) }
        val c = collection()
        val unsubscribe = c.subscribe {}
        runDue()
        grids = listOf("sensor.new_meter")
        c.refresh()
        runDue()
        assertEquals("one connection reads them once", listOf("sensor.grid_in", "sensor.grid_in"), meters())
        // Home Assistant is starting: those it had, and the next fetch asks again.
        prefsFail = true
        onConnection!!.invoke(false)
        onConnection!!.invoke(true)
        runDue()
        assertEquals("sensor.grid_in", meters().last())
        prefsFail = false
        advanceTo(ms("2026-11-12T15:20:00Z"))
        assertEquals("sensor.new_meter", meters().last())
        val asked = types().count { it == "energy/get_prefs" }
        advanceTo(ms("2026-11-12T16:20:00Z"))
        assertEquals("and then no more", asked, types().count { it == "energy/get_prefs" })
        // Every energy card gone for longer than the grace, and one back.
        unsubscribe()
        advanceTo(clock + EnergyCollection.UNSUB_GRACE_MS)
        grids = listOf("sensor.third_meter")
        c.subscribe {}
        runDue()
        assertEquals("sensor.third_meter", meters().last())
    }

    @Test fun aFetchANewPeriodOvertookIsDropped() {
        val c = collection()
        val got = ArrayList<EnergyData>()
        hold = true
        c.subscribe { got += it }
        runDue()
        // Yesterday, while today's fetch is on its way.
        val yesterday = ms("2026-11-10T23:00:00Z")
        c.setPeriod(yesterday, ms("2026-11-11T22:59:59.999Z"))
        release()
        runDue()
        assertTrue("today's data never goes out: ${got.map { it.start }}", got.none { it.start != yesterday })
        c.refresh()
        runDue()
        assertEquals(yesterday, got.last().start)
    }

    @Test fun aFailedReadHandsOutNothingAndTheNextFetchTriesAgain() {
        failInfo = true
        val c = collection()
        val got = ArrayList<EnergyData>()
        c.subscribe { got += it }
        runDue()
        assertTrue(got.isEmpty())
        failInfo = false
        advanceTo(ms("2026-11-12T15:19:00Z"))
        assertEquals("not only at 20 past", 1, got.size)
    }

    // ------------------------------------------------------------------ what only some cards show

    /** A home with gas in MJ, water, and a CO2 signal whose state Vitro has to wait for. */
    private var cameLate: (() -> Unit)? = null
    private var waitsEnded = 0
    private var gasDevices = "[]"
    private var omitComparedGas = false
    private var waiting: (() -> Unit)? = null
    private var awaited: Set<String> = emptySet()

    private fun fullHome(co2: List<String> = listOf("sensor.co2_grams", "sensor.co2_share")) = EnergyCollection(
        "energy_x", { msg, done ->
            calls += msg
            if (refuse(msg)) done(false, null, refusal) else when (msg.getString("type")) {
                "energy/get_prefs" -> done(true, JSONObject("""{"energy_sources": [
                    {"type": "grid", "stat_energy_from": "sensor.grid_in", "stat_energy_to": null, "stat_rate": "sensor.watts"},
                    {"type": "gas", "stat_energy_from": "sensor.gas"}, {"type": "water", "stat_energy_from": "sensor.water"}],
                    "device_consumption_gas": $gasDevices}"""), null)
                "recorder/get_statistics_metadata" -> done(true, JSONArray("""[{"statistic_id": "sensor.gas", "unit_class": "energy", "statistics_unit_of_measurement": "MJ"}]"""), null)
                "energy/fossil_energy_consumption" -> done(true, JSONObject("""{"2026-11-12T00:00:00+00:00": 0.25, "2026-11-12T01:00:00+00:00": 0.5}"""), null)
                "recorder/statistics_during_period" -> {
                    val ids = msg.getJSONArray("statistic_ids")
                    val unit = msg.getJSONObject("units").optString("energy")
                    val rows = JSONObject()
                    if (!omitComparedGas || !msg.comparedGas()) {
                        for (i in 0 until ids.length()) rows.put(ids.getString(i), JSONArray("""[{"start": 1, "end": 2, "change": ${if (unit == "MJ") 36 else 10}}]"""))
                    }
                    done(true, rows, null)
                }
                else -> answer(msg, done)
            }
        }, watchConnection, { EnergyZones("server", berlin, berlin) }, { clock }, scheduler,
        stateUnit = { mapOf("sensor.co2_grams" to "gCO2eq/kWh", "sensor.co2_share" to "%", "sensor.gas" to "MJ", "sensor.water" to "gal")[it] },
        withStates = { ids, then, late -> awaited = ids; waiting = then; cameLate = late; ({ waitsEnded++ }) },
        co2Entities = { co2 },
    )

    /** Which of a full home's reads Home Assistant refuses, and how. */
    private var refuse: (JSONObject) -> Boolean = { false }
    private var refusal: JSONObject? = JSONObject().put("code", "unknown_error")

    private fun JSONObject.compares() = has("start_time") && getString("start_time") < "2026-11-11T23"
    private fun JSONObject.powers() = optJSONArray("types")?.optString(0) == "mean"
    private fun JSONObject.fossil() = getString("type") == "energy/fossil_energy_consumption"
    private fun secondsOn(s: Long) = advanceTo(clock + s * 1000)

    /** #3635: a refused comparison, refused power and a refused CO2 read, each beside a summary that needs none of them. */
    @Test fun oneRefusedReadKeepsOnlyWhoNeedsItWaiting() {
        val whats: List<Pair<EnergyPart, (JSONObject) -> Boolean>> =
            listOf(EnergyPart.COMPARE to { it.compares() }, EnergyPart.POWER to { it.powers() }, EnergyPart.FOSSIL to { it.fossil() })
        for ((part, which) in whats) {
            clock = ms("2026-11-12T15:08:00Z")
            tasks.clear(); calls.clear()
            refuse = which
            val c = fullHome()
            if (part == EnergyPart.COMPARE) c.setCompare(CompareMode.PREVIOUS)
            val (summary, chart) = ArrayList<EnergyData>() to ArrayList<EnergyData>()
            c.subscribe { summary += it }
            c.subscribe(setOf(part)) { chart += it }
            runDue()
            waiting?.invoke(); waiting = null
            runDue()
            assertEquals("$part: the summary has its energy", 10.0, summary.single().stats.getValue("sensor.grid_in").single().change!!, 0.0)
            assertEquals("$part: the chart knows", setOf(part), chart.single().missing)
            assertNull(chart.single().statsCompare)
            assertNull(chart.single().fossilEnergyConsumption)
            assertTrue("sensor.watts" !in chart.single().stats)
            // By itself, and that read alone.
            val asked = calls.size
            refuse = { false }
            secondsOn(29)
            assertEquals("$part: not at once", asked, calls.size)
            secondsOn(1)
            assertTrue("$part: only what was refused", calls.drop(asked).let { it.isNotEmpty() && it.all(which) })
            assertEquals("$part: then it's whole", emptySet<EnergyPart>(), chart.last().missing)
            assertEquals(2, chart.size)
            when (part) {
                EnergyPart.COMPARE -> assertEquals(10.0, chart.last().statsCompare!!.getValue("sensor.grid_in").single().change!!, 0.0)
                EnergyPart.POWER -> assertTrue("sensor.watts" in chart.last().stats)
                else -> assertEquals(0.75, chart.last().fossilEnergyConsumption!!.values.sum(), 0.0)
            }
            val done = calls.size
            advanceTo(ms("2026-11-12T15:19:00Z"))
            assertEquals("$part: nothing more until the hour's", done, calls.size)
        }
    }

    @Test fun whoHadItsPartKeepsWhatItHasUntilItsBack() {
        val c = fullHome(emptyList())
        val chart = ArrayList<EnergyData>()
        c.subscribe(setOf(EnergyPart.POWER)) { chart += it }
        runDue()
        refuse = { it.powers() }
        advanceTo(ms("2026-11-12T15:20:00Z"))
        assertEquals("an hour old, not gone", 1, chart.size)
        // A card that comes now has no older data.
        val late = ArrayList<EnergyData>()
        c.subscribe(setOf(EnergyPart.POWER)) { late += it }
        runDue()
        assertEquals(setOf(EnergyPart.POWER), late.single().missing)
        refuse = { false }
        secondsOn(30)
        assertEquals(2 to 2, chart.size to late.size)
        // Another period: what it has is of the old one.
        refuse = { it.powers() }
        c.setPeriod(ms("2026-11-10T23:00:00Z"), ms("2026-11-11T22:59:59.999Z"))
        c.refresh()
        runDue()
        assertEquals(setOf(EnergyPart.POWER), chart.last().missing)
    }

    @Test fun aRefusalIsAskedAgainSoonAndThenLessAndLess() {
        // Just after the hour's own fetch: the next one is an hour off.
        clock = ms("2026-11-12T15:21:00Z")
        refuse = { it.fossil() }
        val c = fullHome()
        val off = c.subscribe(setOf(EnergyPart.FOSSIL)) { }
        runDue(); waiting!!(); runDue()
        fun asked() = calls.count { it.fossil() }
        val after = listOf(29L, 1L, 119L, 1L, 599L, 1L, 599L, 1L).map { secondsOn(it); asked() }
        assertEquals("30 s, 2 min, then every 10", listOf(1, 2, 2, 3, 3, 4, 4, 5), after)
        off()
        advanceTo(clock + 3_600_000L)
        assertEquals("no one shows it", 5, asked())
    }

    @Test fun backWithinTheGraceTheRestIsAskedForAgain() {
        refuse = { it.fossil() }
        val c = fullHome()
        val off = c.subscribe(setOf(EnergyPart.FOSSIL)) { }
        runDue(); waiting!!(); runDue()
        off()
        secondsOn(2)
        refuse = { false }
        val got = ArrayList<EnergyData>()
        c.subscribe(setOf(EnergyPart.FOSSIL)) { got += it }
        runDue(); waiting!!(); runDue()
        assertEquals(emptySet<EnergyPart>(), got.last().missing)
    }

    /** Without the energy itself there's nothing to hand out: the whole fetch is tried again, not only at the next hour's. */
    @Test fun aRefusedFetchIsTriedAgainSoonButNotWithoutAConnection() {
        for (code in listOf("unknown_error", null)) {
            clock = ms("2026-11-12T15:08:00Z")
            tasks.clear()
            refusal = code?.let { JSONObject().put("code", it) }
            refuse = { it.getString("type") == "recorder/statistics_during_period" }
            val c = fullHome(emptyList())
            val got = ArrayList<EnergyData>()
            c.subscribe { got += it }
            runDue()
            assertTrue(got.isEmpty())
            refuse = { false }
            secondsOn(30)
            assertEquals("$code", if (code == null) 0 else 1, got.size)
        }
    }

    @Test fun gasWaterAndFossilFuelAreReadOnceForEveryCardThatShowsThem() {
        val c = fullHome()
        val whole = setOf(EnergyPart.GAS, EnergyPart.WATER, EnergyPart.FOSSIL)
        val a = ArrayList<EnergyData>()
        val b = ArrayList<EnergyData>()
        c.subscribe(whole) { a += it }
        c.subscribe(whole) { b += it }
        runDue()
        assertEquals("the states they're worked out from come first", setOf("sensor.co2_grams", "sensor.co2_share", "sensor.gas", "sensor.water"), awaited)
        assertEquals(0, statisticsCalls().size)
        waiting!!()
        runDue()
        assertEquals("one fetch for both", 1, types().count { it == "energy/info" })
        val (energy, gas, water) = statisticsCalls().also { assertEquals(3, it.size) }
        assertEquals(setOf("kWh"), energy.getJSONObject("units").let { u -> u.keys().asSequence().map(u::getString).toSet() })
        assertEquals("MJ", gas.getJSONObject("units").getString("energy"))
        assertEquals("""["sensor.gas"]""", gas.getJSONArray("statistic_ids").toString())
        assertEquals("gal", water.getJSONObject("units").getString("volume"))
        val fossil = calls.single { it.getString("type") == "energy/fossil_energy_consumption" }
        assertEquals("""["sensor.grid_in"]""", fossil.getJSONArray("energy_statistic_ids").toString())
        assertEquals("sensor.co2_share", fossil.getString("co2_statistic_id"))
        assertEquals("hour", fossil.getString("period"))
        val d = a.single()
        assertEquals(d, b.single())
        assertEquals("the gas in its own unit replaces it in kWh", 36.0, d.stats.getValue("sensor.gas").single().change!!, 0.0)
        assertEquals(listOf("gal", "MJ", "sensor.co2_share", 0.75), listOf(d.waterUnit, d.gasUnit, d.co2SignalEntity, d.fossilEnergyConsumption!!.values.sum()))
    }

    private fun JSONObject.comparedGas() = compares() && optJSONObject("units")?.optString("energy") == "MJ"

    private fun gasComparison(): List<EnergyData> {
        val c = fullHome()
        c.setCompare(CompareMode.PREVIOUS)
        val seen = ArrayList<EnergyData>()
        c.subscribe(setOf(EnergyPart.GAS, EnergyPart.COMPARE)) { seen += it }
        runDue()
        waiting!!()
        runDue()
        return seen
    }

    @Test fun aMissingGasRowNeverShowsTheKwhReadingAsMegajoules() {
        omitComparedGas = true
        val data = gasComparison().single()
        assertEquals("MJ", data.gasUnit)
        assertEquals(36.0, data.stats.getValue("sensor.gas").single().change!!, 0.0)
        val previous = data.statsCompare!!
        assertTrue("sensor.grid_in" in previous)
        assertFalse("sensor.gas" in previous)
    }

    @Test fun aRefusedGasComparisonRetriesOnlyTheReadInMegajoules() {
        refuse = { it.comparedGas() }
        val seen = gasComparison()
        assertNull(seen.single().statsCompare)
        val asked = calls.size
        refuse = { false }
        secondsOn(30)
        assertTrue(calls.drop(asked).single().comparedGas())
        assertEquals(36.0, seen.last().statsCompare!!.getValue("sensor.gas").single().change!!, 0.0)
    }

    @Test fun anUnansweredGasComparisonRecoversOnReconnect() {
        refuse = { it.comparedGas() }
        refusal = null
        val seen = gasComparison()
        assertNull(seen.single().statsCompare)
        refuse = { false }
        onConnection!!.invoke(true)
        runDue()
        waiting!!()
        runDue()
        assertEquals(36.0, seen.last().statsCompare!!.getValue("sensor.gas").single().change!!, 0.0)
    }

    @Test fun aGasDevicesUnitIsWaitedForToo() {
        gasDevices = """[{"stat_consumption": "sensor.boiler"}, {"stat_consumption": "energy:boiler_total"}]"""
        val c = fullHome()
        c.subscribe(setOf(EnergyPart.GAS)) { }
        runDue()
        // The unit gas is shown in is the one its source and its devices agree on; a statistic of no entity has no state.
        assertEquals(setOf("sensor.gas", "sensor.boiler"), awaited)
    }

    @Test fun aStateThatComesTooLateIsReadWithOnceItsThere() {
        val c = fullHome()
        val got = ArrayList<EnergyData>()
        val off = c.subscribe(setOf(EnergyPart.FOSSIL)) { got += it }
        runDue()
        // The wait ran out: read without it.
        waiting!!()
        runDue()
        assertEquals(1, got.size)
        cameLate!!()
        runDue()
        assertEquals("another fetch, which waits for the states of its own", 2, types().count { it == "energy/info" })
        waiting!!()
        runDue()
        assertEquals(2, got.size)
        // A new fetch ends the wait of the one before it, and so does the last subscriber's leaving.
        val before = waitsEnded
        c.refresh()
        runDue()
        assertEquals(before + 1, waitsEnded)
        off()
        advanceTo(clock + 10_000)
        assertEquals(before + 2, waitsEnded)
    }

    @Test fun aCardThatShowsMoreReadsAgainForEveryone() {
        val c = fullHome()
        val home = ArrayList<EnergyData>()
        c.subscribe { home += it }
        runDue()
        assertEquals("a home summary asks for energy alone", listOf("energy/get_prefs", "energy/info", "recorder/get_statistics_metadata", "recorder/statistics_during_period"), types())
        calls.clear()
        val card = ArrayList<EnergyData>()
        c.subscribe(setOf(EnergyPart.WATER)) { card += it }
        runDue()
        assertTrue("nothing without its water", card.isEmpty())
        waiting!!()
        runDue()
        assertEquals("gal", card.single().waterUnit)
        assertEquals(2, home.size)
        assertEquals("no fossil fuel, no gas of its own", listOf("energy/info", "recorder/get_statistics_metadata", "recorder/statistics_during_period", "recorder/statistics_during_period"), types())
        // And the summary again: the data there is has all it shows.
        calls.clear()
        val later = ArrayList<EnergyData>()
        c.subscribe { later += it }
        runDue()
        assertTrue(calls.isEmpty() && later.size == 1)
    }

    /** A badge of the power right now shows only what the settings say (#3829). */
    @Test fun oneThatShowsTheSettingsAloneReadsNoStatisticsButGetsTheOthersData() {
        val c = collection()
        val badge = ArrayList<EnergyData>()
        c.subscribe(energy = false) { badge += it }
        runDue()
        assertEquals(listOf("energy/get_prefs"), types())
        assertEquals(1, badge.single().prefs.sources.size)
        val card = ArrayList<EnergyData>()
        val off = c.subscribe { card += it }
        runDue()
        assertEquals("the settings aren't read again", listOf("energy/get_prefs", "energy/info", "recorder/get_statistics_metadata", "recorder/statistics_during_period"), types())
        assertEquals(1.75, card.single().usedTotal(), 1e-9)
        assertEquals(2, badge.size)
        // One more badge takes the data there is, and once the card goes, the next hour asks for nothing.
        calls.clear()
        val late = ArrayList<EnergyData>()
        c.subscribe(energy = false) { late += it }
        runDue()
        assertEquals(1, late.size)
        off()
        advanceTo(clock + 3_600_000)
        assertEquals(emptyList<String>(), types())
        c.subscribe { card += it }
        runDue()
        assertEquals("a card that comes back has its energy", 1.75, card.last().usedTotal(), 1e-9)
    }

    /** The statistics failing is no reason for a badge of the power right now to stay empty beside a card that needs them. */
    @Test fun theSettingsReachABadgeWhenAnotherCardsStatisticsFail() {
        val c = collection()
        val (badge, card) = ArrayList<EnergyData>() to ArrayList<EnergyData>()
        c.subscribe(energy = false) { badge += it }
        c.subscribe { card += it }
        failInfo = true
        runDue()
        assertEquals(1, badge.last().prefs.sources.size)
        assertTrue("the card waits for its energy", card.isEmpty())
        failInfo = false
        c.refresh()
        runDue()
        assertEquals(1.75, card.single().usedTotal(), 1e-9)
    }

    @Test fun aBadgeThatLeavesWhileTheSettingsAreReadStartsNoStatistics() {
        val c = collection()
        hold = true
        val off = c.subscribe(energy = false) { }
        runDue()
        off()
        release()
        runDue()
        assertEquals(listOf("energy/get_prefs"), types())
    }

    @Test fun aHomeWithoutACo2SignalAsksForNoFossilFuel() {
        val c = fullHome(co2 = emptyList())
        val got = ArrayList<EnergyData>()
        c.subscribe(setOf(EnergyPart.FOSSIL)) { got += it }
        runDue()
        assertNull(got.single().co2SignalEntity)
        assertNull(got.single().fossilEnergyConsumption)
        assertFalse("energy/fossil_energy_consumption" in types())
    }

    /** The app's parity run (#4229): asked once the collection has its first data, once, and waited for until it's in. */
    @Test fun theParityRunsComparisonIsAskedOnceAndPendingUntilItsIn() {
        val step = dev.glassworks.engine.vitro.device.EnergyCompareStep.of(JSONObject("""{"mode":"previous","collections":["energy_home_dashboard"]}"""))
        val c = collection()
        assertEquals("no session yet", 1, step.pending(null))
        assertEquals("no data yet", 1, step.pending { c })
        assertEquals(CompareMode.NONE, c.compare)
        c.subscribe(setOf(EnergyPart.COMPARE)) {}
        runDue()
        hold = true
        assertEquals("asked, not in", 1, step.pending { c })
        val asked = calls.size
        assertEquals(1, step.pending { c })
        assertEquals("asked once", asked, calls.size)
        release()
        runDue()
        assertEquals(0, step.pending { c })
        assertEquals(CompareMode.PREVIOUS, c.state!!.compareMode)
        assertTrue(runCatching { dev.glassworks.engine.vitro.device.EnergyCompareStep.of(JSONObject("""{"mode":"week","collections":["energy_a"]}""")) }.isFailure)
    }

    /** Home Assistant refuses the other period alone: Vitro's cards have today's, and the run still waits (#4229). */
    @Test fun aRefusedComparisonIsStillPendingForTheParityRun() {
        val step = dev.glassworks.engine.vitro.device.EnergyCompareStep.of(JSONObject("""{"mode":"previous","collections":["energy_x"]}"""))
        refuse = { it.compares() }
        val c = fullHome()
        c.subscribe(setOf(EnergyPart.COMPARE)) {}
        fun run() { runDue(); waiting?.invoke(); waiting = null; runDue() }
        run()
        assertEquals("asked", 1, step.pending { c })
        run()
        assertEquals(CompareMode.PREVIOUS to setOf(EnergyPart.COMPARE), c.state!!.let { it.compareMode to it.missing })
        assertEquals("refused", 1, step.pending { c })
        refuse = { false }
        secondsOn(30)
        assertEquals("in, once asked again", 0, step.pending { c })
    }
}
