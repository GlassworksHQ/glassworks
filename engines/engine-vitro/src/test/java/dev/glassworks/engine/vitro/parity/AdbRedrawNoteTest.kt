/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * What the device report says of a screen drawn again because the emulator's adb connection dropped while it drew
 * (device.mjs, lib/adbdrop.mjs, #1691): each of its cards notes it, and a screen it dropped on every draw is not compared.
 */
class AdbRedrawNoteTest {
    private fun record(redraws: Int, vararg drops: String, gaveUp: Boolean = false) =
        JSONObject().put("redraws", redraws).put("drops", JSONArray(drops.toList())).apply { if (gaveUp) put("gaveUp", true) }

    @Test
    fun aScreenWithoutADropHasNoNote() {
        assertNull(DeviceParityReportTest.adbRedrawNote(JSONObject().put("id", "b001")))
        assertNull(DeviceParityReportTest.adbRedrawNote(JSONObject().put("adb", record(0))))
    }

    @Test
    fun aRedrawnScreenSaysSoOnItsBatchAndInTheManifest() {
        val batch = JSONObject().put("id", "b007").put("adb", record(1, "error: device offline"))
        assertEquals("drawn again 1 time after the emulator's adb connection dropped while it drew (error: device offline)",
            DeviceParityReportTest.adbRedrawNote(batch))
        assertEquals("drawn again 2 times after the emulator's adb connection dropped while it drew (error: device offline; adb get-state: offline)",
            DeviceParityReportTest.adbRedrawNote(record(2, "error: device offline", "adb get-state: offline")))
    }

    @Test
    fun aScreenItDroppedOnEveryDrawIsNotCompared() {
        assertEquals("the emulator's adb connection dropped during each of its 3 draws (error: closed): not compared",
            DeviceParityReportTest.adbRedrawNote(record(2, "error: closed", gaveUp = true)))
    }
}
