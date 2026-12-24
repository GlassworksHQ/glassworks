/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.photos

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper

/**
 * Whether the room is dark, from the panel's light sensor, for a night mode that turns on by itself. It listens only
 * between [start] and [stop], while the screensaver shows. Main thread.
 *
 * Dark and light have a gap between them ([DARK_LUX], [LIGHT_LUX]), so a photo's own glow on the wall can't switch it
 * back and forth. Someone passing the sensor doesn't count as night either: it has to stay dark for [DARK_FOR_MS].
 */
internal class RoomLight(context: Context, private val changed: () -> Unit) {
    private val sensors = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager

    /** Asked for each time: a panel can list its sensors late after it starts. */
    private val sensor: Sensor? get() = sensors?.getDefaultSensor(Sensor.TYPE_LIGHT)
    private val main = Handler(Looper.getMainLooper())

    /** Whether the panel has a light sensor. */
    val available: Boolean get() = sensor != null

    /** As it was when last looked at: the next screensaver starts from it until its first reading,
     * which decides anew. */
    var dark = false
        private set

    private var listening = false
    private var first = true
    private var waiting: Boolean? = null
    private val flip = Runnable { waiting?.let(::set) }

    private val listener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            if (listening) read(event.values[0])
        }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    fun start() {
        val sensor = sensor
        if (listening || sensor == null) return
        listening = true
        first = true
        sensors?.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL, main)
    }

    fun stop() {
        if (!listening) return
        listening = false
        sensors?.unregisterListener(listener)
        settle()
    }

    /** A sensor speaks only when its reading changes, so the wait runs on a timer and not on the next reading. */
    internal fun read(lux: Float) {
        if (first) {
            // Not from how it was: that can be hours ago.
            first = false
            return set(lux < FIRST_LUX)
        }
        val now = when {
            lux < DARK_LUX -> true
            lux > LIGHT_LUX -> false
            else -> dark
        }
        if (now == dark) return settle()
        if (waiting == now) return
        settle()
        waiting = now
        main.postDelayed(flip, if (now) DARK_FOR_MS else LIGHT_FOR_MS)
    }

    private fun settle() {
        waiting = null
        main.removeCallbacks(flip)
    }

    private fun set(now: Boolean) {
        settle()
        if (dark == now) return
        dark = now
        changed()
    }

    companion object {
        /** Below this the room is dark: lights off, with the curtains closed or night outside. */
        const val DARK_LUX = 3f

        /** Above this it's light again: a lamp on, or morning. */
        const val LIGHT_LUX = 10f

        /** The first reading has to say one or the other. */
        const val FIRST_LUX = 6f
        const val DARK_FOR_MS = 10_000L
        const val LIGHT_FOR_MS = 2_000L
    }
}
