package dev.glassworks.shellyxl.frame

import android.content.Context
import android.os.Handler
import android.os.Looper
import dev.glassworks.screen.PresenceSource
import dev.glassworks.shellyxl.relay.InputDevices
import dev.glassworks.shellyxl.relay.InputEvent
import dev.glassworks.shellyxl.relay.InputEventSource
import dev.glassworks.shellyxl.relay.LinuxInputReader
import java.io.File

/**
 * The XL's radar, as the screen policy's presence: the `gpio_keys` input device (`/dev/input/event4` on the panel
 * read), `KEY_F5` when it detects someone and `KEY_F6` when it clears (frames/shelly-wall-display-xl/research/
 * hardware-interfaces.md; which key the radar raises is still to be confirmed on a panel, so the mapping is
 * [reading]'s alone). Read-only: the node is `0664` on stock firmware, and the radar's enable line (gpio 153) is
 * Shelly's `rootcmd.sh`'s, which this never touches.
 *
 * [source] is the node's reader; a test passes a fake.
 */
class RadarPresence(
    private val source: InputEventSource = LinuxInputReader("radar", { InputDevices.find(DEVICE) ?: NODE }),
    private val exists: () -> Boolean = { InputDevices.find(DEVICE) != null || File(NODE).exists() },
    private val post: (Runnable) -> Unit = { r -> Handler(Looper.getMainLooper()).post(r) },
) : PresenceSource {

    /** Built into every XL, so the Screen settings count it without asking the sensor service. */
    override val builtIn = true

    override fun available(context: Context) = exists()

    override fun start(context: Context, onReading: (near: Boolean, raw: Float) -> Unit) {
        source.start { e ->
            val near = reading(e) ?: return@start
            post(Runnable { onReading(near, if (near) 1f else 0f) })
        }
    }

    override fun stop(context: Context) = source.stop()

    companion object {
        /** The kernel's name for the radar's input device, and its node on the panel read. */
        const val DEVICE = "gpio_keys"
        const val NODE = "/dev/input/event4"

        const val DETECTED = InputEvent.KEY_F5
        const val CLEARED = InputEvent.KEY_F6

        /** Someone near (true), nobody (false), or null when [e] says neither (another key, a key up, a sync). */
        fun reading(e: InputEvent): Boolean? {
            if (!e.isKey || e.value != InputEvent.DOWN) return null
            return when (e.code) {
                DETECTED -> true
                CLEARED -> false
                else -> null
            }
        }
    }
}
