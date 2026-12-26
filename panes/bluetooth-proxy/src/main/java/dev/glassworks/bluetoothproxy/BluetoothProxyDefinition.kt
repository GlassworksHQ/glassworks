/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.bluetoothproxy

import dev.glassworks.frame.Capability
import android.content.SharedPreferences
import dev.glassworks.pane.PaneChoice
import dev.glassworks.pane.PaneContext
import dev.glassworks.pane.PaneDefinition
import dev.glassworks.pane.PaneState
import dev.glassworks.pane.PaneSwitch
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import dev.glassworks.esphome.bluetoothproxy.ProxyStatus
import dev.glassworks.esphome.bluetoothproxy.ScanFailure
import dev.glassworks.esphome.bluetoothproxy.bluetoothProxyPermissions
import java.util.concurrent.ScheduledExecutorService

/**
 * The Bluetooth proxy pane's definition, for the whole process: its on/off (off by default, #67),
 * its setup card (none without Bluetooth LE) and its settings page. [page] builds the page from this
 * definition: both apps give it [BluetoothProxyPage]. Without one, the page is a line of text.
 */
class BluetoothProxyDefinition(
    private val file: SharedPreferences,
    private val radio: ProxyRadio,
    /**
     * Reads the Bluetooth adapter's MAC where the frame can (the S1: its root helper's file), for
     * Home Assistant's `bluetooth_mac_address`. The default has none: HA keys the scanner on the device's
     * ESPHome MAC, as before (#246).
     */
    readAdapterMac: () -> String? = { null },
    private val page: ((SettingsItem.NativeHost, BluetoothProxyModel) -> SettingsItem.NativeView)? = null,
) : PaneDefinition, BluetoothProxyModel {
    override val id = "bluetooth-proxy"
    override val requires = setOf(Capability.BLUETOOTH_LE)

    /**
     * Scanning needs location (FINE from Android 10) and, from Android 12, `BLUETOOTH_SCAN`; connecting
     * needs `BLUETOOTH_CONNECT` from Android 12. Asked for while the pane is on, never on a screen without
     * touch (the installer grants them there).
     */
    override val permissions get() = bluetoothProxyPermissions

    override val switch = PaneSwitch(
        file, BluetoothProxyPrefs.KEY_ENABLED, default = BluetoothProxyPrefs.DEFAULT_ENABLED,
        title = { TITLE }, detail = { proxyText("bluetooth-proxy.detail") },
        objectId = "bluetooth_proxy", entityName = "Bluetooth proxy", icon = "mdi:bluetooth", inSetup = true,
    )

    override val setupChoice get() = if (radio.unavailable() == ScanFailure.NO_BLE) null else switch.choice().run {
        PaneChoice({ title }, detail, on, apply, icon, setupTitleProvider = { proxyText("bluetooth-proxy.setup.title") })
    }

    /** The running pane, for the page. Set by [pane]; the device builds one per run. */
    @Volatile private var live: BluetoothProxyPane? = null

    /**
     * Holds the saved mode and [live] together: a pane built while the mode changes gets the new value,
     * or is told it. The pane's own change runs on the device thread, so nothing waits under it.
     */
    private val modeLock = Any()

    /** For the whole process: settled once, so every pane this run builds sends the same MAC. */
    private val adapterMac = AdapterMac(readAdapterMac, BluetoothProxyPrefs(file))

    /** The pane for the device's run. [device] is the shell's device thread. */
    fun pane(ctx: PaneContext, device: ScheduledExecutorService) = synchronized(modeLock) {
        BluetoothProxyPane(ctx, radio, device, connect = BluetoothProxyPrefs(file).connect, adapterMac = { adapterMac.value }).also { live = it }
    }

    /** "Listen and connect" (#246): kept, and handed to the running pane. */
    override var connect: Boolean
        get() = BluetoothProxyPrefs(file).connect
        set(value) {
            synchronized(modeLock) {
                BluetoothProxyPrefs(file).connect = value
                live?.setConnect(value)
            }
        }

    /** The connections in use, or null in listen only or while the proxy isn't running. */
    override fun connections(): ProxyConnections? = live?.connections()

    val on: Boolean get() = switch.on

    override fun phase(): ProxyPhase = ProxyPhase.of(switch.on, radio.unavailable(), live?.status())

    override fun status(): ProxyStatus? = live?.status()

    override fun turnBluetoothOn(): Boolean = radio.turnBluetoothOn()

    override fun turnLocationOn(): Boolean = radio.turnLocationOn()

    override fun settings() = listOf(
        SettingsSection(
            id, TITLE,
            // The frame's own view on the panel; its typed twin everywhere else (#269).
            items = listOf(page?.let { p -> SettingsItem.Native(id, proxyText("bluetooth-proxy.devices"), twin = { ProxyPage.twin(this) }) { host -> p(host, this) } }
                ?: SettingsItem.Note { phase().displayText ?: proxyText("bluetooth-proxy.off") }),
            unavailable = { if (radio.unavailable() == ScanFailure.NO_BLE) proxyText("bluetooth-proxy.noBle") else null },
            // On, but Bluetooth, location or the permission stops it: Can't run, with why, and the page keeps
            // its switch and its "Turn on" card. Otherwise the chip says On, from the switch.
            status = { phase().cantRun?.let { PaneState(PaneState.Kind.CANT_RUN, it) } },
        ),
    )

    companion object {
        val TITLE: String get() = proxyText("bluetooth-proxy.title")
    }
}
