package dev.glassworks.shellyxl.frame

import android.app.Application
import android.os.Looper
import dev.glassworks.shellyxl.relay.InputEvent
import dev.glassworks.shellyxl.relay.InputEventSource
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ScreenButtonTest {
    private var send: ((InputEvent) -> Unit)? = null
    private val button = ScreenButton(object : InputEventSource {
        override fun start(onEvent: (InputEvent) -> Unit) { send = onEvent }
        override fun stop() { send = null }
    })
    private fun key(ms: Long, value: Int, code: Int = 68) {
        send!!(InputEvent(ms * 1000, InputEvent.EV_KEY, code, value))
    }

    @Test fun onlyShortF10ReleasesCountOnce() {
        var presses = 0
        button.start { presses++ }
        key(0, InputEvent.UP)
        key(1, InputEvent.DOWN, InputEvent.KEY_F1)
        key(2, InputEvent.UP, InputEvent.KEY_F1)
        key(100, InputEvent.DOWN)
        key(200, InputEvent.REPEAT)
        key(239, InputEvent.UP)
        key(240, InputEvent.UP)
        key(300, InputEvent.DOWN)
        key(1100, InputEvent.UP)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, presses)
        button.stop()
    }

    @Test fun stopDropsQueuedPressAndPartialHold() {
        var presses = 0
        button.start { presses++ }
        key(0, InputEvent.DOWN)
        key(100, InputEvent.UP)
        key(200, InputEvent.DOWN)
        button.stop()
        assertEquals(null, send)
        button.start { presses++ }
        key(300, InputEvent.UP)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, presses)
        key(400, InputEvent.DOWN)
        key(500, InputEvent.UP)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, presses)
        button.stop()
    }
}
