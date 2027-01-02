/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.screen

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.os.PowerManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.provider.Settings as AndroidSettings
import dev.glassworks.frame.SleepMode
import dev.glassworks.platform.WindowBrightness
import dev.glassworks.shard.HomeAssistantMedia
import dev.glassworks.shard.Screensaver
import dev.glassworks.shards.IdleDisplay
import dev.glassworks.shards.IdleHost
import dev.glassworks.shards.roomLight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowPowerManager
import java.io.File
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ScreenPolicyTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    /** Android counts its boots from 7 on, and a test hold is only taken up in its own (Robolectric starts without a count). */
    @org.junit.Before fun aBootThatCounts() = bootCount(7)

    private class Settings(
        autoBrightness: Boolean = true,
        manualBrightness: Float = -1f,
        override var screenMode: String = "presence",
        override val wakeOnApproach: Boolean = true,
    ) : ScreenSettings {
        /** The saved settings the policy wrote. */
        val writes = mutableListOf<String>()
        override var autoBrightness = autoBrightness
            set(v) { writes += "autoBrightness"; field = v }
        override var manualBrightness = manualBrightness
            set(v) { writes += "manualBrightness"; field = v }
        override var idleOffSec = 120
        override val presenceRangeM = 0f
        override val minBrightness = 0.1f
        override var maxBrightness = 1f
        override var approachKeepsSaver = false
        override var dimBrightness = 0.05f
    }

    /** Counts starts and stops, and lets a test send a reading while it is started. */
    private class FakeSource : PresenceSource, LightSource {
        var starts = 0
        var stops = 0
        var presence: ((Boolean, Float) -> Unit)? = null
        override fun start(context: Context, onReading: (near: Boolean, raw: Float) -> Unit) { starts++; presence = onReading }
        var lux: ((Float) -> Unit)? = null
        override fun start(context: Context, onLux: (Float) -> Unit) { starts++; lux = onLux }
        var available = true
        override fun available(context: Context) = available
        override fun stop(context: Context) { stops++; presence = null }
    }

    private fun policy(
        presence: PresenceSource? = null,
        light: LightSource? = null,
        settings: Settings = Settings(),
        sleepMode: SleepMode = SleepMode.LOCK,
        screenButton: ScreenButtonSource? = null,
    ) = ScreenPolicy(
        presence, light, admin = Application::class.java, settings = { settings },
        logTag = "Test.Screen", wakeLockTag = "test:wake", sleepMode = sleepMode, screenButton = screenButton,
    )

    @Test fun intercomWaitsForHangupAtNormalBrightnessAndReportsTheActualScreen() {
        val settings = Settings(false, 0.4f).apply { idleOffSec = 3 }
        val screen = policy(settings = settings, sleepMode = SleepMode.BACKLIGHT_OFF)
        screen.start(context)
        val changes = mutableListOf<Boolean>()
        screen.addListener { changes += screen.screenOn }
        try {
            screen.intercom.show(true)
            advance(6_000)
            assertTrue(screen.screenOn)
            assertFalse(screen.held)
            assertEquals(0.4f, screen.brightness, 0.001f)
            screen.sleep(ScreenReason.HOME_ASSISTANT)
            screen.intercom.touched() // Mute or Hang up while the card is still up.
            advance(6_000)
            assertTrue(screen.screenOn)
            assertFalse(screen.offByRequest)
            assertFalse(changes.contains(false))
            screen.intercom.show(false)
            screen.userActivity() // A page or voice event after the call isn't a touch.
            power(true) // A late screen-on broadcast without an intervening screen-off.
            advance(2_000)
            assertTrue(screen.blackout)
            assertTrue(screen.offByRequest)
            assertEquals(false, changes.last())
        } finally { screen.stop() }
    }

    @Test fun intercomDropsWaitingOffOnWakeOrATouchAfterTheCall() {
        val screen = policy(sleepMode = SleepMode.BACKLIGHT_OFF)
        screen.start(context)
        try {
            for (cancel in listOf("wake", "touch", "on")) {
                screen.intercom.show(true)
                screen.sleep(ScreenReason.INTENT)
                if (cancel == "wake") screen.wake(ScreenReason.HOME_ASSISTANT)
                screen.intercom.show(false)
                when (cancel) {
                    "touch" -> screen.intercom.touched()
                    "on" -> screen.wake(ScreenReason.INTENT)
                }
                advance(3_000)
                assertTrue(cancel, screen.screenOn)
                assertFalse(screen.offByRequest)
            }
        } finally { screen.stop() }
    }

    @Test fun intercomScreenKeyAndSystemOffStillWorkAndWakeDoesNotReplayAnOff() {
        val button = object : ScreenButtonSource {
            lateinit var press: () -> Unit
            override fun start(onPress: () -> Unit) { press = onPress }
            override fun stop() {}
        }
        val screen = policy(settings = Settings().apply { idleOffSec = 3 }, screenButton = button)
        var keep = true
        screen.onKeepScreenOn = { keep = it }
        screen.start(context)
        try {
            screen.intercom.show(true)
            screen.sleep(ScreenReason.INTENT)
            assertTrue(keep)
            button.press()
            assertFalse(keep)
            power(false)
            assertFalse(screen.screenOn)
            button.press()
            power(true)
            advance(5_000)
            assertTrue(keep)
            screen.sleep(ScreenReason.HOME_ASSISTANT)
            power(false)
            assertFalse(screen.screenOn)
            power(true)
            screen.intercom.show(false)
            advance(2_000)
            assertTrue("no delayed off on the wake", keep)
            advance(3_000)
            assertFalse("ordinary idle restored", keep)
        } finally { screen.stop() }
    }

    @Test fun intercomStuckCardCannotHoldTheDisplayForever() {
        val screen = policy(settings = Settings().apply { idleOffSec = 3 }, sleepMode = SleepMode.BACKLIGHT_OFF)
        screen.start(context)
        try {
            screen.intercom.show(true)
            shadowOf(Looper.getMainLooper()).idle()
            org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(IntercomScreen.MAX_MS))
            screen.intercom.show(true) // A repaint of the same stuck card.
            advance(6_000)
            assertTrue(screen.blackout)
            screen.wake(ScreenReason.TOUCH)
            screen.intercom.show(false)
            screen.intercom.show(true)
            advance(6_000)
            assertTrue("next call has its own limit", screen.screenOn)
        } finally { screen.stop() }
    }

    @Test fun intercomStopForgetsTheCallAndAnyWaitingOff() {
        val screen = policy(settings = Settings().apply { idleOffSec = 5 }, sleepMode = SleepMode.BACKLIGHT_OFF)
        screen.start(context)
        screen.intercom.show(true)
        screen.sleep(ScreenReason.HOME_ASSISTANT)
        screen.stop()
        screen.start(context)
        try {
            advance(2_000)
            assertTrue(screen.screenOn)
            advance(5_000)
            assertTrue(screen.blackout)
        } finally { screen.stop() }
    }

    @Test fun screenButtonTogglesWhilePresenceStaysNearAndNewApproachesStillWake() {
        val radar = FakeSource()
        val button = object : ScreenButtonSource {
            var press: (() -> Unit)? = null
            override fun start(onPress: () -> Unit) { press = onPress }
            override fun stop() { press = null }
        }
        val screen = policy(presence = radar, sleepMode = SleepMode.BACKLIGHT_OFF, screenButton = button)
        screen.start(context)
        radar.presence!!(true, 1f)
        button.press!!()
        radar.presence!!(true, 1f)
        assertFalse(screen.screenOn)
        button.press!!()
        assertTrue(screen.screenOn)
        button.press!!()
        radar.presence!!(false, 0f)
        radar.presence!!(true, 1f)
        assertTrue(screen.screenOn)
        screen.stop()
        assertEquals(null, button.press)
    }

    @Test fun thePanelCodeTakesDownTheNightClockBeforeTheWindowAndKeepsItDown() {
        val screen = policy(sleepMode = SleepMode.BACKLIGHT_OFF)
        val dashboard = android.widget.FrameLayout(context)
        val clock = IdleHost("photos", "Photos", false, { true }, { it() }).apply {
            register(object : Screensaver {
                override fun create(context: Context, media: HomeAssistantMedia) =
                    android.widget.TextView(context).apply { text = "1:22" }
            })
        }
        // The night clock is an idle layer in the activity, below the service window.
        val display = IdleDisplay(dashboard, { clock }, 10_000L, { false })
        screen.onIdle = display::idle
        screen.start(context)
        try {
            advance(20_000)
            assertTrue(display.showing)
            // KioskService does these synchronously, before CodeOverlay.show.
            screen.stayOn(ScreenReason.PANEL_CODE, true)
            screen.wake(ScreenReason.PANEL_CODE)
            assertEquals(0, dashboard.childCount)
            advance(299_000)
            assertFalse(display.showing)
            assertEquals(0, dashboard.childCount)
            screen.stayOn(ScreenReason.PANEL_CODE, false)
            advance(20_000)
            assertTrue(display.showing)
        } finally { screen.stop() }
    }

    @Test fun aSaverNeverChangesThePowerDeadlineAndWakesResetIdleImmediately() {
        val presence = FakeSource()
        val screen = policy(presence, sleepMode = SleepMode.BACKLIGHT_OFF)
        var idle = 0L
        screen.onIdle = { idle = it }
        screen.start(context)
        try {
            advance(60_000)
            assertTrue(idle >= 60_000)
            presence.presence!!(true, 1f)
            assertEquals(0L, idle)
            presence.presence!!(false, 0f)
            advance(60_000)
            screen.voiceRunning(true)
            assertEquals(0L, idle)
            screen.voiceRunning(false)
            advance(60_000)
            screen.userActivity()
            assertEquals(0L, idle)
            advance(119_000)
            assertTrue(idle >= 119_000)
            advance(1_000)
            assertTrue(screen.blackout)
            assertEquals(0L, idle)
        } finally { screen.stop() }
    }

    private fun dims(idle: Int = 5, wakeOnApproach: Boolean = true) =
        Settings(autoBrightness = false, manualBrightness = 0.6f, screenMode = "dim", wakeOnApproach = wakeOnApproach).apply { idleOffSec = idle }

    /** #5399: the same timeout only lowers the light, and presence, a touch or a wake brings all of it back at once. */
    @Test fun dimLowersTheLightWhenNobodysThereAndWhatWakesAScreenBringsItBack() {
        val presence = FakeSource()
        val screen = policy(presence, settings = dims())
        val lit = mutableListOf<Float>()
        val keep = mutableListOf<Boolean>()
        var returns = 0
        activeAdmin()
        screen.start(context)
        screen.onBrightness = { lit += it }
        screen.onKeepScreenOn = { keep += it }
        screen.onIdleTimeout = { returns++ }
        try {
            val back = listOf<Pair<String, () -> Unit>>(
                "presence" to { presence.presence!!(true, 1f); presence.presence!!(false, 0f) },
                "the camera" to { screen.arrived() },
                "a touch" to { screen.wake(ScreenReason.TOUCH) },
                "use" to { screen.userActivity() },
                "a critical notification" to { screen.hold(ScreenReason.NOTIFICATION); screen.release(ScreenReason.NOTIFICATION) },
            )
            for ((n, b) in back.withIndex()) {
                advance(6_000)
                assertTrue(b.first, screen.dimmed)
                assertTrue("lit all the while", screen.screenOn)
                assertFalse(screen.blackout)
                assertEquals(0.05f, lit.last(), 0f)
                assertEquals("back to the dashboard once", n + 1, returns)
                b.second()
                assertFalse(b.first, screen.dimmed)
                assertEquals(b.first, 0.6f, lit.last(), 0f)
            }
            advance(3_600_000)
            assertTrue(screen.dimmed)
            assertFalse("the display never goes off", lockedNow() || false in keep)
        } finally { screen.stop() }
    }

    /** As with a screen that's off: what only keeps a lit one on (Home Assistant away at night) doesn't light up the room. */
    @Test fun dimmedWhatWouldNotWakeAScreenLeavesItDimmed() {
        val presence = FakeSource()
        val screen = policy(presence, settings = dims(wakeOnApproach = false))
        screen.start(context)
        try {
            advance(6_000)
            assertTrue(screen.dimmed)
            presence.presence!!(true, 1f)
            advance(3_000)
            screen.stayOn(ScreenReason.NOT_READY, true)
            advance(60_000)
            screen.setManualBrightness(0.8f)
            assertTrue(screen.dimmed)
            var window = -1f
            screen.onBrightness = { window = it }
            assertEquals(0.05f, window, 0f)
            screen.wake(ScreenReason.TOUCH)
            assertEquals(0.8f, window, 0f)
        } finally { screen.stop() }
    }

    @Test fun someoneNearOrAPausedTimeoutNeverDims() {
        val presence = FakeSource()
        val screen = policy(presence, settings = dims())
        screen.start(context)
        try {
            presence.presence!!(true, 1f)
            advance(60_000)
            assertFalse(screen.dimmed)
            screen.stayOn(ScreenReason.VIDEO, true)
            presence.presence!!(false, 0f)
            advance(60_000)
            assertFalse(screen.dimmed)
            screen.stayOn(ScreenReason.VIDEO, false)
            advance(6_000)
            assertTrue(screen.dimmed)
        } finally { screen.stop() }
    }

    /** Auto brightness goes on underneath, and nothing makes Dim brighter than the screen was. */
    @Test fun dimWithAutoBrightnessComesBackToTheRoomAndIsNeverBrighterThanTheScreenWas() {
        val light = FakeSource()
        val settings = Settings(screenMode = "dim").apply { idleOffSec = 5; dimBrightness = 0.3f }
        val screen = policy(light = light, settings = settings)
        var window = -1f
        screen.onBrightness = { window = it }
        screen.start(context)
        try {
            light.lux!!(999f)
            advance(6_000)
            assertEquals(0.3f, window, 0f)
            light.lux!!(0f)
            assertEquals("a dark room's is lower", 0.1f, window, 0.001f)
            light.lux!!(999f)
            assertEquals(0.3f, window, 0f)
            screen.wake(ScreenReason.TOUCH)
            assertEquals("at once, no easing", 1f, window, 0.001f)
            screen.setManualBrightness(0.08f)
            advance(6_000)
            assertTrue(screen.dimmed)
            assertEquals(0.08f, window, 0f)
        } finally { screen.stop() }
    }

    /** A sensor reports about once a second all night: the window hears only of a level it doesn't have. */
    @Test fun whileDimmedTheWindowHearsOnlyOfAnotherBrightness() {
        val light = FakeSource()
        val screen = policy(light = light, settings = Settings(screenMode = "dim").apply { idleOffSec = 5; dimBrightness = 0.2f })
        screen.start(context)
        try {
            light.lux!!(500f)
            advance(6_000)
            assertTrue(screen.dimmed)
            val lit = mutableListOf<Float>()
            screen.onBrightness = { lit += it }
            lit.clear()
            for (lux in listOf(400f, 700f, 300f, 999f)) { light.lux!!(lux); advance(1_000) }
            assertEquals(emptyList<Float>(), lit)
            repeat(3) { light.lux!!(0f); advance(1_000) }
            assertEquals("darker than Dim: once", listOf(0.1f), lit)
            light.lux!!(999f)
            assertEquals(listOf(0.1f, 0.2f), lit)
            screen.wake(ScreenReason.TOUCH)
            assertEquals("and the room's newest level after", 1f, lit.last(), 0.001f)
        } finally { screen.stop() }
    }

    /** No brightness of the panel's own: Dim lies under Android's, never over it, and gives the window back to it. */
    @Test fun dimWhileFollowingAndroidsOwnBrightness() {
        val settings = Settings(autoBrightness = false, screenMode = "dim").apply { idleOffSec = 5; dimBrightness = 0.2f }
        val screen = policy(settings = settings)
        fun android(level: Int) = android.provider.Settings.System.putInt(context.contentResolver, android.provider.Settings.System.SCREEN_BRIGHTNESS, level)
        android(204)
        var window = Float.NaN
        screen.start(context)
        screen.onBrightness = { window = it }
        try {
            assertEquals("Android's", -1f, window, 0f)
            advance(6_000)
            assertTrue(screen.dimmed)
            assertEquals(0.2f, window, 0f)
            android(26)
            advance(1_000)
            assertEquals("Android's is lower now", 26 / 255f, window, 0.001f)
            screen.wake(ScreenReason.TOUCH)
            assertEquals(-1f, window, 0f)
        } finally { screen.stop() }
    }

    /** The Shelly XL's side button (#5399): on a dimmed screen the first press wakes, as every key does, and the next turns it off. */
    @Test fun theScreenButtonWakesADimmedScreenFirst() {
        val button = object : ScreenButtonSource {
            lateinit var press: () -> Unit
            override fun start(onPress: () -> Unit) { press = onPress }
            override fun stop() {}
        }
        for (level in listOf(0.05f, 0f)) {
            val screen = policy(settings = dims().apply { dimBrightness = level }, screenButton = button)
            var keep = true
            screen.onKeepScreenOn = { keep = it }
            screen.start(context)
            try {
                advance(6_000)
                assertEquals("$level", level > 0f, screen.dimmed)
                assertEquals("$level", level == 0f, screen.blackout)
                button.press()
                assertFalse(screen.dimmed || screen.blackout)
                assertTrue(screen.screenOn && keep)
                assertFalse(screen.offByRequest)
                button.press()
                assertTrue(screen.offByRequest)
                assertFalse(keep)
            } finally { screen.stop() }
        }
    }

    /** Dim's lowest step is the Mirror's own sleep on any panel: display on, black over the page, and any wake ends it. */
    @Test fun dimAtItsLowestStepIsBlackWithTheDisplayOn() {
        val presence = FakeSource()
        val settings = dims().apply { dimBrightness = 0f }
        val screen = policy(presence, settings = settings)
        activeAdmin()
        screen.start(context)
        var black = false
        var window = -1f
        screen.onBlackout = { black = it }
        screen.onBrightness = { window = it }
        try {
            advance(6_000)
            assertTrue(screen.blackout && black)
            assertFalse(screen.screenOn)
            assertFalse(lockedNow())
            // Android 11 and later ignore less than the device's minimum, and would light the black at the system's own.
            assertEquals(WindowBrightness.least(context).takeIf { it > 0.001f } ?: 0f, window, 0f)
            presence.presence!!(true, 1f)
            assertFalse(screen.blackout || black)
            assertEquals(0.6f, window, 0f)
            presence.presence!!(false, 0f)
            advance(6_000)
            assertTrue(screen.blackout)
            settings.screenMode = "presence"
            advance(2_000)
            assertTrue("Home Assistant went back to Off: now the display does", lockedNow())
        } finally { screen.stop() }
    }

    /** Another level (Home Assistant's *Dim to*): a dimmed screen has it at once, any other only from its next dim on. */
    @Test fun aNewDimLevelReachesOnlyADimmedScreen() {
        val settings = dims()
        val screen = policy(settings = settings)
        val lit = mutableListOf<Float>()
        fun level(v: Float) { settings.dimBrightness = v; lit.clear(); screen.refreshDim() }
        screen.start(context)
        screen.onBrightness = { lit += it }
        try {
            level(0.3f)
            assertEquals("bright", emptyList<Float>(), lit)
            advance(6_000)
            assertTrue(screen.dimmed)
            level(0.2f)
            assertEquals(listOf(0.2f), lit)
            level(0.2f)
            assertEquals("the same again", emptyList<Float>(), lit)
            level(0f)
            assertTrue("its lowest step", screen.blackout && !screen.dimmed)
            level(0.4f)
            advance(6_000)
            assertTrue("black is off: nothing lights it up", screen.blackout && !screen.screenOn && lit.isEmpty())
            screen.wake(ScreenReason.TOUCH)
            assertEquals(0.6f, lit.last(), 0f)
            advance(6_000)
            assertEquals("the next dim", 0.4f, lit.last(), 0f)
            screen.sleep(ScreenReason.HOME_ASSISTANT)
            power(false)
            level(0.1f)
            advance(6_000)
            assertFalse("off stays off", screen.screenOn || screen.dimmed)
        } finally { power(true); screen.stop() }
    }

    /** Home Assistant can change the mode and the level in one go, with the screen still dimmed from before. */
    @Test fun aNewDimLevelLeavesAScreenThatStoppedDimmingAlone() {
        val settings = dims()
        val screen = policy(settings = settings)
        val lit = mutableListOf<Float>()
        fun dimmed() {
            settings.screenMode = "dim"
            settings.idleOffSec = 5
            settings.dimBrightness = 0.05f
            screen.wake(ScreenReason.TOUCH)
            advance(6_000)
            assertTrue(screen.dimmed)
            lit.clear()
        }
        fun level(v: Float) { settings.dimBrightness = v; screen.refreshDim() }
        screen.start(context)
        screen.onBrightness = { lit += it }
        try {
            dimmed()
            settings.screenMode = "always"
            level(0f)
            assertFalse("None never goes black", screen.blackout)
            advance(2_000)
            assertTrue("and comes back by itself", screen.screenOn && !screen.dimmed && !screen.blackout)
            dimmed()
            settings.idleOffSec = 0
            level(0f)
            assertFalse("a time of 0 is None too", screen.blackout)
            dimmed()
            settings.screenMode = "presence" // no device admin here: the screen waits for Android's own timeout
            level(0.4f)
            advance(3_000)
            level(0.4f)
            screen.setManualBrightness(0.7f)
            assertTrue("on its way off it doesn't light up: $lit", screen.dimmed && lit.none { it > 0.05f })
        } finally { screen.stop() }
    }

    /** The Mirror's Off is its backlight, so its Dim stops where the screen can still be seen. */
    @Test fun onAScreenThatSleepsByItsBacklightDimStaysVisible() {
        val settings = dims().apply { dimBrightness = 0f }
        val screen = policy(settings = settings, sleepMode = SleepMode.BACKLIGHT_OFF)
        var window = -1f
        screen.onBrightness = { window = it }
        screen.start(context)
        try {
            advance(6_000)
            assertTrue(screen.dimmed)
            assertFalse(screen.blackout)
            assertEquals(ScreenPolicy.VISIBLE_FLOOR, window, 0f)
            settings.screenMode = "presence"
            advance(2_000)
            assertTrue(screen.blackout)
            assertFalse(screen.dimmed)
        } finally { screen.stop() }
    }

    @Test fun aDimmedScreenTurnsOffWhenAskedAndComesBackAtItsNormalBrightness() {
        val screen = policy(settings = dims())
        activeAdmin()
        var window = -1f
        screen.onBrightness = { window = it }
        screen.start(context)
        try {
            advance(6_000)
            screen.sleep(ScreenReason.HOME_ASSISTANT)
            assertTrue(lockedNow())
            power(false)
            assertFalse(screen.dimmed)
            assertTrue(screen.offByRequest)
            screen.wake(ScreenReason.HOME_ASSISTANT)
            power(true)
            assertEquals(0.6f, window, 0f)
        } finally { screen.stop() }
    }

    @Test fun noLongerDimmingBringsTheLightBack() {
        for (change in listOf<(Settings) -> Unit>({ it.screenMode = "always" }, { it.idleOffSec = 0 })) {
            val settings = dims()
            val screen = policy(settings = settings)
            screen.start(context)
            try {
                advance(6_000)
                assertTrue(screen.dimmed)
                change(settings)
                advance(1_000)
                assertFalse(screen.dimmed)
                advance(60_000)
                assertFalse(screen.dimmed)
            } finally { screen.stop() }
        }
    }

    /** The screensaver keeps its own time: up before the screen dims, or after. */
    @Test fun theScreensaverStaysUpDimmedAndCanStartOnADimmedScreen() {
        val presence = FakeSource()
        val settings = dims(idle = 5)
        val screen = policy(presence, settings = settings)
        var idle = 0L
        screen.onIdle = { idle = it }
        screen.start(context)
        try {
            advance(60_000)
            assertTrue(screen.dimmed)
            assertTrue("$idle", idle >= 59_000)
            screen.saverShowing = { idle >= 10_000 }
            settings.approachKeepsSaver = true
            presence.presence!!(true, 1f)
            assertFalse(screen.dimmed)
            assertTrue("whoever walks up finds it, at full light", screen.saverShowing())
            advance(20_000)
            assertFalse(screen.dimmed)
            presence.presence!!(false, 0f)
            advance(7_000)
            assertTrue(screen.dimmed)
            screen.wake(ScreenReason.TOUCH)
            assertEquals(0L, idle)
        } finally { screen.stop() }
    }

    @Test fun alwaysOnReportsIdleOnlyToAnInstalledListenerAndExplicitSleepStillWins() {
        val screen = policy(settings = Settings(screenMode = "always"), sleepMode = SleepMode.BACKLIGHT_OFF)
        var idle = 0L
        screen.start(context)
        try {
            advance(60_000)
            screen.onIdle = { idle = it }
            advance(120_000)
            assertTrue(idle >= 120_000)
            assertTrue(screen.screenOn)
            screen.sleep(ScreenReason.shard("manual"))
            assertEquals(0L, idle)
            assertTrue(screen.blackout)
        } finally { screen.stop() }
    }

    /** #2929: with the screen not following presence, someone walking past neither ends nor puts off the screensaver. */
    @Test fun inAlwaysPresenceLeavesTheScreensaverAlone() {
        val presence = FakeSource()
        val screen = policy(presence, settings = Settings(screenMode = "always"))
        var idle = 0L
        var ends = 0
        screen.onIdle = { idle = it; if (it == 0L) ends++ }
        screen.start(context)
        try {
            advance(60_000)
            ends = 0
            presence.presence!!(true, 1f)
            screen.arrived()
            advance(10_000)
            assertEquals("nothing ended the idle period", 0, ends)
            assertTrue("near doesn't hold it back", idle >= 70_000)
            assertTrue("presence is still reported", screen.near)
            screen.userActivity()
            assertEquals("a touch still ends it", 1, ends)
        } finally { screen.stop() }
    }

    /** A policy whose screensaver is due after a minute, as Core's own display has it, and stays when someone walks up. */
    private class Kept(val screen: ScreenPolicy) {
        var showing = false
        /** What the panel showed as its black lifted. */
        val lit = mutableListOf<String>()
        val idle: (Long) -> Unit = { showing = it >= 60_000 }
        init {
            screen.saverShowing = { showing }
            screen.onIdle = idle
            screen.onBlackout = { if (!it) lit += if (showing) "screensaver" else "dashboard" }
            lit.clear() // it says how it is as it's set
        }
    }

    @Test fun someoneWalkingUpKeepsAScreensaverThatStaysAndTheScreenOn() {
        val presence = FakeSource()
        val screen = policy(presence, settings = Settings().apply { approachKeepsSaver = true }, sleepMode = SleepMode.BACKLIGHT_OFF)
        val saver = Kept(screen)
        screen.start(context)
        try {
            presence.presence!!(true, 1f)
            advance(100_000)
            assertFalse("it doesn't start on someone reading the dashboard", saver.showing)
            presence.presence!!(false, 0f)
            advance(61_000)
            assertTrue(saver.showing)
            presence.presence!!(true, 1f)
            screen.arrived()
            advance(300_000)
            assertTrue("it stays for as long as they're near", saver.showing)
            assertTrue("and the screen with it", screen.screenOn)
            presence.presence!!(false, 0f)
            advance(118_000)
            assertTrue("the idle timeout counts from when they left", screen.screenOn)
            advance(3_000)
            assertFalse(screen.screenOn)
        } finally { screen.stop() }
    }

    @Test fun walkingUpToADarkPanelLightsTheScreensaverAndATouchOpensTheDashboard() {
        val presence = FakeSource()
        val screen = policy(presence, settings = Settings().apply { approachKeepsSaver = true }, sleepMode = SleepMode.BACKLIGHT_OFF)
        val saver = Kept(screen)
        screen.start(context)
        try {
            advance(125_000)
            assertFalse(screen.screenOn)
            presence.presence!!(true, 1f)
            assertTrue(screen.screenOn)
            assertEquals("no dashboard in between", listOf("screensaver"), saver.lit)
            advance(200_000)
            assertTrue(saver.showing)
            screen.userActivity()
            assertFalse(saver.showing)
            advance(200_000)
            assertFalse("near, they go on with the dashboard", saver.showing)
            presence.presence!!(false, 0f)
            advance(125_000)
            screen.wake(ScreenReason.HOME_ASSISTANT)
            assertEquals("another wake opens the dashboard", listOf("screensaver", "dashboard"), saver.lit)
        } finally { screen.stop() }
    }

    /** A screen that locks takes the dashboard's activity down with it: its screensaver is there again only once that is back. */
    @Test fun afterALockTheScreensaverIsBackWithTheActivity() {
        val presence = FakeSource()
        val screen = policy(presence, settings = Settings().apply { approachKeepsSaver = true })
        val saver = Kept(screen)
        screen.start(context)
        try {
            advance(125_000)
            screen.onIdle = null
            saver.showing = false
            power(false)
            assertFalse(screen.screenOn)
            presence.presence!!(true, 1f)
            power(true)
            // The camera sees them too, and the sensor loses them for a moment.
            screen.arrived()
            presence.presence!!(false, 0f)
            presence.presence!!(true, 1f)
            advance(3_000)
            screen.onIdle = saver.idle
            assertTrue("at once", saver.showing)
            // Android's word of the sleep before comes only now.
            context.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(saver.showing)
            power(true)
            advance(10_000)
            assertTrue(saver.showing)
        } finally { screen.stop() }
    }

    /**
     * A display that lights up shows the window's last frame first. On a device where only Android's own timeout turns it off
     * that frame was the dashboard, for a tenth of a second. Every frame from the idle timeout on is the screensaver or black.
     */
    @Test fun aDisplayAndroidTurnsOffNeverKeepsTheDashboardAsItsLastFrame() {
        val presence = FakeSource()
        val screen = policy(presence, settings = Settings().apply { approachKeepsSaver = true })
        val saver = Kept(screen)
        val seen = mutableListOf<String>()
        var dark = false
        fun frame() { seen += if (dark) "black" else if (saver.showing) "screensaver" else "dashboard" }
        screen.onDarkPage = { dark = it; frame() }
        var keepOn = true
        screen.onKeepScreenOn = { keepOn = it }
        screen.start(context)
        try {
            seen.clear()
            advance(130_000)
            assertTrue("it waits for Android with the screensaver up", saver.showing && !keepOn)
            presence.presence!!(true, 1f)
            advance(200_000)
            assertTrue("and stays for who comes by then", saver.showing && keepOn)
            presence.presence!!(false, 0f)
            advance(125_000)
            frame()
            // Off: the activity pauses, and takes its screensaver along.
            shadowOf(context.getSystemService(Context.POWER_SERVICE) as PowerManager).setIsInteractive(false)
            screen.darkenPage()
            screen.onIdle = null
            saver.showing = false
            frame()
            power(false)
            presence.presence!!(true, 1f)
            assertTrue("still black: the activity isn't back", dark)
            power(true)
            assertTrue(dark)
            screen.onIdle = saver.idle
            screen.pageInFront()
            assertFalse(dark)
            assertEquals(listOf("screensaver", "black", "black", "screensaver"), seen)
        } finally { screen.stop() }
    }

    /** Android tells of a sleep only once the wake before it is through, so that one's word can come with the display off again. */
    @Test fun lateWordOfAWakeDoesNotUncoverTheDashboardAsTheDisplayGoesOff() {
        val presence = FakeSource()
        val screen = policy(presence, settings = Settings().apply { approachKeepsSaver = true })
        val saver = Kept(screen)
        var dark = false
        screen.onDarkPage = { dark = it }
        screen.start(context)
        fun late(action: String) {
            context.sendBroadcast(Intent(action))
            shadowOf(Looper.getMainLooper()).idle()
        }
        try {
            advance(130_000)
            assertTrue(saver.showing)
            shadowOf(context.getSystemService(Context.POWER_SERVICE) as PowerManager).setIsInteractive(false)
            screen.darkenPage()
            screen.onIdle = null
            saver.showing = false
            late(Intent.ACTION_SCREEN_ON)
            assertTrue("the display is off", dark)
            late(Intent.ACTION_SCREEN_OFF)
            advance(5_000)
            assertTrue(dark)
            power(true)
            assertFalse("lit again, by the power key", dark)
        } finally { screen.stop() }
    }

    /**
     * The display goes off [afterMs] into an idle panel, and ticks come before the activity pauses. They take the screensaver
     * down, so the black comes first: [then] is what else happens in between.
     */
    private fun goesOffBeforeThePause(afterMs: Long, then: (ScreenPolicy) -> Unit = {}) {
        val screen = policy(FakeSource(), settings = Settings().apply { approachKeepsSaver = true })
        val saver = Kept(screen)
        val seen = mutableListOf<String>()
        var dark = false
        fun frame() { seen += if (dark) "black" else if (saver.showing) "screensaver" else "dashboard" }
        screen.onDarkPage = { dark = it; frame() }
        screen.start(context)
        try {
            advance(afterMs)
            assertTrue(saver.showing)
            seen.clear()
            screen.onIdle = { saver.idle(it); frame() }
            shadowOf(context.getSystemService(Context.POWER_SERVICE) as PowerManager).setIsInteractive(false)
            then(screen)
            advance(3_000)
            assertTrue(seen.isNotEmpty() && dark)
            assertFalse("$seen", "dashboard" in seen)
            power(false)
            assertTrue(dark)
            power(true)
            assertFalse(dark)
        } finally { screen.stop() }
    }

    @Test fun aTickAsTheDisplayGoesOffCoversTheDashboardFirst() = goesOffBeforeThePause(130_000)

    /** The power key, with the panel still held on. */
    @Test fun aTickAfterThePowerKeyCoversTheDashboardFirst() = goesOffBeforeThePause(70_000)

    @Test fun aTickAfterLateWordOfAWakeCoversTheDashboardFirst() = goesOffBeforeThePause(130_000) {
        context.sendBroadcast(Intent(Intent.ACTION_SCREEN_ON))
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** Someone comes between the two: a panel that took itself for lit wouldn't wake for them. */
    @Test fun lateWordOfAWakeDoesNotCountADarkDisplayAsLit() {
        val screen = policy(FakeSource())
        screen.start(context)
        try {
            power(false)
            context.sendBroadcast(Intent(Intent.ACTION_SCREEN_ON))
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(screen.screenOn)
            power(true)
            assertTrue(screen.screenOn)
        } finally { screen.stop() }
    }

    /** Its delay is longer than the idle timeout, so it's up early, as the display is about to go off, when someone comes. */
    @Test fun aScreensaverUpEarlyStaysForWhoComesAndAsTheyLeave() {
        val presence = FakeSource()
        val screen = policy(presence, settings = Settings().apply { approachKeepsSaver = true; idleOffSec = 30 })
        val saver = Kept(screen)
        var keepOn = true
        screen.onKeepScreenOn = { keepOn = it }
        screen.start(context)
        try {
            advance(35_000)
            assertTrue("it waits for Android", saver.showing && !keepOn)
            presence.presence!!(true, 1f)
            repeat(5) {
                advance(1_000)
                assertTrue("near, second $it", saver.showing && keepOn)
            }
            presence.presence!!(false, 0f)
            repeat(20) {
                advance(1_000)
                assertTrue("gone, second $it", saver.showing && keepOn)
            }
            advance(15_000)
            assertTrue("30 s after they left", saver.showing && !keepOn)
            screen.userActivity()
            assertFalse(saver.showing)
        } finally { screen.stop() }
    }

    /** The same for a screensaver that wasn't up, or that something took down while Android's timeout ran. */
    @Test fun theScreensaverComesUpAsTheDisplayIsAboutToGoOff() {
        val presence = FakeSource()
        val screen = policy(presence, settings = Settings().apply { approachKeepsSaver = true })
        val saver = Kept(screen)
        // It waits longer than the idle timeout, and not at all once it's due.
        screen.onIdle = { saver.showing = it >= 600_000 }
        var keepOn = true
        screen.onKeepScreenOn = { keepOn = it }
        screen.start(context)
        try {
            advance(115_000)
            assertFalse(saver.showing)
            advance(10_000)
            assertTrue(saver.showing && !keepOn)
            saver.showing = false
            advance(2_000)
            assertTrue("a page that loaded again took it down", saver.showing)
            screen.voiceRunning(true)
            advance(2_000)
            assertFalse("not over somebody who talks", saver.showing)
            screen.voiceRunning(false)
            screen.userActivity()
            assertTrue(keepOn)
            advance(5_000)
            assertFalse("a touch has the dashboard", saver.showing)
            screen.sleep(ScreenReason.HOME_ASSISTANT)
            presence.presence!!(true, 1f)
            advance(5_000)
            assertFalse("turned off by Home Assistant, it goes off all the same", keepOn)
        } finally { screen.stop() }
    }

    /** Another window is in front, so the activity doesn't come back, and something ends the arrival or its clock. */
    @Test fun aLitDisplayIsNeverLeftBlack() {
        val ends = listOf<Pair<String, (ScreenPolicy, Settings) -> Unit>>(
            "something keeps the screen on" to { s, _ -> s.stayOn(ScreenReason.SETUP, true) },
            "a touch" to { s, _ -> s.userActivity() },
            "the mode is always now" to { _, set -> set.screenMode = "always" },
            "Android's word of the sleep before comes late" to { _, _ -> context.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF)) },
        )
        for ((why, end) in ends) {
            val presence = FakeSource()
            val settings = Settings().apply { approachKeepsSaver = true }
            val screen = policy(presence, settings = settings)
            var dark = false
            screen.onDarkPage = { dark = it }
            screen.start(context)
            try {
                power(false)
                assertTrue(dark)
                presence.presence!!(true, 1f)
                power(true)
                assertTrue(dark)
                end(screen, settings)
                shadowOf(Looper.getMainLooper()).idle()
                advance(7_000)
                assertFalse(why, dark)
            } finally { screen.stop() }
        }
    }

    @Test fun theBlackOverAPageThatIsOffAlwaysLifts() {
        val presence = FakeSource()
        val settings = Settings().apply { approachKeepsSaver = true }
        val screen = policy(presence, settings = settings)
        val saver = Kept(screen)
        var dark = false
        screen.onDarkPage = { dark = it }
        fun off() {
            presence.presence!!(false, 0f)
            screen.onIdle = null
            saver.showing = false
            power(false)
            assertTrue(dark)
        }
        screen.start(context)
        try {
            off()
            power(true)
            assertFalse("the power key", dark)
            off()
            screen.wake(ScreenReason.HOME_ASSISTANT)
            assertFalse(dark)
            power(true)
            off()
            presence.presence!!(true, 1f)
            power(true)
            advance(10_000)
            assertFalse("another app is in front, or the screensaver doesn't come", dark)
            settings.approachKeepsSaver = false
            power(false)
            assertFalse("not for who finds the dashboard", dark)
        } finally { screen.stop() }
    }

    @Test fun anArrivalEndsWithoutTheScreensaverToo() {
        val presence = FakeSource()
        val screen = policy(presence, settings = Settings().apply { approachKeepsSaver = true })
        val saver = Kept(screen)
        fun lockedThenNear() {
            presence.presence!!(false, 0f)
            advance(125_000)
            screen.onIdle = null
            saver.showing = false
            power(false)
            presence.presence!!(true, 1f)
            assertTrue(screen.arriving)
        }
        screen.start(context)
        try {
            // Android's settings were in front: the dashboard comes back much later, for someone who has been using them.
            lockedThenNear()
            power(true)
            presence.presence!!(false, 0f)
            advance(20_000)
            assertFalse(screen.arriving)
            screen.onIdle = saver.idle
            advance(2_000)
            assertFalse("not at once", saver.showing)
            // The power key turned it off again before the dashboard was back, and then on.
            lockedThenNear()
            power(true)
            power(false)
            assertFalse(screen.arriving)
            power(true)
            screen.onIdle = saver.idle
            advance(2_000)
            assertFalse("the key opens the dashboard", saver.showing)
            // Something holds the screen for itself meanwhile.
            lockedThenNear()
            screen.stayOn(ScreenReason.SETUP, true)
            assertFalse(screen.arriving)
            screen.stayOn(ScreenReason.SETUP, false)
        } finally { screen.stop() }
    }

    @Test fun aPanelThatWentDarkSoonAfterItsLastTouchLightsTheScreensaverToo() {
        val presence = FakeSource()
        val screen = policy(presence, settings = Settings().apply { approachKeepsSaver = true }, sleepMode = SleepMode.BACKLIGHT_OFF)
        val saver = Kept(screen)
        screen.start(context)
        try {
            var ends = 0
            screen.onIdleTimeout = { ends++ }
            screen.userActivity()
            screen.sleep(ScreenReason.HOME_ASSISTANT)
            advance(5_000)
            presence.presence!!(true, 1f)
            assertEquals(listOf("screensaver"), saver.lit)
            advance(30_000)
            assertTrue(saver.showing)
            presence.presence!!(false, 0f)
            advance(125_000)
            assertFalse(screen.screenOn)
            presence.presence!!(true, 1f)
            presence.presence!!(false, 0f)
            advance(125_000)
            assertEquals("each time it goes off, the dashboard goes back to its start", 2, ends)
        } finally { screen.stop() }
    }

    /**
     * #2929: a screen that starts following presence counts its idle timeout from that moment, so a screensaver that has
     * been up longer than the timeout keeps showing for the whole timeout instead of going dark on the next tick.
     */
    @Test fun turningPresenceOnCountsTheIdleTimeoutFromThen() {
        val settings = Settings(screenMode = "always")
        val screen = policy(settings = settings, sleepMode = SleepMode.BACKLIGHT_OFF)
        var idle = 0L
        screen.onIdle = { idle = it }
        screen.start(context)
        try {
            advance(300_000)
            settings.screenMode = "presence"
            advance(119_000)
            assertFalse("not off before the timeout", screen.blackout)
            assertTrue("the screensaver kept its time", idle >= 419_000)
            advance(2_000)
            assertTrue("off after the timeout", screen.blackout)
        } finally { screen.stop() }
    }

    private fun advance(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    /** The display goes on or off, as Android does it and says so. */
    private fun power(on: Boolean) {
        shadowOf(context.getSystemService(PowerManager::class.java)).setIsInteractive(on)
        context.sendBroadcast(Intent(if (on) Intent.ACTION_SCREEN_ON else Intent.ACTION_SCREEN_OFF))
        shadowOf(Looper.getMainLooper()).idle()
    }

    private val holdFile get() = File(context.noBackupFilesDir, "test_hold")

    /** The app's process dies (a force-stop): nothing of it runs on, and its files stay. */
    private fun kill(screen: ScreenPolicy) {
        val saved = holdFile.takeIf { it.exists() }?.readText()
        screen.stop()
        saved?.let(holdFile::writeText)
    }

    private fun testHoldLog() = ShadowLog.getLogsForTag("Test.Screen").map { it.msg }.filter { it.startsWith("test hold") }

    /**
     * Someone walks up to a screen that is off, with [settings]. Returns whether it woke, and checks that presence is
     * reported either way: `near`, and a change for the listeners that send the `presence` binary_sensor.
     */
    private fun approachToAScreenThatIsOff(settings: Settings): Boolean {
        ShadowLog.clear()
        val presence = FakeSource()
        val screen = policy(presence = presence, settings = settings)
        screen.start(context)
        screen.sleep(ScreenReason.HOME_ASSISTANT)
        shadowOf(context.getSystemService(PowerManager::class.java)).setIsInteractive(false)
        context.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        advance(10)
        assertFalse(screen.screenOn)
        var changes = 0
        screen.addListener { changes++ }

        presence.presence!!(true, 1f)

        assertTrue("presence is near", screen.near)
        assertEquals("presence is reported", 1, changes)
        val woke = ShadowLog.getLogsForTag("Test.Screen").any { it.msg == "wake (approach)" }
        screen.stop()
        return woke
    }

    /** #1922: someone arrives at one presence source while another already reads near (a phone's stuck proximity sensor). */
    private fun arrivalAtAScreenThatIsOff(settings: Settings): Boolean {
        ShadowLog.clear()
        val presence = FakeSource()
        val screen = policy(presence = presence, settings = settings)
        screen.start(context)
        presence.presence!!(true, 0f) // the proximity sensor reads near
        screen.sleep(ScreenReason.HOME_ASSISTANT)
        shadowOf(context.getSystemService(PowerManager::class.java)).setIsInteractive(false)
        context.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        advance(10)
        assertFalse(screen.screenOn)
        ShadowLog.clear()

        screen.arrived()

        val woke = ShadowLog.getLogsForTag("Test.Screen").any { it.msg == "wake (approach)" }
        screen.stop()
        return woke
    }

    @Test fun anArrivalWhilePresenceIsAlreadyNearWakesLikeAnApproach() {
        assertTrue(arrivalAtAScreenThatIsOff(Settings(screenMode = "presence")))
        assertFalse("not in always (#601)", arrivalAtAScreenThatIsOff(Settings(screenMode = "always")))
        assertFalse(arrivalAtAScreenThatIsOff(Settings(screenMode = "presence", wakeOnApproach = false)))
    }

    @Test fun anArrivalBeforeStartDoesNothing() {
        ShadowLog.clear()
        policy(presence = FakeSource(), settings = Settings(screenMode = "presence")).arrived()
        assertTrue(ShadowLog.getLogsForTag("Test.Screen").none { it.msg == "wake (approach)" })
    }

    /** #601: the Mirror's camera turned on a screen Home Assistant had turned off, in "always". */
    @Test fun alwaysDoesNotWakeOnApproachAndStillReportsPresence() {
        assertFalse(approachToAScreenThatIsOff(Settings(screenMode = "always")))
    }

    @Config(sdk = [27, 34])
    @Test fun alwaysHoldsAnAlreadyLitScreenPastAndroidTimeoutAndReleasesForIdle() {
        val settings = Settings(screenMode = "always")
        val screen = policy(settings = settings)
        screen.start(context)
        advance(1_000)
        val lock = ShadowPowerManager.getLatestWakeLock()
        assertTrue("start without a wake still acquires a lock", lock?.isHeld == true)
        val held = shadowOf(lock).timesHeld
        advance(ScreenPolicy.AWAKE_MAX_MS + 1_000)
        assertTrue(lock.isHeld)
        assertTrue("renewed beyond the lock timeout", shadowOf(lock).timesHeld > held)
        screen.userActivity()
        settings.screenMode = "presence"
        advance(121_000)
        assertFalse(lock.isHeld)
        screen.stop()
    }

    @Config(sdk = [27, 34])
    @Test fun alwaysRespectsExplicitSleepUntilAndroidReportsTheNextWake() {
        activeAdmin()
        val screen = policy(settings = Settings(screenMode = "always"))
        screen.start(context)
        screen.wake(ScreenReason.shard("test"))
        val lock = ShadowPowerManager.getLatestWakeLock()
        screen.sleep(ScreenReason.HOME_ASSISTANT)
        advance(2_000)
        assertFalse("do not race lockNow before SCREEN_OFF", lock.isHeld)
        val power = shadowOf(context.getSystemService(PowerManager::class.java))
        power.setIsInteractive(false)
        context.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        advance(2_000)
        assertFalse(lock.isHeld)
        power.setIsInteractive(true)
        context.sendBroadcast(Intent(Intent.ACTION_SCREEN_ON))
        advance(2_000)
        assertTrue("a system wake without a Glassworks wake request also needs a hold", lock.isHeld)
        screen.stop()
        assertFalse(lock.isHeld)
    }

    @Config(sdk = [27, 34])
    @Test fun alwaysDoesNotWakeAnOffScreenAtStartupOrDuringAPowerKeyRace() {
        val power = shadowOf(context.getSystemService(PowerManager::class.java))
        power.setIsInteractive(false)
        val screen = policy(settings = Settings(screenMode = "always"))
        screen.start(context)
        advance(2_000)
        assertEquals(null, ShadowPowerManager.getLatestWakeLock())
        power.setIsInteractive(true)
        context.sendBroadcast(Intent(Intent.ACTION_SCREEN_ON))
        advance(2_000)
        val lock = ShadowPowerManager.getLatestWakeLock()
        assertTrue(lock?.isHeld == true)
        power.setIsInteractive(false)
        lock.release()
        advance(2_000)
        assertFalse("do not wake a device whose off broadcast is still queued", lock.isHeld)
        screen.stop()
    }

    @Test fun presenceWakesOnApproach() {
        assertTrue(approachToAScreenThatIsOff(Settings(screenMode = "presence")))
    }

    @Test fun wakeOnApproachOffDoesNotWakeInEitherMode() {
        assertFalse(approachToAScreenThatIsOff(Settings(screenMode = "presence", wakeOnApproach = false)))
        assertFalse(approachToAScreenThatIsOff(Settings(screenMode = "always", wakeOnApproach = false)))
    }

    /** The settings' wake switch reads the same condition the policy wakes on. */
    @Test fun approachWakesOnlyInPresenceWithWakeOnApproach() {
        assertTrue(Settings(screenMode = "presence", wakeOnApproach = true).approachWakes)
        assertFalse(Settings(screenMode = "presence", wakeOnApproach = false).approachWakes)
        assertFalse(Settings(screenMode = "always", wakeOnApproach = true).approachWakes)
        assertFalse(Settings(screenMode = "always", wakeOnApproach = false).approachWakes)
    }

    /** The runtime builds the policy long before the activity starts it; the idle countdown starts at start(). */
    @Test fun theIdleCountdownStartsAtStartNotWhenThePolicyWasBuilt() {
        val screen = policy()
        val keepOn = mutableListOf<Boolean>()
        advance(200_000)
        screen.start(context)
        screen.onKeepScreenOn = { keepOn += it }
        keepOn.clear()
        advance(119_000)
        assertEquals(emptyList<Boolean>(), keepOn)
        advance(1_000)
        assertEquals(listOf(false), keepOn)
    }

    @Test fun roomLightOnlyReportsValidReadingsFromThisRunOfTheSensor() {
        val bare = policy()
        bare.start(context)
        assertNull(bare.roomLight)
        bare.stop()

        val light = FakeSource()
        val screen = policy(light = light, settings = Settings(autoBrightness = false))
        screen.start(context)
        light.available = false
        assertNull(screen.roomLight)
        light.available = true
        assertNull(checkNotNull(screen.roomLight).lux)
        assertNull(checkNotNull(screen.roomLight).ageMillis)
        light.lux!!(0f)
        advance(500)
        val dark = checkNotNull(screen.roomLight)
        assertEquals(0f, dark.lux)
        assertEquals(500L, dark.ageMillis)
        light.lux!!(1.5f) // Too small to notify the settings page.
        assertEquals(1.5f, screen.roomLight?.lux)
        assertEquals(0L, screen.roomLight?.ageMillis)
        for (invalid in listOf(Float.NaN, Float.POSITIVE_INFINITY, -1f)) {
            light.lux!!(invalid)
            assertNull(checkNotNull(screen.roomLight).lux)
            assertNull(checkNotNull(screen.roomLight).ageMillis)
        }
        light.lux!!(80f)
        screen.stop()
        assertNull(screen.roomLight)
        screen.start(context)
        assertNull(checkNotNull(screen.roomLight).lux)
        assertNull(checkNotNull(screen.roomLight).ageMillis)
        screen.stop()
    }

    @Test fun stopUndoesStartAndStartWorksAgain() {
        val presence = FakeSource()
        val light = FakeSource()
        val screen = policy(presence, light)
        val brightness = AndroidSettings.System.getUriFor(AndroidSettings.System.SCREEN_BRIGHTNESS)
        val keepOn = mutableListOf<Boolean>()
        var changes = 0
        screen.start(context)
        screen.onKeepScreenOn = { keepOn += it }
        screen.onStateChanged = { changes++ }
        keepOn.clear()
        assertEquals(1, shadowOf(context.contentResolver).getContentObservers(brightness).size)
        // A wake holds the screen until the idle timeout (#257); stop() lets go of it.
        screen.wake(ScreenReason.shard("test"))
        val awake = org.robolectric.shadows.ShadowPowerManager.getLatestWakeLock()
        assertTrue("the wake holds the screen", awake.isHeld)

        screen.stop()
        screen.stop()

        assertFalse("stop() let go of the wake lock", awake.isHeld)

        assertEquals("each source stopped once", listOf(1, 1), listOf(presence.stops, light.stops))
        assertEquals("brightness observer gone", 0, shadowOf(context.contentResolver).getContentObservers(brightness).size)
        context.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        advance(600_000)
        assertEquals("no screen broadcast reached it", 0, changes)
        assertTrue("the screen still counts as on", screen.screenOn)
        assertEquals("no tick turned the screen off", emptyList<Boolean>(), keepOn)

        screen.start(context)
        assertEquals("sources started again", listOf(2, 2), listOf(presence.starts, light.starts))
        presence.presence!!(true, 1f)
        assertTrue(screen.near)
        advance(1_000)
        screen.stop()
    }

    @Test fun logsAndWakesUnderTheTagsItWasGiven() {
        ShadowLog.clear()
        val screen = policy()
        screen.start(context)
        shadowOf(context.getSystemService(PowerManager::class.java)).setIsInteractive(false)
        screen.wake(ScreenReason.shard("test"))
        assertEquals("test:wake", shadowOf(ShadowPowerManager.getLatestWakeLock()).tag)
        assertTrue(ShadowLog.getLogsForTag("Test.Screen").any { it.msg == "wake (test)" })
        screen.stop()
    }

    /** The light sensor reports only on change, so in a dark, still room no reading may come for a long time. */
    @Test fun startAppliesTheSavedManualBrightnessBeforeAnyLightReading() {
        val screen = policy(light = FakeSource(), settings = Settings(autoBrightness = false, manualBrightness = 0.4f))
        val hookBeforeStart = mutableListOf<Float>()
        screen.onBrightness = { hookBeforeStart += it }
        hookBeforeStart.clear()

        screen.start(context)
        val hookAfterStart = mutableListOf<Float>()
        screen.onBrightness = { hookAfterStart += it }

        assertEquals(0.4f, screen.brightness)
        assertEquals("a hook set before start", listOf(0.4f), hookBeforeStart)
        assertEquals("a hook set after start, as the activity does", listOf(0.4f), hookAfterStart)
        screen.stop()
    }

    @Test fun startWithAutoBrightnessKeepsTheSystemBrightnessUntilTheFirstLightReading() {
        val screen = policy(light = FakeSource(), settings = Settings(autoBrightness = true, manualBrightness = 0.4f))
        val calls = mutableListOf<Float>()
        screen.onBrightness = { calls += it }
        calls.clear()

        screen.start(context)

        assertEquals(-1f, screen.brightness)
        assertEquals(emptyList<Float>(), calls)
        screen.stop()
    }

    @Test fun theLimitCapsBrightnessUnlessHeld() {
        assertEquals(0.2f, ScreenPolicy.brightnessCap(held = false, max = 0.2f))
        assertEquals(1f, ScreenPolicy.brightnessCap(held = true, max = 0.2f))
        assertEquals(1f, ScreenPolicy.brightnessCap(held = false, max = 1f))
    }

    /** A high or critical notification (#118): full brightness past a night limit Home Assistant set, at once, and back after release. */
    @Test fun aHoldLiftsTheBrightnessLimitAtOnce() {
        val light = FakeSource()
        val settings = Settings().apply { maxBrightness = 0.2f }
        val screen = policy(light = light, settings = settings)
        screen.start(context)
        light.lux!!(1000f)
        advance(10)
        assertEquals(0.2f, screen.brightness, 0.001f)
        screen.hold(ScreenReason.NOTIFICATION)
        assertEquals(1f, screen.brightness, 0.001f)
        assertTrue(screen.held)
        screen.release(ScreenReason.NOTIFICATION)
        assertEquals(0.2f, screen.brightness, 0.001f)
        screen.stop()
    }

    /** Held, the idle timeout doesn't turn the screen off; after release it counts from the release. */
    @Test fun aHoldKeepsTheScreenOnPastTheIdleTimeout() {
        val screen = policy()
        screen.start(context)
        val keepOn = mutableListOf<Boolean>()
        screen.onKeepScreenOn = { keepOn += it }
        keepOn.clear()
        screen.hold(ScreenReason.NOTIFICATION)
        advance(300_000)
        assertEquals(emptyList<Boolean>(), keepOn.filter { !it })
        screen.release(ScreenReason.NOTIFICATION)
        advance(119_000)
        assertEquals(emptyList<Boolean>(), keepOn.filter { !it })
        advance(1_000)
        assertEquals(listOf(false), keepOn.filter { !it })
        screen.stop()
    }

    /**
     * #449: a frame with no presence sensor through setup. Past a 20 s idle timeout, under the brightness limit,
     * with no wake; the countdown starts when it ends.
     */
    @Test fun stayOnPausesTheIdleTimeoutAndChangesNothingElse() {
        val light = FakeSource()
        val settings = Settings().apply { idleOffSec = 20; maxBrightness = 0.2f }
        val screen = policy(light = light, settings = settings)
        screen.start(context)
        light.lux!!(1000f)
        advance(10)
        val keepOn = mutableListOf<Boolean>()
        screen.onKeepScreenOn = { keepOn += it }
        keepOn.clear()

        screen.stayOn(ScreenReason.NOT_READY, true)
        screen.stayOn(ScreenReason.NOT_READY, true)
        advance(600_000)
        assertEquals("on far past the 20 s idle timeout", emptyList<Boolean>(), keepOn.filter { !it })
        assertEquals("the brightness limit stays", 0.2f, screen.brightness, 0.001f)
        light.lux!!(2000f) // a brighter room while it stays on: still under the limit
        advance(10)
        assertEquals("the brightness limit stays in a bright room", 0.2f, screen.brightness, 0.001f)
        assertFalse("not a hold", screen.held)
        assertEquals("no wake", null, ShadowPowerManager.getLatestWakeLock())

        screen.stayOn(ScreenReason.NOT_READY, false)
        advance(19_000)
        assertEquals(emptyList<Boolean>(), keepOn.filter { !it })
        advance(2_000)
        assertEquals("the idle timeout counts from the end", listOf(false), keepOn.filter { !it })
        screen.stop()
    }

    /**
     * A long Assist answer: the run (and its look on screen) keeps the screen on far past a 30 s idle timeout, and the
     * countdown starts again when the last of them ends. Either one alone holds it.
     */
    @Test fun aVoiceRunKeepsTheScreenOnUntilItEndsThenTheIdleTimeoutRunsFromThere() {
        val settings = Settings().apply { idleOffSec = 30 }
        val screen = policy(settings = settings)
        screen.start(context)
        val keepOn = mutableListOf<Boolean>()
        screen.onKeepScreenOn = { keepOn += it }
        keepOn.clear()

        screen.wake(ScreenReason.VOICE)
        screen.voiceRunning(true)
        screen.voiceShowing(true)
        advance(90_000) // thinking, then a long answer, with no voice event in between
        assertEquals("on through the run", emptyList<Boolean>(), keepOn.filter { !it })
        screen.voiceRunning(false) // the answer ended
        advance(2_000) // the look's closing moment
        assertEquals("on while the look still shows the run", emptyList<Boolean>(), keepOn.filter { !it })
        screen.voiceShowing(false)
        advance(29_000)
        assertEquals("a full timeout after the run", emptyList<Boolean>(), keepOn.filter { !it })
        advance(2_000)
        assertEquals("then off", listOf(false), keepOn.filter { !it })
        screen.stop()
    }

    /** A run that never says it ended can't keep the screen on for good: the idle timeout comes back after a while. */
    @Test fun aVoiceRunThatGoesSilentLetsTheIdleTimeoutBackAfterItsLimit() {
        val settings = Settings().apply { idleOffSec = 30 }
        val screen = policy(settings = settings)
        screen.start(context)
        val keepOn = mutableListOf<Boolean>()
        screen.onKeepScreenOn = { keepOn += it }
        keepOn.clear()

        screen.voiceRunning(true)
        screen.voiceShowing(true)
        advance(ScreenPolicy.VOICE_MAX_MS - 60_000)
        screen.voiceRunning(true) // a voice event renews it
        advance(ScreenPolicy.VOICE_MAX_MS - 1_000)
        assertEquals("on while the run still speaks up", emptyList<Boolean>(), keepOn.filter { !it })
        advance(33_000)
        assertEquals("off a timeout after the limit", listOf(false), keepOn.filter { !it })
        screen.stop()
    }

    /** What was heard and the answer's text renew a run in progress, and hold nothing on their own. */
    @Test fun aVoiceRunsTextsRenewItAndStartNothing() {
        val settings = Settings().apply { idleOffSec = 30 }
        val screen = policy(settings = settings)
        screen.start(context)
        val keepOn = mutableListOf<Boolean>()
        screen.onKeepScreenOn = { keepOn += it }
        keepOn.clear()

        screen.voiceRenew() // no run: nothing to renew
        advance(31_000)
        assertEquals("a text outside a run holds nothing", listOf(false), keepOn.filter { !it })

        screen.wake(ScreenReason.VOICE)
        keepOn.clear()
        screen.voiceRunning(true)
        advance(ScreenPolicy.VOICE_MAX_MS - 60_000)
        screen.voiceRenew() // the answer's text
        advance(ScreenPolicy.VOICE_MAX_MS - 1_000)
        assertEquals("on: the text renewed the run", emptyList<Boolean>(), keepOn.filter { !it })
        screen.stop()
    }

    @Test fun stayOnLeavesAScreenThatIsOffAlone() {
        val screen = policy()
        screen.start(context)
        screen.sleep(ScreenReason.shard("test"))
        context.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        advance(10)
        ShadowPowerManager.reset()
        screen.stayOn(ScreenReason.NOT_READY, true)
        advance(10_000)
        assertFalse(screen.screenOn)
        assertEquals("nothing turned it on", null, ShadowPowerManager.getLatestWakeLock())
        screen.stop()
    }

    /** Clarity's test hold (#240): the screen on past a 20 s night timeout, at the night's brightness limit. */
    @Test fun aTestHoldKeepsTheScreenOnAndLeavesTheBrightnessLimitAlone() {
        ShadowLog.clear()
        val light = FakeSource()
        val settings = Settings().apply { idleOffSec = 20; maxBrightness = 0.2f }
        val screen = policy(light = light, settings = settings)
        screen.start(context)
        light.lux!!(1000f)
        advance(10)
        val keepOn = mutableListOf<Boolean>()
        screen.onKeepScreenOn = { keepOn += it }
        keepOn.clear()

        screen.testHold(context, 600)
        assertEquals("the night cap stays", 0.2f, screen.brightness, 0.001f)
        light.lux!!(1000f)
        advance(599_000)
        assertEquals("still the night cap", 0.2f, screen.brightness, 0.001f)
        assertEquals("on far past the 20 s night timeout", emptyList<Boolean>(), keepOn.filter { !it })
        assertTrue(screen.testHeld)
        assertFalse("not a hold that lifts night dimming", screen.held)

        advance(2_000) // the next tick
        assertFalse("expired by itself", screen.testHeld)
        advance(19_000)
        assertEquals(emptyList<Boolean>(), keepOn.filter { !it })
        advance(2_000) // the next tick
        assertEquals("the night timeout counts from the end", listOf(false), keepOn.filter { !it })

        assertEquals("no saved setting written", emptyList<String>(), settings.writes)
        assertEquals(
            listOf("test hold on for 600 s", "test hold off (expired)"),
            ShadowLog.getLogsForTag("Test.Screen").map { it.msg }.filter { it.startsWith("test hold") },
        )
        screen.stop()
    }

    @Test fun zeroEndsATestHoldAtOnceAndLeavesOtherHolds() {
        ShadowLog.clear()
        val screen = policy()
        screen.start(context)
        screen.testHold(context, 600)
        screen.hold(ScreenReason.NOTIFICATION)
        screen.testHold(context, 0)
        assertFalse(screen.testHeld)
        assertTrue("the notification still holds it", screen.held)
        screen.release(ScreenReason.NOTIFICATION)
        advance(600_000)
        assertEquals(
            listOf("test hold on for 600 s", "test hold off (ended)"),
            ShadowLog.getLogsForTag("Test.Screen").map { it.msg }.filter { it.startsWith("test hold") },
        )
        screen.stop()
    }

    @Test fun aNewTestHoldMovesTheEnd() {
        ShadowLog.clear()
        val screen = policy()
        screen.start(context)
        screen.testHold(context, 30)
        advance(20_000)
        screen.testHold(context, 30)
        advance(20_000)
        assertTrue("held 40 s after the first, 20 s after the second", screen.testHeld)
        advance(10_000)
        assertFalse(screen.testHeld)
        assertEquals(
            listOf("test hold on for 30 s", "test hold renewed for 30 s", "test hold off (expired)"),
            ShadowLog.getLogsForTag("Test.Screen").map { it.msg }.filter { it.startsWith("test hold") },
        )
        screen.stop()
    }

    @Test fun aTestHoldLastsAnHourAtMost() {
        val screen = policy()
        screen.start(context)
        screen.testHold(context, 86_400)
        advance(3_599_000)
        assertTrue(screen.testHeld)
        advance(1_000)
        assertFalse(screen.testHeld)
        screen.stop()
    }

    /**
     * Home Assistant's away mode turned the S1 off about 10 s after each restart, in the middle of Clarity's test hold,
     * and an off screen voids the run (2026-12-03). A sleep asked for during the hold waits for it to end.
     */
    @Test fun aSleepAskedDuringATestHoldWaitsForItsEnd() {
        activeAdmin()
        val screen = policy()
        screen.start(context)
        screen.testHold(context, 600)
        screen.sleep(ScreenReason.HOME_ASSISTANT)
        assertFalse("no lockNow during the hold", lockedNow())
        assertTrue(screen.screenOn)
        screen.testHold(context, 0)
        assertTrue("lockNow once the hold ends", lockedNow())
        screen.stop()
    }

    /** A wake after it drops the waiting sleep: the screen stays on when the hold ends. */
    @Test fun aWakeDuringATestHoldDropsTheWaitingSleep() {
        activeAdmin()
        val screen = policy()
        screen.start(context)
        screen.testHold(context, 600)
        screen.sleep(ScreenReason.HOME_ASSISTANT)
        screen.wake(ScreenReason.HOME_ASSISTANT)
        screen.testHold(context, 0)
        assertFalse("no lockNow", lockedNow())
        screen.stop()
    }

    /** The runner renews its hold as it goes, and a hold() wakes too: neither drops the waiting sleep. */
    @Test fun aRenewedTestHoldKeepsTheWaitingSleep() {
        activeAdmin()
        val screen = policy()
        screen.start(context)
        screen.testHold(context, 600)
        screen.sleep(ScreenReason.HOME_ASSISTANT)
        screen.testHold(context, 600)
        screen.hold(ScreenReason.VOICE)
        screen.release(ScreenReason.VOICE)
        assertFalse("not while held", lockedNow())
        screen.testHold(context, 0)
        assertTrue("the sleep asked for during the hold, once it ends", lockedNow())
        screen.stop()
    }

    /** stop() then start() (the activity recreated) doesn't leave the panel held. */
    @Test fun stopEndsATestHold() {
        val screen = policy()
        screen.start(context)
        screen.testHold(context, 600)
        screen.stop()
        assertFalse(screen.testHeld)
        assertFalse("nothing left for the next start", holdFile.exists())
        screen.start(context)
        val keepOn = mutableListOf<Boolean>()
        screen.onKeepScreenOn = { keepOn += it }
        keepOn.clear()
        advance(121_000)
        assertEquals("the 120 s idle timeout runs again", listOf(false), keepOn.filter { !it })
        screen.stop()
    }

    /** The kiosk's intent extra (MainActivity.applyIntent): `--ez test_hold true --ei test_hold_s 90`. */
    @Test fun theIntentExtraHoldsAndIsUsedOnce() {
        ShadowLog.clear()
        val screen = policy()
        screen.start(context)
        val on = Intent().putExtra("test_hold", true).putExtra("test_hold_s", 90)
        screen.applyTestHoldExtra(context, on)
        assertTrue(screen.testHeld)
        assertFalse("removed, so a recreated activity doesn't apply it again", on.hasExtra("test_hold"))
        screen.applyTestHoldExtra(context, Intent().putExtra("test_hold", true))
        screen.applyTestHoldExtra(context, Intent())
        screen.applyTestHoldExtra(context, Intent().putExtra("test_hold", false))
        assertFalse(screen.testHeld)
        assertEquals(
            listOf("test hold on for 90 s", "test hold renewed for 1800 s", "test hold off (ended)"),
            ShadowLog.getLogsForTag("Test.Screen").map { it.msg }.filter { it.startsWith("test hold") },
        )
        screen.stop()
    }

    /** A cold launch: MainActivity applies the intent before it starts the policy (CodeRabbit on #332). */
    @Test fun aTestHoldFromBeforeStartWakesTheScreenAtStart() {
        ShadowLog.clear()
        val screen = policy()
        screen.applyTestHoldExtra(context, Intent().putExtra("test_hold", true))
        screen.start(context)
        assertTrue(ShadowLog.getLogsForTag("Test.Screen").any { it.msg == "wake (test hold)" })
        assertTrue(ShadowPowerManager.getLatestWakeLock().isHeld)
        screen.stop()
    }

    /**
     * The end is on elapsedRealtime and the tick checks it before anything else, so it also ends while
     * the screen is off (CodeRabbit on #332: a Handler delay counts uptime, which deep sleep stops).
     */
    @Test fun aTestHoldEndsWhileTheScreenIsOff() {
        val screen = policy()
        screen.start(context)
        screen.testHold(context, 60)
        context.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        advance(10)
        assertFalse(screen.screenOn)
        advance(61_000)
        assertFalse(screen.testHeld)
        screen.stop()
    }

    /**
     * The S1's night run (2026-11-16): each graded restart force-stops the app, and the new process's
     * 20 s night timeout turned the screen off before the runner sent the hold again. The hold now
     * outlives the restart, and still expires on time.
     */
    @Test fun aTestHoldOutlivesARestartOfTheApp() {
        val settings = Settings().apply { idleOffSec = 20 }
        val before = policy(settings = settings)
        before.start(context)
        before.testHold(context, 600)
        advance(100_000)
        kill(before)
        ShadowLog.clear()

        val after = policy(settings = settings)
        after.start(context)
        val keepOn = mutableListOf<Boolean>()
        after.onKeepScreenOn = { keepOn += it }
        keepOn.clear()
        assertTrue(after.testHeld)
        assertEquals(listOf("test hold resumed for 500 s"), testHoldLog())
        assertTrue("it wakes the screen", ShadowLog.getLogsForTag("Test.Screen").any { it.msg == "wake (test hold)" })
        advance(60_000)
        assertEquals("on past the 20 s night timeout in the new process", emptyList<Boolean>(), keepOn.filter { !it })

        advance(440_000)
        assertFalse("expired at the first hold's end", after.testHeld)
        assertFalse(holdFile.exists())
        advance(21_000)
        assertEquals("the night timeout is back", listOf(false), keepOn.filter { !it })
        after.stop()
    }

    @Test fun falseEndsAHoldThatOutlivedARestart() {
        val before = policy()
        before.start(context)
        before.testHold(context, 600)
        kill(before)
        val after = policy()
        after.start(context)
        assertTrue(after.testHeld)
        after.applyTestHoldExtra(context, Intent().putExtra("test_hold", false))
        assertFalse(after.testHeld)
        assertFalse(holdFile.exists())
        kill(after)
        val next = policy()
        next.start(context)
        assertFalse(next.testHeld)
        next.stop()
    }

    /**
     * A hold saved in another boot, one further ahead than the hour a hold may last (a reboot reset
     * elapsedRealtime, on an Android without a boot count), or a file that doesn't parse, is dropped.
     */
    @Test fun aHoldFromAnotherBootIsDropped() {
        AndroidSettings.Global.putInt(context.contentResolver, "boot_count", 7)
        val now = android.os.SystemClock.elapsedRealtime()
        for (saved in listOf("${now + 600_000} 6", "${now + 3_700_000} 7", "garbage")) {
            holdFile.writeText(saved)
            val screen = policy()
            screen.start(context)
            assertFalse(saved, screen.testHeld)
            assertFalse(saved, holdFile.exists())
            screen.stop()
        }
    }

    private fun dashboardLog() = ShadowLog.getLogsForTag("Test.Screen").map { it.msg }.filter { it.startsWith("test dashboard") }

    /** Clarity's own dashboard rides on the test hold: only a loopback address, and only while a hold is on. */
    @Test fun aTestDashboardNeedsAHoldAndAnAddressOnThisDevice() {
        ShadowLog.clear()
        val screen = policy()
        screen.start(context)
        val changes = mutableListOf<String?>()
        screen.onTestDashboard = { changes += it }
        screen.setTestDashboard(context, "http://127.0.0.1:8089/clarity-ref/start")
        assertEquals("no hold", null, screen.testDashboard)
        screen.applyTestHoldExtra(context, Intent().putExtra("test_hold", true).putExtra("test_dashboard", "http://192.0.2.10:8123/lovelace/0"))
        assertEquals("not on this device", null, screen.testDashboard)
        val both = Intent().putExtra("test_hold", true).putExtra("test_dashboard", "http://127.0.0.1:8089/clarity-ref/start")
        screen.applyTestHoldExtra(context, both)
        assertEquals("http://127.0.0.1:8089/clarity-ref/start", screen.testDashboard)
        assertFalse("removed once applied", both.hasExtra("test_dashboard"))
        screen.applyTestHoldExtra(context, Intent().putExtra("test_dashboard", "http://localhost:8089/x"))
        screen.applyTestHoldExtra(context, Intent().putExtra("test_dashboard", "http://localhost:8089/x"))
        screen.applyTestHoldExtra(context, Intent().putExtra("test_dashboard", ""))
        screen.applyTestHoldExtra(context, Intent().putExtra("test_dashboard", ""))
        assertEquals(null, screen.testDashboard)
        assertEquals(listOf("http://127.0.0.1:8089/clarity-ref/start", "http://localhost:8089/x", null), changes)
        assertEquals(
            listOf(
                "test dashboard refused: no test hold", "test dashboard refused: only http on 127.0.0.1, localhost or a local network address",
                "test dashboard on: http://127.0.0.1:8089", "test dashboard on: http://localhost:8089",
                "test dashboard on: http://localhost:8089 (already)", "test dashboard off (cleared)",
            ),
            dashboardLog(),
        )
        assertTrue("the hold goes on", screen.testHeld)
        screen.stop()
    }

    /** Each graded restart force-stops the app: the new process comes back to the test's dashboard, until the hold ends. */
    @Test fun aTestDashboardOutlivesARestartAndEndsWithTheHold() {
        val before = policy()
        before.start(context)
        before.testHold(context, 600)
        before.setTestDashboard(context, "http://127.0.0.1:8089/clarity-ref/start")
        before.testHold(context, 900)
        assertEquals("a renewed hold keeps it", "http://127.0.0.1:8089/clarity-ref/start", TestHold.dashboard(context))
        kill(before)
        ShadowLog.clear()

        val after = policy()
        after.start(context)
        val changes = mutableListOf<String?>()
        after.onTestDashboard = { changes += it }
        assertEquals("http://127.0.0.1:8089/clarity-ref/start", after.testDashboard)
        assertEquals(listOf("test dashboard resumed: http://127.0.0.1:8089"), dashboardLog())
        after.applyTestHoldExtra(context, Intent().putExtra("test_hold", false))
        assertEquals(null, after.testDashboard)
        assertEquals("back to the saved dashboard", listOf<String?>(null), changes)
        assertEquals(null, TestHold.dashboard(context))
        after.stop()
    }

    /**
     * The emulator run of 2026-11-19: the runner's clear reached a kiosk that had just been force-stopped, so the intent
     * launched it, and it applied the extra before [ScreenPolicy.start] read the hold's file: nothing to clear, and the
     * dashboard came back at start.
     */
    @Test fun aColdLaunchThatEndsTheTestDashboardEndsIt() {
        val before = policy()
        before.start(context)
        before.testHold(context, 600)
        before.setTestDashboard(context, "http://127.0.0.1:8089/clarity-ref/start")
        kill(before)
        ShadowLog.clear()

        val after = policy()
        after.applyTestHoldExtra(context, Intent().putExtra("test_dashboard", ""))
        after.start(context)
        assertEquals(null, after.testDashboard)
        assertTrue("the hold goes on", after.testHeld)
        assertEquals(listOf("test dashboard resumed: http://127.0.0.1:8089", "test dashboard off (cleared)"), dashboardLog())
        assertEquals(null, TestHold.dashboard(context))
        after.stop()
    }

    private fun bootCount(n: Int?) { AndroidSettings.Global.putString(context.contentResolver, "boot_count", n?.toString()) }

    /** An app killed in the middle of a test, in Android's boot 7, with the test's dashboard on. */
    private fun killedInATest() {
        bootCount(7)
        val before = policy()
        before.start(context)
        before.testHold(context, 600)
        before.setTestDashboard(context, FAKE)
        kill(before)
        ShadowLog.clear()
    }

    /**
     * #1609: a start while Android doesn't say which boot this is (its settings can't be read yet). The hold isn't lost,
     * and isn't guessed at: the panel shows its own dashboard until the count is there and is the hold's.
     */
    @Test fun aHoldWaitsForItsBootAndResumesOnceItIsTheSame() {
        killedInATest()
        bootCount(null)
        val after = policy()
        val changes = mutableListOf<String?>()
        after.onTestDashboard = { changes += it }
        after.start(context)
        advance(5_000)
        assertFalse(after.testHeld)
        assertEquals("nothing on a guess", null, after.testDashboard)
        assertEquals("nor for what reads the file itself", null, TestHold.dashboard(context))
        assertTrue(holdFile.exists())
        assertEquals(emptyList<String?>(), changes)
        assertEquals("said once", listOf("test hold kept: Android doesn't say which boot this is, asking again"), testHoldLog())

        bootCount(7)
        advance(2_000)
        assertTrue(after.testHeld)
        assertEquals(FAKE, after.testDashboard)
        assertEquals("the page hears of it once", listOf<String?>(FAKE), changes)
        assertEquals(listOf("test dashboard resumed: http://127.0.0.1:8089"), dashboardLog())
        after.stop()
    }

    @Test fun aHoldThatWaitedIsDroppedInAnotherBoot() {
        killedInATest()
        bootCount(null)
        val after = policy()
        val changes = mutableListOf<String?>()
        after.onTestDashboard = { changes += it }
        after.start(context)
        advance(2_000)
        assertTrue(holdFile.exists())
        bootCount(8)
        advance(2_000)
        assertFalse(after.testHeld)
        assertEquals(null, after.testDashboard)
        assertFalse(holdFile.exists())
        assertEquals(emptyList<String?>(), changes)
        assertEquals("test hold dropped: it is over, or another boot's", testHoldLog().last())
        after.stop()
    }

    /** A test's hold ends when the policy stops, the one that still waits for its boot as well. */
    @Test fun aHoldThatWaitsEndsWithThePolicy() {
        killedInATest()
        bootCount(null)
        val after = policy()
        after.start(context)
        assertTrue(holdFile.exists())
        after.stop()
        assertFalse(holdFile.exists())
        bootCount(7)
        after.start(context)
        advance(2_000)
        assertFalse(after.testHeld)
        assertEquals(null, after.testDashboard)
        after.stop()
    }

    /** Two boots nobody knew are no proof they are the same: such a hold isn't taken up. Android 6 has no count, and its limits do. */
    @Test fun anUnknownBootIsNeverTakenForAnother() {
        bootCount(null)
        val now = android.os.SystemClock.elapsedRealtime()
        holdFile.writeText("${now + 600_000} -1 $FAKE")
        val screen = policy()
        screen.start(context)
        advance(2_000)
        assertFalse(screen.testHeld)
        assertEquals(null, screen.testDashboard)
        assertFalse(holdFile.exists())
        screen.stop()

        holdFile.writeText("${now + 600_000} -1 $FAKE")
        assertEquals(FAKE, TestHoldFile(holdFile).read(now, TestHoldFile.NO_BOOT, 3_600_000, countsBoots = false)?.dashboard)
        assertEquals(null, TestHoldFile(holdFile).read(now, TestHoldFile.NO_BOOT, 3_600_000, countsBoots = true))
        assertFalse(holdFile.exists())
    }

    /** The runner's next hold comes before the boot is known, as in #1609's log: it holds the screen, and the dashboard still waits. */
    @Test fun aHoldSentMeanwhileKeepsTheDashboardThatWaits() {
        for ((boot, dashboard) in listOf(7 to FAKE, 8 to null)) {
            killedInATest()
            bootCount(null)
            val after = policy()
            after.applyTestHoldExtra(context, Intent().putExtra("test_hold", true).putExtra("test_hold_s", 900))
            after.start(context)
            advance(2_000)
            assertTrue("$boot", after.testHeld)
            assertEquals("$boot: nothing on a guess", null, after.testDashboard)
            bootCount(boot)
            advance(2_000)
            assertTrue("$boot: the new hold goes on", after.testHeld)
            assertEquals("$boot", dashboard, after.testDashboard)
            assertEquals("$boot: saved for the next restart", dashboard, TestHold.dashboard(context))
            assertEquals("$boot", "$boot", holdFile.readText().split(" ")[1])
            advance(700_000)
            assertTrue("$boot: for its own time", after.testHeld)
            after.testHold(context, 0)
            assertFalse(holdFile.exists())
            after.stop()
        }
    }

    /** The runner's end of the test, before the boot is known, ends what waits too. */
    @Test fun anEndSentMeanwhileEndsWhatWaits() {
        killedInATest()
        bootCount(null)
        val after = policy()
        after.applyTestHoldExtra(context, Intent().putExtra("test_dashboard", ""))
        after.start(context)
        bootCount(7)
        advance(2_000)
        assertTrue("the hold goes on", after.testHeld)
        assertEquals("without its dashboard", null, after.testDashboard)
        after.applyTestHoldExtra(context, Intent().putExtra("test_hold", false))
        kill(after)

        killedInATest()
        bootCount(null)
        val next = policy()
        next.applyTestHoldExtra(context, Intent().putExtra("test_hold", false))
        next.start(context)
        bootCount(7)
        advance(2_000)
        assertFalse(next.testHeld)
        assertFalse(holdFile.exists())
        next.stop()
    }

    /** A runner that died leaves nothing behind: the dashboard ends when the hold expires. */
    @Test fun aTestDashboardEndsWhenTheHoldExpires() {
        val screen = policy()
        screen.start(context)
        screen.testHold(context, 60)
        screen.setTestDashboard(context, "http://127.0.0.1:8089/clarity-ref/start")
        val changes = mutableListOf<String?>()
        screen.onTestDashboard = { changes += it }
        advance(61_000)
        assertFalse(screen.testHeld)
        assertEquals(null, screen.testDashboard)
        assertEquals(listOf<String?>(null), changes)
        assertFalse(holdFile.exists())
        screen.stop()
    }

    /** Clarity's fake over the LAN (`run.sh --ha-transport lan`, the Mirror's Android 6): taken with a hold, as on loopback. */
    @Test fun aLocalNetworkTestDashboardIsTakenWithAHold() {
        ShadowLog.clear()
        val screen = policy()
        screen.start(context)
        screen.setTestDashboard(context, "http://10.0.0.41:8089/clarity-ref/start")
        assertEquals("no hold", null, screen.testDashboard)
        screen.testHold(context, 60)
        screen.setTestDashboard(context, "http://10.0.0.41:8089/clarity-ref/start")
        assertEquals("http://10.0.0.41:8089/clarity-ref/start", screen.testDashboard)
        assertEquals("test dashboard on: http://10.0.0.41:8089", dashboardLog().last())
        screen.stop()
    }

    @Test fun onlyLoopbackOrLocalNetworkHttpIsATestDashboard() {
        // Loopback (adb reverse), or a local network address (Clarity's --ha-transport lan, where adb reverse fails).
        for (ok in listOf("http://127.0.0.1:8089/clarity-ref/start", "http://localhost:8089/", "https://127.0.0.1:8443/x", "http://[::1]:8089/",
                          "http://10.0.0.41:8089/clarity-ref/start", "http://[fd00::41]:8089/", "http://169.254.0.41:8089/",
                          "http://[::ffff:10.0.0.41]:8089/", "http://10.0.0.0:8089/", "http://172.16.0.1:8089/")) {
            assertTrue(ok, TestHoldFile.isTestDashboard(ok))
        }
        // 192.0.2.0/24 and 203.0.113.0/24 are documentation ranges, not private: like any public address, refused. So is
        // any name, which would be resolved. A leading zero is octal to Gecko (010.0.0.1 loads 8.0.0.1, 0172.16.0.1
        // 122.16.0.1) though Java reads it as decimal, so it is refused; so are "any", IPv4-compatible and mapped public.
        for (no in listOf("http://192.0.2.10:8123/", "http://203.0.113.5:8089/", "http://[2001:db8::1]:8089/",
                          "http://010.0.0.1:8089/", "http://0172.16.0.1:8089/", "http://10.0.0.01:8089/", "http://0.0.0.0:8089/",
                          "http://[::]:8089/", "http://[::ffff:8.8.8.8]:8089/", "http://[::10.0.0.1]:8089/",
                          "http://[::ffff:010.0.0.1]:8089/", "http://167772161:8089/", "http://0x0a.0.0.1:8089/", "http://10.1:8089/",
                          "http://10.0.0.256:8089/",
                          "http://homeassistant.local:8123", "http://10.0.0.41.example/", "file:///sdcard/x.html", "http://127.0.0.1.example/",
                          "ftp://10.0.0.41/", "javascript:alert(1)", "", "http://127.0.0.1:8089/a b")) {
            assertFalse(no, TestHoldFile.isTestDashboard(no))
        }
    }

    // ------------------------------------------------------------ the Screen page's "Right now" (#675)

    private val s1 = ScreenHardware(ScreenHardware.Presence.Sensor(ranged = true), light = true, touch = true)

    /** The Mirror: presence from the camera pane, no light sensor. */
    private val mirror = ScreenHardware(ScreenHardware.Presence.Pane("camera", "Camera", on = true), light = false, touch = false)

    @Test fun theLineSaysWhatTheFrameHasInWords() {
        assertEquals("Someone near: yes · Room light: 120 lux · Brightness: 40 %", s1.status(near = true, lux = 120.4f, brightness = 0.4f))
        assertEquals("Someone near: no · Room light: no reading yet · Brightness: set by Android", s1.status(false, Float.NaN, -1f))
    }

    @Test fun theLineLeavesOutWhatTheFrameLacks() {
        assertEquals("Someone near: no · Brightness: set by Android", mirror.status(near = false, lux = Float.NaN, brightness = -1f))
        val cameraOff = mirror.copy(presence = ScreenHardware.Presence.Pane("camera", "Camera", on = false))
        assertEquals("Brightness: 75 %", cameraOff.status(near = false, lux = Float.NaN, brightness = 0.75f))
        assertEquals("Brightness: 75 %", mirror.copy(presence = ScreenHardware.Presence.None).status(true, 3f, 0.75f))
    }

    @Test fun theRawReadingsGoToLogcatOnly() {
        ShadowLog.clear()
        val sensor = FakeSource()
        val screen = policy(presence = sensor)
        screen.start(context)
        sensor.presence!!(false, 7.716E-4f)
        val line = screen.status(mirror)
        assertEquals("Someone near: no · Brightness: set by Android", line)
        val raw = ShadowLog.getLogsForTag("Test.Screen").map { it.msg }.single { it.startsWith("status: ") }
        assertTrue(raw, "raw 7.716E-4" in raw && "lux=NaN" in raw && "admin=" in raw)
        screen.stop()
    }

    // ------------------------------------------------------------ backlight-only sleep (the lululemon Mirror's display)

    /** What a [SleepMode.BACKLIGHT_OFF] policy told the activity, in order. */
    private class Hooks(screen: ScreenPolicy) {
        val keepOn = mutableListOf<Boolean>()
        val brightness = mutableListOf<Float>()
        val blackout = mutableListOf<Boolean>()
        var changes = 0
        init {
            screen.onKeepScreenOn = { keepOn += it }
            screen.onBrightness = { brightness += it }
            screen.onBlackout = { blackout += it }
            screen.addListener { changes++ }
            keepOn.clear(); brightness.clear(); blackout.clear()
        }
    }

    /** An active device admin, so a [SleepMode.LOCK] policy would lockNow(). */
    private fun activeAdmin() {
        shadowOf(context.getSystemService(DevicePolicyManager::class.java)).setActiveAdmin(ComponentName(context, Application::class.java))
    }

    /** Robolectric's lockNow() locks the keyguard; nothing else here does. */
    private fun lockedNow() = context.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked

    /** adb's `remove_admin` opens an app that isn't running, and its activity reads it before the policy has started. */
    @Test fun theAdminGoesAlsoBeforeTheStart() {
        activeAdmin()
        val admins = context.getSystemService(DevicePolicyManager::class.java)
        val screen = policy()
        screen.removeAdmin(context)
        assertFalse(admins.isAdminActive(ComponentName(context, Application::class.java)))
        screen.removeAdmin(context) // nothing left to drop
        activeAdmin()
        screen.start(context)
        screen.removeAdmin(context)
        assertFalse(admins.isAdminActive(ComponentName(context, Application::class.java)))
    }

    @Test fun idleFiresOnceBeforeLockEvenWhileWaitingForTheScreenOffBroadcast() {
        activeAdmin()
        val screen = policy(settings = Settings().apply { idleOffSec = 10 })
        val lockedAtIdle = mutableListOf<Boolean>()
        screen.onIdleTimeout = { lockedAtIdle += lockedNow() }
        screen.start(context)

        advance(9_000)
        assertTrue(lockedAtIdle.isEmpty())
        advance(5_000)
        assertEquals(listOf(false), lockedAtIdle)
        assertTrue(lockedNow())

        screen.userActivity()
        advance(9_000)
        assertEquals(1, lockedAtIdle.size)
        advance(5_000)
        assertEquals(2, lockedAtIdle.size)
        screen.stop()
    }

    @Test fun powerKeyJustBeforeTheTimeoutDoesNotSignalIdleWhileScreenOffIsQueued() {
        val screen = policy(settings = Settings().apply { idleOffSec = 10 })
        var idle = 0
        screen.onIdleTimeout = { idle++ }
        screen.start(context)
        advance(9_990)
        shadowOf(context.getSystemService(PowerManager::class.java)).setIsInteractive(false)
        advance(20)
        context.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        advance(1_000)
        assertEquals(0, idle)
        screen.stop()
    }

    @Test fun manualOffAndDisabledTimeoutsNeverSignalIdle() {
        activeAdmin()
        val settings = Settings(screenMode = "always").apply { idleOffSec = 10 }
        val screen = policy(settings = settings)
        var idle = 0
        screen.onIdleTimeout = { idle++ }
        screen.start(context)

        advance(15_000)
        settings.screenMode = "presence"
        settings.idleOffSec = 0
        advance(15_000)
        settings.idleOffSec = 10
        screen.sleep(ScreenReason.HOME_ASSISTANT)
        advance(15_000)
        context.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        advance(15_000)
        assertEquals(0, idle)
        screen.stop()
    }

    @Test fun backlightOffIdleSleepNeverLocksAndKeepsTheDisplayOn() {
        activeAdmin()
        val settings = Settings(autoBrightness = false, manualBrightness = 0.6f).apply { idleOffSec = 30 }
        val screen = policy(settings = settings, sleepMode = SleepMode.BACKLIGHT_OFF)
        screen.start(context)
        val h = Hooks(screen)

        advance(31_000)

        assertFalse("no lockNow", lockedNow())
        assertEquals("keep-screen-on never let go", emptyList<Boolean>(), h.keepOn.filter { !it })
        assertEquals("the backlight goes to 0", listOf(ScreenPolicy.BLACKOUT_BRIGHTNESS), h.brightness)
        assertEquals("black over the page", listOf(true), h.blackout)
        assertTrue(screen.blackout)
        assertFalse("off to Home Assistant", screen.screenOn)
        assertTrue("the Screen entity heard of it", h.changes > 0)
        assertEquals("the policy's own brightness is kept for the wake", 0.6f, screen.brightness, 0.001f)
        advance(600_000)
        assertEquals("one sleep, not one a tick", listOf(true), h.blackout)
        screen.stop()
    }

    @Test fun backlightOffHomeAssistantSleepAndWakeKeepTheScreenEntityInStep() {
        activeAdmin()
        val screen = policy(settings = Settings(autoBrightness = false, manualBrightness = 0.6f), sleepMode = SleepMode.BACKLIGHT_OFF)
        screen.start(context)
        val h = Hooks(screen)

        screen.sleep(ScreenReason.HOME_ASSISTANT)
        assertFalse(lockedNow())
        assertFalse(screen.screenOn)
        assertEquals(listOf(true), h.blackout)
        assertEquals(listOf(0f), h.brightness)

        val before = h.changes
        screen.wake(ScreenReason.HOME_ASSISTANT)
        assertTrue(screen.screenOn)
        assertFalse(screen.blackout)
        assertEquals(listOf(true, false), h.blackout)
        assertEquals("the saved brightness comes back", listOf(0f, 0.6f), h.brightness)
        assertTrue("the Screen entity heard of the wake", h.changes > before)
        assertEquals(emptyList<Boolean>(), h.keepOn.filter { !it })
        screen.stop()
    }

    /**
     * A blackout renews the wake lock a wake took while Android is interactive, and stops once it isn't: the power key
     * may have just turned the display off, and the lock's ACQUIRE_CAUSES_WAKEUP would turn it back on.
     */
    @Test fun backlightOffRenewsTheWakeLockOnlyWhileInteractive() {
        val screen = policy(settings = Settings(), sleepMode = SleepMode.BACKLIGHT_OFF)
        screen.start(context)
        screen.wake(ScreenReason.shard("test"))
        val lock = ShadowPowerManager.getLatestWakeLock()
        screen.sleep(ScreenReason.HOME_ASSISTANT)
        assertTrue(screen.blackout)
        assertTrue("the wake's lock is kept through the blackout", lock.isHeld)

        val held = shadowOf(lock).timesHeld
        advance(ScreenPolicy.AWAKE_REFRESH_MS + 2_000)
        assertTrue("renewed while interactive", shadowOf(lock).timesHeld > held)

        shadowOf(context.getSystemService(PowerManager::class.java)).setIsInteractive(false)
        val off = shadowOf(lock).timesHeld
        advance(ScreenPolicy.AWAKE_REFRESH_MS + 2_000)
        assertEquals("not renewed once Android isn't interactive", off, shadowOf(lock).timesHeld)
        screen.stop()
    }

    @Test fun backlightOffWakeRestoresAutoBrightnessAtTheRoomsLevelAndRestartsTheIdleTimeout() {
        val light = FakeSource()
        val settings = Settings().apply { idleOffSec = 30 }
        val screen = policy(light = light, settings = settings, sleepMode = SleepMode.BACKLIGHT_OFF)
        screen.start(context)
        light.lux!!(1000f)
        val h = Hooks(screen)

        screen.sleep(ScreenReason.HOME_ASSISTANT)
        light.lux!!(0f) // the room went dark while the screen slept
        assertEquals("still black: a reading doesn't light it", listOf(0f, 0f), h.brightness)
        screen.wake(ScreenReason.TOUCH)
        assertEquals("straight to the dark room's level", settings.minBrightness, h.brightness.last(), 0.001f)

        advance(29_000)
        assertEquals("the countdown started again at the wake", listOf(true, false), h.blackout)
        advance(2_000)
        assertEquals(listOf(true, false, true), h.blackout)
        screen.stop()
    }

    @Test fun backlightOffAVoiceRunStillDelaysTheIdleSleep() {
        val screen = policy(settings = Settings().apply { idleOffSec = 30 }, sleepMode = SleepMode.BACKLIGHT_OFF)
        screen.start(context)
        val h = Hooks(screen)

        screen.wake(ScreenReason.VOICE)
        screen.voiceRunning(true)
        advance(90_000)
        assertEquals("on through the run", emptyList<Boolean>(), h.blackout)
        screen.voiceRunning(false)
        advance(29_000)
        assertEquals(emptyList<Boolean>(), h.blackout)
        advance(2_000)
        assertEquals("then dark", listOf(true), h.blackout)
        screen.stop()
    }

    @Test fun backlightOffAHoldWakesTheScreenAndKeepsIt() {
        val screen = policy(settings = Settings().apply { idleOffSec = 30 }, sleepMode = SleepMode.BACKLIGHT_OFF)
        var idle = 0
        screen.onIdleTimeout = { idle++ }
        screen.start(context)
        val h = Hooks(screen)
        screen.sleep(ScreenReason.HOME_ASSISTANT)

        screen.hold(ScreenReason.NOTIFICATION)
        assertTrue(screen.screenOn)
        assertEquals(listOf(true, false), h.blackout)
        advance(120_000)
        assertEquals("held past the timeout", listOf(true, false), h.blackout)
        assertEquals(0, idle)
        screen.release(ScreenReason.NOTIFICATION)
        advance(31_000)
        assertEquals(listOf(true, false, true), h.blackout)
        assertEquals(1, idle)
        screen.wake(ScreenReason.TOUCH)
        advance(31_000)
        assertEquals(2, idle)
        screen.stop()
    }

    @Test fun backlightOffApproachWakesFromTheBlackout() {
        val presence = FakeSource()
        val screen = policy(presence = presence, sleepMode = SleepMode.BACKLIGHT_OFF)
        screen.start(context)
        val h = Hooks(screen)
        screen.sleep(ScreenReason.HOME_ASSISTANT)

        presence.presence!!(true, 1f)

        assertTrue(screen.screenOn)
        assertEquals(listOf(true, false), h.blackout)
        screen.stop()
    }

    /** Android's display never went off, so its screen-on broadcast can't end the blackout behind the policy's back. */
    @Test fun backlightOffAScreenOnBroadcastLeavesTheBlackout() {
        val screen = policy(sleepMode = SleepMode.BACKLIGHT_OFF)
        screen.start(context)
        val h = Hooks(screen)
        screen.sleep(ScreenReason.HOME_ASSISTANT)

        context.sendBroadcast(Intent(Intent.ACTION_SCREEN_ON))
        advance(10)

        assertFalse(screen.screenOn)
        assertTrue(screen.blackout)
        assertEquals(listOf(true), h.blackout)
        screen.stop()
    }

    /** If Android genuinely went SCREEN_OFF (e.g. physical power key) during blackout, a subsequent SCREEN_ON wakes cleanly. */
    @Test fun backlightOffScreenOffThenScreenOnExitsBlackout() {
        val screen = policy(sleepMode = SleepMode.BACKLIGHT_OFF)
        screen.start(context)
        val h = Hooks(screen)
        screen.sleep(ScreenReason.HOME_ASSISTANT)

        context.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        context.sendBroadcast(Intent(Intent.ACTION_SCREEN_ON))
        advance(10)

        assertTrue(screen.screenOn)
        assertFalse(screen.blackout)
        assertEquals(listOf(true, false), h.blackout)
        screen.stop()
    }

    /** An activity made during a blackout (a restart) draws it at once. */
    @Test fun backlightOffAHookSetDuringABlackoutGetsIt() {
        val screen = policy(sleepMode = SleepMode.BACKLIGHT_OFF)
        screen.start(context)
        screen.sleep(ScreenReason.HOME_ASSISTANT)
        val blackout = mutableListOf<Boolean>()
        val brightness = mutableListOf<Float>()
        screen.onBlackout = { blackout += it }
        screen.onBrightness = { brightness += it }
        assertEquals(listOf(true), blackout)
        assertEquals(listOf(0f), brightness)
        screen.stop()
    }

    // ------------------------------------------------------------ visible floor (the Mirror: brightness 0 is the backlight off)

    private val systemBrightnessUri = AndroidSettings.System.getUriFor(AndroidSettings.System.SCREEN_BRIGHTNESS)

    /** Android's brightness setting (0..255), and the change its slider sends. */
    private fun systemBrightness(v: Int) {
        AndroidSettings.System.putInt(context.contentResolver, AndroidSettings.System.SCREEN_BRIGHTNESS, v)
        context.contentResolver.notifyChange(systemBrightnessUri, null)
        advance(10)
    }

    /** Android's adaptive brightness on or off (`Settings.System.SCREEN_BRIGHTNESS_MODE`). */
    private fun systemAdaptiveBrightness(on: Boolean) = AndroidSettings.System.putInt(
        context.contentResolver, AndroidSettings.System.SCREEN_BRIGHTNESS_MODE,
        if (on) AndroidSettings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC else AndroidSettings.System.SCREEN_BRIGHTNESS_MODE_MANUAL,
    )

    /** The S1's shade: with Android's adaptive brightness off, a change is the slider, and the screen follows it. */
    @Test fun theSystemSliderTurnsAutoBrightnessOffAndIsFollowed() {
        systemAdaptiveBrightness(false)
        val settings = Settings(autoBrightness = true)
        val screen = policy(light = FakeSource(), settings = settings)
        screen.start(context)
        advance(31_000)

        systemBrightness(90)

        assertFalse("auto brightness off", settings.autoBrightness)
        assertEquals("no override: the system value", 0f, settings.manualBrightness, 0f)
        assertEquals(-1f, screen.brightness, 0f)
        screen.stop()
    }

    /** #1962: on a phone, Android's adaptive brightness writes the setting itself as the light changes. */
    @Test fun androidsAdaptiveBrightnessWritesLeaveAutoBrightnessOn() {
        systemAdaptiveBrightness(true)
        val light = FakeSource()
        val settings = Settings(autoBrightness = true)
        val screen = policy(light = light, settings = settings)
        screen.start(context)
        light.lux!!(300f)
        advance(31_000)
        val before = screen.brightness

        systemBrightness(90)
        systemBrightness(140)

        assertTrue("auto brightness stays on", settings.autoBrightness)
        assertEquals("nothing saved", emptyList<String>(), settings.writes)
        assertEquals("still following the room", before, screen.brightness, 0f)
        screen.stop()
    }

    @Test fun awakeBrightnessKeepsABacklightOffFrameVisible() {
        val floor = ScreenPolicy.VISIBLE_FLOOR
        assertEquals("a manual value below the floor", floor, ScreenPolicy.awakeBrightness(0.01f, null, floor), 0f)
        assertEquals("auto brightness at 0", floor, ScreenPolicy.awakeBrightness(0f, 0.8f, floor), 0f)
        assertEquals("a value above it is kept", 0.6f, ScreenPolicy.awakeBrightness(0.6f, 0f, floor), 0f)
        assertEquals("the system value at 0", floor, ScreenPolicy.awakeBrightness(-1f, 0f, floor), 0f)
        assertEquals("a visible system value stays the system's", -1f, ScreenPolicy.awakeBrightness(-1f, 200 / 255f, floor), 0f)
        assertEquals("an unreadable system value stays the system's", -1f, ScreenPolicy.awakeBrightness(-1f, null, floor), 0f)
        assertEquals("no floor elsewhere", 0f, ScreenPolicy.awakeBrightness(0f, 0f, null), 0f)
        assertEquals("no floor elsewhere", -1f, ScreenPolicy.awakeBrightness(-1f, 0f, null), 0f)
    }

    /** The Mirror came up awake and dark: following a system brightness of 0, which is its backlight off. */
    @Test fun backlightOffFollowingASystemBrightnessOfZeroStaysVisibleAndWakesVisible() {
        AndroidSettings.System.putInt(context.contentResolver, AndroidSettings.System.SCREEN_BRIGHTNESS, 0)
        val screen = policy(settings = Settings(autoBrightness = false, manualBrightness = 0f), sleepMode = SleepMode.BACKLIGHT_OFF)
        screen.start(context)
        val brightness = mutableListOf<Float>()
        screen.onBrightness = { brightness += it }
        assertEquals("awake at the floor, not at 0", listOf(ScreenPolicy.VISIBLE_FLOOR), brightness)
        assertEquals("still following the system value", -1f, screen.brightness, 0f)

        screen.sleep(ScreenReason.HOME_ASSISTANT)
        screen.wake(ScreenReason.HOME_ASSISTANT)
        assertEquals("the blackout is 0, the wake visible", listOf(ScreenPolicy.VISIBLE_FLOOR, 0f, ScreenPolicy.VISIBLE_FLOOR), brightness)
        screen.stop()
    }

    /** onBrightness attached before start(): the first value came without the system's, so start sends the floor. */
    @Test fun backlightOffAHookAttachedBeforeStartGetsTheFloorAtStart() {
        AndroidSettings.System.putInt(context.contentResolver, AndroidSettings.System.SCREEN_BRIGHTNESS, 0)
        val screen = policy(settings = Settings(autoBrightness = false, manualBrightness = 0f), sleepMode = SleepMode.BACKLIGHT_OFF)
        val brightness = mutableListOf<Float>()
        screen.onBrightness = { brightness += it }
        screen.start(context)
        assertEquals("the floor once the system value is known", ScreenPolicy.VISIBLE_FLOOR, brightness.last(), 0f)
        screen.stop()
    }

    @Test fun backlightOffTheSystemValueIsFollowedAgainOnceItIsVisible() {
        AndroidSettings.System.putInt(context.contentResolver, AndroidSettings.System.SCREEN_BRIGHTNESS, 200)
        val screen = policy(settings = Settings(autoBrightness = false, manualBrightness = -1f), sleepMode = SleepMode.BACKLIGHT_OFF)
        screen.start(context)
        val brightness = mutableListOf<Float>()
        screen.onBrightness = { brightness += it }
        assertEquals("a visible system value: no override", listOf(-1f), brightness)

        systemBrightness(0)
        assertEquals("slid to 0: the floor", listOf(-1f, ScreenPolicy.VISIBLE_FLOOR), brightness)
        systemBrightness(0)
        assertEquals("said once", listOf(-1f, ScreenPolicy.VISIBLE_FLOOR), brightness)
        systemBrightness(120)
        assertEquals("back to the system's own", listOf(-1f, ScreenPolicy.VISIBLE_FLOOR, -1f), brightness)

        screen.sleep(ScreenReason.HOME_ASSISTANT)
        systemBrightness(0)
        assertEquals("a blackout stays at 0", listOf(-1f, ScreenPolicy.VISIBLE_FLOOR, -1f, 0f), brightness)
        screen.stop()
    }

    @Config(sdk = [23, 34])
    @Test fun everyManualStepReachesTheWindowSubjectToAndroidsMinimum() {
        val least = WindowBrightness.least(context)
        for (mode in listOf(SleepMode.BACKLIGHT_OFF, SleepMode.LOCK)) {
            val screen = policy(settings = Settings(autoBrightness = false), sleepMode = mode)
            screen.start(context)
            var window = -1f
            screen.onBrightness = { window = it }
            for (step in 0..100) {
                val level = step.coerceAtLeast(1) / 100f
                screen.setManualBrightness(step / 100f)
                assertEquals("$mode at $step%", maxOf(least, level), window, 0f)
                assertEquals(level, screen.currentBrightness(), 0f)
            }
            screen.stop()
        }
    }

    @Config(sdk = [23])
    @Test fun setupAndManageCodesTemporarilyLiftASavedDimLevel() {
        val screen = policy(settings = Settings(autoBrightness = false, manualBrightness = 0.01f), sleepMode = SleepMode.BACKLIGHT_OFF)
        screen.start(context)
        var window = -1f
        screen.onBrightness = { window = it }
        assertEquals(0.01f, window, 0f)
        screen.sleep(ScreenReason.HOME_ASSISTANT)
        screen.setManualBrightness(0.05f)
        screen.stayReadable(ScreenReason.SETUP, true)
        assertEquals(0f, window, 0f)
        screen.wake(ScreenReason.SETUP)
        assertEquals(ScreenPolicy.VISIBLE_FLOOR, window, 0f)
        screen.stayReadable(ScreenReason.shard("code"), true)
        screen.stayReadable(ScreenReason.SETUP, false)
        assertEquals(ScreenPolicy.VISIBLE_FLOOR, window, 0f)
        assertEquals(0.05f, screen.currentBrightness(), 0f)
        screen.stayReadable(ScreenReason.shard("code"), false)
        assertEquals(0.05f, window, 0f)
        screen.sleep(ScreenReason.HOME_ASSISTANT)
        screen.wake(ScreenReason.HOME_ASSISTANT)
        assertEquals(0.05f, window, 0f)
        screen.stop()
    }

    @Test fun anAlertLiftsADimScreenUntilTheLastHoldEnds() {
        val screen = policy(settings = Settings(autoBrightness = false, manualBrightness = 0.05f), sleepMode = SleepMode.BACKLIGHT_OFF)
        screen.start(context)
        var window = -1f
        screen.onBrightness = { window = it }
        screen.hold(ScreenReason.NOTIFICATION)
        assertEquals(0.1f, window, 0f)
        screen.hold(ScreenReason.TIMER)
        screen.release(ScreenReason.NOTIFICATION)
        assertEquals(0.1f, window, 0f)
        screen.release(ScreenReason.TIMER)
        assertEquals(0.05f, window, 0f)
        screen.stop()
    }

    @Test fun movingTheSystemSliderBelowTheFloorEndsADimManualOverride() {
        systemAdaptiveBrightness(false)
        val settings = Settings(autoBrightness = false, manualBrightness = 0.05f)
        val screen = policy(settings = settings, sleepMode = SleepMode.BACKLIGHT_OFF)
        screen.start(context)
        var window = -1f
        screen.onBrightness = { window = it }
        advance(31_000)
        assertEquals(0.05f, window, 0f)
        systemBrightness(5)
        assertEquals(0f, settings.manualBrightness, 0f)
        assertEquals(0.1f, window, 0f)
        assertEquals(0.1f, screen.currentBrightness(), 0f)
        screen.stop()
    }

    @Test fun onlyAutomaticBrightnessKeepsTheFloorAtTheSameLevel() {
        val light = FakeSource()
        val settings = Settings().apply { maxBrightness = 0.05f }
        val screen = policy(light = light, settings = settings, sleepMode = SleepMode.BACKLIGHT_OFF)
        screen.start(context)
        var window = -1f
        screen.onBrightness = { window = it }
        light.lux!!(0f)
        assertTrue(settings.autoBrightness)
        assertEquals(0.05f, screen.brightness, 0f)
        assertEquals(ScreenPolicy.VISIBLE_FLOOR, window, 0f)
        screen.setManualBrightness(0.05f)
        assertFalse(settings.autoBrightness)
        assertEquals(0.05f, screen.brightness, 0f)
        assertEquals(0.05f, window, 0f)
        settings.autoBrightness = true
        screen.refreshBrightness()
        assertEquals(ScreenPolicy.VISIBLE_FLOOR, window, 0f)
        screen.stop()
    }

    private fun screenGoes(on: Boolean) {
        shadowOf(context.getSystemService(PowerManager::class.java)).setIsInteractive(on)
        context.sendBroadcast(Intent(if (on) Intent.ACTION_SCREEN_ON else Intent.ACTION_SCREEN_OFF))
        shadowOf(android.os.Looper.getMainLooper()).idle()
    }

    /** Android drops the window's value while the screen is off, and a still page gets it back only when asked again (#3912). */
    @Test fun theBrightnessIsAskedForAgainAsTheScreenComesOn() {
        val screen = policy(settings = Settings(autoBrightness = false, manualBrightness = 0.2f))
        screen.start(context)
        val brightness = mutableListOf<Float>()
        screen.onBrightness = { brightness += it }
        brightness.clear()
        screenGoes(on = false)
        assertEquals("nothing to light with the screen off", emptyList<Float>(), brightness)
        screenGoes(on = true)
        assertEquals(listOf(0.2f), brightness)
        advance(5_000)
        assertEquals("once", listOf(0.2f), brightness)
        screen.stop()
    }

    @Test fun whatIsAskedForOnAWakeIsTheNewestValue() {
        val light = FakeSource()
        val settings = Settings(autoBrightness = true)
        val screen = policy(light = light, settings = settings)
        screen.start(context)
        val brightness = mutableListOf<Float>()
        screen.onBrightness = { brightness += it }
        light.lux!!(0f)
        assertEquals(0.1f, brightness.last(), 0.001f)
        screenGoes(on = false)
        // Set from Home Assistant with the screen off: that's the one the wake asks for, not the one before it.
        screen.setManualBrightness(0.7f)
        brightness.clear()
        screenGoes(on = true)
        assertEquals(listOf(0.7f), brightness)

        // A change with the screen on is the last word: nothing sent for the wake comes after it.
        screen.setManualBrightness(0.3f)
        advance(5_000)
        assertEquals(listOf(0.7f, 0.3f), brightness)
        screen.stop()
    }

    @Test fun aLightChangeRightAfterAWakeWins() {
        val light = FakeSource()
        val screen = policy(light = light)
        screen.start(context)
        val brightness = mutableListOf<Float>()
        screen.onBrightness = { brightness += it }
        light.lux!!(0f)
        screenGoes(on = false)
        brightness.clear()
        screenGoes(on = true)
        light.lux!!(1000f)
        val brighter = brightness.last()
        assertTrue("dim first, then the new light: $brightness", brightness.first() < 0.11f && brighter > 0.3f)
        advance(5_000)
        assertEquals("nothing older comes after it: $brightness", brightness.sorted(), brightness)
        assertEquals("and it gets there (#4439)", 1f, brightness.last(), 0f)
        screen.stop()
    }

    /** Someone holding the screen on (an alert at full brightness) while it wakes, and letting go after. */
    @Test fun aHoldsFullBrightnessIsAskedForOnAWakeAndEndsAsBefore() {
        val light = FakeSource()
        val screen = policy(light = light, settings = Settings().apply { maxBrightness = 0.4f })
        screen.start(context)
        val brightness = mutableListOf<Float>()
        screen.onBrightness = { brightness += it }
        light.lux!!(1000f)
        assertEquals(0.4f, brightness.last(), 0.001f)
        screenGoes(on = false)
        screen.hold(ScreenReason.NOTIFICATION)
        screenGoes(on = true)
        assertEquals(1f, brightness.last(), 0.001f)
        screen.release(ScreenReason.NOTIFICATION)
        assertEquals(0.4f, brightness.last(), 0.001f)
        screen.stop()
    }

    /**
     * Android 11 and later ignore a window brightness below the device's minimum and light the screen at the system's
     * setting: 1 to 3% on a Shelly Wall Display XL came out brighter, not darker (#3912).
     */
    @Config(sdk = [30, 34])
    @Test fun aValueBelowTheDevicesMinimumIsLiftedToIt() {
        // Android's own default, and the XL's: 10 of 255.
        val least = 9 / 254f
        val screen = policy(settings = Settings(autoBrightness = false, manualBrightness = 0.6f))
        screen.start(context)
        val brightness = mutableListOf<Float>()
        screen.onBrightness = { brightness += it }
        for (b in listOf(0.01f, 0.02f, 0.03f)) {
            screen.setManualBrightness(b)
            assertTrue("$b is asked for as ${brightness.last()}", brightness.last() >= least && brightness.last() < least + 0.001f)
        }
        screen.setManualBrightness(0.04f)
        assertEquals("above it, as asked", 0.04f, brightness.last(), 0f)
        screen.stop()
    }

    /** A device's float minimum counts only beside a float maximum and default, as Android itself reads them. */
    @Test fun theDevicesMinimumIsReadAsAndroidReadsIt() {
        fun least(min: Float?, max: Float?, default: Float?, integer: Int? = 10) = WindowBrightness.least(min, max, default, integer)
        val fromInteger = 9 / 254f + 0.0005f
        assertEquals("none set, as on the Shelly XL", fromInteger, least(-2f, -2f, -2f), 1e-6f)
        assertEquals("all set", 0.0125f, least(0.012f, 1f, 0.4f), 1e-6f)
        assertEquals("only the minimum: not taken", fromInteger, least(0.012f, -2f, -2f), 1e-6f)
        assertEquals("one missing", fromInteger, least(0.012f, 1f, null), 1e-6f)
        assertEquals("the default not set", fromInteger, least(0.012f, 1f, -2f), 1e-6f)
        assertEquals("a device that says nothing", 0f, least(null, null, null, integer = null), 0f)
        assertEquals("1 of 255 is all the way down", 0.0005f, least(-2f, -2f, -2f, integer = 1), 1e-6f)
    }

    /** Older versions raise a low value themselves, and "follow the system" stays that. */
    @Config(sdk = [29])
    @Test fun lockFramesHaveNoFloor() {
        AndroidSettings.System.putInt(context.contentResolver, AndroidSettings.System.SCREEN_BRIGHTNESS, 0)
        val screen = policy(settings = Settings(autoBrightness = false, manualBrightness = -1f))
        screen.start(context)
        val brightness = mutableListOf<Float>()
        screen.onBrightness = { brightness += it }
        screen.setManualBrightness(0.01f)
        assertEquals(listOf(-1f, 0.01f), brightness)
        screen.stop()
    }

    /** The default: every frame but the Mirror turns Android's display off, as before. */
    @Test fun lockSleepStillLocksAndNeverBlacksOut() {
        activeAdmin()
        val screen = policy(settings = Settings().apply { idleOffSec = 30 })
        screen.start(context)
        val h = Hooks(screen)

        advance(31_000)

        assertTrue("lockNow", lockedNow())
        assertEquals(emptyList<Boolean>(), h.blackout)
        assertFalse(screen.blackout)
        assertFalse("no brightness 0", 0f in h.brightness)
        screen.stop()
    }

    @Test fun currentBrightnessHandlesZeroSystemBrightnessAndVisibleFloor() {
        AndroidSettings.System.putInt(context.contentResolver, AndroidSettings.System.SCREEN_BRIGHTNESS, 0)

        // Lock frame following system brightness 0 reports the slider minimum (1%), not 100%.
        val normal = policy(settings = Settings(autoBrightness = false, manualBrightness = -1f))
        normal.start(context)
        assertEquals(0.01f, normal.currentBrightness(), 0.0001f)
        normal.stop()

        // Backlight-off frame (Mirror) following system brightness 0 reports its 10% visible floor.
        val mirror = policy(settings = Settings(autoBrightness = false, manualBrightness = -1f), sleepMode = SleepMode.BACKLIGHT_OFF)
        mirror.start(context)
        assertEquals(ScreenPolicy.VISIBLE_FLOOR, mirror.currentBrightness(), 0.0001f)
        // A manual value below the system floor keeps its slider position.
        mirror.setManualBrightness(0.01f)
        assertEquals(0.01f, mirror.currentBrightness(), 0.0001f)
        mirror.stop()

        // Before start(), savedManual is honored.
        val unstartedMirror = policy(settings = Settings(autoBrightness = false, manualBrightness = -1f), sleepMode = SleepMode.BACKLIGHT_OFF)
        assertEquals(0.01f, unstartedMirror.currentBrightness(savedManual = 0.01f), 0.0001f)
        assertEquals(0.65f, unstartedMirror.currentBrightness(savedManual = 0.65f), 0.0001f)
    }

    /** A touch on a live badge over the screensaver: the screen stays on 30 s more, and the idle count that shows the screensaver runs on. */
    @Test fun aQuietTouchPutsOffSleepWithoutEndingTheScreensaver() {
        val screen = policy(sleepMode = SleepMode.BACKLIGHT_OFF)
        var ends = 0
        screen.onIdle = { if (it == 0L) ends++ }
        screen.start(context)
        try {
            advance(110_000)
            ends = 0
            screen.keepAwakeQuietly()
            advance(28_000)
            assertFalse("past the 120 s timeout, still on", screen.blackout)
            assertEquals("nothing ended the idle period", 0, ends)
            advance(4_000)
            assertTrue(screen.blackout)
        } finally { screen.stop() }
    }

    @Test fun nonFiniteManualBrightnessIsRefusedAndStoredNaNHealsOnStart() {
        val settings = Settings(autoBrightness = true, manualBrightness = Float.NaN)
        val screen = policy(settings = settings)
        screen.start(context)
        try {
            assertEquals("stored NaN healed to system default", -1f, settings.manualBrightness, 0f)
            assertTrue(settings.autoBrightness)
            for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
                screen.setManualBrightness(bad)
            }
            assertTrue("auto brightness untouched", settings.autoBrightness)
            assertEquals(-1f, settings.manualBrightness, 0f)
        } finally { screen.stop() }
    }

    private companion object {
        /** Clarity's fake Home Assistant, as run.sh shows it. */
        const val FAKE = "http://127.0.0.1:8089/clarity-ref/start"
    }
}
