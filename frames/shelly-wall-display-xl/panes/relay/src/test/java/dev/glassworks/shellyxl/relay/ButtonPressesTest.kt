package dev.glassworks.shellyxl.relay

import dev.glassworks.shellyxl.relay.InputEvent.Companion.DOWN
import dev.glassworks.shellyxl.relay.InputEvent.Companion.KEY_F1
import dev.glassworks.shellyxl.relay.InputEvent.Companion.KEY_F11
import dev.glassworks.shellyxl.relay.InputEvent.Companion.KEY_F12
import dev.glassworks.shellyxl.relay.InputEvent.Companion.KEY_F4
import dev.glassworks.shellyxl.relay.InputEvent.Companion.REPEAT
import dev.glassworks.shellyxl.relay.InputEvent.Companion.UP
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ButtonPressesTest {
    private fun key(ms: Long, code: Int, value: Int) = InputEvent(ms * 1000, InputEvent.EV_KEY, code, value)

    @Test fun aShortPressIsPressAndAHoldIsLongPress() {
        val b = ButtonPresses()
        assertNull(b.on(key(1000, KEY_F1, DOWN)))
        assertEquals(1 to "press", b.on(key(1200, KEY_F1, UP)))
        assertNull(b.on(key(2000, KEY_F4, DOWN)))
        assertNull("autorepeat is no press", b.on(key(2500, KEY_F4, REPEAT)))
        assertEquals(4 to "long_press", b.on(key(2000 + ButtonPresses.LONG_MS, KEY_F4, UP)))
    }

    @Test fun anUpWithoutItsDownAndOtherKeysAreDropped() {
        val b = ButtonPresses()
        assertNull(b.on(key(1, KEY_F1, UP)))
        assertNull(b.on(key(1, KEY_F11, DOWN)))
        assertNull(b.on(InputEvent(1, InputEvent.EV_SYN, 0, 0)))
    }

    @Test fun theWallSwitchFollowsItsTwoKeys() {
        assertEquals(true, RelayKeys.switchState(key(1, KEY_F11, DOWN)))
        assertEquals(false, RelayKeys.switchState(key(1, KEY_F12, DOWN)))
        assertNull(RelayKeys.switchState(key(1, KEY_F11, UP)))
        assertNull(RelayKeys.switchState(key(1, KEY_F1, DOWN)))
    }
}
