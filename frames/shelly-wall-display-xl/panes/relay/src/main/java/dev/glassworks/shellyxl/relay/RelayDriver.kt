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
class SysfsRelayDriver(private val file: File = File(PATH)) : RelayDriver {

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
        const val PATH = "/sys/class/strelay/relay1"

        /** What the node takes for closed (on) and open (off). */
        const val ON = "0"
        const val OFF = "1"

        /** The node's text: `0` on, `1` off (a newline after it or not), anything else unknown. */
        fun parse(text: String): Boolean? = when (text.trim()) {
            ON -> true
            OFF -> false
            else -> null
        }
    }
}
