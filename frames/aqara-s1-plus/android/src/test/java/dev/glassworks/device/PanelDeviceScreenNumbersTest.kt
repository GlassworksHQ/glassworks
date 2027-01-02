package dev.glassworks.device

import android.app.Application
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Looper
import android.os.PowerManager
import dev.glassworks.esphome.ApiEntity
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.esphome.EspHomeLog
import dev.glassworks.esphome.ProtoMessage
import dev.glassworks.esphome.ProtoWriter
import dev.glassworks.platform.AppBuild
import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.copyKey
import dev.glassworks.settings.S1Settings
import java.time.Duration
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
import dev.glassworks.KioskPrefs
import dev.glassworks.s1.frame.AqaraS1Plus
import dev.glassworks.s1.frame.Vi5300Presence
import dev.glassworks.frame.Frame
import dev.glassworks.screen.ScreenReason

/**
 * The two numbers Home Assistant's night mode sets (#473), Idle timeout and Max auto brightness, and Dim to (#5399),
 * driven through their entities as HA does.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PanelDeviceScreenNumbersTest {
    private val app = RuntimeEnvironment.getApplication()
    private val prefs = KioskPrefs(app)

    /** The S1's own sensor, whose range can't be written while this is false. */
    private var rangeTakes = true
    private val s1 = object : Frame by AqaraS1Plus() {
        override val presence = Vi5300Presence { _, _, _ -> rangeTakes }
    }
    private val runtime = KioskApp.runtime(s1, build = AppBuild("1.0.0", 10000, debug = false))

    private fun withDevice(block: PanelDevice.(set: (String, Float) -> Unit, state: (String) -> Float) -> Unit) {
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

        runtime.screen.sleep(ScreenReason.HOME_ASSISTANT)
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

    /** #5399: Dim is one more option, the first two keep their names, and a new timeout (night mode's) leaves a panel dimming. */
    @Test fun dimIsAScreenModeAndAnIdleTimeoutKeepsIt() = withDevice { set, _ ->
        val mode = entityList().single { it.objectId == "screen_mode" }
        assertEquals(listOf("presence", "dim", "always"), ProtoMessage(mode.info().toByteArray()).strings(6))
        mode.command(ProtoMessage(ProtoWriter().fixed32(1, mode.key, true).string(2, "dim").toByteArray()))
        assertEquals("dim", prefs.screenMode)
        set("idle_timeout", 20f)
        assertEquals(20, prefs.idleOffSec)
        assertEquals("dim", prefs.screenMode)
    }

    /**
     * One day with the Panel night mode blueprint (core/blueprints): it sets a panel whose timeout is
     * the day's to the night's, and back. A panel that always stays on used to say 120 s, and slept by day from then on.
     */
    @Test fun aScreenThatStaysOnSaysZeroAndSleepsOnlyAtNightIfAsked() = withDevice { set, state ->
        fun night(day: Float, night: Float = 20f) {
            if (state("idle_timeout") == day) set("idle_timeout", night)
            if (state("idle_timeout") == night) set("idle_timeout", day)
        }
        assertEquals("a new panel stays on", "always" to 0f, prefs.screenMode to state("idle_timeout"))
        night(day = 120f)
        assertEquals("left alone", "always" to 120, prefs.screenMode to prefs.idleOffSec)
        set("idle_timeout", 20f)
        assertEquals("presence", prefs.screenMode)
        set("idle_timeout", 0f)
        assertEquals("on again by day", 0f, state("idle_timeout"), 0f)
        prefs.screenMode = "presence"; prefs.idleOffSec = 120
        night(day = 120f)
        assertEquals("one that sleeps goes on as it did", "presence" to 120f, prefs.screenMode to state("idle_timeout"))
        prefs.screenMode = "dim"; prefs.idleOffSec = 0
        night(day = 0f)
        assertEquals("dim" to 0f, prefs.screenMode to state("idle_timeout"))
    }

    /** A scene made while the screen always stays on has a 0 for it. Putting that back isn't picking "never" for the other modes. */
    @Test fun zeroWhileTheScreenAlwaysStaysOnKeepsTheTimeForLater() = withDevice { set, state ->
        prefs.screenMode = "always"; prefs.idleOffSec = 300
        set("idle_timeout", 0f)
        assertEquals("always" to 0f, prefs.screenMode to state("idle_timeout"))
        prefs.screenMode = "presence"
        assertEquals("the screen still turns off once it may", 300f, state("idle_timeout"), 0f)
        set("idle_timeout", 0f)
        assertEquals("never, while it could", "presence" to 0f, prefs.screenMode to state("idle_timeout"))
        assertEquals(0, prefs.idleOffSec)
    }

    /** A scene made while the screen never turned off, over one that always stays on: its two halves come in any order. */
    @Test fun aSceneOfAScreenThatNeverTurnsOffKeepsItOn() = withDevice { set, state ->
        val mode = entityList().single { it.objectId == "screen_mode" }
        fun presence() = mode.command(ProtoMessage(ProtoWriter().fixed32(1, mode.key, true).string(2, "presence").toByteArray()))
        for (timeFirst in listOf(true, false)) {
            prefs.screenMode = "always"; prefs.idleOffSec = 300
            if (timeFirst) { set("idle_timeout", 0f); presence() } else { presence(); set("idle_timeout", 0f) }
            assertEquals("$timeFirst", "presence" to 0f, prefs.screenMode to state("idle_timeout"))
        }
        // Much later it's a choice of its own, and the time kept for it counts.
        prefs.screenMode = "always"; prefs.idleOffSec = 300
        set("idle_timeout", 0f)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(1))
        presence()
        assertEquals("presence" to 300f, prefs.screenMode to state("idle_timeout"))
    }

    /** A scene made while the screen always stays on, over one that turns off: that one's time is there again after it. */
    @Test fun aSceneThatKeepsTheScreenOnLeavesItsTime() = withDevice { set, state ->
        fun mode(m: String) = entityList().single { it.objectId == "screen_mode" }.let { it.command(ProtoMessage(ProtoWriter().fixed32(1, it.key, true).string(2, m).toByteArray())) }
        for (timeFirst in listOf(true, false)) for (sec in listOf(0f, 120f)) {
            prefs.screenMode = "presence"; prefs.idleOffSec = 120
            if (timeFirst) { set("idle_timeout", sec); mode("always") } else { mode("always"); set("idle_timeout", sec) }
            assertEquals("$timeFirst $sec", "always" to 0f, prefs.screenMode to state("idle_timeout"))
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(1))
            mode("presence")
            assertEquals("$timeFirst $sec", "presence" to 120f, prefs.screenMode to state("idle_timeout"))
        }
    }

    /** Less than a second is none: it doesn't take the screen out of "always". */
    @Test fun aPartOfASecondIsZero() = withDevice { set, _ ->
        prefs.screenMode = "always"; prefs.idleOffSec = 300
        set("idle_timeout", 0.4f)
        assertEquals("always" to 300, prefs.screenMode to prefs.idleOffSec)
    }

    @Test fun presenceRangeKeepsToTheStepsItsRowHas() = withDevice { set, state ->
        runtime.screen.start(app)
        for ((sent, kept) in listOf(1.27f to 1.3f, 1.3f to 1.3f, 0f to 0f, 2.5f to 2.5f, 0.04f to 0f)) {
            set("presence_range", sent)
            assertEquals("$sent", kept, state("presence_range"), 0f)
        }
    }

    /** An automation may send any number in the range. */
    @Test fun maxAutoBrightnessKeepsToTheStepsItsRowHas() = withDevice { set, state ->
        for ((sent, kept) in listOf(33f to 35f, 20f to 20f, 5f to 5f, 6f to 5f, 100f to 100f)) {
            set("max_brightness", sent)
            assertEquals("$sent", kept, state("max_brightness"), 0f)
        }
    }

    /** What [block] writes to the Log. */
    private fun logged(block: () -> Unit): List<String> {
        val lines = java.util.Collections.synchronizedList(ArrayList<String>())
        val sink = EspHomeLog.sink
        EspHomeLog.sink = EspHomeLog.Sink { _, _, msg, _ -> lines += msg }
        try { block() } finally { EspHomeLog.sink = sink }
        return lines
    }

    /** Its number used to stay, though the sensor never had it. */
    @Test fun aRangeTheSensorRefusesIsNotKept() = withDevice { set, state ->
        runtime.screen.start(app)
        prefs.presenceRangeM = 1f
        rangeTakes = false
        assertEquals(listOf("Presence range from Home Assistant not taken: ${Vi5300Presence.NOT_WRITTEN}"), logged { set("presence_range", 2f) })
        assertEquals(1f, state("presence_range"), 0f)
        rangeTakes = true
        set("presence_range", 2f)
        assertEquals(2f, state("presence_range"), 0f)
    }

    @Test fun zoomOutsideItsLimitsIsNotSent() = withDevice { set, state ->
        // Its number goes from 0, for automatic, to 3: what's between 0 and 0.5 is the nearer one.
        fun refused(z: Float) = logged { set("zoom", z) }.any { it.startsWith("Zoom from Home Assistant not taken") }
        assertEquals(listOf(false, false, false), listOf(0.3f, 1.5f, 0f).map(::refused))
        assertEquals(listOf(0f, 0f, 0.5f, 0.5f), listOf(0.05f, 0.24f, 0.25f, 0.45f).map(KioskPrefs::zoomFrom))
        assertEquals("the rest as sent", listOf(0f, 0.5f, 3f, null, null), listOf(0f, 0.5f, 3f, 3.5f, Float.NaN).map(KioskPrefs::zoomFrom))
        // What an automation sends each evening, and a slider on its way, as the panel takes them one after the other.
        fun taken(from: Float, sent: List<Float>) = sent.runningFold(from) { _, z -> KioskPrefs.zoomFrom(z)!! }.drop(1)
        assertEquals("the same again changes nothing", listOf(0.5f, 0.5f, 0.5f), taken(1f, listOf(0.4f, 0.4f, 0.4f)))
        assertEquals("dragged up", listOf(0f, 0f, 0f, 0.5f, 0.5f), taken(0f, listOf(0.05f, 0.1f, 0.2f, 0.3f, 0.45f)))
        assertEquals("dragged down", listOf(0.5f, 0.5f, 0.5f, 0f, 0f), taken(0.5f, listOf(0.45f, 0.4f, 0.3f, 0.2f, 0f)))
        val row = S1Settings.model(runtime, prefs, emptyList(), deviceSettings = false, fullScreen = {}, context = app)
            .sections.single { it.id == "dashboard" }.items.filterIsInstance<SettingsItem.Text>().single { it.title == "Zoom" }
        for ((typed, why) in listOf("50" to "Pick from 0.5 to 3.", "0.01" to "Pick from 0.5 to 3.", "1.25" to null, "" to null)) {
            SettingsChange.change(row, typed) { assertEquals("typed on the panel, in Manage or through the API: $typed", why, it) }
        }
        for ((saved, used) in listOf(50f to 3f, 0.01f to 0.5f, -1f to 0f, 1.25f to 1.25f, 0f to 0f)) {
            prefs.zoom = saved
            assertEquals("saved before it had limits: $saved", used, prefs.zoom, 0f)
            assertEquals(used, state("zoom"), 0f)
        }
    }

    /** 0 (never) changes nothing on an "always" screen, which shows it already. */
    @Test fun zeroLeavesTheScreenModeAlone() = withDevice { set, state ->
        prefs.screenMode = "always"
        set("idle_timeout", 0f)
        assertEquals(0f, state("idle_timeout"), 0f)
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

    @Test fun maxAutoBrightnessIsAPercentOfTheCurvesCeiling() = withDevice { set, state ->
        assertEquals("the panel's default", 100f, state("max_brightness"), 0f)
        set("max_brightness", 20f)
        assertEquals(0.2f, prefs.maxBrightness, 1e-6f)
        assertEquals(20f, state("max_brightness"), 0f)
        set("max_brightness", 1f) // below the entity's 5 %: HA can't send it, and the panel clamps it anyway
        assertEquals(0.05f, prefs.maxBrightness, 1e-6f)
    }

    private fun slider(key: String) = S1Settings.model(runtime, prefs, emptyList(), deviceSettings = false, fullScreen = {}, context = app)
        .sections.single { it.id == "screen" }.items.filterIsInstance<SettingsItem.Slider>().singleOrNull { it.copyKey == key }

    /** The Screen page's *Max auto brightness*: Home Assistant's number, on its scale, whoever sets it, and at once. */
    @Test fun maxAutoBrightnessIsThePanelsOwnBothWays() = withDevice { set, state ->
        val sensors = app.getSystemService(SensorManager::class.java)
        val light = ShadowSensor.newInstance(Sensor.TYPE_LIGHT)
        shadowOf(sensors).addSensor(light)
        runtime.screen.start(app)
        shadowOf(sensors).sendSensorEventToListeners(SensorEventBuilder.newBuilder().setSensor(light).setValues(floatArrayOf(1000f)).setTimestamp(0).build())
        shadowOf(Looper.getMainLooper()).idle()
        val row = checkNotNull(slider("max_brightness"))
        assertEquals(listOf(5f, 100f, 5f, 100f), listOf(row.min, row.max, row.step, row.value()))
        set("max_brightness", 20f)
        assertEquals("20 %", row.shown(row.value()))
        row.save(35f) {}
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(35f, state("max_brightness"), 0f)
        assertEquals("on the screen at once, as from Home Assistant", 0.35f, runtime.screen.brightness, 1e-4f)
        assertTrue(row.visible())
        prefs.autoBrightness = false
        assertFalse("nothing for it to limit", row.visible())
    }

    /** The Screen page's *Dim to*, whose changes the panel and Manage save. */
    private fun dimRow() = checkNotNull(slider("dim_brightness"))

    /** #5399: one level, whoever sets it, and only that: a panel that isn't on Dim stays as it is. */
    @Test fun dimToIsThePanelsOwnBothWaysAndLastsBeyondARestart() {
        withDevice { set, state ->
            assertEquals("until someone picks one", 5f, state("dim_to"), 0f)
            set("dim_to", 30f)
            assertEquals("always", prefs.screenMode)
            prefs.screenMode = "dim"
            assertEquals(30f, dimRow().value(), 0f)
            dimRow().save(15f) {}
            assertEquals(15f, state("dim_to"), 0f)
            set("dim_to", 0f)
            assertEquals("Black screen", dimRow().run { shown(value()) })
            set("dim_to", 20f)
        }
        withDevice { _, state -> assertEquals("saved", 20f, state("dim_to"), 0f) }
    }

    /** A script can send any number: past the ends it's the end, between two steps the nearest, and only 0 is black. */
    @Test fun dimToStaysOnThePanelsScale() = withDevice { set, state ->
        for ((sent, kept) in listOf(80f to 50f, -5f to 0f, 12f to 10f, 13f to 15f, 1f to 5f, 0f to 0f)) {
            set("dim_to", sent)
            assertEquals("$sent", kept, state("dim_to"), 0f)
            assertEquals("$sent", kept / 100f, prefs.dimBrightness, 0f)
        }
    }

    /** From Home Assistant to the window: at once on a dimmed screen, and nothing but saved on one that's black or bright. */
    @Test fun dimToReachesADimmedScreenAtOnceAndLightsNoneUp() = withDevice { set, _ ->
        prefs.screenMode = "dim"
        prefs.idleOffSec = 5
        shadowOf(app.getSystemService(PowerManager::class.java)).setIsInteractive(true)
        val screen = runtime.screen
        val lit = mutableListOf<Float>()
        screen.start(app)
        screen.setManualBrightness(0.6f)
        screen.onBrightness = { lit += it }
        lit.clear()
        set("dim_to", 40f)
        assertEquals("bright: saved only", emptyList<Float>(), lit)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(7))
        assertTrue(screen.dimmed)
        set("dim_to", 20f)
        dimRow().save(10f) {}
        assertEquals("from Home Assistant, and from Manage", listOf(0.4f, 0.2f, 0.1f), lit)
        set("dim_to", 0f)
        assertTrue(screen.blackout)
        lit.clear()
        set("dim_to", 50f)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(7))
        assertTrue("black stays black", screen.blackout && !screen.screenOn && lit.isEmpty())
        screen.wake(ScreenReason.TOUCH)
        assertEquals(0.6f, lit.last(), 0f)
    }

    /** A scene that ends Dim: None lights a dimmed screen at once, and a level sent with it doesn't make it black. */
    @Test fun alwaysWakesADimmedScreenWhateverLevelComesWithIt() = withDevice { set, _ ->
        prefs.screenMode = "dim"
        prefs.idleOffSec = 5
        shadowOf(app.getSystemService(PowerManager::class.java)).setIsInteractive(true)
        val screen = runtime.screen
        screen.start(app)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(7))
        assertTrue(screen.dimmed)
        val mode = entityList().single { it.objectId == "screen_mode" }
        mode.command(ProtoMessage(ProtoWriter().fixed32(1, mode.key, true).string(2, "always").toByteArray()))
        set("dim_to", 0f)
        assertTrue(screen.screenOn && !screen.dimmed && !screen.blackout)
    }

    @Test fun aLevelThatIsNoNumberChangesNothing() = withDevice { set, state ->
        for (v in listOf(Float.NaN, Float.POSITIVE_INFINITY)) {
            set("dim_to", v)
            assertEquals("$v", 5f, state("dim_to"))
        }
    }
}
