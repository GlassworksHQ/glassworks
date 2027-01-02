/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.bluetoothproxy

import dev.glassworks.bluetoothproxy.ProxyPhase.BLUETOOTH_OFF
import dev.glassworks.bluetoothproxy.ProxyPhase.LISTENING
import dev.glassworks.bluetoothproxy.ProxyPhase.LOCATION_OFF
import dev.glassworks.bluetoothproxy.ProxyPhase.NEEDS_KEY
import dev.glassworks.bluetoothproxy.ProxyPhase.NO_BLE
import dev.glassworks.bluetoothproxy.ProxyPhase.NO_PERMISSION
import dev.glassworks.bluetoothproxy.ProxyPhase.OFF
import dev.glassworks.bluetoothproxy.ProxyPhase.RETRYING
import dev.glassworks.bluetoothproxy.ProxyPhase.WAITING
import dev.glassworks.esphome.bluetoothproxy.ProxyStatus
import dev.glassworks.pane.IN_HOME_ASSISTANT
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.keyed

/**
 * The Bluetooth proxy page's words (#121's approved page), once, for the frame's own view and for its
 * typed twin on the Manage page (#269): the status line, the card when something stops it, the three
 * tiles, the mode (#246), the note while it's off, and its entities as Home Assistant shows them. Pure.
 */
object ProxyPage {

    /** The line under the heading, or "" when the page shows none (off, no Bluetooth LE). */
    fun line(phase: ProxyPhase, s: ProxyStatus?): String = when (phase) {
        LISTENING -> proxyText("bluetooth-proxy.listeningFor") + (s?.devicesPerMinute?.takeIf { it > 0 }?.let { proxyText("bluetooth-proxy.nearby", "count" to it) } ?: "")
        WAITING -> proxyText("bluetooth-proxy.waitingDetail")
        NEEDS_KEY -> NEEDS_KEY_LINE
        BLUETOOTH_OFF -> proxyText("bluetooth-proxy.btOff")
        LOCATION_OFF -> proxyText("bluetooth-proxy.locOff")
        NO_PERMISSION -> proxyText("bluetooth-proxy.permission")
        RETRYING -> proxyText("bluetooth-proxy.stopped", "retry" to retry(s))
        OFF, NO_BLE -> ""
    }

    fun retry(s: ProxyStatus?) = s?.retryInMs?.let { proxyText("bluetooth-proxy.retry", "seconds" to (it + 999) / 1000) } ?: proxyText("bluetooth-proxy.soon")

    /** The card when something stops the proxy: its title, its words, and its button's, or null for none. */
    class Card(val title: String, val text: String, val action: String?)

    fun card(phase: ProxyPhase): Card? = when (phase) {
        BLUETOOTH_OFF -> Card(proxyText("bluetooth-proxy.enable"), proxyText("bluetooth-proxy.enableDetail"), proxyText("bluetooth-proxy.turnOn"))
        LOCATION_OFF -> Card(
            proxyText("bluetooth-proxy.location"),
            proxyText("bluetooth-proxy.locationDetail"),
            proxyText("bluetooth-proxy.turnOnLocation"),
        )
        NO_PERMISSION -> Card(proxyText("bluetooth-proxy.cantScan"), proxyText("bluetooth-proxy.cantScanDetail"), proxyText("bluetooth-proxy.openSettings"))
        else -> null
    }

    /** Whether the page shows its tiles. */
    fun tiles(phase: ProxyPhase) = phase in TILES

    val ADS: String get() = proxyText("bluetooth-proxy.ads")
    val ADS_UNIT: String get() = proxyText("bluetooth-proxy.perMinute")
    val SCANNER: String get() = proxyText("bluetooth-proxy.scanner")

    /** The advertisements tile: the count a minute, and the line under it. */
    fun ads(s: ProxyStatus?): Pair<String, String> =
        (s?.advertisementsPerMinute ?: 0).toString() to if (s != null && s.devicesPerMinute > 0) proxyText("bluetooth-proxy.fromDevices", "count" to s.devicesPerMinute) else proxyText("bluetooth-proxy.noDevices")

    /** The scanner tile: On or Off, and the line under it. */
    fun scanner(phase: ProxyPhase, s: ProxyStatus?): Pair<String, String> = (if (s?.scanning == true) proxyText("bluetooth-proxy.on") else proxyText("bluetooth-proxy.off")) to when (phase) {
        LISTENING -> proxyText("bluetooth-proxy.always")
        WAITING, NEEDS_KEY -> proxyText("bluetooth-proxy.notNeeded")
        RETRYING -> retry(s)
        else -> proxyText("bluetooth-proxy.off")
    }

    val CONNECTIONS: String get() = proxyText("bluetooth-proxy.connections")

    /** The connections tile: the count, its unit, the line under it, and how full the slots are (null: no meter). */
    class Connections(val value: String, val unit: String, val line: String, val meter: Float?)

    fun connections(connect: Boolean, c: ProxyConnections?): Connections = when {
        !connect -> Connections("—", "", proxyText("bluetooth-proxy.listenOnly"), null)
        c == null -> Connections("0", proxyText("bluetooth-proxy.limit", "limit" to SLOTS), proxyText("bluetooth-proxy.unused"), 0f)
        else -> Connections(c.inUse.toString(), proxyText("bluetooth-proxy.limit", "limit" to c.limit), if (c.inUse > 0) proxyText("bluetooth-proxy.inUse") else proxyText("bluetooth-proxy.unused"), c.inUse.toFloat() / c.limit)
    }

    /** Whether the page offers the mode: while the proxy is on and can run. */
    fun mode(phase: ProxyPhase) = phase != OFF && phase != NO_BLE

