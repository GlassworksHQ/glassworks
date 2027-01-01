/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.os.Looper
import dev.glassworks.engine.vitro.energy.EnergyCollection
import dev.glassworks.engine.vitro.energy.EnergyData
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** Energy settings read before Home Assistant said its release, or before it was updated. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class EnergyReleaseChangeTest {
    private val main = shadowOf(Looper.getMainLooper())
    private var config = JSONObject()
    private var settings = december()
    private var reads = 0
    private var used = 2.0

    /** Home Assistant is still starting: it doesn't know Energy's questions yet. */
    private var refuses = false
    private var hold = false
    private val held = ArrayList<() -> Unit>()
    private val watchers = ArrayList<(JSONObject) -> Unit>()
    private val session = testSession(
        haConfig = { config },
        // On the hour, so the fetch at 20 past never comes in between.
        now = { 1_800_000_000_000L },
        watchConfig = { onChange -> watchers += onChange; { watchers -= onChange } },
        callWs = { msg, done ->
            val type = msg.optString("type")
            if (type == "energy/get_prefs") reads++
            val starting = { done(false, null, JSONObject().put("code", "unknown_command")) }
            when {
                refuses && type.startsWith("energy/") -> starting()
                type == "energy/get_prefs" -> {
                    val answer = settings
                    if (hold) held += { done(true, answer, null) } else done(true, answer, null)
                }
                type == "energy/info" -> done(true, JSONObject(), null)
                type == "recorder/get_statistics_metadata" -> done(true, JSONArray(), null)
                type == "recorder/statistics_during_period" -> {
                    val start = java.time.Instant.parse(msg.getString("start_time")).toEpochMilli()
                    val hour = JSONObject().put("start", start).put("end", start + 3_600_000).put("change", used)
                    done(true, JSONObject().put("sensor.grid", JSONArray().put(hour)), null)
                }
                else -> starting()
            }
        },
    )

    private fun december() = JSONObject("""{"energy_sources":[{"type":"grid","stat_energy_from":"sensor.grid"}],"device_consumption":[]}""")

    /** January's lists alone. */
    private fun january() = januaryEnergy().apply { for (key in keys().asSequence().toList()) if (key !in listOf("sources", "devices", "fixed_costs")) remove(key) }

    private fun says(version: String) {
        config = JSONObject().put("version", version)
        watchers.toList().forEach { it(config) }
        main.idle()
    }

    private fun EnergyCollection.read(into: ArrayList<EnergyData>) = subscribe(energy = false) { into += it }.also { main.idle() }

    @Test fun settingsReadBeforeTheReleaseIsKnownAreReadAgainForJanuary() {
        settings = january()
        val got = ArrayList<EnergyData>()
        session.energyCollection("energy_one").read(got)
        assertTrue(got.last().prefs.sources.isEmpty())
        says("2027.1.0")
        assertEquals(listOf("sensor.pump"), got.last().prefs.deviceConsumption.map { it.statConsumption })
        assertEquals(2, reads)
        says("2027.1.1")
        assertEquals("a patch changes nothing", 2, reads)
    }

    /** A card first shown while Home Assistant starts: not empty until 20 past the hour. */
    @Test fun settingsFirstAskedWhileHomeAssistantStartsAreAskedAgainOnceEnergyIsLoaded() {
        fun state(state: String, vararg components: String) {
            config = JSONObject().put("version", "2026.12.4").put("state", state).put("components", org.json.JSONArray(components.toList()))
            watchers.toList().forEach { it(config) }
            main.idle()
        }
        refuses = true
        state("NOT_RUNNING")
        val got = ArrayList<EnergyData>()
        session.energyCollection("energy_one").read(got)
        assertTrue("asked, and refused", reads == 1 && got.isEmpty())
        state("NOT_RUNNING", "history")
        assertEquals("not before it's loaded", 1, reads)
        refuses = false
        state("NOT_RUNNING", "history", "energy")
        assertEquals("the settings once it is", listOf("grid"), got.lastOrNull()?.prefs?.sources?.map { it.type })
        state("RUNNING", "history", "energy")
        assertEquals("and no more", 2, reads)
    }

    /** Every energy card draws from what's handed out: the table's currency, the home's name in the distribution and the flows. */
    @Test fun anotherCurrencyOrHomeNameIsHandedOutAgainWithoutAsking() {
        fun says(currency: String, name: String, zone: String = "UTC") {
            config = JSONObject().put("version", "2026.12.4").put("currency", currency).put("location_name", name).put("time_zone", zone)
            watchers.toList().forEach { it(config) }
            main.idle()
        }
        says("USD", "Home")
        val got = ArrayList<EnergyData>()
        session.energyCollection("energy_one").read(got)
        val before = got.size
        says("EUR", "Home")
        assertEquals(before + 1, got.size)
        says("EUR", "Villa Nova")
        assertEquals(before + 2, got.size)
        says("EUR", "Villa Nova", zone = "Europe/Berlin")
        assertEquals("nothing they write", before + 2, got.size)
        assertEquals("nothing is asked", 1, reads)
    }

    @Test fun settingsReadBeforeDecemberIsKnownAreNotReadTwice() {
        val got = ArrayList<EnergyData>()
        session.energyCollection("energy_one").read(got)
        says("2026.12.4")
        assertEquals(1, reads)
        assertEquals(listOf("grid"), got.last().prefs.sources.map { it.type })
    }

    @Test fun settingsKeptFromAnotherReleaseDecideNothing() {
        says("2026.12.4")
        val off = session.energyCollection("energy_one").read(ArrayList())
        off()
        main.idleFor(Duration.ofMillis(EnergyCollection.UNSUB_GRACE_MS + 1_000))
        says("2027.1.0")
        assertNull("no view goes to Home Assistant for December's settings", session.energyResources)
        // What January answers does decide, also when it can't be read.
        settings = JSONObject()
        session.energyCollection("energy_two").read(ArrayList())
        assertNotNull(session.energyResources)
        says("2026.12.4")
        assertNull("back to an older release", session.energyResources)
    }

    private val EnergyData.total get() = stats["sensor.grid"]!!.sumOf { it.change!! }

    /** A card of the energy itself, as the view builds it again after the update. */
    private fun EnergyCollection.card() = ArrayList<EnergyData>().also { got -> subscribe { got += it } }

    /** Home Assistant is back as 2027.1. Its config is in, and the cards haven't been told yet. */
    private fun updated() {
        settings = january()
        used = 5.0
        config = JSONObject().put("version", "2027.1.0")
    }

    @Test fun cardsBuiltWhileTheSettingsAreReadAgainShareThatRead() {
        says("2026.12.4")
        val collection = session.energyCollection("energy_one")
        val first = collection.card()
        main.idle()
        updated()
        hold = true
        says("2027.1.0")
        assertEquals(1, held.size)
        val cards = List(5) { collection.card() }
        main.idle()
        assertEquals("December's, and one for January", 2, reads)
        assertEquals("the old numbers meanwhile", List(5) { listOf(2.0) }, cards.map { got -> got.map { it.total } })
        hold = false
        held.forEach { it() }
        main.idle()
        for (got in cards + listOf(first)) {
            assertEquals(5.0, got.last().total, 0.0)
            assertNotNull(got.last().prefs.resourceDevices)
        }
        assertEquals(2, reads)
    }

    @Test fun cardsKeepTheirNumbersWhileHomeAssistantStillStarts() {
        says("2026.12.4")
        val collection = session.energyCollection("energy_one")
        val old = collection.subscribe {}
        main.idle()
        updated()
        refuses = true
        says("2027.1.0")
        // The view is built again: its cards come one after the other, and the last ones' leave.
        val cards = List(5) { collection.card().also { main.idle() } }
        old()
        assertEquals("the old numbers", List(5) { 2.0 }, cards.map { it.last().total })
        assertEquals("one refused, the rest wait with it", 2, reads)
        assertNull(session.energyResources)
        refuses = false
        main.idleFor(Duration.ofSeconds(31))
        assertEquals("without another config", List(5) { 5.0 }, cards.map { it.last().total })
        assertEquals(3, reads)
    }

    @Test fun refusedSettingsAreReadAsSoonAsHomeAssistantHasStarted() {
        says("2026.12.4")
        val card = session.energyCollection("energy_one").card()
        main.idle()
        updated()
        refuses = true
        says("2027.1.0")
        refuses = false
        says("2027.1.0")
        assertEquals(5.0, card.last().total, 0.0)
        main.idleFor(Duration.ofSeconds(31))
        assertEquals("no retry is left", 3, reads)
    }

    @Test fun aCardBackWithinTheGraceHasItsNumbersAndThenJanuarys() {
        says("2026.12.4")
        val collection = session.energyCollection("energy_one")
        val off = collection.subscribe {}
        main.idle()
        off()
        updated()
        val got = collection.card()
        main.idle()
        assertEquals(listOf(2.0, 5.0), got.map { it.total }.distinct())
        assertNotNull(got.last().prefs.resourceDevices)
        assertEquals(2, reads)
    }

    @Test fun nothingIsWatchedOnceNoCardReadsTheEnergy() {
        val off = session.energyCollection("energy_one").read(ArrayList())
        off()
        main.idleFor(Duration.ofMillis(EnergyCollection.UNSUB_GRACE_MS + 1_000))
        assertTrue(watchers.isEmpty())
        says("2027.1.0")
        assertEquals(1, reads)
        assertFalse(session.energyCollection("energy_one").isActive)
    }
}
