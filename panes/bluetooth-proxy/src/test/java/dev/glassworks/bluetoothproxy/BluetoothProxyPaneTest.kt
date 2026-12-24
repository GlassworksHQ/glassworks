/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.bluetoothproxy

import android.app.Application
import dev.glassworks.pane.PaneContext
import dev.glassworks.platform.AppBuild
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import dev.glassworks.esphome.bluetoothproxy.BleScanner
import dev.glassworks.esphome.bluetoothproxy.BluetoothConnectionEngine
import dev.glassworks.esphome.bluetoothproxy.BluetoothProxyEngine
import dev.glassworks.esphome.bluetoothproxy.GattLink
import dev.glassworks.esphome.bluetoothproxy.GattRadio
import dev.glassworks.esphome.bluetoothproxy.ScanFailure
import dev.glassworks.esphome.bluetoothproxy.ScanPower
import dev.glassworks.esphome.ApiServer
import dev.glassworks.esphome.DeviceIdentity
import java.util.concurrent.Executors

/** The pane around the engine: it offers the proxy to Home Assistant only while it is on, on the server it was given. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BluetoothProxyPaneTest {
    private val identity = DeviceIdentity(
        name = "test-panel", friendlyName = "Test Panel", macAddress = "02:00:00:00:00:01",
        esphomeVersion = "2026.10.2", compilationTime = "test", manufacturer = "Test", model = "JVM", voiceFeatures = 0,
    )
    private val device = Executors.newSingleThreadScheduledExecutor()
    private var rebuilds = 0
    private val ctx = PaneContext(
        RuntimeEnvironment.getApplication(), prefs = { throw IllegalArgumentException(it) }, identity,
        publishStates = {}, emit = {}, entitiesChanged = { rebuilds++ }, sendEvent = { _, _ -> },
        build = AppBuild("1.0.0", 10000, debug = false),
    )

    /** Records what each scanner it hands out is asked, in order. */
    private class Radio(var why: ScanFailure? = null) : ProxyRadio {
        val scanners = java.util.concurrent.CopyOnWriteArrayList<MutableList<String>>()
        override fun newScanner(): BleScanner {
            val calls = java.util.Collections.synchronizedList(ArrayList<String>())
            scanners += calls
            return object : BleScanner {
                override fun start(power: ScanPower, listener: BleScanner.Listener) { calls += "start" }
                override fun stop() { calls += "stop" }
                override fun release() { calls += "release" }
            }
        }
        var gattRadios = 0
        override fun newGattRadio(): GattRadio { gattRadios++; return GattRadio { _: Long, _: GattLink.Listener -> null } }
        override fun unavailable() = why
        override fun turnBluetoothOn() = false
        override fun turnLocationOn() = false
    }

    private fun server() = ApiServer(0, { identity }, emptyList(), keys = null)

    @After fun tearDown() { device.shutdownNow() }

    @Test fun onOffersTheProxyAndOffTakesItBack() {
        val pane = BluetoothProxyPane(ctx, Radio(), device)
        val s = server()
        pane.bind(s)
        assertNull("off: no proxy flags", s.bluetooth)
        assertNull("and its status entity is unavailable", pane.phase().entityText)

        pane.start()
        assertTrue(s.bluetooth is BluetoothProxyEngine)
        assertEquals("HA reconnects to read DeviceInfo", 1, rebuilds)
        assertEquals(ProxyPhase.WAITING, pane.phase())

        pane.stop()
        assertNull(s.bluetooth)
        assertEquals(2, rebuilds)
        assertEquals(ProxyPhase.OFF, pane.phase())
    }

    @Test fun aNewServerGetsTheProxyAndTheOldOneLosesIt() {
        val pane = BluetoothProxyPane(ctx, Radio(), device)
        val first = server()
        pane.bind(first)
        pane.start()
        val engine = first.bluetooth
        val second = server()
        pane.bind(second)
        assertNull(first.bluetooth)
        assertTrue(second.bluetooth is BluetoothProxyEngine)
        assertTrue("a new engine for the new server", second.bluetooth !== engine)
        pane.stop()
    }

    /** The old engine closes on its own thread, after the new one started: it must not touch the new one's scanner. */
    @Test fun aNewServersEngineHasAScannerTheOldOneCantStop() {
        val radio = Radio()
        val pane = BluetoothProxyPane(ctx, radio, device)
        pane.bind(server())
        pane.start()
        pane.bind(server())
        val until = System.nanoTime() + 5_000_000_000L
        while (radio.scanners[0].lastOrNull() != "release" && System.nanoTime() < until) Thread.sleep(10)
        assertEquals("one scanner per engine", 2, radio.scanners.size)
        assertEquals("the old engine released its own", "release", radio.scanners[0].last())
        assertTrue("and never the new one's: ${radio.scanners[1]}", "release" !in radio.scanners[1] && "stop" !in radio.scanners[1])
        pane.stop()
    }

    @Test fun withoutBluetoothLeHomeAssistantIsNeverOfferedAProxy() {
        val pane = BluetoothProxyPane(ctx, Radio(ScanFailure.NO_BLE), device)
        val s = server()
        pane.bind(s)
        pane.start()
        assertNull(s.bluetooth)
        assertEquals(ProxyPhase.NO_BLE, pane.phase())
        pane.stop()
    }

    @Test fun startedBeforeTheServerExistsItAttachesOnBind() {
        val pane = BluetoothProxyPane(ctx, Radio(), device)
        pane.start()
        val s = server()
        pane.bind(s)
        val engine = s.bluetooth
        assertTrue(engine is BluetoothProxyEngine)
        pane.bind(s)
        assertSame("binding the same server again keeps the engine", engine, s.bluetooth)
        pane.stop()
    }

    @Test fun listenOnlyOffersNoConnections() {
        val pane = BluetoothProxyPane(ctx, Radio(), device)
        val s = server()
        pane.bind(s)
        pane.start()
        assertNull(s.bluetoothConnections)
        assertNull(pane.connections())
        pane.stop()
    }

    @Test fun listenAndConnectRunsTheConnectionsNextToTheScan() {
        val pane = BluetoothProxyPane(ctx, Radio(), device, connect = true)
        val s = server()
        pane.bind(s)
        assertNull("off: no connections either", s.bluetoothConnections)
        pane.start()
        assertTrue(s.bluetoothConnections is BluetoothConnectionEngine)
        assertEquals(ProxyConnections(0, 3), pane.connections())
        pane.stop()
        assertNull(s.bluetoothConnections)
        assertNull(pane.connections())
    }

    @Test fun switchingTheModeWhileOnMakesHomeAssistantRereadTheFlags() {
        val pane = BluetoothProxyPane(ctx, Radio(), device)
        val s = server()
        pane.bind(s)
        pane.start()
        val before = rebuilds
        pane.setConnect(true)
        assertTrue(s.bluetoothConnections is BluetoothConnectionEngine)
        assertEquals(before + 1, rebuilds)
        pane.setConnect(true)
        assertEquals("the same mode again changes nothing", before + 1, rebuilds)
        pane.setConnect(false)
        assertNull(s.bluetoothConnections)
        assertEquals(before + 2, rebuilds)
        pane.stop()
    }

    @Test fun theModeChosenWhileOffAppliesWhenItStarts() {
        val radio = Radio()
        val pane = BluetoothProxyPane(ctx, radio, device)
        val s = server()
        pane.bind(s)
        pane.setConnect(true)
        assertEquals("nothing to reread while off", 0, rebuilds)
        assertNull(s.bluetoothConnections)
        pane.start()
        assertTrue(s.bluetoothConnections is BluetoothConnectionEngine)
        assertEquals(1, radio.gattRadios)
        pane.stop()
    }

    @Test fun aNewServerGetsTheConnectionsAndTheOldOneLosesThem() {
        val pane = BluetoothProxyPane(ctx, Radio(), device, connect = true)
        val first = server()
        pane.bind(first)
        pane.start()
        val second = server()
        pane.bind(second)
        assertNull(first.bluetoothConnections)
        assertTrue(second.bluetoothConnections is BluetoothConnectionEngine)
        pane.stop()
    }
}
