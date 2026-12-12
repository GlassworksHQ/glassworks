package dev.glassworks.shellyxl.frame

import android.os.Handler
import android.os.Looper
import dev.glassworks.screen.ScreenButtonSource
import dev.glassworks.shellyxl.relay.ButtonPresses
import dev.glassworks.shellyxl.relay.InputDevices
import dev.glassworks.shellyxl.relay.InputEvent
import dev.glassworks.shellyxl.relay.InputEventSource
import dev.glassworks.shellyxl.relay.LinuxInputReader

/** The side key runs independently of the relay pane, even while the activity is asleep. */
class ScreenButton(
    private val source: InputEventSource = LinuxInputReader("screen", { InputDevices.find("rk805 pwrkey") }),
    private val main: Handler = Handler(Looper.getMainLooper()),
) : ScreenButtonSource {
    private var pending: Runnable? = null

    override fun start(onPress: () -> Unit) {
        if (pending != null) return
        val press = Runnable(onPress)
        pending = press
        var down: Long? = null
        source.start read@{ event ->
            if (!event.isKey || event.code != InputEvent.KEY_F10) return@read
            when (event.value) {
                InputEvent.DOWN -> down = event.timeUs
                InputEvent.UP -> {
                    val began = down ?: return@read
                    down = null
                    if (event.timeUs - began in 0 until ButtonPresses.LONG_MS * 1000) {
                        main.post(press)
                    }
                }
            }
        }
    }

    override fun stop() {
        source.stop()
        pending?.let { main.removeCallbacks(it) }
        pending = null
    }
}
