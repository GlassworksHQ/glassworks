package dev.glassworks.device

import android.app.Application
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Looper
import android.os.PowerManager
import dev.glassworks.esphome.ApiEntity
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.esphome.ProtoMessage
import dev.glassworks.esphome.ProtoWriter
import dev.glassworks.platform.AppBuild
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
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowPowerManager
import dev.glassworks.s1.KioskApp
import dev.glassworks.GlassworksRuntime
import dev.glassworks.KioskPrefs
import dev.glassworks.s1.frame.AqaraS1Plus
import dev.glassworks.s1.frame.TestFrames

/**
 * Screen settings driven through their entities as Home Assistant does, including night mode (#473).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PanelDeviceScreenNumbersTest {
    private val app = RuntimeEnvironment.getApplication()
    private val prefs = KioskPrefs(app)

    private val runtime = KioskApp.runtime(AqaraS1Plus(), build = AppBuild("1.0.0", 10000, debug = false))

    private fun withDevice(
        runtime: GlassworksRuntime = this.runtime,
        block: PanelDevice.(set: (String, Float) -> Unit, state: (String) -> Float) -> Unit,
    ) {
        val device = PanelDevice(app, runtime, runtime::devicePanes)
        try {
            device.initEntities(
                DeviceIdentity(
                    name = "aqara-s1-plus-000001", friendlyName = "Aqara S1 Plus", macAddress = "02:00:00:00:00:01",
                    esphomeVersion = PanelDevice.ESPHOME_VERSION, compilationTime = "test", manufacturer = "Aqara",
                    model = "test", voiceFeatures = PanelDevice.VOICE_FEATURES,
                ),
            )
            fun entity(id: String): ApiEntity = device.entityList().single { it.objectId == id }
            device.block(
                { id, v -> entity(id).command(ProtoMessage(ProtoWriter().fixed32(1, entity(id).key, true).float(2, v).toByteArray())); shadowOf(Looper.getMainLooper()).idle() },
                { id -> ProtoMessage(entity(id).state()!!.toByteArray()).float(2) },
            )
        } finally {
            runtime.screen.stop()
            device.stop()
        }
    }

    @Config(sdk = [27, 34])
    @Test fun selectingAlwaysWakesOnceButRepeatingItRespectsScreenOff() = withDevice { _, _ ->
        prefs.screenMode = "presence"
        shadowOf(app.getSystemService(PowerManager::class.java)).setIsInteractive(false)
        runtime.screen.start(app)
        assertFalse(runtime.screen.screenOn)
        val mode = entityList().single { it.objectId == "screen_mode" }
        val always = ProtoMessage(ProtoWriter().fixed32(1, mode.key, true).string(2, "always").toByteArray())
        mode.command(always)
        assertEquals("always", prefs.screenMode)
        shadowOf(Looper.getMainLooper()).idle()
        val lock = ShadowPowerManager.getLatestWakeLock()
        assertTrue("the select command requests a wake", lock?.isHeld == true)

        runtime.screen.sleep("home assistant")
        mode.command(always)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse("a repeated selection leaves an explicit off alone", lock.isHeld)
    }

    /** #2929: as the panel's own switch, "always" wakes only a screen that is off, so a screensaver on it stays up. */
    @Test fun selectingAlwaysLeavesALitScreenAndItsScreensaverAlone() = withDevice { _, _ ->
        prefs.screenMode = "presence"
        shadowOf(app.getSystemService(PowerManager::class.java)).setIsInteractive(true)
        runtime.screen.start(app)
        assertTrue(runtime.screen.screenOn)
        ShadowLog.clear()
        val mode = entityList().single { it.objectId == "screen_mode" }
        mode.command(ProtoMessage(ProtoWriter().fixed32(1, mode.key, true).string(2, "always").toByteArray()))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("always", prefs.screenMode)
        assertTrue(runtime.screen.screenOn)
        assertFalse("no wake ends the idle period", ShadowLog.getLogs().any { it.msg == "wake (screen mode)" })
    }

    /** A panel set to stay on ("always") turns off when idle again once HA sets a timeout, as the panel's own row does. */
    @Test fun anIdleTimeoutFromHaPutsAnAlwaysOnScreenBackToPresence() = withDevice { set, state ->
        prefs.screenMode = "always"
        set("idle_timeout", 20f)
        assertEquals(20, prefs.idleOffSec)
        assertEquals("presence", prefs.screenMode)
        assertEquals(20f, state("idle_timeout"), 0f)
    }

    /** 0 (never) changes the timeout only: an "always" screen stays on. */
    @Test fun zeroLeavesTheScreenModeAlone() = withDevice { set, _ ->
        prefs.screenMode = "always"
        set("idle_timeout", 0f)
        assertEquals(0, prefs.idleOffSec)
        assertEquals("always", prefs.screenMode)
    }

    /**
     * CodeRabbit on #477: a new limit used to ease 30% of the way and wait for the next light reading, which a steady
     * room never sends (the sensor reports only changes). At 100% auto, 20% left the screen at about 76%.
     */
    @Test fun aNewMaxAutoBrightnessAppliesWithoutAnotherLightReading() = withDevice { set, _ ->
        val sensors = app.getSystemService(SensorManager::class.java)
        val light = ShadowSensor.newInstance(Sensor.TYPE_LIGHT)
        shadowOf(sensors).addSensor(light)
        runtime.screen.start(app)
        shadowOf(sensors).sendSensorEventToListeners(SensorEventBuilder.newBuilder().setSensor(light).setValues(floatArrayOf(1000f)).setTimestamp(0).build())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("the room's light, at the panel's 100% ceiling", 1f, runtime.screen.brightness, 1e-4f)
        set("max_brightness", 20f)
        assertEquals(0.2f, runtime.screen.brightness, 1e-4f)
        set("max_brightness", 100f)
        assertEquals("and back up for the day, as quickly", 1f, runtime.screen.brightness, 1e-4f)
    }

    @Test fun mirrorLimitsChangeTheWindowButNotTheScreenLight() {
        val mirror = KioskApp.runtime(TestFrames.mirror(app), build = AppBuild("1.0.0", 10000, debug = false))
        withDevice(mirror) { set, state ->
            mirror.screen.start(app)
            var window = -1f
            mirror.screen.onBrightness = { window = it }
            for (id in listOf("custom_brightness_range", "min_manual_brightness", "max_manual_brightness")) {
                assertTrue(id, entityList().single { it.objectId == id }.authOnly)
            }
            val toggle = entityList().single { it.objectId == "custom_brightness_range" }
            toggle.command(ProtoMessage(ProtoWriter().fixed32(1, toggle.key, true).bool(2, true).toByteArray()))
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(mirror.screen.brightness > 0f)
            mirror.screen.setManualBrightness(0.01f)
            set("min_manual_brightness", 5f)
            assertEquals(5f, state("min_manual_brightness"), 0f)
            assertEquals(0.05f, window, 0f)
            val light = entityList().single { it.objectId == "screen" }
            assertEquals(0.01f, ProtoMessage(light.state()!!.toByteArray()).float(3), 0f)
            mirror.screen.setManualBrightness(1f)
            set("max_manual_brightness", 30f)
            assertEquals(0.3f, window, 0f)
        }
    }

    @Test fun maxAutoBrightnessIsAPercentOfTheCurvesCeiling() = withDevice { set, state ->
        assertEquals("the panel's default", 100f, state("max_brightness"), 0f)
        set("max_brightness", 20f)
        assertEquals(0.2f, prefs.maxBrightness, 1e-6f)
        assertEquals(20f, state("max_brightness"), 0f)
        set("max_brightness", 1f) // below the entity's 5 %: HA can't send it, and the panel clamps it anyway
        assertEquals(0.05f, prefs.maxBrightness, 1e-6f)
    }
}
