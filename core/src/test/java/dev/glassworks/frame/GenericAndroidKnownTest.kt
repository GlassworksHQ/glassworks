/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.frame

import dev.glassworks.testing.RepoFiles
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** [GenericAndroid.KNOWN] holds Kiln's models that have a frame, each standing as its frame.json's `display`, or freely, and docking as its `dock`. */
class GenericAndroidKnownTest {
    private val kilnModels: Map<String, String> = Regex("""code: /\^([^/$]+)\$/,[^\n]*\bframe: '([a-z0-9-]+)'""")
        .findAll(RepoFiles.file("frames/generic-android/installer/src/devices.ts").readText())
        .associate { it.groupValues[1] to it.groupValues[2] }

    @Test fun theSameModelsAsKilns() {
        assertTrue("devices.ts has no model with a frame: the pattern no longer reads it", "Pixel Tablet" in kilnModels)
        assertEquals(kilnModels.keys, GenericAndroid.KNOWN.keys)
    }

    /**
     * What each stood as in 1.2.0, by default. Every other model was an ordinary device there, which turns freely, and it
     * goes on doing so with a frame: an update mustn't turn a panel that hangs on a wall. Nothing is added here.
     */
    private val in120 = mapOf("Pixel Tablet" to Orientation.LANDSCAPE, "SM-T580" to Orientation.LANDSCAPE)

    @Test fun anUpdateTurnsNoPanel() {
        for ((model, known) in GenericAndroid.KNOWN) assertEquals(model, in120[model] ?: Orientation.ANY, known.orientation)
        for (frame in DeviceFrame.ALL - setOf(DeviceFrame.LULULEMON_MIRROR, DeviceFrame.LULULEMON_MIRROR_1_1)) {
            assertEquals(frame.id, null, frame.orientation)
            assertEquals(frame.id, true, frame.mayAutoRotate)
            // Meta Portal, Portal+, and Portal Go sleep via BACKLIGHT_OFF so their Smart Camera presence service stays active.
            val expectedSleep = if (frame in setOf(DeviceFrame.META_PORTAL, DeviceFrame.META_PORTAL_PLUS, DeviceFrame.META_PORTAL_GO)) {
                SleepMode.BACKLIGHT_OFF
            } else {
                SleepMode.LOCK
            }
            assertEquals(frame.id, expectedSleep, frame.sleepMode)
            assertEquals("${frame.id}: nor renames it in Home Assistant", NamedBy.MODEL, frame.namedBy)
        }
    }

    @Test fun eachThatHasAWayUpStandsAsItsFrameJsonsDisplay() {
        for ((model, frame) in kilnModels.filterKeys { GenericAndroid.KNOWN[it]?.orientation != Orientation.ANY }) {
            val d = JSONObject(RepoFiles.file("frames/$frame/design/frame.json").readText()).getJSONObject("display")
            val stands = if (d.getInt("height") > d.getInt("width")) Orientation.PORTRAIT else Orientation.LANDSCAPE
            assertEquals("$model ($frame)", stands, GenericAndroid.KNOWN[model]?.orientation)
        }
    }

    @Test fun eachDocksAsItsFrameJsonSays() {
        for ((model, frame) in kilnModels) {
            val docks = JSONObject(RepoFiles.file("frames/$frame/design/frame.json").readText()).optBoolean("dock", false)
            assertEquals("$model ($frame)", docks, GenericAndroid.KNOWN[model]?.docks)
        }
        assertTrue("the Pixel Tablet's frame says it docks", GenericAndroid.KNOWN.getValue("Pixel Tablet").docks)
    }

    /** Either the frame or Google's dock manager makes a device dock; any other may, once it has. */
    @Test fun aDeviceDocksWhenItsFrameOrItsDockManagerSaysSo() {
        assertEquals(Dock.YES, GenericAndroid.dockOf(frameDocks = true, dockManager = false))
        assertEquals(Dock.YES, GenericAndroid.dockOf(frameDocks = false, dockManager = true))
        assertEquals(Dock.YES, GenericAndroid.dockOf(frameDocks = true, dockManager = true))
        assertEquals(Dock.IF_SEEN, GenericAndroid.dockOf(frameDocks = false, dockManager = false))
    }
}
