/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.photos

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import dev.glassworks.shard.PanelControls
import dev.glassworks.shard.ShardContext

/** Photos runs on API 1. Even a guarded direct call would link its dex to API 2, so look up only the public getters. */
internal fun ShardContext.roomLux(): Float? {
    if (apiVersion < 2) return null
    return try {
        val light = PanelControls::class.java.getMethod("getRoomLight").invoke(panel) ?: return null
        light.javaClass.getMethod("getLux").invoke(light) as? Float
    } catch (_: ReflectiveOperationException) {
        // Some development builds advertised API 2 before it had room light.
        null
    }
}

/**
 * Whether the room is dark, from the panel's light sensor, for a night mode that turns on by itself. It listens only
 * between [start] and [stop], while the screensaver shows. Main thread.
 *
 * Dark and light have a gap between them ([DARK_LUX], [LIGHT_LUX]), so a photo's own glow on the wall can't switch it
 * back and forth. Someone passing the sensor doesn't count as night either: it has to stay dark for [DARK_FOR_MS].
 */
internal class RoomLight(
    private val context: Context,
    private val initialLux: () -> Float? = { null },
    private val changed: () -> Unit,
) {
    private var sensors = manager(context)

    /**
     * Asked for each time: a panel can list its sensors late after it starts. A SensorManager reads that list once, when
     * it's made, so without a light sensor on it a new one is asked, which takes a context of its own.
     */
    private val sensor: Sensor? get() = light() ?: run {
        sensors = manager(context.createConfigurationContext(context.resources.configuration))
        light()
    }

    private fun light() = sensors?.getDefaultSensor(Sensor.TYPE_LIGHT)
    private fun manager(of: Context) = of.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val main = Handler(Looper.getMainLooper())

    /** Whether the panel has a light sensor. */
    val available: Boolean get() = sensor != null || initialLux() != null

    /** As it was when last looked at: the next screensaver starts from it until its first reading,
     * which decides anew. */
    var dark = false
        private set

    private var active = false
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
        if (active) return
        val sensor = sensor
        val initial = initialLux()
        first = true
        listening = sensor != null && sensors?.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL, main) == true
        active = listening || initial != null
        // The panel may already know the light even when Android sends no event until it changes.
        initial?.let(::read)
    }

    fun stop() {
        if (!active) return
        active = false
        if (listening) sensors?.unregisterListener(listener)
        listening = false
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
