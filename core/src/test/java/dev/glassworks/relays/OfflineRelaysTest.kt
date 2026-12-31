/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.relays

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.pane.LocalRelay
import dev.glassworks.pane.LocalRelays
import dev.glassworks.pane.Pane
import dev.glassworks.pane.PaneDefinition
import dev.glassworks.pane.PaneSwitch
import dev.glassworks.pane.runningRelayPanes
import dev.glassworks.ui.CountedWindow
import dev.glassworks.ui.Uplight
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.ServerSocket
import java.time.Duration
import kotlin.concurrent.thread

/** The panel's relays on screen while Home Assistant is unreachable (#3524). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class OfflineRelaysTest {
    private var now = 1_000_000L
    private var up = true
    private var base: String? = "http://homeassistant.local:8123"
    private var checks = 0
    private var stuck = false
    private var overSetup = false
    private var refuses = false
    private var throws = false
    private var retries = 0
    private var called: String? = null
    private var secondCalled: String? = null
    private var under = "dashboard"
    private var clockMayShow = true
    private var settings = 0
    /** The panel's clock: December 25, 2026, 09:41 UTC. */
    private var wall = 1_798_191_660_000L
    private var seenAt = 0L
    private var saves = 0
    private val heard = ArrayList<Boolean>()
    private val states = arrayOf<Boolean?>(true, false)

    private inner class RelayPane(n: Int) : Pane, LocalRelays {
        override val id = "relay"
        override fun homeAssistantAway(away: Boolean) { heard += away }
        override val localRelays = (1..n).map { i -> LocalRelay(i, { states.getOrNull(i - 1) }, { if (throws) error("no node"); if (!refuses) states[i - 1] = it }, name = { when (i) { 1 -> called; 2 -> secondCalled; else -> "1 · Lamp" } }) }
    }

    private var panes: List<Pane> = listOf(RelayPane(2))
    private val definitions = listOf(object : PaneDefinition {
        override val id = "relay"
        override val switch = PaneSwitch(
            RuntimeEnvironment.getApplication().getSharedPreferences("offline-relays-test", 0), "relay_enabled", default = true,
            title = "Relays", detail = "", objectId = "relay_pane", entityName = "Relay pane", icon = "", inSetup = false, offNote = "",
        )
    })
    /** In a window: a view outside one holds its delayed work and its taps. */
    private val root = Robolectric.buildActivity(Activity::class.java).setup().get().let(::CountedWindow)
    private val relays = OfflineRelays(root, { panes.runningRelayPanes(definitions) }, { base }, {
        when (under) {
            "dashboard" -> OfflineStatus(action = OfflineStatus.Action("Dashboard", aside = true))
            "loading" -> OfflineStatus(action = OfflineStatus.Action("Try now") { retries++ })
            "wifi-off" -> OfflineStatus("Wi-Fi is off")
            else -> OfflineStatus()
        }
    }, { overSetup }, { clockMayShow }, ClockTrust({ seenAt }, { seenAt = it; saves++ }, { wall }), openSettings = { settings++ },
        answers = { _, _ -> checks++; if (up) HomeAssistantReach.Answer.ONLINE else HomeAssistantReach.Answer.OFFLINE },
        clock = { now }, checks = { if (!stuck) it.run() }, switching = { it.run() })

    private val bakeOn = Uplight.bakeOn

    /** The lamp's light is painted in place: from another thread it can come in the next test, and draw this one's window there. */
    @Before fun setUp() { Uplight.bakeOn = { it.run() } }

    @After fun tearDown() { Uplight.bakeOn = bakeOn }

    private fun run(seconds: Int, network: Boolean = true, screenOn: Boolean = true, lay: Boolean = true) = repeat(seconds / 2) {
        now += 2_000
        wall += 2_000
        relays.tick(network, screenOn)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        if (lay) layout()
    }

    private fun layout() {
        root.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 960, 480)
    }

    private fun screen() = views().filterIsInstance<OfflineRelayScreen>().singleOrNull()
    private fun cards() = views().filter { it.isClickable && it.contentDescription?.startsWith("Relay ") == true }
    /** What the cards say, "Relay 1, On, Tap to turn off". */
    private fun says() = cards().map { it.contentDescription.toString() }
    private fun press(text: String) = views().filterIsInstance<TextView>().single { it.text.toString() == text }.performClick()

    private fun views(v: View = root): List<View> =
        if (v.visibility != View.VISIBLE) emptyList() else listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { views(g.getChildAt(it)) } } ?: emptyList())
    private fun texts() = views().filterIsInstance<TextView>().map { it.text.toString() }

    @Test fun theRelaysComeAfterTheGraceAndGoWhenHomeAssistantAnswers() {
        run(20)
        assertEquals("nothing is added while Home Assistant answers", 0, root.childCount)
        up = false
        run(10)
        assertTrue("a short restart shows nothing", texts().isEmpty())
        run(14)
        assertEquals("no tap needed to see them", listOf("Relay 1, On, Tap to turn off", "Relay 2, Off, Tap to turn on"), says())
        assertTrue(relays.showing)
        up = true
        run(4)
        assertNull(screen())
        assertFalse(relays.showing)
        assertEquals("the relays stay as they are", listOf<Boolean?>(true, false), states.toList())
    }

    @Test fun aDashboardThatFailsToLoadBringsTheRelaysAtOnce() {
        run(4)
        up = false
        relays.pageFailed()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(2, cards().size)
        run(20)
        assertEquals("through the retries too", 2, cards().size)
        up = true
        run(4)
        assertNull(screen())
    }

    @Test fun aFailedPageAloneIsNotAnOutage() {
        run(4)
        relays.pageFailed()
        run(20)
        assertNull(screen())
    }

    @Test fun aLostNetworkCountsWithoutAsking() {
        run(4)
        val asked = checks
        run(24, network = false)
        assertEquals(2, cards().size)
        assertEquals(asked, checks)
    }

    @Test fun aCheckThatNeverEndsDoesntHideALostNetwork() {
        stuck = true
        run(4)
        run(24, network = false)
        assertEquals(2, cards().size)
    }

    @Test fun oneTapSwitchesARelayAndShowsAtOnce() {
        up = false
        run(30)
        cards()[1].performClick()
        assertEquals(listOf<Boolean?>(true, true), states.toList())
        assertEquals("Relay 2, On, Tap to turn off", says()[1])
        cards()[1].performClick()
        assertEquals("a second tap right after it switches back", listOf<Boolean?>(true, false), states.toList())
        assertEquals("Relay 2, Off, Tap to turn on", says()[1])
    }

    @Test fun aRelayThatDoesntFollowSaysSoAndTheOthersStillWork() {
        up = false
        run(30)
        refuses = true
        cards()[1].performClick()
        run(2)
        assertEquals("the tap holds while a wall base answers", "Relay 2, On, Tap to turn off", says()[1])
        run(2)
        assertEquals("Relay 2, Off, Didn't switch. Tap to try again.", says()[1])
        refuses = false
        cards()[0].performClick()
        assertEquals("Relay 1, Off, Tap to turn on", says()[0])
        cards()[1].performClick()
        run(4)
        assertEquals("Relay 2, On, Tap to turn off", says()[1])
        assertEquals(listOf<Boolean?>(false, true), states.toList())
    }

    @Test fun aWriteThatThrowsSaysSoAtOnceAndClearsOnceTheRelayFollows() {
        up = false
        run(30)
        throws = true
        cards()[1].performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Relay 2, Off, Didn't switch. Tap to try again.", says()[1])
        states[1] = true // from the wall
        run(2)
        assertEquals("Relay 2, On, Tap to turn off", says()[1])
    }

    @Test fun aCardShowsTheRelaysNameAndFollowsANewOne() {
        called = "Kitchen"
        up = false
        run(30)
        assertTrue(texts().containsAll(listOf("Kitchen", "Relay 2")))
        assertFalse("Relay 1" in texts())
        called = null
        run(2)
        assertTrue("Relay 1" in texts())
    }

    @Test fun twoRelaysWithOneNameKeepTheirNumbers() {
        called = "Lamp"
        secondCalled = "lamp"
        up = false
        run(24)
        assertTrue(texts().containsAll(listOf("1 · Lamp", "2 · lamp")))
        secondCalled = null
        called = "Relay 2"
        run(2)
        assertTrue("nor the number of another", texts().containsAll(listOf("1 · Relay 2", "2 · Relay 2")))
        called = "Lamp"
        run(2)
        assertTrue(texts().containsAll(listOf("Lamp", "Relay 2")))
    }

    @Test fun aNumberInFrontNeverMakesAnothersName() {
        panes = listOf(RelayPane(3)) // the third is called "1 · Lamp"
        called = "Lamp"
        secondCalled = "Lamp"
        up = false
        run(24)
        assertTrue(texts().containsAll(listOf("1 · Lamp", "2 · Lamp", "3 · 1 · Lamp")))
    }

    @Test fun aDashboardThatLoadedAfterAllHasTheFullGrace() {
        run(4)
        relays.pageFailed()
        relays.pageLoaded()
        up = false
        run(12)
        assertNull(screen())
        run(12)
        assertEquals(2, cards().size)
    }

    @Test fun aDashboardThatFailedDuringSetupAndThenLoadedHasTheFullGrace() {
        val ha = base
        base = null
        run(4)
        relays.pageFailed()
        relays.pageLoaded()
        base = ha
        up = false
        run(6)
        assertNull(screen())
    }

    @Test fun anAnswerFromBeforeTheDashboardFailedDoesntCount() {
        relays.tick(hasNetwork = true, screenOn = true) // answered, and not heard yet
        up = false
        relays.pageFailed()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("asked again at once", 2, checks)
        assertEquals(2, cards().size)
    }

    @Test fun aDashboardThatFailedDuringSetupCountsOnceSetupIsDone() {
        val ha = base
        base = null
        up = false
        run(4)
        relays.pageFailed()
        run(20)
        assertNull("not over setup", screen())
        base = ha
        run(2)
        assertEquals(2, cards().size)
    }

    @Test fun aButtonTakesOverOnlyAfterTheGraceHoweverSoonTheScreenComes() {
        run(4)
        up = false
        relays.pageFailed()
        run(4)
        assertEquals(2, cards().size)
        assertFalse("its press still goes to Home Assistant", heard.last())
        run(14)
        assertTrue(heard.last())
        up = true
        run(4)
        assertFalse(heard.last())
    }

    /** The bar at the bottom only says what a tap does: the whole card takes it. */
    @Test fun aTapAnywhereOnACardSwitchesIt() {
        up = false
        run(30)
        val card = cards()[1]
        val at = IntArray(2).also { card.getLocationInWindow(it) }
        val top = IntArray(2).also { root.getLocationInWindow(it) }
        val x = (at[0] - top[0]).toFloat()
        val y = (at[1] - top[1]).toFloat()
        for ((dx, dy) in listOf(3f to 3f, card.width - 3f to 3f, 3f to card.height - 3f, card.width / 2f to card.height / 2f)) {
            val was = states[1]!!
            val t = android.os.SystemClock.uptimeMillis()
            for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP))
                android.view.MotionEvent.obtain(t, t + 50, action, x + dx, y + dy, 0).let { root.dispatchTouchEvent(it); it.recycle() }
            run(2)
            assertEquals("at $dx, $dy", !was, states[1])
        }
        assertEquals("the other one is left alone", true, states[0])
    }

    @Test fun anUnreadableRelayTakesNoTap() {
        states[0] = null
        up = false
        run(30)
        assertEquals("Relay 1, Can't be read right now", says()[0])
        assertFalse(cards()[0].isEnabled)
        cards()[0].performClick()
        assertNull(states[0])
    }

    @Test fun itStaysUntilARelayJustTappedHasAnswered() {
        up = false
        run(30)
        up = true
        cards()[1].performClick()
        relays.tick(true, true)
        assertEquals(2, cards().size)
        run(8)
        assertNull(screen())
        assertEquals(listOf<Boolean?>(true, true), states.toList())
    }

    @Test fun theDashboardIsOneTapAwayAndSoAreTheRelays() {
        up = false
        run(30)
        press("Dashboard")
        run(6)
        assertTrue(cards().isEmpty())
        assertFalse(relays.showing)
        views().single { it.contentDescription == "Relays" && it.isClickable }.performClick()
        assertEquals(2, cards().size)
        assertTrue("back uncovers the dashboard as well", relays.back())
        assertTrue(cards().isEmpty())
        assertFalse(relays.back())
        run(2, screenOn = false)
        assertEquals("a screen that slept wakes to the relays", 2, cards().size)
    }

    @Test fun theRelaysComeBackWhenTheDashboardGoes() {
        up = false
        run(30)
        press("Dashboard")
        under = "loading"
        run(2)
        assertEquals(2, cards().size)
    }

    @Test fun tryNowRunsTheRetryAndTheRelaysStay() {
        up = false
        under = "loading"
        run(30)
        press("Try now")
        assertEquals(1, retries)
        assertTrue(relays.back())
        assertEquals("nothing to see under it", 2, cards().size)
    }

    @Test fun itGoesOverSetupsWifiStepAndUnderTheTimersOtherwise() {
        up = false
        run(30)
        val dp = root.resources.displayMetrics.density
        assertTrue(screen()!!.elevation < 6 * dp)
        overSetup = true
        run(2)
        assertTrue(screen()!!.elevation > 20 * dp)
    }

    @Test fun theRelaysGoWhenSetupStarts() {
        up = false
        run(40)
        assertEquals(2, cards().size)
        base = null // MainActivity's, while the panel is being set up
        run(4)
        assertNull(screen())
    }

    @Test fun nothingUnderItTakesATouch() {
        up = false
        var under = 0
        root.addView(View(root.context).apply { setOnClickListener { under++ } }, 0, FrameLayout.LayoutParams(-1, -1))
        run(40)
        val at = android.os.SystemClock.uptimeMillis()
        for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP))
            android.view.MotionEvent.obtain(at, at + 50, action, 480f, 4f, 0).let { root.dispatchTouchEvent(it); it.recycle() }
        run(2)
        assertEquals(0, under)
    }

    @Test fun onlyAPanelWithAHomeAssistantChecks() {
        up = false
        panes = listOf(RelayPane(1))
        base = null
        run(40)
        assertEquals(0, checks)
        assertEquals(0, root.childCount)
        base = "http://homeassistant.local:8123"
        run(30)
        assertTrue("one relay", texts().contains("Relay"))
    }

    @Test fun aRelayPaneThatIsOffShowsNoRelays() {
        up = false
        clockMayShow = false // the time would come instead
        definitions.single().switch.on = false
        run(40)
        assertEquals(0, root.childCount)
        definitions.single().switch.on = true
        run(40)
        assertEquals(2, cards().size)
        definitions.single().switch.on = false // while they show: its relays are no longer read
        run(2)
        assertNull(screen())
    }

    @Test fun theCardsFollowTheRelaysOfARestartedPane() {
        up = false
        run(40)
        val after = arrayOf(false, false)
        panes = listOf(object : Pane, LocalRelays {
            override val id = "relay"
            override val localRelays = (1..2).map { i -> LocalRelay(i, { after[i - 1] }, { after[i - 1] = it }) }
        })
        run(2)
        assertEquals("Relay 1, Off, Tap to turn on", says()[0])
        cards()[1].performClick()
        assertEquals(listOf(false, true), after.toList())
        assertEquals("the old pane's relays are left alone", listOf<Boolean?>(true, false), states.toList())
    }

    // ------------------------------------------------------------------ a panel without relays: the time

    private fun withoutRelays() { panes = emptyList(); up = false }

    @Test fun withoutRelaysTheTimeComesAfterAMinuteAndGoesWhenHomeAssistantAnswers() {
        withoutRelays()
        run(50)
        assertNull("a dashboard that lost its connection stays a while", screen())
        run(40)
        assertTrue(texts().toString(), texts().any { Regex("\\d{1,2}:\\d{2}").matches(it) })
        assertTrue(texts().contains("Your dashboard comes back by itself."))
        assertTrue(relays.showing)
        assertTrue("a screensaver may cover it", relays.clockShowing)
        up = true
        run(8)
        assertNull(screen())
    }

    @Test fun nothingMovesWhileTheScreenIsOff() {
        fun light() = views().filterIsInstance<dev.glassworks.ui.Uplight>().single()
        fun dot() = views().filterIsInstance<Pulse>().single()
        withoutRelays()
        run(90)
        assertTrue(light().drifting && dot().beating)
        run(2, screenOn = false)
        assertFalse(light().drifting || dot().beating)
        run(20, screenOn = false)
        assertFalse(light().drifting || dot().beating)
        run(2)
        assertTrue(light().drifting && dot().beating)
    }

    @Test fun anAnswerForARelayThatWentLeavesTheTimesLampOn() {
        up = false
        run(90)
        assertFalse("the relays aren't the time", relays.clockShowing)
        cards().first().performClick() // answers with the next message
        panes = emptyList()
        relays.tick(true, true)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertTrue(relays.clockShowing)
        assertEquals(listOf(true), views().filterIsInstance<dev.glassworks.ui.Uplight>().single().on)
    }

    /** Frames drawn in [seconds]. Each costs the S1 8 to 19 ms, so ten or twenty a second took a quarter of a core. */
    private fun frames(seconds: Int, screenOn: Boolean = true): Int {
        run(2, screenOn = screenOn, lay = false) // the window's own size again
        root.frames = 0
        run(seconds, screenOn = screenOn, lay = false)
        return root.frames
    }

    @Test fun theTimeDrawsFewerThanAHundredFramesAMinuteAndNoneInTheDark() {
        withoutRelays()
        run(120)
        val n = frames(300)
        println("the time: ${n / 5f} frames a minute")
        assertTrue("$n in five minutes", n in 5 * 60..5 * 95)
        run(4, screenOn = false)
        val dark = frames(300, screenOn = false)
        assertTrue("$dark in five dark minutes: the time's text alone", dark <= 5)
    }

    @Test fun theRelaysDrawTheDotsBreathsAndNothingElse() {
        up = false
        run(60)
        val n = frames(300)
        println("the relays: ${n / 5f} frames a minute")
        assertTrue("$n in five minutes", n in 5 * 40..5 * 62)
    }

    @Test fun aScreenAddedWhileThePanelIsDarkDoesntMoveEither() {
        withoutRelays()
        run(120, screenOn = false)
        assertFalse(views().filterIsInstance<dev.glassworks.ui.Uplight>().single().drifting)
        assertFalse(views().filterIsInstance<Pulse>().single().beating)
        run(2)
        assertTrue(views().filterIsInstance<Pulse>().single().beating)
    }

    /** A name lookup has no timeout: one that hangs as the network goes must not hold up the way back. */
    @Test fun aCheckThatHangsAsTheNetworkGoesDoesntHoldUpTheReturn() {
        run(20)
        stuck = true
        run(20) // a check starts and never answers
        run(30, network = false)
        assertEquals(2, cards().size)
        stuck = false
        run(8)
        assertNull("the next check answers, and the relays go", screen())
    }

    @Test fun overRelaysOnlyTheDotMoves() {
        up = false
        run(30)
        assertFalse(views().filterIsInstance<dev.glassworks.ui.Uplight>().single().drifting)
        assertTrue(views().filterIsInstance<Pulse>().single().beating)
    }

    @Test fun aFailedDashboardBringsNoTimeAnySooner() {
        withoutRelays()
        run(4)
        relays.pageFailed()
        run(30)
        assertNull("the connecting screen is still there", screen())
    }

    @Test fun theTimeNeverCoversWhatSomeoneHasToActOn() {
        withoutRelays()
        clockMayShow = false // setup's Wi-Fi step, or a button to set it up
        run(120)
        assertNull(screen())
        clockMayShow = true
        run(2)
        assertTrue(relays.showing)
        clockMayShow = false
        run(4)
        assertNull(screen())
    }

    @Test fun aPanelThatCantKnowTheTimeShowsNone() {
        withoutRelays()
        seenAt = wall
        wall = 1_500_000_000_000L // no battery for its clock: back in 2017 after a power cut
        run(120)
        assertNull("no wrong time on the wall", screen())
        panes = listOf(RelayPane(2))
        run(2)
        assertEquals("the relays need no time", 2, cards().size)
        assertTrue(texts().toString(), "Offline" in texts())
        assertFalse(texts().toString(), texts().any { ':' in it })
    }

    @Test fun theDashboardIsOneTapUnderTheTimeToo() {
        withoutRelays()
        run(100)
        press("Dashboard")
        assertFalse(relays.showing)
        run(2, screenOn = false)
        assertTrue("a screen that slept wakes to the time", relays.showing)
    }

    @Test fun withoutRelaysItAsksLessOften() {
        panes = emptyList()
        run(120)
        assertEquals(4, checks)
    }

    @Test fun aTwoMinuteRestartIsNoticedWithinSixSecondsWithoutAPageLoad() {
        withoutRelays()
        run(120, lay = false)
        assertTrue(relays.clockShowing)
        val before = checks
        up = true
        run(6, lay = false)
        assertEquals(before + 1, checks)
        assertFalse(relays.clockShowing)
    }

    @Test fun recoveryWhileAsleepDoesNotPollEarlyButWakingDoes() {
        withoutRelays()
        run(340, lay = false)
        val before = checks
        run(2, network = false, screenOn = false, lay = false)
        up = true
        run(10, screenOn = false, lay = false)
        assertEquals(before, checks)
        run(2, lay = false)
        assertEquals(before + 1, checks)
        relays.pageLoaded()
        run(10, lay = false)
        assertEquals("healthy page loads keep the usual interval", before + 1, checks)
    }

    @Test fun aLongOutageSlowsOnlyThePanelWithoutRelays() {
        withoutRelays()
        run(302, lay = false)
        assertEquals("every six seconds until five minutes from the first failure", 50, checks)
        val before = checks
        run(120, lay = false)
        assertEquals("once every thirty seconds", 4, checks - before)
        panes = listOf(RelayPane(2))
        val withRelays = checks
        run(10, lay = false)
        assertEquals("local relays still need a prompt answer", 5, checks - withRelays)
    }

    @Test fun aSocketReconnectChecksOnTheNextTickWithoutReloadingTheDashboard() {
        withoutRelays()
        run(340, lay = false)
        val before = checks
        relays.dashboardConnection(false)
        run(2, lay = false)
        assertEquals(before, checks)
        up = true
        relays.dashboardConnection(true)
        assertTrue("only the manifest answer clears the clock", relays.clockShowing)
        run(2, lay = false)
        assertEquals(before + 1, checks)
        assertFalse(relays.clockShowing)
    }

    @Test fun eitherTheDashboardOrTheNetworkReturningBringsTheNextCheckForward() {
        withoutRelays()
        run(340, lay = false)
        assertTrue(relays.clockShowing)
        val before = checks
        relays.pageLoaded()
        run(2)
        assertEquals(before + 1, checks)
        run(2, network = false)
        up = true
        run(2)
        assertEquals(before + 2, checks)
        assertFalse(relays.clockShowing)
    }

    // ------------------------------------------------------------------ the strip

    @Test fun itSaysSinceWhenAndAProblemInstead() {
        up = false
        run(30)
        assertTrue(texts().toString(), texts().any { it.startsWith("Offline since ") })
        under = "wifi-off"
        run(2)
        assertTrue(texts().toString(), "Wi-Fi is off" in texts())
    }

    @Test fun settingsAreOneTapAway() {
        up = false
        run(30)
        views().single { it.contentDescription == "Panel settings" }.performClick()
        assertEquals(1, settings)
    }

    @Test fun theClockIsKeptAboutHourlyWhileHomeAssistantAnswers() {
        run(60)
        assertEquals(1, saves)
        now += 3_600_000; wall += 3_600_000
        run(20)
        assertEquals(2, saves)
    }

    @Test fun aRelayPaneHearsWhenHomeAssistantGoesAndComesBack() {
        run(20)
        assertEquals("once while it is there", listOf(false), heard)
        up = false
        run(40)
        assertEquals(listOf(false, true), changes())
        heard.clear()
        run(4)
        assertEquals("on every tick while it lasts: the pane may have restarted", listOf(true, true), heard)
        heard.clear()
        panes = listOf(RelayPane(2)) // the device restarted: a new pane has to hear it too
        run(2)
        assertEquals(listOf(true), heard)
        up = true
        run(10)
        assertEquals(listOf(true, false), changes())
        assertEquals("once again", 1, heard.count { !it })
        relays.destroy()
        assertEquals(1, heard.count { !it })
    }

    @Test fun nothingStaysBorrowedWhenTheScreenIsTornDown() {
        up = false
        run(40)
        relays.destroy()
        assertEquals(listOf(false, true, false), changes())
    }

    /** What the pane heard, without the repeats. */
    private fun changes() = heard.filterIndexed { i, away -> i == 0 || away != heard[i - 1] }

    @Test fun checksAreRareWhileHomeAssistantAnswers() {
        run(60)
        assertEquals(6, checks)
        checks = 0
        run(120, screenOn = false)
        assertEquals(2, checks)
    }

    @Test fun aProxyWhoseHomeAssistantIsDownIsNoAnswer() {
        fun answering(status: String): Boolean = ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { s -> // nosemgrep
            thread(isDaemon = true) {
                s.accept().use { c ->
                    val r = c.getInputStream().bufferedReader()
                    while (r.readLine()?.isNotEmpty() == true) Unit
                    c.getOutputStream().write("HTTP/1.1 $status\r\nContent-Length: 0\r\n\r\n".toByteArray())
                }
            }
            HomeAssistantReach.check("http://127.0.0.1:${s.localPort}/", readManifest = false).online
        }
        assertTrue(answering("200 OK"))
        assertTrue(answering("404 Not Found"))
        assertFalse(answering("502 Bad Gateway"))
        val closed = ServerSocket(0).use { it.localPort } // nosemgrep
        assertFalse(HomeAssistantReach.check("http://127.0.0.1:$closed", readManifest = false).online)
    }
}
