/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.screen

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.os.PowerManager
import dev.glassworks.frame.SleepMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** Auto brightness gets all the way to the room's level, also from a sensor that goes quiet once the light is steady (#4439). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AutoBrightnessTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    private class Settings : ScreenSettings {
        override var screenMode = "always"
        override val wakeOnApproach = true
        override var autoBrightness = true
        override var manualBrightness = -1f
        override var idleOffSec = 120
        override val presenceRangeM = 0f
        override val minBrightness = 0.1f
        /** How often the policy worked the brightness out. */
        var looks = 0
        override var maxBrightness = 1f
            get() { looks++; return field }
        override var approachKeepsSaver = false
    }

    /** An on-change sensor: it says a value once, and nothing more until the light changes. */
    private class OnChange : LightSource {
        private var report: ((Float) -> Unit)? = null
        private var last = Float.NaN
        override fun start(context: Context, onLux: (Float) -> Unit) { report = onLux }
        override fun stop(context: Context) { report = null }
        override fun available(context: Context) = true
        fun room(lux: Float) { if (lux != last) { last = lux; report?.invoke(lux) } }
        /** What a sensor that reports constantly does. */
        fun again() { report?.invoke(last) }
    }

    private val light = OnChange()
    private val settings = Settings()
    private val sent = mutableListOf<Float>()
    private var screen: ScreenPolicy? = null

    private fun start(sleepMode: SleepMode = SleepMode.LOCK): ScreenPolicy = ScreenPolicy(
        null, light, admin = Application::class.java, settings = { settings },
        logTag = "Test.Screen", wakeLockTag = "test:wake", sleepMode = sleepMode,
    ).also {
        screen = it
        it.start(context)
        it.onBrightness = { b -> sent += b }
        sent.clear() // it says how it is as it's set
    }

    @After fun stop() { screen?.stop() }

    private fun advance(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun power(on: Boolean) {
        shadowOf(context.getSystemService(PowerManager::class.java)).setIsInteractive(on)
        context.sendBroadcast(Intent(if (on) Intent.ACTION_SCREEN_ON else Intent.ACTION_SCREEN_OFF))
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** Nothing is sent or even looked at for a minute. */
    private fun assertStill(why: String) {
        val calls = sent.size
        settings.looks = 0
        advance(60_000)
        assertEquals("$why: nothing sent", calls, sent.size)
        assertEquals("$why: nothing ticks", 0, settings.looks)
    }

    /** The report's own readings on a Shelly XL: 5, 2 and 0 lux, 200 ms apart, then silence. It stayed near 30 %. */
    @Test fun suddenDarkGetsAllTheWayDown() {
        val screen = start()
        light.room(20f)
        assertEquals(0.4967f, screen.brightness, 0.001f)
        for (lux in listOf(5f, 2f, 0f)) { light.room(lux); advance(200) }
        assertTrue("it eases: ${screen.brightness}", screen.brightness > 0.2f)
        advance(5_000)
        assertEquals(0.1f, screen.brightness, 0f)
        assertEquals("and only ever down: $sent", sent.sortedDescending(), sent)
        assertStill("dark and there")
    }

    @Test fun aSteadyFlashlightGetsAllTheWayUp() {
        val screen = start()
        light.room(0f)
        light.room(2000f)
        assertEquals("the first step is at once", 0.37f, screen.brightness, 0.001f)
        advance(5_000)
        assertEquals(1f, screen.brightness, 0f)
        assertEquals("and only ever up: $sent", sent.sorted(), sent)
        assertStill("bright and there")
    }

    @Test fun aChangeMidwayTurnsItAroundFromWhereItIs() {
        val screen = start()
        light.room(0f)
        light.room(2000f)
        advance(ScreenPolicy.EASE_MS)
        val midway = screen.brightness
        assertTrue("$midway", midway in 0.4f..0.8f)
        light.room(0f)
        assertEquals("no jump, and no step of its own", midway, screen.brightness, 0f)
        advance(ScreenPolicy.EASE_MS)
        assertEquals(midway + (0.1f - midway) * 0.3f, screen.brightness, 0.001f)
        advance(5_000)
        assertEquals(0.1f, screen.brightness, 0f)
        assertStill("back in the dark")
    }

    @Test fun theScreenGoingOffMidwayEndsItAndItWakesAtTheRoomsLevel() {
        val screen = start()
        light.room(1000f)
        light.room(0f)
        power(on = false)
        assertStill("off")
        sent.clear()
        power(on = true)
        assertEquals(listOf(0.1f), sent)
        assertEquals(0.1f, screen.brightness, 0f)
        assertStill("on again")
    }

    @Test fun aLightChangeWithTheScreenOffStartsNothing() {
        val screen = start()
        light.room(1000f)
        power(on = false)
        light.room(0f)
        assertEquals("there already", 0.1f, screen.brightness, 0f)
        assertStill("off")
    }

    @Test fun aBacklightOffSleepMidwayStaysBlack() {
        val screen = start(SleepMode.BACKLIGHT_OFF)
        light.room(1000f)
        light.room(0f)
        screen.sleep(ScreenReason.HOME_ASSISTANT)
        assertEquals(0f, sent.last(), 0f)
        assertStill("asleep")
        light.room(3f)
        assertEquals("a reading doesn't light it", 0f, sent.last(), 0f)
        assertStill("asleep in another light")
        light.room(0f)
        screen.wake(ScreenReason.TOUCH)
        assertEquals("straight to the dark room's level", 0.1f, sent.last(), 0f)
        assertStill("awake")
    }

    @Test fun aBrightnessSetByHandMidwayStays() {
        val screen = start()
        light.room(0f)
        light.room(2000f)
        screen.setManualBrightness(0.25f)
        assertEquals(0.25f, sent.last(), 0f)
        assertStill("set by hand")
        assertEquals(0.25f, screen.brightness, 0f)
    }

    /** The report's way out: it left the screen a step off the 1 % it was set to by hand, under the lowest automatic brightness. */
    @Test fun autoBrightnessBackOnEasesFromTheBrightnessSetByHand() {
        val screen = start()
        light.room(0f)
        screen.setManualBrightness(0.01f)
        settings.autoBrightness = true
        screen.refreshBrightness()
        assertEquals(0.037f, screen.brightness, 0.001f)
        advance(5_000)
        assertEquals(0.1f, screen.brightness, 0f)
    }

    /** The step still due when somebody set a brightness is gone: it doesn't keep auto brightness from starting again. */
    @Test fun autoBrightnessBackOnAfterAChangeByHandMidwayGetsThere() {
        val screen = start()
        light.room(0f)
        light.room(2000f)
        screen.setManualBrightness(0.25f)
        advance(5_000)
        assertEquals(0.25f, screen.brightness, 0f)
        settings.autoBrightness = true
        screen.refreshBrightness()
        advance(5_000)
        assertEquals(1f, screen.brightness, 0f)
        assertStill("auto again")
    }

    /** Home Assistant's night mode sets Max auto brightness: at once, and nothing older comes after it. */
    @Test fun nightDimmingMidwayWins() {
        val screen = start()
        light.room(0f)
        light.room(2000f)
        advance(ScreenPolicy.EASE_MS)
        settings.maxBrightness = 0.2f
        screen.refreshBrightness(immediate = true)
        assertEquals(0.2f, sent.last(), 0f)
        assertStill("night")
        assertEquals(0.2f, screen.brightness, 0f)
    }

    @Test fun anAlertMidwayIsAtFullBrightnessAndEndsAtTheRoomsLevel() {
        val screen = start()
        light.room(1000f)
        light.room(0f)
        screen.hold(ScreenReason.NOTIFICATION)
        assertEquals("auto brightness, at the dark room's level", 0.1f, sent.last(), 0f)
        light.room(1000f)
        settings.maxBrightness = 0.3f
        advance(ScreenPolicy.EASE_MS)
        assertTrue("past the night's limit while held", screen.brightness > 0.3f)
        screen.release(ScreenReason.NOTIFICATION)
        assertEquals(0.3f, sent.last(), 0f)
        assertStill("after the alert")
    }

    /** Easing isn't someone using the panel: the screensaver comes when it would have, and stays. */
    @Test fun theScreensaverComesAndStaysWhileItEases() {
        val screen = start()
        light.room(0f)
        var idle = 0L
        var ends = 0
        screen.onIdle = { idle = it; if (it == 0L) ends++ }
        advance(60_000)
        assertTrue(idle >= 60_000)
        ends = 0
        light.room(2000f)
        advance(5_000)
        assertEquals("the room's level behind it", 1f, screen.brightness, 0f)
        assertEquals("nothing ended it", 0, ends)
        assertTrue("$idle", idle >= 64_000)
    }

    /** How often a sensor reports makes no difference: once a second as an S1's, or five times as a phone's. */
    @Test fun aSensorThatReportsConstantlyEasesAtTheSamePace() {
        fun ramp(everyMs: Long): List<Float> {
            sent.clear()
            val screen = start()
            light.room(0f)
            light.room(2000f)
            repeat((6_000 / everyMs).toInt()) { advance(everyMs); light.again() }
            assertEquals(1f, screen.brightness, 0f)
            screen.stop()
            light.room(-1f) // forgotten: the next one starts in the dark
            return sent.toList()
        }
        val quiet = ramp(6_000)
        assertEquals("no more often than the slowest", quiet, ramp(200))
        assertEquals(quiet, ramp(1_000))
        assertTrue("small steps, not one jump: $quiet", quiet.size > 6)
    }

    /** Once it's there, a reading that flickers a little moves nothing; one that changes does. */
    @Test fun aFlickeringReadingMovesNothing() {
        val screen = start()
        light.room(200f)
        val there = screen.brightness
        repeat(50) { light.room(if (it % 2 == 0) 224f else 176f); advance(200) }
        assertEquals("one value: $sent", 1, sent.size)
        assertEquals(there, screen.brightness, 0f)
        light.room(400f)
        advance(5_000)
        assertTrue(screen.brightness > there + 0.05f)
    }

    /** A slow dusk comes in steps too small to follow one by one, and still ends at the darkest. */
    @Test fun aSlowDuskEndsAtTheDarkest() {
        val screen = start()
        light.room(0.3f)
        assertTrue(screen.brightness > 0.13f)
        light.room(0.15f)
        assertStill("too little to follow")
        light.room(0f)
        advance(5_000)
        assertEquals(0.1f, screen.brightness, 0f)
        repeat(20) { light.room(if (it % 2 == 0) 0.2f else 0f); advance(200) }
        assertEquals("and a flicker near the dark doesn't move it", 0.1f, screen.brightness, 0f)
        assertStill("dark")
    }

    @Test fun stoppingMidwayLeavesNothingBehind() {
        val screen = start()
        light.room(0f)
        light.room(2000f)
        screen.stop()
        assertStill("stopped")
    }
}