    val MODE: String get() = proxyText("bluetooth-proxy.mode")
    const val LISTEN = "listen"
    const val CONNECT = "connect"
    /** The two modes: id, name, and the line under it. */
    val MODES get() = listOf(
        Triple(LISTEN, proxyText("bluetooth-proxy.listen"), proxyText("bluetooth-proxy.listenDetail")),
        Triple(CONNECT, proxyText("bluetooth-proxy.connect"), proxyText("bluetooth-proxy.connectDetail", "slots" to SLOTS)),
    )

    /** The note while it's off or can't run, or null. */
    fun note(phase: ProxyPhase): String? = when (phase) {
        NO_BLE -> NO_BLE_NOTE
        OFF -> OFF_NOTE
        else -> null
    }

    /** Whether the page lists its entities (not without Bluetooth LE). */
    fun inHomeAssistant(phase: ProxyPhase) = phase != NO_BLE

    val ADS_ENTITY: String get() = proxyText("bluetooth-proxy.adsEntity")
    val STATUS_ENTITY: String get() = proxyText("bluetooth-proxy.statusEntity")

    /** Its two entities' states as Home Assistant shows them; [UNAVAILABLE] while it's off. */
    fun entities(phase: ProxyPhase, s: ProxyStatus?): List<Pair<String, String>> = listOf(
        ADS_ENTITY to if (phase == OFF) UNAVAILABLE else proxyText("bluetooth-proxy.rate", "count" to (s?.advertisementsPerMinute ?: 0)),
        STATUS_ENTITY to (phase.displayText ?: UNAVAILABLE),
    )

    /** The three tiles, as the panel's page and Manage both show them: advertisements, scanner, connections. */
    fun readings(model: BluetoothProxyModel): List<SettingsItem.Tile> {
        val st = model.status()
        val (n, adsLine) = ads(st)
        val (on, scanLine) = scanner(model.phase(), st)
        val c = connections(model.connect, model.connections())
        return listOf(
            SettingsItem.Tile(ADS, n, ADS_UNIT, adsLine, history = st?.lastHour?.map { it.toFloat() }),
            SettingsItem.Tile(SCANNER, on, detail = scanLine),
            SettingsItem.Tile(CONNECTIONS, c.value, c.unit, c.line, meter = c.meter),
        )
    }

    /**
     * The page as typed items, read again with the page, for every surface but the panel's own view. The
     * card's button turns Bluetooth or location on, as the panel's does, or says why it couldn't. No device
     * address is ever on the page.
     */
    fun twin(model: BluetoothProxyModel): List<SettingsItem> {
        val phase = model.phase()
        val s = model.status()
        val items = ArrayList<SettingsItem>()
        line(phase, s).takeIf { it.isNotEmpty() }?.let { items += SettingsItem.Status({ line(model.phase(), model.status()) }, { false }, { model.phase() == RETRYING }) }
        card(phase)?.let { c ->
            // A permission is the person's to give, at the panel.
            items += if (c.action == null || phase == NO_PERMISSION) SettingsItem.Info({ c.title }, { c.text })
            else SettingsItem.Action(c.title, { c.text }, c.action) { done ->
                val ok = if (phase == BLUETOOTH_OFF) model.turnBluetoothOn() else model.turnLocationOn()
                done(if (ok) null else REFUSED)
            }.keyed(if (phase == BLUETOOTH_OFF) "Turn Bluetooth on to listen" else "Turn location on to listen")
        }
        if (tiles(phase)) items += SettingsItem.Tiles(3) { readings(model) }
        if (mode(phase)) items += SettingsItem.Choice(
            MODE,
            value = { if (model.connect) CONNECT else LISTEN },
            options = { MODES.map { (id, name, _) -> id to name } },
        ) { id, done ->
            model.connect = id == CONNECT
            done(null)
        }.keyed("Mode")
        // The panel draws both modes with their lines; the Choice's row names the picked one. These rows say
        // what each does, so a browser explains both too.
        if (mode(phase)) for ((_, name, line) in MODES) items += SettingsItem.Info({ name }, { line })
        note(phase)?.let { n -> items += SettingsItem.Note { n } }
        if (inHomeAssistant(phase)) {
            items += SettingsItem.States(IN_HOME_ASSISTANT) { entities(model.phase(), model.status()).map { (k, v) -> SettingsItem.StateRow(k, v) } }
            items += SettingsItem.Note { FOOTNOTE }
        }
        return items
    }

    private val TILES = setOf(LISTENING, WAITING, NEEDS_KEY, RETRYING)
    /** Connection slots, as the engine's `BluetoothConnectionEngine.DEFAULT_LIMIT`. */
    private const val SLOTS = dev.glassworks.esphome.bluetoothproxy.BluetoothConnectionEngine.DEFAULT_LIMIT
    val UNAVAILABLE: String get() = proxyText("bluetooth-proxy.unavailable")
    val NEEDS_KEY_LINE: String get() = proxyText("bluetooth-proxy.keyDetail")
    val OFF_NOTE: String get() = proxyText("bluetooth-proxy.offNote")
    val NO_BLE_NOTE: String get() = proxyText("bluetooth-proxy.noBleNote")
    /** What to do where the button did nothing. */
    fun refused(phase: ProxyPhase): String = if (phase == NO_PERMISSION) proxyText("bluetooth-proxy.cantScanKiln") else REFUSED

    val REFUSED: String get() = proxyText("bluetooth-proxy.refused")
    val FOOTNOTE: String get() = proxyText("bluetooth-proxy.footnote")
}
