/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import dev.glassworks.engine.vitro.camera.CameraStreamFactories
import dev.glassworks.engine.vitro.camera.CameraStreamKind
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** A two-way camera's screen registers the Talk player only for itself (#2880, DeviceParityRun). */
class TalkPlayerTest {
    @After fun clean() = CameraStreamFactories.unregister(CameraStreamKind.WEB_RTC)

    @Test fun aScreenThatFailsHalfwayLeavesNoTalkPlayerForTheNext() {
        // Only the screen's own failure is caught: an assertion inside fails the test.
        val halfway = IllegalStateException("the screen failed halfway")
        val thrown = runCatching {
            TalkPlayer.open(canTalk = true).use {
                assertNotNull(CameraStreamFactories.provider(CameraStreamKind.WEB_RTC))
                throw halfway
            }
        }.exceptionOrNull()
        assertSame(halfway, thrown)
        TalkPlayer.open(canTalk = false).use {
            assertNull("the next screen has no Talk player", CameraStreamFactories.provider(CameraStreamKind.WEB_RTC))
        }
    }
}
