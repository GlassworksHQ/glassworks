/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.app.ActivityManager
import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Which of setup's moves a panel has. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SetupMoveTest {
    private val app = RuntimeEnvironment.getApplication()

    @Test fun aDeviceLowOnMemoryHasNoneOfThem() {
        shadowOf(app.getSystemService(ActivityManager::class.java)).setIsLowRamDevice(true)
        assertEquals(SetupMove.QUIET, SetupMove.of(app))
    }

    @Test fun a32BitProcessHasNoOptionalEffectsEvenWithEnoughMemory() {
        shadowOf(app.getSystemService(ActivityManager::class.java)).setIsLowRamDevice(false)
        org.robolectric.shadows.ShadowBuild.setSupportedAbis(arrayOf("armeabi-v7a"))
        org.robolectric.shadows.ShadowBuild.setSupported32BitAbis(arrayOf("armeabi-v7a"))
        org.robolectric.shadows.ShadowBuild.setSupported64BitAbis(emptyArray())
        assertEquals("armeabi-v7a", dev.glassworks.platform.Platform.processAbi)
        assertEquals(emptySet<SetupMove>(), SetupMove.of(app))
    }

    @Test fun theMeasuringNamesThem() {
        assertEquals(setOf(SetupMove.LIGHT, SetupMove.STANDS), SetupMove.named("light, stands"))
        assertTrue(SetupMove.named("").isEmpty())
        assertEquals("what the script calls them", SetupMove.entries.map { it.name.lowercase() },
            Regex("UP_TO = \\((.*)\\)").find(dev.glassworks.testing.RepoFiles.root.resolve("tools/perf/setup_moves.py").readText())!!.groupValues[1].split(", ").map { it.trim('\'') })
    }
}
