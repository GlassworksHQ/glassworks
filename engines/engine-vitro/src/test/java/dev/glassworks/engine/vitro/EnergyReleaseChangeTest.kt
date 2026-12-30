/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.os.Looper
import dev.glassworks.engine.vitro.energy.EnergyCollection
import dev.glassworks.engine.vitro.energy.EnergyData
import dev.glassworks.engine.vitro.energy.EnergyPrefs
import dev.glassworks.engine.vitro.energy.EnergyRequests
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
    private val watchers = ArrayList<(JSONObject) -> Unit>()
    private val session = testSession(
        haConfig = { config },
        watchConfig = { onChange -> watchers += onChange; { watchers -= onChange } },
        callWs = { msg, done ->
            if (msg.optString("type") == "energy/get_prefs") {
                reads++
                done(true, settings, null)
            } else done(false, null, JSONObject().put("code", "unknown_command"))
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

    @Test fun aCardBackWithinTheGraceNeverGetsAnotherReleasesSettings() {
        says("2026.12.4")
        val collection = session.energyCollection("energy_one")
        collection.read(ArrayList())()
        settings = january()
        config = JSONObject().put("version", "2027.1.0")
        val got = ArrayList<EnergyData>()
        collection.read(got)
        assertTrue(got.isNotEmpty())
        assertTrue(got.all { it.prefs.resourceDevices != null })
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

    @Test fun gasInThermsStaysInTherms() {
        val old = JSONObject("""{"energy_sources":[{"type":"gas","stat_energy_from":"sensor.gas"}],"device_consumption":[]}""")
        val new = JSONObject("""{"sources":[{"resource":"gas","type":"meter","stat_energy_from":"sensor.gas"}],"devices":[],"fixed_costs":[]}""")
        val meta = mapOf("sensor.gas" to JSONObject().put("unit_class", "energy").put("statistics_unit_of_measurement", "thm"))
        for (prefs in listOf(EnergyPrefs.parse(old), januaryPrefs(new))) assertEquals("thm", EnergyRequests.gasUnit(prefs, meta, { null }, true))
    }
}
