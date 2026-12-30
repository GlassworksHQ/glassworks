/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.screen

import android.app.Application
import android.content.Context
import android.os.Looper
import dev.glassworks.frame.SleepMode
import dev.glassworks.pane.PanelSignals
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
import java.time.Duration

/** A wake on someone else's behalf (a shard, #2489) does what a touch does and no more: never past a screen turned off. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class WakeForTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    private class Settings : ScreenSettings {
        override var autoBrightness = true
        override var manualBrightness = -1f
        override var screenMode = "presence"
        override val wakeOnApproach = true
        override var idleOffSec = 30
        override val presenceRangeM = 0f
        override val minBrightness = 0.1f
        override var maxBrightness = 1f
        override var screenOffByRequest = false
    }

    private class Button : ScreenButtonSource {
        var press: (() -> Unit)? = null
        override fun start(onPress: () -> Unit) { press = onPress }
        override fun stop() { press = null }
    }

    private fun policy(sleepMode: SleepMode = SleepMode.LOCK, button: ScreenButtonSource? = null, settings: Settings = Settings()) = ScreenPolicy(
        null, null, admin = Application::class.java, settings = { settings },
        logTag = "Test.Screen", wakeLockTag = "test:wake", sleepMode = sleepMode, screenButton = button,
    ).also { it.start(context) }

    private fun idle(seconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))

    @After fun quiet() = PanelSignals.listen(null, emptySet())

    @Test fun refusedWhileHomeAssistantKeepsTheScreenOffAndAllowedAgainAfterATouchWakesIt() {
        val screen = policy()
        screen.sleep(ScreenReason.HOME_ASSISTANT)
        assertTrue(screen.offByRequest)
        assertFalse("Home Assistant turned it off", screen.wakeFor(ScreenReason.shard("shard:a")))
        screen.wake(ScreenReason.TOUCH)
        assertFalse(screen.offByRequest)
        assertTrue(screen.wakeFor(ScreenReason.shard("shard:a")))
    }

    @Test fun aSleepHomeAssistantAskedForOutlivesARestartOfTheAppWhileTheScreenStaysDark() {
        val kept = Settings()
        val before = policy(settings = kept)
        before.sleep(ScreenReason.HOME_ASSISTANT)
        assertTrue(kept.screenOffByRequest)
        before.stop()
        // The app restarts with the display still dark: the new policy still refuses.
        shadowOf(context.getSystemService(android.os.PowerManager::class.java)).setIsInteractive(false)
        val after = policy(settings = kept)
        assertTrue(after.offByRequest)
        assertFalse(after.wakeFor(ScreenReason.shard("shard:a")))
        // Something else wakes it (a touch): gone, here and for the next start.
        after.wake(ScreenReason.TOUCH)
        assertFalse(kept.screenOffByRequest)
        assertTrue(after.wakeFor(ScreenReason.shard("shard:a")))
    }

    @Test fun homeAssistantTurningTheScreenBackOnClearsTheKeptSleepSoWakesWorkAgain() {
        val kept = Settings()
        val screen = policy(settings = kept)
        screen.sleep(ScreenReason.HOME_ASSISTANT)
        assertTrue(kept.screenOffByRequest)
        assertFalse(screen.wakeFor(ScreenReason.shard("shard:a")))
        // Home Assistant lets the screen come back: nothing keeps refusing, now or after a restart.
        screen.wake(ScreenReason.HOME_ASSISTANT)
        assertFalse(screen.offByRequest)
        assertFalse(kept.screenOffByRequest)
        assertTrue(screen.wakeFor(ScreenReason.shard("shard:a")))
    }

    @Test fun aKeptSleepIsDroppedWhenTheAppStartsWithTheScreenLit() {
        val kept = Settings().apply { screenOffByRequest = true }
        shadowOf(context.getSystemService(android.os.PowerManager::class.java)).setIsInteractive(true)
        val screen = policy(settings = kept)
        assertFalse(screen.offByRequest)
        assertFalse(kept.screenOffByRequest)
        assertTrue(screen.wakeFor(ScreenReason.shard("shard:a")))
    }

    @Test fun refusedOnABacklightOffFrameWhoseLightHomeAssistantTurnedOff() {
        val screen = policy(SleepMode.BACKLIGHT_OFF)
        screen.sleep(ScreenReason.HOME_ASSISTANT)
        assertFalse(screen.screenOn)
        assertFalse(screen.wakeFor(ScreenReason.shard("shard:a")))
        assertFalse("still dark", screen.screenOn)
    }

    @Test fun anIdleSleepIsNoRequestSoItWakesAsATouchWould() {
        val screen = policy(SleepMode.BACKLIGHT_OFF)
        idle(31)
        assertFalse(screen.screenOn)
        assertFalse(screen.offByRequest)
        assertTrue(screen.wakeFor(ScreenReason.shard("shard:a")))
        assertTrue(screen.screenOn)
    }

    @Test fun aWakeOverTheScreensaverEndsItAsATouchWould() {
        val screen = policy(SleepMode.BACKLIGHT_OFF)
        val told = ArrayList<Long>()
        screen.onIdle = { told += it }
        idle(20)
        assertTrue("the screensaver hears how long the panel has been idle", told.any { it > 0 })
        told.clear()
        assertTrue(screen.wakeFor(ScreenReason.shard("shard:a")))
        assertEquals("idle time 0: the screensaver goes, as for a touch", 0L, told.first())
        assertTrue(screen.screenOn)
    }

    @Test fun aWakeAfterAnIdleSleepLightsTheScreenAsATouchWould() {
        val screen = policy(SleepMode.BACKLIGHT_OFF)
        idle(31)
        assertFalse(screen.screenOn)
        assertTrue(screen.wakeFor(ScreenReason.shard("shard:a")))
        assertTrue(screen.screenOn)
        assertFalse(screen.offByRequest)
    }

    @Test fun itKeepsTheScreenOnUntilItEndsThenTheIdleTimeoutCountsFromThen() {
        val screen = policy(SleepMode.BACKLIGHT_OFF)
        assertTrue(screen.wakeFor(ScreenReason.shard("shard:a")))
        idle(60)
        assertTrue("past the idle timeout, still held", screen.screenOn)
        screen.endWake(ScreenReason.shard("shard:a"))
        idle(20)
        assertTrue(screen.screenOn)
        idle(11)
        assertFalse(screen.screenOn)
    }

    @Test fun itEndsOnItsOwnAfterItsLimit() {
        val screen = policy(SleepMode.BACKLIGHT_OFF)
        assertTrue(screen.wakeFor(ScreenReason.shard("shard:a"), maxMs = 40_000))
        idle(41)
        assertTrue("its limit only starts the countdown", screen.screenOn)
        idle(31)
        assertFalse(screen.screenOn)
    }

    @Test fun aSleepHomeAssistantAsksForEndsEveryWakeAndTheScreenStaysOffAfterATouch() {
        val screen = policy(SleepMode.BACKLIGHT_OFF)
        assertTrue(screen.wakeFor(ScreenReason.shard("shard:a")))
        screen.sleep(ScreenReason.HOME_ASSISTANT)
        screen.wake(ScreenReason.TOUCH)
        idle(31)
        assertFalse("the shard's wake didn't survive Home Assistant's sleep", screen.screenOn)
    }

    @Test fun theScreenKeyIsAKeyPressForWhoeverListensAndTurningOffByItCountsAsAsked() {
        val keys = ArrayList<Pair<String, String>>()
        PanelSignals.listen(object : PanelSignals.Listener {
            override fun key(key: String, type: String) { keys += key to type }
            override fun playersChanged() {}
        }, setOf(PanelSignals.Kind.KEYS))
        val button = Button()
        val screen = policy(SleepMode.BACKLIGHT_OFF, button)
        button.press!!()
        assertEquals(listOf("screen" to "press"), keys)
        assertFalse(screen.screenOn)
        assertFalse("the person turned it off with the key", screen.wakeFor(ScreenReason.shard("shard:a")))
    }
}
