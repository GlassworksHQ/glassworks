/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.nspanelgen2.relay

import android.content.SharedPreferences
import android.util.Log
import dev.glassworks.esphome.ApiEntity
import dev.glassworks.esphome.SwitchEntity
import dev.glassworks.frame.Capability
import dev.glassworks.pane.LocalRelay
import dev.glassworks.pane.LocalRelays
import dev.glassworks.pane.Pane
import dev.glassworks.pane.PaneContext
import dev.glassworks.pane.PaneDefinition
import dev.glassworks.pane.PaneSwitch
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import java.io.File
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * One built-in mains relay on the SONOFF NSPanel Pro (Gen 2).
 *
 * Building a driver and calling [read] never write to hardware. Only [write] changes the relay state, and the pane
 * calls it only when Home Assistant asks.
 */
interface Gen2RelayDriver {
    /** Whether the relay is closed (on) now; null when unreadable or invalid. Never writes. */
    fun read(): Boolean?

    /** Closes ([on]) or opens the relay. True when the write went through. */
    fun write(on: Boolean): Boolean
}

/**
 * Active-high sysfs driver for `/sys/class/st_relay/relay1` and `/sys/class/st_relay/relay2` (`1` = on, `0` = off;
 * verified on stock 4.7.0 / `ns_relay_4.7.0`, 2026-12-21).
 */
class SysfsGen2RelayDriver(
    private val file: File,
    private val reader: (File) -> String = { it.readText() },
    private val writer: (File, String) -> Unit = { f, v -> f.writeText(v) },
) : Gen2RelayDriver {
    override fun read(): Boolean? = try {
        parse(reader(file))
    } catch (_: Exception) {
        null
    }

    override fun write(on: Boolean): Boolean = try {
        writer(file, if (on) ON else OFF)
        true
    } catch (_: Exception) {
        false
    }

    companion object {
        const val SYSFS_DIR = "/sys/class/st_relay"
        const val RELAY_1_PATH = "$SYSFS_DIR/relay1"
        const val RELAY_2_PATH = "$SYSFS_DIR/relay2"
        const val ON = "1"
        const val OFF = "0"

        fun parse(text: String): Boolean? = when (text.trim()) {
            ON -> true
            OFF -> false
            else -> null
        }

        fun forDir(dir: File): List<SysfsGen2RelayDriver> =
            listOf(SysfsGen2RelayDriver(File(dir, "relay1")), SysfsGen2RelayDriver(File(dir, "relay2")))

        fun defaults(): List<SysfsGen2RelayDriver> =
            listOf(SysfsGen2RelayDriver(File(RELAY_1_PATH)), SysfsGen2RelayDriver(File(RELAY_2_PATH)))
    }
}

/**
 * Frame-local relay pane for the SONOFF NSPanel Pro (Gen 2): exposes its two built-in mains relays as Home Assistant
 * switch entities (`relay_1` and `relay_2`).
 *
 * Read-only on [start] and [stop] so app restarts or reboots never toggle physical loads. Polls every [pollMs] to
 * reflect changes made outside Glassworks.
 */
