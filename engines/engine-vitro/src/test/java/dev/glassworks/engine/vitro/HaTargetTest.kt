/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaTarget
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/** [HaTarget] against Home Assistant's own resolver, on the made-up home of targets/home.json (target-oracle.mjs). */
class HaTargetTest {
    private val home = JSONObject(javaClass.getResource("/dev/glassworks/engine/vitro/targets/home.json")!!.readText())

    @Before @After fun forget() = HaDisplay.reset()

    private fun load(): HaTarget.Registries {
        HaDisplay.applyRegistry(JSONObject().put("entities", home.getJSONArray("entities")))
        HaDisplay.applyDevices(home.getJSONArray("devices"))
        HaDisplay.applyAreas(home.getJSONArray("areas"))
        return HaDisplay.targetRegistries()!!
    }

    private fun target(raw: JSONObject): HaTarget {
        val e = raw.opt("entity_id")
        return HaTarget.of(raw, if (e is JSONArray) (0 until e.length()).map(e::getString) else listOfNotNull(e as? String))
    }

    @Test fun everyTargetStandsForTheEntitiesHomeAssistantGives() {
        val r = load()
        val cases = home.getJSONArray("cases")
        assertEquals(13, cases.length())
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val want = c.getJSONArray("expected").let { a -> (0 until a.length()).map(a::getString) }
            assertEquals(c.getString("what"), want, target(c.getJSONObject("target")).resolve(r).sorted())
        }
    }

    @Test fun theRegistriesAreInOnceAllThreeAre() {
        assertNull(HaDisplay.targetRegistries())
        HaDisplay.applyRegistry(JSONObject().put("entities", home.getJSONArray("entities")))
        HaDisplay.applyDevices(home.getJSONArray("devices"))
        assertNull(HaDisplay.targetRegistries())
        // A home without areas has them all too.
        HaDisplay.applyAreas(JSONArray())
        assertNotNull(HaDisplay.targetRegistries())
        HaDisplay.reset()
        assertNull(HaDisplay.targetRegistries())
    }

    @Test fun aSplitDeviceIsTheOnesItWasSplitInto() {
        val r = load()
        val splits = JSONObject("""{"old": {"split_ids": ["lamp", "gone", "stray"]}, "lost": {"split_ids": ["gone"]}, "fan": {"split_ids": ["hub"]}}""")
        val now = HaTarget(devices = listOf("old", "lost", "fan", "lamp")).withSplits(splits, r)
        assertEquals("a device still there is itself", listOf("lamp", "stray", "lost", "fan"), now.devices)
        assertEquals(listOf("lost"), now.missingDevices(r))
        assertEquals("a device without a name is there too", emptyList<String>(), HaTarget(devices = listOf("unnamed")).missingDevices(r))
    }
}
