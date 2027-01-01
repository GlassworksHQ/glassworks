/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.vitro.camera.CameraDoorbell
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What rules a doorbell out before a camera's video may be delayed. The entities are those HA's integrations make. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CameraDoorbellTest {
    private val store = EntityStore()

    @After fun forget() = HaDisplay.reset()

    private fun entity(id: String, platform: String, key: String? = null, device: String? = "cam") =
        JSONObject().put("ei", id).put("pl", platform).put("tk", key).put("di", device)

    private fun entities(vararg list: JSONObject) = HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray(list.toList())))

    private fun device(id: String = "cam", model: String? = null, parent: String? = null) =
        JSONObject().put("id", id).put("name", "Doorbell or not").put("model", model).put("parent_device_id", parent)

    private fun devices(vararg list: JSONObject) = HaDisplay.applyDevices(JSONArray(list.toList()))

    private fun ruledOut() = CameraDoorbell.ruledOut("camera.front", store)

    /** The camera of integration [platform] with one more entity on its device. */
    private fun beside(platform: String, id: String, key: String?): Boolean {
        devices(device())
        entities(entity("camera.front", platform), entity(id, platform, key))
        return ruledOut()
    }

    @Test fun nothingIsRuledOutUntilBothListsAreInAndTheCameraHasADevice() {
        assertFalse("no list", ruledOut())
        entities(entity("camera.front", "generic"))
        assertFalse("no devices", ruledOut())
        devices(device())
        assertTrue(ruledOut())
        entities(entity("camera.front", "generic", device = null))
        assertFalse("a camera without a device", ruledOut())
        entities(entity("camera.other", "generic"))
        assertFalse("a camera HA's list doesn't have", ruledOut())
    }

    @Test fun anEventEntityCountsByItsClassAndAnUnknownOneMayBeADoorbell() {
        assertFalse("no card follows it", beside("mqtt", "event.front", null))
        for ((cls, out) in listOf("doorbell" to false, "motion" to true, "button" to true, "new_in_2028" to false, null to false)) {
            store.putLocal(EntityState("event.front", "unknown", if (cls == null) emptyMap() else mapOf("device_class" to cls)))
            assertEquals("$cls", out, ruledOut())
        }
    }

    @Test fun theEntitiesHomeAssistantsIntegrationsGiveADoorbell() {
        for ((platform, id, key) in listOf(
            Triple("reolink", "binary_sensor.front_visitor", "visitor"), Triple("nest", "event.front_chime", "chime"),
            Triple("ring", "event.front_ding", "ding"), Triple("unifiprotect", "event.front", "doorbell"),
            Triple("unifiprotect", "select.front", "doorbell_text"), Triple("august", "binary_sensor.front", "ding"),
            Triple("tuya", "event.front", "doorbell_message"), Triple("doorbird", "event.front", "doorbell"),
            Triple("homekit_controller", "event.front", "doorbell"), Triple("axis", "event.front", null), Triple("matter", "event.front", null),
        )) assertFalse("$platform $key", beside(platform, id, key))
    }

    @Test fun aPlainCamerasOtherEntitiesDontStandInTheWay() {
        for ((platform, id, key) in listOf(
            Triple("nest", "event.garden_motion", "motion"), Triple("unifiprotect", "event.garden", "smart_detection"),
            Triple("hikvision", "event.garden", "line_crossing"), Triple("reolink", "binary_sensor.garden", "motion"),
            // The key alone is no sign: another integration may mean something else by it.
            Triple("frigate", "sensor.garden", "visitor"),
        )) assertTrue("$platform $key", beside(platform, id, key))
    }

    @Test fun ezvizSaysNothingEitherWay() {
        assertFalse(beside("ezviz", "sensor.front", "battery"))
        assertFalse(beside("ezviz", "event.front", "motion"))
    }

    @Test fun theMakersModelTellsWhenTheEventIsDisabledAndThePeoplesNameDoesnt() {
        entities(entity("camera.front", "nest"))
        for (model in listOf("Doorbell", "Video Doorbell WiFi", "G4 Doorbell Pro", "Door Bell 2", "Intercom")) {
            devices(device(model = model))
            assertFalse(model, ruledOut())
        }
        devices(device(model = "Camera"))
        assertTrue(ruledOut())
    }

    @Test fun aDoorbellOnAnotherPartOfTheSameThingCountsAndOneNextDoorDoesnt() {
        val bell = entity("event.bell", "matter", device = "bell")
        entities(entity("camera.front", "matter"), bell)
        devices(device(), device("bell"))
        assertTrue("another device", ruledOut())
        devices(device(), device("bell", parent = "cam"))
        assertFalse("its part", ruledOut())
        devices(device(parent = "main"), device("bell", parent = "main"), device("main"))
        assertFalse("its sibling", ruledOut())
        devices(device(parent = "bell"), device("bell"))
        assertFalse("its main device", ruledOut())
    }
}