class NsPanelGen2RelayPane(
    private val ctx: PaneContext,
    private val relays: List<Gen2RelayDriver>,
    private val poll: ScheduledExecutorService?,
    private val pollMs: Long = POLL_MS,
) : Pane, LocalRelays {
    init {
        require(relays.size == CHANNEL_COUNT) { "Expected $CHANNEL_COUNT relays, got ${relays.size}" }
    }

    override val id = ID

    private val lock = Any()
    private val states = arrayOfNulls<Boolean>(CHANNEL_COUNT)
    private var polling: ScheduledFuture<*>? = null

    /** Last read state for channel [channel] (`1` or `2`): true = on, false = off, null = unknown. */
    fun relayOn(channel: Int): Boolean? = synchronized(lock) {
        states.getOrNull(channel - 1)
    }

    override val localRelays = (1..CHANNEL_COUNT).map { ch -> LocalRelay(ch, on = { relayOn(ch) }, set = { setRelay(ch, it) }) }

    val relay1Entity = SwitchEntity(
        RELAY_1, "Relay 1", ICON, deviceClass = "switch",
        get = { relayOn(1) == true }, set = { on -> setRelay(1, on) },
    )

    val relay2Entity = SwitchEntity(
        RELAY_2, "Relay 2", ICON, deviceClass = "switch",
        get = { relayOn(2) == true }, set = { on -> setRelay(2, on) },
    )

    override fun entities(): List<ApiEntity> = listOf(relay1Entity, relay2Entity)

    /** Reads both relays (never writes them), then schedules periodic polling. */
    override fun start() {
        refresh()
        synchronized(lock) {
            polling?.cancel(false)
            polling = poll?.scheduleWithFixedDelay(::refresh, pollMs, pollMs, TimeUnit.MILLISECONDS)
        }
    }

    /** Stops polling. Both relays stay as they are. */
    override fun stop() {
        synchronized(lock) {
            polling?.cancel(false)
            polling = null
        }
    }

    /** Writes channel [channel] (`1` or `2`) and reads it back so a refused write never reports the wrong state. */
    fun setRelay(channel: Int, on: Boolean) {
        val index = channel - 1
        if (index !in 0 until CHANNEL_COUNT) return
        synchronized(lock) {
            val driver = relays[index]
            if (!driver.write(on)) {
                Log.w(TAG, "relay $channel: write (${if (on) "on" else "off"}) failed")
            }
            states[index] = driver.read() ?: states[index]
        }
        ctx.publishStates()
    }

    /** Reads both relays again and publishes when any state changed. */
    fun refresh() {
        val changed = synchronized(lock) {
            var any = false
            for (i in 0 until CHANNEL_COUNT) {
                val now = relays[i].read()
                if (now != states[i]) {
                    states[i] = now
                    any = true
                }
            }
            any
        }
        if (changed) ctx.publishStates()
    }

    companion object {
        const val ID = "relay"
        const val CHANNEL_COUNT = 2
        const val RELAY_1 = "relay_1"
        const val RELAY_2 = "relay_2"
        const val ICON = "mdi:electric-switch"
        const val POLL_MS = 5_000L
        val OBJECT_IDS: List<String> = listOf(RELAY_1, RELAY_2)

        private const val TAG = "Glassworks.Relay"
    }
}

/**
 * Process-level definition for the Gen 2 dual-relay pane: on/off switch, setup card, and live settings rows.
 * On by default because starting the pane is strictly read-only.
 */
class NsPanelGen2RelayDefinition(
    file: SharedPreferences,
    private val relays: List<Gen2RelayDriver> = SysfsGen2RelayDriver.defaults(),
) : PaneDefinition {
    override val id = NsPanelGen2RelayPane.ID
    override val requires = setOf(Capability.RELAY)

    override val switch = PaneSwitch(
        file = file,
        key = KEY_ENABLED,
        default = true,
        title = TITLE,
        detail = "Two built-in mains relays exposed to Home Assistant",
        objectId = "relay_pane",
        entityName = "Relay pane",
        icon = NsPanelGen2RelayPane.ICON,
        inSetup = true,
        offNote = "Relays are hidden from Home Assistant. Their physical state is unchanged.",
    )

    fun pane(ctx: PaneContext, device: ScheduledExecutorService): NsPanelGen2RelayPane =
        NsPanelGen2RelayPane(ctx, relays, device)

    override fun settings(running: Pane?): List<SettingsSection> {
        val p = running as? NsPanelGen2RelayPane ?: return emptyList()
        val items = listOf(
            relaySwitch(p, 1, "Relay 1"),
            relaySwitch(p, 2, "Relay 2"),
        )
        return listOf(SettingsSection(id, TITLE, items, covers = NsPanelGen2RelayPane.OBJECT_IDS.toSet()))
    }

    companion object {
        /** The pane's on/off key in `relay.xml` and the adb extra (`--ez relay_enabled true`). */
        const val KEY_ENABLED = "relay_enabled"
        const val TITLE = "Relays"

        private fun relaySwitch(p: NsPanelGen2RelayPane, channel: Int, title: String) = SettingsItem.Switch(
            title = title,
            detail = if (p.relayOn(channel) == null) "Unknown" else "",
            value = { p.relayOn(channel) == true },
            save = { on, done -> p.setRelay(channel, on); done(null) },
        )
    }
}
