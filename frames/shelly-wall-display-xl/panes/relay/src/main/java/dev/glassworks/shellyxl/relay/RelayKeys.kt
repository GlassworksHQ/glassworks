package dev.glassworks.shellyxl.relay

/**
 * What the Wall Display XL's input nodes mean (frames/shelly-wall-display-xl/research/hardware-interfaces.md), as pure
 * functions a JVM test drives.
 *
 * - `relay detect` (`/dev/input/event5` on the panel read): the wall switch (SW) terminal, `KEY_F11` and `KEY_F12`,
 *   the two levels of its detect line. Which level is "closed" is read from Shelly's launcher, not yet tried on a
 *   panel: [SWITCH_CLOSED] and [SWITCH_OPEN] are the one place to swap them.
 * - `adc-keys` (`event3`): the four bezel buttons, `KEY_F1` to `KEY_F4`.
 */
object RelayKeys {
    /** The kernel's names for the two input devices ([InputDevices.find]), and the nodes they had on the panel read. */
    const val SWITCH_DEVICE = "relay detect"
    const val SWITCH_NODE = "/dev/input/event5"
    const val BUTTONS_DEVICE = "adc-keys"
    const val BUTTONS_NODE = "/dev/input/event3"

    const val SWITCH_CLOSED = InputEvent.KEY_F11
    const val SWITCH_OPEN = InputEvent.KEY_F12

    /** The bezel buttons, top to bottom as numbered in Home Assistant (`button_1` … `button_4`). */
    val BUTTONS = listOf(InputEvent.KEY_F1, InputEvent.KEY_F2, InputEvent.KEY_F3, InputEvent.KEY_F4)

    /** The wall switch's state after [e]: true closed, false open, null when [e] doesn't say (another key, a key up). */
    fun switchState(e: InputEvent): Boolean? {
        if (!e.isKey || e.value != InputEvent.DOWN) return null
        return when (e.code) {
            SWITCH_CLOSED -> true
            SWITCH_OPEN -> false
            else -> null
        }
    }
}

/**
 * Presses of the bezel buttons from their key downs and ups: a press shorter than [longMs] is `press`, a longer one
 * `long_press`, reported when the button comes up (from the kernel's own times, so a slow app doesn't turn a press into
 * a long one). Autorepeat is ignored; an up without its down is dropped. Not thread-safe: one reader feeds it.
 */
class ButtonPresses(private val longMs: Long = LONG_MS) {
    private val down = HashMap<Int, Long>()

    /** The button (1 to 4) and its event type when [e] ends a press, else null. */
    fun on(e: InputEvent): Pair<Int, String>? {
        if (!e.isKey) return null
        val n = RelayKeys.BUTTONS.indexOf(e.code) + 1
        if (n == 0) return null
        return when (e.value) {
            InputEvent.DOWN -> { down[e.code] = e.timeUs; null }
            InputEvent.UP -> {
                val t0 = down.remove(e.code) ?: return null
                n to if (e.timeUs - t0 >= longMs * 1000) LONG_PRESS else PRESS
            }
            else -> null
        }
    }

    companion object {
        const val PRESS = "press"
        const val LONG_PRESS = "long_press"
        val EVENT_TYPES = listOf(PRESS, LONG_PRESS)

        /** How long a hold counts as a long press. */
        const val LONG_MS = 800L
    }
}
