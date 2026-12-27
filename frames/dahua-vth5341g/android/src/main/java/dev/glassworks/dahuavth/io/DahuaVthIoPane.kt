/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.dahuavth.io

import android.content.SharedPreferences
import android.util.Log
import dev.glassworks.esphome.ApiEntity
import dev.glassworks.esphome.BinarySensorEntity
import dev.glassworks.esphome.SwitchEntity
import dev.glassworks.frame.Capability
import dev.glassworks.i18n.Catalog
import dev.glassworks.pane.LocalRelay
import dev.glassworks.pane.LocalRelays
import dev.glassworks.pane.Pane
import dev.glassworks.pane.PaneContext
import dev.glassworks.pane.PaneDefinition
import dev.glassworks.pane.PaneSwitch
import dev.glassworks.pane.RelayNames
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import java.io.File
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** One wired digital output on the Dahua VTH5341G-W (`gpio13` / `gpio17`). Read-only until [write] is called. */
interface VthOutputDriver {
    fun read(): Boolean?
    fun write(on: Boolean): Boolean
}

/** One wired digital input or analog threshold sensor (`gpio99..111`, SARADC CH1 tamper). Strictly read-only. */
interface VthInputDriver {
    /** True when triggered/closed, false when open/clear, null when unreadable. */
    fun read(): Boolean?
}

/** Standard Linux `/sys/class/gpio/gpio<N>/value` output driver (active-high: `1` = on, `0` = off). */
class SysfsGpioOutput(
    private val file: File,
    private val reader: (File) -> String = { it.readText() },
    private val writer: (File, String) -> Unit = { f, v -> f.writeText(v) },
) : VthOutputDriver {
    override fun read(): Boolean? = try {
        when (reader(file).trim()) {
            "1" -> true
            "0" -> false
            else -> null
        }
    } catch (_: Exception) {
        null
    }

    override fun write(on: Boolean): Boolean = try {
        writer(file, if (on) "1" else "0")
        true
    } catch (_: Exception) {
        false
    }

    companion object {
        val OUTPUT_GPIOS = listOf(13, 17)
        fun forDir(dir: File): List<SysfsGpioOutput> = OUTPUT_GPIOS.map { SysfsGpioOutput(File(dir, "gpio$it/value")) }
        fun defaults(): List<SysfsGpioOutput> = forDir(File("/sys/class/gpio"))
    }
}

/**
 * Standard Linux `/sys/class/gpio/gpio<N>/value` input driver for the 8 alarm zone dry contacts.
 * Pulled high (`1`) when open and grounded (`0`) when triggered (active-low).
 */
class SysfsGpioInput(
    private val file: File,
    private val activeLow: Boolean = true,
    private val reader: (File) -> String = { it.readText() },
) : VthInputDriver {
    override fun read(): Boolean? = try {
        when (reader(file).trim()) {
            "0" -> activeLow
            "1" -> !activeLow
            else -> null
        }
    } catch (_: Exception) {
        null
    }

    companion object {
        val ALARM_INPUT_GPIOS = listOf(99, 101, 103, 104, 105, 108, 110, 111)
        fun forDir(dir: File): List<SysfsGpioInput> = ALARM_INPUT_GPIOS.map { SysfsGpioInput(File(dir, "gpio$it/value")) }
        fun defaults(): List<SysfsGpioInput> = forDir(File("/sys/class/gpio"))
    }
}

/**
 * SARADC CH1 tamper switch driver (`/sys/bus/iio/devices/iio:device0/in_voltage1_raw`):
 * reads ~1023 when idle and pulls low (`< 512`) when triggered (per `px30-snj2.dtb` `alarm` node).
 */
class SaradcTamperInput(
    private val file: File = File(DEFAULT_PATH),
    private val threshold: Int = DEFAULT_THRESHOLD,
    private val reader: (File) -> String = { it.readText() },
) : VthInputDriver {
    override fun read(): Boolean? = try {
        val raw = reader(file).trim().toIntOrNull() ?: return null
        raw < threshold
    } catch (_: Exception) {
        null
    }

    companion object {
        const val DEFAULT_PATH = "/sys/bus/iio/devices/iio:device0/in_voltage1_raw"
        const val DEFAULT_THRESHOLD = 512
    }
}

