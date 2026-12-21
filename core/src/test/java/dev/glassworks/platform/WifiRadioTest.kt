/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.platform

import android.app.Application
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** Whether the app may switch Wi-Fi on, on Robolectric: any app up to Android 9, the device owner after. */
@RunWith(RobolectricTestRunner::class)
class WifiRadioTest {
    private val app: Application = RuntimeEnvironment.getApplication()

    private fun owner() = shadowOf(app.getSystemService(DevicePolicyManager::class.java))
        .setDeviceOwner(ComponentName(app.packageName, "Admin"))

    @Test
    fun `any app may switch it on up to Android 9`() {
        assertTrue(WifiRadio.mayEnable(app, PlatformApi(28)))
    }

    @Test
    fun `an ordinary app may not from Android 10`() {
        assertFalse(WifiRadio.mayEnable(app, PlatformApi(29)))
    }

    @Test
    fun `the device owner may from Android 10 too`() {
        owner()
        assertTrue(WifiRadio.mayEnable(app, PlatformApi(29)))
    }
}