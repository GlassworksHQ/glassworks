package dev.glassworks.shellyxl.relay

import java.io.File

/**
 * One relay the panel switches itself. The pane talks to the relay only through this, so another panel with a relay
 * (a second Shelly) brings its own driver and keeps the pane's entities.
 *
 * A driver never switches the relay on its own: building it, and [read], change nothing. Only [write] does, and the
 * pane calls it only when Home Assistant asks (the relay is latching: it keeps its state over an app restart, and a
 * write at start could switch a load nobody asked to switch).
 */
interface RelayDriver {
    /** Whether the relay is closed (the load on) now; null when that can't be read. Never writes. */
    fun read(): Boolean?

    /** Closes ([on]) or opens the relay. True when the write went through. */
    fun write(on: Boolean): Boolean
}

/**
 * The Wall Display XL's latching mains relay, `/sys/class/strelay/relay1` (driver `smatek-keep-relay`, `0666 system`
 * on stock firmware). Its polarity is **inverted**: `0` closes the relay (on), `1` opens it (off), as Shelly's own
 * launcher writes it (`GPIO_FILE_VALUES_FOR_RELAY_ON = "0"`; frames/shelly-wall-display-xl/research/hardware-interfaces.md),
 * and the node read `1` with the load off on a panel (2026-11-30).
 */
class SysfsRelayDriver(
    private val file: File = File(PATH),
    private val onValue: String = ON,
    private val offValue: String = OFF,
) : RelayDriver {

    override fun read(): Boolean? = try {
        parse(file.readText(), onValue, offValue)
    } catch (_: Exception) {
        null
    }

    override fun write(on: Boolean): Boolean = try {
        file.writeText(if (on) onValue else offValue)
        true
    } catch (_: Exception) {
        false
    }

    companion object {
        const val PATH = "/sys/class/strelay/relay1"
        const val PATH_2 = "/sys/class/strelay/relay2"

        /** What the XL node takes for closed (on) and open (off) — inverted. */
        const val ON = "0"
        const val OFF = "1"

        /** Active-high relay values (e.g. Shelly Wall Display X1i: `1` closes, `0` opens). */
        const val ACTIVE_HIGH_ON = "1"
        const val ACTIVE_HIGH_OFF = "0"

        /** The node's text: [onValue] on, [offValue] off (a newline after it or not), anything else unknown. */
        fun parse(text: String, onValue: String = ON, offValue: String = OFF): Boolean? = when (text.trim()) {
            onValue -> true
            offValue -> false
            else -> null
        }
    }
}

/**
 * One bezel button LED the panel drives itself. Like [RelayDriver], building it and [read] never write to hardware.
 */
interface LedDriver {
    /** Whether the LED is lit now; null when that can't be read. Never writes. */
    fun read(): Boolean?

    /** Turns the LED on or off. True when the write went through. */
    fun write(on: Boolean): Boolean
}

/**
 * One of the Wall Display XL's four bezel button LEDs (`/sys/class/gpio/gpio147..150/value`, `0666` after boot).
 * Unlike the relay, their polarity is **active-high**: `1` lights the LED, `0` turns it off (verified live on a
 * panel top to bottom: `gpio147` = Button 1, `gpio148` = Button 2, `gpio149` = Button 3, `gpio150` = Button 4,
 * 2026-11-30; frames/shelly-wall-display-xl/research/hardware-interfaces.md).
 */
class SysfsLedDriver(private val file: File) : LedDriver {

    override fun read(): Boolean? = try {
        parse(file.readText())
    } catch (_: Exception) {
        null
    }

    override fun write(on: Boolean): Boolean = try {
        file.writeText(if (on) ON else OFF)
        true
    } catch (_: Exception) {
        false
    }

    companion object {
        /** The four bezel LEDs, top to bottom (`button_1_led` … `button_4_led`). */
        val PATHS: List<String> = listOf(
            "/sys/class/gpio/gpio147/value",
            "/sys/class/gpio/gpio148/value",
            "/sys/class/gpio/gpio149/value",
            "/sys/class/gpio/gpio150/value",
        )

        const val ON = "1"
        const val OFF = "0"

        fun defaults(): List<LedDriver> = PATHS.map { SysfsLedDriver(File(it)) }

        /** The node's text: `1` on, `0` off (with or without newline), anything else unknown. */
        fun parse(text: String): Boolean? = when (text.trim()) {
            ON -> true
            OFF -> false
            else -> null
        }
    }
}