/**
 * Frame-local wired I/O pane for the Dahua VTH5341G-W:
 * - Two wired digital outputs (`relay_1` = GPIO 13, `relay_2` = GPIO 17) implementing [LocalRelays]
 * - Eight wired dry-contact alarm inputs (`alarm_input_1`..`alarm_input_8`, GPIOs 99–111)
 * - Tamper switch (`tamper`, SARADC CH1)
 *
 * Strictly read-only on [start] and [stop]; polls every [pollMs] to reflect external changes.
 */
class DahuaVthIoPane(
    private val ctx: PaneContext,
    private val outputs: List<VthOutputDriver>,
    private val alarmInputs: List<VthInputDriver>,
    private val tamperInput: VthInputDriver,
    private val poll: ScheduledExecutorService?,
    private val pollMs: Long = POLL_MS,
) : Pane, LocalRelays {
    init {
        require(outputs.size == OUTPUT_COUNT) { "Expected $OUTPUT_COUNT outputs, got ${outputs.size}" }
        require(alarmInputs.size == ALARM_INPUT_COUNT) { "Expected $ALARM_INPUT_COUNT alarm inputs, got ${alarmInputs.size}" }
    }

    override val id = ID

    val names = RelayNames(ctx, id)

    private val lock = Any()
    @Volatile private var outputStates: List<Boolean?> = List(OUTPUT_COUNT) { null }
    @Volatile private var inputStates: List<Boolean?> = List(ALARM_INPUT_COUNT) { null }
    @Volatile private var tamperState: Boolean? = null
    private var polling: ScheduledFuture<*>? = null

    fun relayOn(channel: Int): Boolean? = outputStates.getOrNull(channel - 1)

    fun alarmTriggered(channel: Int): Boolean? = inputStates.getOrNull(channel - 1)

    fun tamperTriggered(): Boolean? = tamperState

    override val localRelays = (1..OUTPUT_COUNT).map { ch ->
        LocalRelay(ch, on = { relayOn(ch) }, set = { setRelay(ch, it) }, name = { names[ch] })
    }

    val relay1Entity = SwitchEntity(
        RELAY_1, "Output 1", ICON_RELAY, deviceClass = "switch",
        get = { relayOn(1) == true }, set = { on -> setRelay(1, on) },
    )

    val relay2Entity = SwitchEntity(
        RELAY_2, "Output 2", ICON_RELAY, deviceClass = "switch",
        get = { relayOn(2) == true }, set = { on -> setRelay(2, on) },
    )

    val alarmInputEntities: List<BinarySensorEntity> = (1..ALARM_INPUT_COUNT).map { ch ->
        BinarySensorEntity(
            alarmInputId(ch), "Alarm input $ch", ICON_ALARM,
            get = { alarmTriggered(ch) },
            disabledByDefault = true,
        )
    }

    val tamperEntity = BinarySensorEntity(
        TAMPER, "Tamper", ICON_TAMPER, deviceClass = "tamper",
        get = { tamperTriggered() },
        disabledByDefault = true,
    )

    private val nameEntities = listOf(names.entity(1, relay1Entity), names.entity(2, relay2Entity))

    override fun entities(): List<ApiEntity> =
        listOf(relay1Entity, relay2Entity) + alarmInputEntities + listOf(tamperEntity) + nameEntities

    override fun start() {
        refresh()
        synchronized(lock) {
            polling?.cancel(false)
            polling = poll?.scheduleWithFixedDelay(::refresh, pollMs, pollMs, TimeUnit.MILLISECONDS)
        }
    }

    override fun stop() {
        synchronized(lock) {
            polling?.cancel(false)
            polling = null
        }
    }

    fun setRelay(channel: Int, on: Boolean) {
        val index = channel - 1
        if (index !in 0 until OUTPUT_COUNT) return
        synchronized(lock) {
            val driver = outputs[index]
            if (!driver.write(on)) {
                Log.w(TAG, "output $channel: write (${if (on) "on" else "off"}) failed")
            }
            val now = driver.read()
            outputStates = outputStates.mapIndexed { i, was -> if (i == index) now else was }
        }
        ctx.publishStates()
    }

    fun refresh() {
        val changed = synchronized(lock) {
            val nextOut = outputs.map { it.read() }
            val nextIn = alarmInputs.map { it.read() }
            val nextTamper = tamperInput.read()
            val diff = nextOut != outputStates || nextIn != inputStates || nextTamper != tamperState
            outputStates = nextOut
            inputStates = nextIn
            tamperState = nextTamper
            diff
        }
        if (changed) ctx.publishStates()
    }

    companion object {
        const val ID = "relay"
        const val OUTPUT_COUNT = 2
        const val ALARM_INPUT_COUNT = 8
        const val RELAY_1 = "relay_1"
        const val RELAY_2 = "relay_2"
        const val TAMPER = "tamper"
        const val ICON_RELAY = "mdi:electric-switch"
        const val ICON_ALARM = "mdi:alarm-light-outline"
        const val ICON_TAMPER = "mdi:shield-alert-outline"
        const val POLL_MS = 1_000L

        fun alarmInputId(channel: Int): String = "alarm_input_$channel"

        val OBJECT_IDS: List<String> =
            listOf(RELAY_1, RELAY_2) +
                (1..ALARM_INPUT_COUNT).map(::alarmInputId) +
                listOf(TAMPER, RelayNames.entityId(RELAY_1), RelayNames.entityId(RELAY_2))

        private const val TAG = "Glassworks.Relay"
    }
}

