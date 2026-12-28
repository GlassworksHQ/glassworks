/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.generic

import android.hardware.input.InputManager
import android.view.InputDevice
import dev.glassworks.engine.gecko.GeckoPinHarness
import dev.glassworks.engine.gecko.GeckoShadows
import dev.glassworks.engine.gecko.SetupBuiltLatePins
import dev.glassworks.frame.Input
import dev.glassworks.glassworks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.InputDeviceBuilder
import org.robolectric.shadows.ShadowInputDevice

/** The setup screen, built when it's first needed, on a square 4-inch panel and on a tablet that stands and turns. */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34],
    application = GenericApp::class,
    instrumentedPackages = ["org.mozilla.geckoview"],
    shadows = [
        GeckoShadows.ShadowRuntime::class, GeckoShadows.ShadowExtensionController::class,
        GeckoShadows.ShadowSessionController::class, GeckoShadows.ShadowSession::class, GeckoShadows.ShadowView::class,
    ],
)
class SetupBuiltLateTest : SetupBuiltLatePins("w480dp-h480dp-mdpi", "w800dp-h1280dp-port-hdpi", turns = true) {
    /** A panel with buttons only stays one until its activity is made anew, whatever is plugged in before setup is first built. */
    @Test fun whatThePanelTakesIsTheSameForAnActivitysWholeLife() {
        val devices = shadowOf(RuntimeEnvironment.getApplication().getSystemService(InputManager::class.java))
        devices.addInputDevice(ShadowInputDevice.makeInputDeviceNamed("gpio-keys"))
        settledPanel()()
        network(true)
        GeckoPinHarness().use { h ->
            h.dashboard()
            devices.addInputDevice(InputDeviceBuilder.newBuilder().setId(703).setName("USB touchscreen").setSources(InputDevice.SOURCE_TOUCHSCREEN).build())
            assertEquals("the frame says so at once", Input.TOUCH, h.app.glassworks.frame.input)
            h.signedIn(false)
            h.advance(3_000)
            assertTrue(h.setupOrNull()!!.isShowing)
            assertEquals("built for the panel it started on", Input.NONE, h.setupOrNull()!!.input)
            assertTrue("and kept on, as nothing on it can wake it", "stay on (setup without touch)" in h.logs("Glassworks.Screen"))
            h.controller.recreate()
            h.signedIn(false)
            h.advance(3_000)
            assertEquals("a new activity looks again", Input.TOUCH, h.setupOrNull()!!.input)
        }
    }
}
