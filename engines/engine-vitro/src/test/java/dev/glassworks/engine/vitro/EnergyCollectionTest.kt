/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.energy.EnergyCollection
import dev.glassworks.engine.vitro.energy.EnergyData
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

    private fun answer(msg: JSONObject, done: (Boolean, Any?, JSONObject?) -> Unit) {
        when (msg.getString("type")) {
            "energy/get_prefs" ->
                if (prefsNotFound) done(false, null, JSONObject().put("code", "not_found"))
                else done(true, JSONObject().put("energy_sources", JSONArray().put(JSONObject().put("type", "grid").put("stat_energy_from", "sensor.grid_in")
                    .put("stat_energy_to", JSONObject.NULL).put("stat_cost", JSONObject.NULL)))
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

    private fun collection() = EnergyCollection(
        "energy_home_dashboard", callWs, watchConnection, { EnergyZones("server", berlin, berlin) }, { clock }, scheduler,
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
        advanceTo(ms("2026-11-12T15:20:00Z"))
        assertEquals(1, got.size)
    }
}
