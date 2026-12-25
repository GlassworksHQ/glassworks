/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.provisioning

import android.net.wifi.WifiManager
import android.os.Looper
import dev.glassworks.glassworks
import dev.glassworks.net.WifiChange
import dev.glassworks.s1.KioskApp
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Codacy on #778: a join from Kiln (the setup page's and Bluetooth's take the same way through [ImprovController]) tells a
 * Wi-Fi change from the settings (#660) that it is newer, and how it ended. Illustrative network names only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = KioskApp::class)
class WifiChangeOtherJoinTest {
    private val app = RuntimeEnvironment.getApplication()
    private val home = WifiChange.Network("Brightside Home", 3)
    private var backs = 0

    private val change = WifiChange(object : WifiChange.Radio {
        override fun block(): WifiChange.Block? = null
        override fun current() = home
        override fun on() = true
        override fun inRange(name: String) = true
        override fun boot(): String? = null
        override fun useSaved(to: WifiChange.Network, done: (WifiChange.Joined) -> Unit) {}
        override fun before(name: String) = WifiChange.Before()
        override fun settle(p: WifiChange.Pending, stays: Boolean) = true
        override fun join(name: String, password: String, done: (WifiChange.Joined) -> Unit) = done(WifiChange.Joined.Ok)
        override fun cancel() {}
        override fun goBack(p: WifiChange.Pending, done: (Boolean) -> Unit) { backs++; done(true) }
        override fun reaches(done: (Boolean) -> Unit) {}
        override fun armHotspot() {}
    }, object : WifiChange.Store {
        override fun load(): WifiChange.Pending? = null
        override fun choice(): WifiChange.Choice? = null
        override fun choose(c: WifiChange.Choice?) = true
        override fun save(p: WifiChange.Pending?) = true
    }, clock = { 0L }, schedule = { _, _ -> {} }) // its own timers never fire here

    @Before fun setUp() {
        @Suppress("DEPRECATION") app.getSystemService(WifiManager::class.java).isWifiEnabled = true
        app.glassworks.screen.start(app)
        ImprovController.init(app)
        app.glassworks.wifiChange = change
        assertEquals(null, change.start("Garden Shed", "correct horse"))
    }

    @After fun tearDown() {
        app.glassworks.wifiChange = null
        ImprovController.shutdown()
        app.glassworks.screen.stop()
    }

    @Test fun kilnsJoinTakesOverAndItsFailureStillGoesBack() {
        val ended = ArrayList<String>()
        assertTrue(ImprovController.connectFromInstaller("Studio", "battery staple", ImprovDone.Via.COMPUTER) { ended += it.javaClass.simpleName })
        assertEquals("told before the join starts", WifiChange.State.Waiting("Garden Shed", home), change.state)
        assertEquals(0, backs)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(3))
        assertEquals("nothing joins here, so it failed", listOf("Failed"), ended)
        assertEquals("then the panel is back on its network", 1, backs)
        assertTrue(change.state is WifiChange.State.Idle)
    }
}
