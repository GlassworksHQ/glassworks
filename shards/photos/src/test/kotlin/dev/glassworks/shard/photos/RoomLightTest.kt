/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.photos

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Looper
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.shard.Setting
import dev.glassworks.shard.ShardEvent
import dev.glassworks.shard.testing.FakeHomeAssistantMedia
import dev.glassworks.shard.testing.FakeShardContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.SensorEventBuilder
import org.robolectric.shadows.ShadowSensor
import java.time.Duration

/** Night mode by the light in the room, from the sensor to the clock's color. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RoomLightTest {
    private val app = RuntimeEnvironment.getApplication()
    private val main = shadowOf(Looper.getMainLooper())
    private val sensors = shadowOf(app.getSystemService(Context.SENSOR_SERVICE) as SensorManager)
    private val sensor = ShadowSensor.newInstance(Sensor.TYPE_LIGHT)
    private val context = FakeShardContext(app, id = "photos")
    private val shard = PhotosShard()

    @After fun stop() = shard.stop()

    private fun start(auto: Boolean = true) {
        sensors.addSensor(sensor)
        context.prefs.edit().putString(PhotoKeys.SOURCE, PhotoKeys.NONE).putBoolean(PhotoKeys.NIGHT_AUTO, auto).commit()
        shard.start(context)
        open()
    }

    private var view: PhotoView? = null
    private fun open() {
        view = context.screensaver.show(app, FakeHomeAssistantMedia()) as PhotoView
        main.idle()
    }

    private fun lux(value: Float) {
        sensors.sendSensorEventToListeners(SensorEventBuilder.newBuilder().setSensor(sensor).setValues(floatArrayOf(value)).build())
        main.idle()
    }

    private fun seconds(n: Long) = main.idleFor(Duration.ofSeconds(n))
    private fun set(key: String, on: Boolean) {
        context.prefs.edit().putBoolean(key, on).commit()
        shard.onEvent(ShardEvent.SettingChanged(key))
        main.idle()
    }

    private val night: Boolean get() = ((view!!.getChildAt(0) as ViewGroup).getChildAt(0) as TextView).currentTextColor != -1

    @Test fun `the first reading counts at once, later ones only once they last`() {
        start()
        assertFalse("nothing read yet", night)
        lux(0f)
        assertTrue("dark as it opens", night)
        lux(80f)
        seconds(1)
        assertTrue("a flash of light", night)
        seconds(2)
        assertFalse("a lamp", night)
        // Dark from here, with no other reading: the sensor speaks only of changes.
        lux(1f)
        seconds(9)
        assertFalse(night)
        seconds(2)
        assertTrue(night)
    }

    @Test fun `someone passing the sensor doesn't make it night`() {
        start()
        lux(60f)
        lux(1f)
        seconds(5)
        lux(60f)
        seconds(30)
        assertFalse(night)
    }

    @Test fun `between dark and light nothing changes`() {
        start()
        lux(0f)
        lux(6f)
        seconds(60)
        assertTrue("the screen's own glow", night)
        lux(20f)
        seconds(3)
        lux(6f)
        seconds(60)
        assertFalse(night)
    }

    @Test fun `home assistant's switch keeps it on in a light room`() {
        start()
        lux(200f)
        set(PhotoKeys.NIGHT, true)
        assertTrue(night)
        set(PhotoKeys.NIGHT, false)
        assertFalse(night)
    }

    @Test fun `the sensor is read only while the screensaver shows and the setting is on`() {
        start(auto = false)
        assertEquals(0, listeners())
        set(PhotoKeys.NIGHT_AUTO, true)
        assertEquals(1, listeners())
        lux(0f)
        assertTrue(night)
        set(PhotoKeys.NIGHT_AUTO, false)
        assertEquals(0, listeners())
        assertFalse(night)
        set(PhotoKeys.NIGHT_AUTO, true)
        lux(0f)
        context.screensaver.hide()
        assertEquals(0, listeners())
        // The next one starts as the last one ended, so it doesn't light up a dark room first.
        open()
        assertTrue(night)
        assertEquals(1, listeners())
    }

    @Test fun `the first reading decides anew, whatever it was hours ago`() {
        start()
        lux(0f)
        context.screensaver.hide()
        open()
        lux(8f)
        assertFalse("a dim lamp in the evening", night)
        lux(80f)
        context.screensaver.hide()
        open()
        lux(4f)
        assertTrue("nearly dark", night)
    }

    @Test fun `turned on, the setting stays on the page while the panel hasn't listed its sensors`() {
        context.prefs.edit().putBoolean(PhotoKeys.NIGHT_AUTO, true).commit()
        shard.start(context)
        main.idle()
        assertTrue(context.settings.sections.last().any { it is Setting.Switch && it.key == PhotoKeys.NIGHT_AUTO })
    }

    @Test fun `a light sensor the panel lists late gets its setting with the next screensaver, and works`() {
        shard.start(context)
        main.idle()
        assertFalse(offered())
        sensors.addSensor(sensor)
        open()
        assertTrue(offered())
        set(PhotoKeys.NIGHT_AUTO, true)
        lux(0f)
        assertTrue(night)
    }

    private fun offered() = context.settings.sections.last().any { it is Setting.Switch && it.key == PhotoKeys.NIGHT_AUTO }
    private fun listeners() = sensors.listeners.size

    @Test fun `without a light sensor there's no setting for it`() {
        shard.start(context)
        main.idle()
        assertFalse(context.settings.sections.last().any { it is Setting.Switch && it.key == PhotoKeys.NIGHT_AUTO })
    }
}