private val T = Catalog("dahua_io")

class DahuaVthIoDefinition(
    file: SharedPreferences,
    private val outputs: List<VthOutputDriver> = SysfsGpioOutput.defaults(),
    private val alarmInputs: List<VthInputDriver> = SysfsGpioInput.defaults(),
    private val tamperInput: VthInputDriver = SaradcTamperInput(),
) : PaneDefinition {
    override val id = DahuaVthIoPane.ID
    override val requires = setOf(Capability.RELAY)

    override val switch = PaneSwitch(
        file = file,
        key = KEY_ENABLED,
        default = true,
        title = { TITLE },
        detail = { T("dahua_io.detail") },
        objectId = "relay_pane",
        entityName = "Wired I/O pane",
        icon = DahuaVthIoPane.ICON_RELAY,
        inSetup = true,
        offNote = { T("dahua_io.off_note") },
    )

    fun pane(ctx: PaneContext, device: ScheduledExecutorService): DahuaVthIoPane =
        DahuaVthIoPane(ctx, outputs, alarmInputs, tamperInput, device)

    override fun settings(running: Pane?): List<SettingsSection> {
        val p = running as? DahuaVthIoPane ?: return emptyList()
        val items = mutableListOf<SettingsItem>()
        items += p.localRelays.map {
            it.setting(
                T("dahua_io.output_n", "n" to it.number.toString()),
                if (it.on() == null) T("dahua_io.unknown") else "",
            )
        }
        items += p.names.setting(p.localRelays)
        for (ch in 1..DahuaVthIoPane.ALARM_INPUT_COUNT) {
            items += SettingsItem.Info(
                { T("dahua_io.alarm_input_n", "n" to ch.toString()) },
                { statusText(p.alarmTriggered(ch)) },
            )
        }
        items += SettingsItem.Info({ T("dahua_io.tamper") }, { statusText(p.tamperTriggered()) })
        return listOf(SettingsSection(id, TITLE, items, covers = DahuaVthIoPane.OBJECT_IDS.toSet()))
    }

    companion object {
        const val KEY_ENABLED = "relay_enabled"
        val TITLE: String get() = T("dahua_io.title")

        private fun statusText(v: Boolean?) = when (v) {
            true -> T("dahua_io.triggered")
            false -> T("dahua_io.clear")
            null -> T("dahua_io.unknown")
        }
    }
}
