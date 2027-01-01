/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.provisioning

import android.bluetooth.BluetoothManager
import dev.glassworks.glassworks
import dev.glassworks.i18n.Language
import dev.glassworks.s1.KioskApp
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Wi-Fi setup over Bluetooth where Bluetooth is off and Android doesn't let an app turn it on (13 and newer): the screen says so, in its language (#4470). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = KioskApp::class)
class BluetoothOffTest {
    private val app = RuntimeEnvironment.getApplication()

    @Before fun setUp() {
        shadowOf(app.getSystemService(BluetoothManager::class.java).adapter).setEnabled(false)
        app.glassworks.screen.start(app)
        ImprovController.init(app)
    }

    @After fun tearDown() {
        ImprovController.shutdown()
        app.glassworks.screen.stop()
        Language.reset()
    }

    @Test fun itSaysThatBluetoothIsOff() {
        Language.setProfile("en")
        ImprovController.startFromSetup()
        assertFalse(ImprovController.active)
        assertTrue(ImprovController.setupFacts.bluetoothOff)
        assertEquals("Bluetooth is off and could not be turned on", ImprovController.setupFacts.startError)
        Language.setProfile("de")
        assertEquals("Bluetooth ist aus und ließ sich nicht einschalten", ImprovController.setupFacts.startError)
    }
}
