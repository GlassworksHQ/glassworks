/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.dahuavth.frame

import android.app.Application
import dev.glassworks.dahuavth.DahuaVthApp
import dev.glassworks.frame.Capability
import dev.glassworks.frame.FrameRelease
import dev.glassworks.frame.GenericAndroid
import dev.glassworks.frame.Orientation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DahuaVthFrameTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test fun matchesByLamyHwidOrFrameId() {
        val byHwid = DahuaVthApp.frame(app) { if (it == DahuaVthFrame.HWID_PROP) DahuaVthFrame.HWID else "" }
        assertTrue(byHwid is DahuaVthFrame)
        assertEquals("dahua-vth5341g", byHwid.board)
        assertEquals(Orientation.LANDSCAPE, byHwid.orientation)
        assertFalse(byHwid.mayHaveBattery)
        assertFalse(byHwid.mayAutoRotate)
        assertNull(byHwid.presence)
        assertNull(byHwid.light)
        assertEquals(setOf(Capability.MICROPHONE, Capability.SPEAKER, Capability.RELAY), byHwid.provides)

        val byFrameId = DahuaVthApp.frame(app) { if (it == FrameRelease.ID_PROP) DahuaVthFrame.ID else "" }
        assertTrue(byFrameId is DahuaVthFrame)

        val other = DahuaVthApp.frame(app) { "" }
        assertTrue(other is GenericAndroid)
    }

    @Test fun frameReleaseSupportsOtaFrom010() {
        val frame = DahuaVthFrame(app, prop = { k ->
            when (k) {
                FrameRelease.ID_PROP -> DahuaVthFrame.ID
                FrameRelease.VERSION_PROP -> "0.1.0"
                else -> ""
            }
        })
        assertEquals("0.1.0", frame.frameRelease.stamp)
        assertNull(frame.frameRelease.install)
    }
}
