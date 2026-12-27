/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import android.os.Looper
import dev.glassworks.KioskPrefs
import dev.glassworks.KioskService
import dev.glassworks.glassworks
import dev.glassworks.provisioning.ImprovController
import dev.glassworks.s1.KioskApp
import dev.glassworks.s1.frame.AqaraS1Plus
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild
import org.robolectric.shadows.ShadowLog

/** A panel that starts without a network (#4426), in the app's real service: with a PIN it opens neither Bluetooth setup nor its hotspot. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = KioskApp::class)
class OfflineBootLockTest {
    private val app = RuntimeEnvironment.getApplication()
    private var service: ServiceController<KioskService>? = null

    @Before fun setUp() {
        ShadowBuild.setHardware(AqaraS1Plus.HARDWARE)
        @Suppress("DEPRECATION") app.getSystemService(WifiManager::class.java).isWifiEnabled = true
        shadowOf(app.getSystemService(ConnectivityManager::class.java)).run { clearAllNetworks(); setActiveNetworkInfo(null) }
        KioskPrefs(app).run { urlSetting = "http://homeassistant.local:8123/lovelace/0"; haSeen = true }
    }

    @After fun tearDown() { service?.destroy() }

    /** What opened by itself in the first five minutes. */
    private fun opened(pin: String?): List<String> {
        app.glassworks.pinLock(app).let { if (pin == null) it.clear() else assertEquals(null, it.set(pin)) }
        ShadowLog.clear()
        service = Robolectric.buildService(KioskService::class.java).create()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(35))
        val bluetooth = ImprovController.active
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(5))
        val hotspot = ShadowLog.getLogsForTag("Glassworks.Hotspot").any { it.msg == "setup hotspot starting" }
        return listOfNotNull("Bluetooth".takeIf { bluetooth }, "hotspot".takeIf { hotspot })
    }

    @Test fun withoutAPinBothOpen() = assertEquals(listOf("Bluetooth", "hotspot"), opened(pin = null))

    @Test fun behindThePinNeitherDoes() = assertEquals(emptyList<String>(), opened(pin = "2580"))
}
