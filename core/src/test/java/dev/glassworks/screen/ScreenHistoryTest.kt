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
import dev.glassworks.screen.ScreenHistory.Did
import dev.glassworks.screen.ScreenReason.Why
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
import kotlin.math.abs

/** What the policy tells [ScreenHistory] (#5421): each change once, and why. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ScreenHistoryTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    private class Settings(override var screenMode: String = "presence", override var wakeOnApproach: Boolean = true) : ScreenSettings {
        override var autoBrightness = false
        override var manualBrightness = 0.6f
        override var idleOffSec = 5
        override val presenceRangeM = 0f
        override val minBrightness = 0.1f
        override var maxBrightness = 1f
        override var dimBrightness = 0.05f
        override var screenOffByRequest = false
    }

    private class Near : PresenceSource {
        var say: (Boolean, Float) -> Unit = { _, _ -> }
        override fun start(context: Context, onReading: (near: Boolean, raw: Float) -> Unit) { say = onReading }
        override fun stop(context: Context) {}
        /** Somebody comes, and goes again. */
        fun passes() { say(true, 1f); say(false, 5f) }
    }

    private class Button : ScreenButtonSource {
        var press: () -> Unit = {}
        override fun start(onPress: () -> Unit) { press = onPress }
        override fun stop() {}
    }

    private val near = Near()
    private val button = Button()
    private val screens = mutableListOf<ScreenPolicy>()

    /** On a [SleepMode.BACKLIGHT_OFF] frame the screen goes off and on at once; on a [SleepMode.LOCK] one Android says when ([power]). */
    private fun policy(settings: Settings = Settings(), sleepMode: SleepMode = SleepMode.BACKLIGHT_OFF) = ScreenPolicy(
        near, null, admin = Application::class.java, settings = { settings },
        logTag = "Test.Screen", wakeLockTag = "test:wake", sleepMode = sleepMode, screenButton = button,
    ).also { it.start(context); screens += it }

    @After fun stop() = screens.forEach { it.stop() }

    private fun advance(seconds: Int) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds.toLong()))

    private fun power(on: Boolean) {
        shadowOf(context.getSystemService(PowerManager::class.java)).setIsInteractive(on)
        context.sendBroadcast(Intent(if (on) Intent.ACTION_SCREEN_ON else Intent.ACTION_SCREEN_OFF))
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** Oldest first, as it happened. */
    private fun ScreenPolicy.did() = history.latest().asReversed().map { it.did to it.why }

    @Test fun aPanelThatJustStartedHasNothingToTell() {
        val screen = policy()
        screen.wake(ScreenReason.HOME_ASSISTANT)
        screen.userActivity()
        assertEquals("on already", emptyList<Any>(), screen.did())
    }

    @Test fun eachReasonThatWakesTheScreenIsToldAsItsKind() {
        val screen = policy()
        val kinds = mapOf(
            ScreenReason.TOUCH to Why.TOUCH, ScreenReason.KEY to Why.KEY, ScreenReason.INTENT to Why.APP,
            ScreenReason.HOME_ASSISTANT to Why.HOME_ASSISTANT, ScreenReason.SCREEN_MODE to Why.HOME_ASSISTANT,
            ScreenReason.SETTINGS to Why.SETTINGS, ScreenReason.REMOTE_CONTROL to Why.MANAGE, ScreenReason.IDENTIFY to Why.MANAGE,
            ScreenReason.PANEL_CODE to Why.CODE, ScreenReason.NOTIFICATION to Why.NOTIFICATION, ScreenReason.TIMER to Why.TIMER,
            ScreenReason.VOICE to Why.VOICE, ScreenReason.VIDEO to Why.CALL, ScreenReason.UPDATE to Why.UPDATE,
            ScreenReason.SETUP to Why.SETUP, ScreenReason.SETUP_NO_TOUCH to Why.SETUP, ScreenReason.IMPROV to Why.SETUP,
            ScreenReason.IMPROV_IDENTIFY to Why.SETUP, ScreenReason.INSTALLER_WIFI to Why.SETUP,
            ScreenReason.SHARD to Why.SHARD, ScreenReason.shard("a shard's own words") to Why.SHARD,
        )
        for ((reason, why) in kinds) {
            screen.sleep(ScreenReason.HOME_ASSISTANT)
            screen.wake(reason)
            assertEquals(reason.log, listOf(Did.OFF to Why.HOME_ASSISTANT, Did.ON to why), screen.did().takeLast(2))
        }
    }

    @Test fun somebodyNearTheScreenButtonAndTheIdleTimeoutAreToldToo() {
        val screen = policy()
        advance(7)
        near.passes()
        button.press()
        button.press()
        assertEquals(listOf(Did.OFF to Why.IDLE, Did.ON to Why.NEAR, Did.OFF to Why.BUTTON, Did.ON to Why.BUTTON), screen.did())
        assertEquals("the timeout it had", 5, screen.history.latest().last().seconds)
    }

    @Test fun whereAndroidTurnsTheDisplayOffTheReasonIsWhoAskedForItAndElseThePowerButton() {
        val screen = policy(sleepMode = SleepMode.LOCK)
        screen.sleep(ScreenReason.HOME_ASSISTANT)
        assertEquals("not before it is off", emptyList<Any>(), screen.did())
        power(false)
        screen.wake(ScreenReason.NOTIFICATION)
        power(true)
        assertEquals(listOf(Did.OFF to Why.HOME_ASSISTANT, Did.ON to Why.NOTIFICATION), screen.did())
        power(false)
        power(true)
        assertEquals("nobody asked", listOf(Did.OFF to Why.POWER, Did.ON to Why.POWER), screen.did().drop(2))
        screen.wake(ScreenReason.TOUCH)
        advance(1)
        power(false)
        advance(60)
        power(true)
        assertEquals("the touch before it has nothing to do with it", listOf(Did.OFF to Why.POWER, Did.ON to Why.POWER), screen.did().drop(4))
    }

    @Test fun aDimmedScreenIsBrightAgainAndTheLowestStepIsBlack() {
        val settings = Settings("dim")
        val screen = policy(settings, SleepMode.LOCK)
        advance(20)
        near.passes()
        advance(7)
        settings.dimBrightness = 0f
        screen.refreshDim(ScreenReason.HOME_ASSISTANT)
        screen.wake(ScreenReason.TOUCH)
        assertEquals(
            listOf(Did.DIMMED to Why.IDLE, Did.BRIGHT to Why.NEAR, Did.DIMMED to Why.IDLE, Did.BLACK to Why.HOME_ASSISTANT, Did.ON to Why.TOUCH),
            screen.did(),
        )
    }

    @Test fun aDimmedScreenThatNoLongerDimsIsBrightBecauseTheModeChanged() {
        val settings = Settings("dim")
        val screen = policy(settings, SleepMode.LOCK)
        advance(7)
        settings.screenMode = "always"
        advance(2)
        assertEquals(listOf(Did.DIMMED to Why.IDLE, Did.BRIGHT to Why.SLEEP_MODE), screen.did())
    }

    @Test fun aBlackScreenThatIsToTurnOffDoesBecauseTheModeChanged() {
        val settings = Settings("dim").apply { dimBrightness = 0f }
        val screen = policy(settings, SleepMode.LOCK)
        advance(7)
        settings.screenMode = "presence"
        advance(1)
        power(false)
        assertEquals(listOf(Did.BLACK to Why.IDLE, Did.OFF to Why.SLEEP_MODE), screen.did())
    }

    @Test fun whatKeptTheScreenOnIsToldOnceItIsOverAndOnlyIfTheScreenHadGoneOff() {
        val keeps = listOf<Triple<Why, (ScreenPolicy) -> Unit, (ScreenPolicy) -> Unit>>(
            Triple(Why.NOTIFICATION, { it.hold(ScreenReason.NOTIFICATION) }, { it.release(ScreenReason.NOTIFICATION) }),
            Triple(Why.VOICE, { it.voiceRunning(true) }, { it.voiceRunning(false) }),
            Triple(Why.CALL, { it.stayOn(ScreenReason.VIDEO, true) }, { it.stayOn(ScreenReason.VIDEO, false) }),
            Triple(Why.CALL, { it.intercom.show(true) }, { it.intercom.show(false) }),
            Triple(Why.MANAGE, { it.stayReadable(ScreenReason.REMOTE_CONTROL, true) }, { it.stayReadable(ScreenReason.REMOTE_CONTROL, false) }),
            Triple(Why.CODE, { it.stayReadable(ScreenReason.PANEL_CODE_SHOWN, true) }, { it.stayReadable(ScreenReason.PANEL_CODE_SHOWN, false) }),
            Triple(Why.SETUP, { it.stayOn(ScreenReason.SETUP_HOTSPOT, true) }, { it.stayOn(ScreenReason.SETUP_HOTSPOT, false) }),
            Triple(Why.NOT_READY, { it.stayOn(ScreenReason.NOT_READY, true) }, { it.stayOn(ScreenReason.NOT_READY, false) }),
            Triple(Why.SHARD, { it.wakeFor(ScreenReason.shard("a")) }, { it.endWake(ScreenReason.shard("a")) }),
            Triple(Why.TEST, { it.testHold(context, 600) }, { it.testHold(context, 0) }),
        )
        for ((why, start, end) in keeps) {
            val long = policy()
            start(long)
            advance(20)
            assertEquals("$why: not while it lasts", emptyList<Any>(), long.did())
            end(long)
            advance(8)
            assertEquals("$why", listOf(Did.STAYED to why, Did.OFF to Why.IDLE), long.did())
            long.stop()
            val short = policy()
            start(short)
            advance(2)
            end(short)
            advance(8)
            assertEquals("$why: too short to matter", listOf(Did.OFF to Why.IDLE), short.did())
            short.stop()
        }
    }

    @Test fun nothingKeptTheScreenOnForSomebodyWhoWasThereAnyway() {
        val screen = policy()
        near.say(true, 1f)
        screen.stayOn(ScreenReason.VIDEO, true)
        advance(20)
        screen.stayOn(ScreenReason.VIDEO, false)
        near.say(false, 5f)
        advance(8)
        assertEquals(listOf(Did.OFF to Why.IDLE), screen.did())
    }

    @Test fun twoThingsInARowKeepItOnAsOne() {
        val screen = policy()
        screen.hold(ScreenReason.NOTIFICATION)
        advance(3)
        screen.stayOn(ScreenReason.VIDEO, true)
        screen.release(ScreenReason.NOTIFICATION)
        advance(4)
        screen.stayOn(ScreenReason.VIDEO, false)
        advance(8)
        assertEquals("the one there as the timeout passed", listOf(Did.STAYED to Why.CALL, Did.OFF to Why.IDLE), screen.did())
    }

    @Test fun whatTakesOverOnceTheScreenWouldHaveGoneOffDoesNotTakeTheReason() {
        val screen = policy()
        screen.hold(ScreenReason.NOTIFICATION)
        advance(8)
        screen.stayOn(ScreenReason.VIDEO, true)
        screen.release(ScreenReason.NOTIFICATION)
        advance(4)
        screen.stayOn(ScreenReason.VIDEO, false)
        advance(8)
        assertEquals(listOf(Did.STAYED to Why.NOTIFICATION, Did.OFF to Why.IDLE), screen.did())
    }

    @Test fun whatKeptTheScreenOnIsToldWhenItIsToStayOnAlwaysFromThen() {
        val settings = Settings()
        val screen = policy(settings)
        screen.hold(ScreenReason.NOTIFICATION)
        advance(8)
        settings.screenMode = "always"
        advance(2)
        screen.release(ScreenReason.NOTIFICATION)
        advance(20)
        assertEquals(listOf(Did.STAYED to Why.NOTIFICATION), screen.did())
    }

    @Test fun aWakeOfAScreenThatIsOnHasNothingToDoWithWhatLightsItNext() {
        val screen = policy(sleepMode = SleepMode.LOCK)
        screen.wake(ScreenReason.NOTIFICATION)
        screen.sleep(ScreenReason.HOME_ASSISTANT)
        power(false)
        advance(1)
        power(true)
        assertEquals(listOf(Did.OFF to Why.HOME_ASSISTANT, Did.ON to Why.POWER), screen.did())
    }

    @Test fun norHasAWakeThatASleepOvertook() {
        val screen = policy(sleepMode = SleepMode.LOCK)
        power(false)
        screen.wake(ScreenReason.NOTIFICATION)
        screen.sleep(ScreenReason.HOME_ASSISTANT)
        power(false)
        power(true)
        assertEquals(listOf(Did.OFF to Why.POWER, Did.ON to Why.POWER), screen.did())
    }

    /** Without device admin a sleep waits for Android's own timeout, and any use ends it. */
    @Test fun aSleepThatWasCanceledHasNothingToDoWithWhatTurnsTheScreenOffNext() {
        val uses = mapOf<String, (ScreenPolicy) -> Unit>("a touch" to { it.userActivity() }, "a wake" to { it.wake(ScreenReason.TIMER) })
        for ((what, use) in uses) {
            val screen = policy(sleepMode = SleepMode.LOCK)
            screen.sleep(ScreenReason.HOME_ASSISTANT)
            advance(2)
            use(screen)
            advance(1)
            power(false)
            assertEquals(what, listOf(Did.OFF to Why.POWER), screen.did())
            power(true)
            screen.stop()
        }
    }

    /** Android tells of the sleep only when the wake after it has lit the display again. */
    @Test fun aSleepToldLateKeepsItsReasonAndSoDoesTheFirstWakeAfterIt() {
        val display = shadowOf(context.getSystemService(PowerManager::class.java))
        val screen = policy(sleepMode = SleepMode.LOCK)
        screen.sleep(ScreenReason.HOME_ASSISTANT)
        display.setIsInteractive(false)
        screen.wake(ScreenReason.TOUCH)
        display.setIsInteractive(true)
        screen.wake(ScreenReason.VOICE)
        for (said in listOf(Intent.ACTION_SCREEN_OFF, Intent.ACTION_SCREEN_ON)) context.sendBroadcast(Intent(said))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(Did.OFF to Why.HOME_ASSISTANT, Did.ON to Why.TOUCH), screen.did())
    }

    @Test fun somebodyNearAScreenThatDoesNotWakeForThemIsToldOnceWithTheLatestTime() {
        val screen = policy(Settings(wakeOnApproach = false))
        screen.sleep(ScreenReason.HOME_ASSISTANT)
        near.passes()
        advance(600)
        repeat(20) { near.passes() }
        assertEquals(listOf(Did.OFF to Why.HOME_ASSISTANT, Did.REFUSED to Why.NEAR), screen.did())
        val (refused, off) = screen.history.latest()
        assertTrue("the latest time, not the first", refused.at - off.at >= 590_000)
        screen.wake(ScreenReason.HOME_ASSISTANT)
        near.passes()
        assertEquals("on, there was nothing to refuse", Did.ON to Why.HOME_ASSISTANT, screen.did().last())
        screen.sleep(ScreenReason.HOME_ASSISTANT)
        near.passes()
        assertEquals("the next time it's off is told again", 2, screen.did().count { it.first == Did.REFUSED })
    }

    @Test fun somebodyNearADimmedScreenThatDoesNotWakeForThemIsToldToo() {
        val screen = policy(Settings("dim", wakeOnApproach = false), SleepMode.LOCK)
        advance(7)
        near.passes()
        assertEquals(listOf(Did.DIMMED to Why.IDLE, Did.REFUSED to Why.NEAR), screen.did())
    }

    @Test fun aShardThatMayNotWakeTheScreenIsTold() {
        val screen = policy()
        screen.sleep(ScreenReason.HOME_ASSISTANT)
        assertFalse(screen.wakeFor(ScreenReason.shard("doorbell")))
        near.passes()
        assertEquals(listOf(Did.OFF to Why.HOME_ASSISTANT, Did.REFUSED to Why.SHARD, Did.ON to Why.NEAR), screen.did())
    }

    @Test fun onlyTheLatestTenAreKeptNewestFirstAndNoneInANewStart() {
        val screen = policy()
        repeat(8) {
            screen.sleep(ScreenReason.HOME_ASSISTANT)
            advance(1)
            screen.wake(if (it == 7) ScreenReason.TIMER else ScreenReason.TOUCH)
            advance(1)
        }
        val latest = screen.history.latest()
        assertEquals(ScreenHistory.KEPT, latest.size)
        assertEquals(Why.TIMER, latest.first().why)
        assertEquals(latest.map { it.at }.sortedDescending(), latest.map { it.at })
        assertEquals("a restarted app starts over", emptyList<Any>(), policy().did())
    }

    @Test fun theTimeIsTheClocksAsItIsWhenSomebodyLooks() {
        val screen = policy()
        screen.sleep(ScreenReason.HOME_ASSISTANT)
        assertTrue(abs(System.currentTimeMillis() - screen.history.latest().single().at) < 2_000)
    }
}
