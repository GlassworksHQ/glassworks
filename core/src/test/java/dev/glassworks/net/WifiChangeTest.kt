/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.net

import dev.glassworks.net.WifiChange.Joined
import dev.glassworks.net.WifiChange.Last
import dev.glassworks.net.WifiChange.Network
import dev.glassworks.net.WifiChange.Refusal
import dev.glassworks.net.WifiChange.State
import dev.glassworks.net.WifiChange.Why
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Changing Wi-Fi after setup (#660): a change stays only once the panel is on the new network with Home Assistant in
 * reach within 2 minutes; every other ending is back on the old network, which stays saved; a restart part way finishes
 * the change the same way. Illustrative network names only.
 */
class WifiChangeTest {
    private val home = Network("Brightside Home", 3)
    private var now = 0L
    private val timers = ArrayList<Pair<Long, () -> Unit>>()
    private val logs = ArrayList<String>()

    private inner class FakeRadio : WifiChange.Radio {
        var block: WifiChange.Block? = null
        var on: Network? = home
        val saved = hashSetOf(home.name)
        var savedReadable = true
        var joinDone: ((Joined) -> Unit)? = null
        val joins = ArrayList<String>()
        val passwords = ArrayList<String>()
        var cancels = 0
        var reach = false
        var reachAsks = 0
        val backs = ArrayList<Triple<Network, String, Boolean>>()
        var backOk = true
        var hotspotArms = 0

        override fun block() = block
        override fun current() = on
        var wifiOn = true
        override fun on() = wifiOn
        var near = setOf("Garden Shed")
        override fun inRange(name: String) = name in near
        var boot: String? = "count:1"
        override fun boot() = boot
        /** Networks that are off until [settle] switches them on. */
        var offUntilSettled = emptySet<String>()
        override fun before(name: String) = if (savedReadable) WifiChange.Before(if (name in saved) setOf("PSK") else emptySet(), offUntilSettled) else null
        /** What each [settle] was asked, and whether it can be done now. */
        val settles = ArrayList<Pair<String, Boolean>>()
        var settleOk = true
        override fun settle(p: WifiChange.Pending, stays: Boolean): Boolean {
            settles += p.target to stays
            if (settleOk) offUntilSettled = emptySet()
            if (settleOk && !stays && p.before.kept.isEmpty()) saved -= p.target
            return settleOk
        }
        override fun join(name: String, password: String, done: (Joined) -> Unit) { joins += name; passwords += password; saved += name; joinDone = done }
        val savedUsed = ArrayList<Network>()
        /** Once a way back failed: whether the target comes up when it is selected. */
        var targetUp = false
        private var wayBackFailed = false
        override fun useSaved(to: Network, done: (Joined) -> Unit) {
            savedUsed += to
            if (!wayBackFailed) { joinDone = done; return }
            if (targetUp) on = Network(to.name, 7)
            done(if (targetUp) Joined.Ok else Joined.Failed(Why.NO_CONNECTION))
        }
        override fun cancel() { cancels++ }
        var forgot = WifiChange.Forgot.DONE
        val forgets = ArrayList<String>()
        override fun saved() = saved.filter { it != on?.name }
        override fun forget(name: String): WifiChange.Forgot { forgets += name; if (forgot == WifiChange.Forgot.DONE) saved -= name; return forgot }
        /** How long the way back takes; 0 answers at once. */
        var backMs = 0L
        override fun goBack(p: WifiChange.Pending, done: (Boolean) -> Unit) {
            val to = p.previous
            backs += Triple(to, p.target, p.before.kept.isEmpty())
            if (!backOk) wayBackFailed = true
            if (backMs > 0) { timers += (now + backMs) to { if (backOk) on = to; done(backOk) }; return }
            if (backOk) on = to else if (targetUp && on?.name == p.target) on = null // switched off
            done(backOk)
        }
        /** What happens while Home Assistant is asked. */
        var whileAsked: () -> Unit = {}
        override fun reaches(done: (Boolean) -> Unit) { reachAsks++; whileAsked(); done(reach) }
        override fun armHotspot() { hotspotArms++ }
    }

    private inner class FakeStore : WifiChange.Store {
        var saved: WifiChange.Pending? = null
        var writable = true
        var chosen: WifiChange.Choice? = null
        override fun choice() = chosen
        override fun choose(c: WifiChange.Choice?): Boolean { if (!writable) return false; chosen = c; return true }
        override fun load() = saved // a restart reads what was written last
        override fun save(p: WifiChange.Pending?): Boolean { if (!writable) return false; saved = p; return true }
    }

    private val pending = WifiChange.Pending("Garden Shed", home)
    private val radio = FakeRadio()
    private val store = FakeStore()
    private fun change() = WifiChange(radio, store, clock = { now }, schedule = { ms, run ->
        val t = (now + ms) to run
        timers += t
        ({ timers.remove(t) })
    }, log = { logs += it })
    private val c = change()

    /** Runs the timers due by [ms] from now, in order. */
    private fun advance(ms: Long) {
        val end = now + ms
        while (true) {
            val next = timers.filter { it.first <= end }.minByOrNull { it.first } ?: break
            timers.remove(next)
            now = next.first
            next.second()
        }
        now = end
    }

    private fun startAndJoin(name: String = "Garden Shed", password: String = "correct horse"): Refusal? {
        val r = c.start(name, password)
        advance(2_000)
        return r
    }

    @Test fun aChangeIsAcceptedSavedThenJoinsAfterTheAnswerGetsOut() {
        assertNull(c.start("Garden Shed", "correct horse"))
        assertEquals(State.Joining("Garden Shed", home, untilMs = 88_000), c.state)
        assertEquals("saved before leaving, never the password", pending, store.saved)
        assertTrue("not yet: the page's answer goes out first", radio.joins.isEmpty())
        advance(2_000)
        assertEquals(listOf("Garden Shed"), radio.joins)
        assertEquals(listOf("correct horse"), radio.passwords)
        assertEquals("the setup hotspot is armed as for any new details", 1, radio.hotspotArms)
    }

    @Test fun joinedWithHomeAssistantInReachStays() {
        startAndJoin()
        radio.on = Network("Garden Shed", 7)
        radio.reach = true
        radio.joinDone!!(Joined.Ok)
        assertEquals(State.Idle(Last.Joined("Garden Shed")), c.state)
        assertNull("nothing left to finish after a restart", store.saved)
        assertTrue("no way back taken", radio.backs.isEmpty())
        advance(10 * 60_000)
        assertEquals("the deadline is gone", State.Idle(Last.Joined("Garden Shed")), c.state)
    }

    @Test fun aFailedJoinIsBackOnTheOldNetworkAndSaysWhy() {
        startAndJoin()
        radio.joinDone!!(Joined.Failed(Why.PASSWORD))
        assertEquals(listOf(Triple(home, "Garden Shed", true)), radio.backs)
        assertEquals(State.Idle(Last.Back("Garden Shed", home.name, Why.PASSWORD)), c.state)
        assertNull(store.saved)
    }

    @Test fun aNetworkSavedBeforeStaysSavedOnTheWayBack() {
        radio.saved += "Garden Shed"
        startAndJoin()
        radio.joinDone!!(Joined.Failed(Why.NO_CONNECTION))
        assertFalse("not forgotten: it was the person's before", radio.backs.single().third)
    }

    @Test fun homeAssistantOutOfReachGoesBackAtTheDeadline() {
        startAndJoin()
        radio.on = Network("Guest Wi-Fi", 9)
        radio.reach = false
        radio.joinDone!!(Joined.Ok)
        assertTrue((c.state as State.Joining).joined)
        advance(60_000)
        assertTrue("asked again every few seconds", radio.reachAsks > 5)
        assertTrue("still trying after 1 minute", c.state is State.Joining)
        advance(26_000)
        assertEquals(State.Idle(Last.Back("Garden Shed", home.name, Why.NO_HOME_ASSISTANT)), c.state)
        assertEquals(0, radio.cancels)
    }

    @Test fun homeAssistantAnsweringLateStillCounts() {
        startAndJoin()
        radio.on = Network("Garden Shed", 7)
        radio.joinDone!!(Joined.Ok)
        advance(30_000)
        radio.reach = true
        advance(5_000)
        assertEquals(State.Idle(Last.Joined("Garden Shed")), c.state)
    }

    @Test fun anAnswerWhileNotOnTheNewNetworkDoesntKeepTheChange() {
        startAndJoin()
        radio.reach = true // Home Assistant answers, but over the old network the panel fell back to
        radio.joinDone!!(Joined.Ok)
        assertTrue("not kept", c.state is State.Joining)
        advance(120_000)
        assertEquals(State.Idle(Last.Back("Garden Shed", home.name, Why.NO_HOME_ASSISTANT)), c.state)
    }

    @Test fun savedNetworksThatCantBeReadRefuseRatherThanRiskForgettingOne() {
        radio.savedReadable = false
        assertEquals(Refusal.SavedUnknown, c.start("Garden Shed", "x"))
        assertNull(store.saved)
        assertTrue(radio.joins.isEmpty())
    }

    @Test fun closingStopsEveryTimerAndAnswerButKeepsTheChangeForTheNextStart() {
        startAndJoin()
        c.close()
        radio.joinDone!!(Joined.Failed(Why.PASSWORD))
        advance(10 * 60_000)
        assertTrue("no way back taken by an ended service", radio.backs.isEmpty())
        assertEquals(pending, store.saved)
        assertTrue(timers.isEmpty())
    }

    @Test fun aJoinThatNeverAnswersTimesOutCancelsAndGoesBack() {
        startAndJoin()
        advance(86_000)
        assertEquals(State.Idle(Last.Back("Garden Shed", home.name, Why.TIMED_OUT)), c.state)
        assertEquals(1, radio.cancels)
        radio.joinDone!!(Joined.Failed(Why.TIMED_OUT)) // the cancelled join answers late
        assertEquals("a late answer changes nothing", 1, radio.backs.size)
    }

    @Test fun anOldNetworkThatDoesntComeBackArmsTheHotspotAndSaysSo() {
        startAndJoin()
        radio.backOk = false
        radio.joinDone!!(Joined.Failed(Why.NO_CONNECTION))
        assertEquals(State.Idle(Last.Stuck("Garden Shed", home.name, Why.NO_CONNECTION)), c.state)
        assertEquals("armed at the start and again now", 2, radio.hotspotArms)
    }

    @Test fun otherWifiDetailsSupersedeWithoutGoingBack() {
        startAndJoin()
        radio.joinDone!!(Joined.Superseded)
        assertEquals(State.Idle(null), c.state)
        assertTrue("Kiln's or Bluetooth's join isn't undone", radio.backs.isEmpty())
        assertNull(store.saved)
    }

    /** Codacy on #778: the way back starts in time for the 2 minutes both surfaces promise, also when it is slow. */
    @Test fun theOldNetworkIsBackWithinTwoMinutesOfAcceptingTheChange() {
        assertEquals("what the words say", 120_000L, WifiChange.BUDGET_MS)
        radio.backMs = 30_500 // the provisioner's 30 seconds, and the half second between its looks
        startAndJoin()
        radio.on = Network("Garden Shed", 7)
        radio.joinDone!!(Joined.Ok)
        advance(118_000)
        assertEquals("2 minutes after Join", 120_000L, now)
        assertEquals(State.Idle(Last.Back("Garden Shed", home.name, Why.NO_HOME_ASSISTANT)), c.state)
        assertEquals(home, radio.on)
    }

    /** Codacy on #778: a join from Bluetooth, Kiln or the setup page is newer, and nothing of the older change may undo it. */
    @Test fun aNewerJoinWhileWaitingForHomeAssistantIsNeverRolledBack() {
        startAndJoin()
        radio.on = Network("Garden Shed", 7)
        radio.joinDone!!(Joined.Ok)
        advance(30_000)
        c.otherJoinStarted("Studio")
        assertEquals(State.Waiting("Garden Shed", home), c.state)
        assertEquals("no change while it runs", Refusal.Busy, c.start("Attic", "x"))
        assertEquals("a restart meanwhile knows both", pending.copy(step = WifiChange.Step.OTHER, other = "Studio"), store.saved)
        advance(10 * 60_000)
        assertTrue("the older deadline is gone", radio.backs.isEmpty() && radio.cancels == 0)
        radio.on = Network("Studio", 9)
        c.otherJoinEnded(worked = true)
        advance(10 * 60_000)
        assertEquals(State.Idle(null), c.state)
        assertTrue(radio.backs.isEmpty())
        assertNull(store.saved)
        assertEquals("the network that never reached Home Assistant is forgotten", setOf(home.name), radio.saved)
    }

    @Test fun aNewerJoinThatFailsStillEndsOnTheOldNetwork() {
        startAndJoin()
        radio.on = Network("Garden Shed", 7) // on the new one, where Home Assistant hasn't answered
        radio.joinDone!!(Joined.Ok)
        c.otherJoinStarted("Studio")
        c.otherJoinEnded(worked = false)
        assertEquals(listOf(Triple(home, "Garden Shed", true)), radio.backs)
        assertEquals(State.Idle(Last.Back("Garden Shed", home.name, Why.REPLACED)), c.state)
    }

    @Test fun aNewerJoinDuringTheWayBackTakesOver() {
        radio.backMs = 20_000
        startAndJoin()
        radio.on = null
        radio.joinDone!!(Joined.Failed(Why.PASSWORD))
        assertTrue(c.state is State.GoingBack)
        c.otherJoinStarted("Studio")
        advance(60_000) // the way back's answer comes and changes nothing
        assertEquals(State.Waiting("Garden Shed", home), c.state)
        c.otherJoinEnded(worked = true)
        assertEquals(State.Idle(null), c.state)
        assertEquals("not armed as stuck", 1, radio.hotspotArms)
    }

    @Test fun aNewerJoinBeforeThePanelLeftStopsTheChange() {
        assertNull(c.start("Garden Shed", "x"))
        c.otherJoinStarted("Studio")
        advance(60_000)
        assertTrue("the older join never starts", radio.joins.isEmpty())
        c.otherJoinEnded(worked = true)
        assertEquals(State.Idle(null), c.state)
    }

    @Test fun otherJoinsWithoutAChangeDoNothing() {
        c.otherJoinStarted("Studio")
        c.otherJoinEnded(worked = false)
        assertEquals(State.Idle(null), c.state)
        startAndJoin()
        c.otherJoinEnded(worked = false) // one this change superseded: its end isn't about it
        assertTrue(c.state is State.Joining && radio.backs.isEmpty())
    }

    @Test fun aRestartOnTheNewNetworkWithoutHomeAssistantGoesBack() {
        store.saved = pending
        radio.on = Network("Garden Shed", 7)
        c.resume()
        advance(60_000)
        assertEquals(State.Idle(Last.Back("Garden Shed", home.name, Why.NO_HOME_ASSISTANT)), c.state)
        assertEquals(home, radio.on)
        assertNull(store.saved)
    }

    /** Finding 1: a network saved before the change isn't the change's to forget, nor one the newer join asked for too. */
    @Test fun aNewerJoinForgetsOnlyWhatTheChangeSaved() {
        radio.saved += "Garden Shed"
        startAndJoin()
        c.otherJoinStarted("Studio")
        c.otherJoinEnded(worked = true)
        assertTrue("Garden Shed" in radio.saved)
        radio.saved -= "Garden Shed"
        startAndJoin()
        c.otherJoinStarted("Garden Shed")
        c.otherJoinEnded(worked = true)
        assertEquals("the same network, asked for by both: it stays", "Garden Shed" to true, radio.settles.last())
        assertTrue("Garden Shed" in radio.saved)
        assertNull(store.saved)
    }

    /** The first change left the panel where it was, and Android wouldn't undo all of it. */
    private fun overButNotUndone() {
        radio.settleOk = false
        startAndJoin()
        radio.joinDone!!(Joined.Failed(Why.PASSWORD))
        assertEquals("the row already says how it ended", State.Idle(Last.Back("Garden Shed", home.name, Why.PASSWORD)), c.state)
        assertEquals(WifiChange.Step.OVER, store.saved?.step)
    }

    @Test fun whatCantBeUndoneNowIsTriedAgain() {
        overButNotUndone()
        advance(60_000)
        assertEquals(WifiChange.Step.OVER, store.saved?.step)
        radio.settleOk = true
        advance(5 * 60_000)
        assertNull(store.saved)
        assertEquals(setOf(home.name), radio.saved)
        assertTrue(timers.isEmpty())
    }

    /** Weeks later, on another network, offline or without Home Assistant: a change that is over moves nothing. */
    @Test fun aChangeThatIsOverNeverMovesThePanelNorTheHotspot() {
        overButNotUndone()
        val backs = radio.backs.size
        val arms = radio.hotspotArms
        radio.on = Network("Attic", 5) // the person's choice, in Android's settings
        advance(10 * 60_000)
        radio.on = null
        advance(60 * 60_000)
        radio.on = Network("Attic", 5)
        advance(10 * 60_000)
        assertEquals(backs, radio.backs.size)
        assertEquals(arms, radio.hotspotArms)
        assertTrue(radio.savedUsed.isEmpty())
        assertEquals("on the network it may still owe forgetting: left alone", State.Idle(Last.Back("Garden Shed", home.name, Why.PASSWORD)), c.state)
        assertTrue("and it stops asking: only a reboot can help now", timers.isEmpty() && radio.settles.size in 3..8)
        c.close()
        val again = change()
        again.resume()
        assertEquals("the row doesn't come back with the app", State.Idle(null), again.state)
        advance(60 * 60_000)
        radio.boot = "count:2"
        radio.settleOk = true
        again.close()
        change().resume()
        assertNull("done after the reboot", store.saved)
        assertEquals(backs to arms, radio.backs.size to radio.hotspotArms)
        assertEquals("Attic", radio.on?.name)
    }

    /** On Android 6 a held save is lost with the reboot, and the panel comes up on the network it had left. */
    @Test fun aHeldSaveThatPutsTheNewNetworkBackIsStillTakenBack() {
        overButNotUndone()
        c.close()
        radio.boot = "count:2"
        radio.settleOk = true
        radio.on = null
        val again = change()
        again.resume()
        advance(30_000)
        radio.on = Network("Garden Shed", 7)
        advance(5_000)
        assertEquals(home, radio.on)
        assertNull(store.saved)
        assertEquals(setOf(home.name), radio.saved)
    }

    /** What a change that is over still owes keeps out of a newer join's way, also when both are about one network. */
    @Test fun aNewerJoinToTheNetworkOfAChangeThatIsOverKeepsIt() {
        overButNotUndone()
        c.otherJoinStarted("Studio")
        assertTrue("nothing to take over", c.state is State.Idle)
        val settles = radio.settles.size
        advance(20 * 60_000)
        assertEquals("nothing touched while it joins", settles, radio.settles.size)
        c.otherJoinEnded(worked = false)
        assertTrue("and it isn't the change's to undo", radio.backs.size == 1)
        assertEquals("then the cleanup goes on", settles + 1, radio.settles.size)
        radio.settleOk = true
        c.otherJoinStarted("Garden Shed")
        c.otherJoinEnded(worked = true)
        advance(20 * 60_000)
        assertNull(store.saved)
        assertTrue("asked for by name now", "Garden Shed" in radio.saved)
    }

    /** A change that stayed must not be taken up again after a power cut because the disk was full for a moment. */
    @Test fun aRecordThatCantBeClearedIsClearedLater() {
        startAndJoin()
        radio.on = Network("Garden Shed", 7)
        radio.reach = true
        store.writable = false
        radio.joinDone!!(Joined.Ok)
        assertEquals("Garden Shed", store.saved?.target)
        c.otherJoinStarted("Studio") // a join meanwhile doesn't end the tries
        c.otherJoinEnded(worked = false)
        advance(5 * 60_000)
        store.writable = true
        advance(60_000)
        assertNull(store.saved)
        assertTrue(timers.isEmpty())
    }

    /** What the last change switched off for its way back wasn't off before the next one. */
    @Test fun aNewChangeReadsWhatIsSavedAfterUndoingTheLast() {
        startAndJoin()
        radio.backOk = false
        radio.joinDone!!(Joined.Failed(Why.NO_CONNECTION))
        radio.on = Network("Attic", 5)
        radio.offUntilSettled = setOf("Garden Shed")
        assertNull(c.start("Studio", "x"))
        assertEquals(emptySet<String>(), store.saved?.before?.off)
    }

    /** Finding 2: the app ended while a newer join was under way, and comes up on that network. */
    @Test fun aRestartDuringANewerJoinKeepsItsNetwork() {
        store.saved = pending.copy(step = WifiChange.Step.OTHER, other = "Studio")
        radio.saved += listOf("Garden Shed", "Studio")
        radio.on = Network("Studio", 9)
        c.resume()
        advance(10 * 60_000)
        assertTrue("never rolled back", radio.backs.isEmpty())
        assertEquals(State.Idle(null), c.state)
        assertEquals("and the change's own network is forgotten", setOf(home.name, "Studio"), radio.saved)
        assertNull(store.saved)
    }

    /** Finding 2: on a network nobody asked for, Home Assistant decides. */
    @Test fun aRestartOnAThirdNetworkStaysOnlyWithHomeAssistant() {
        store.saved = pending
        radio.on = Network("Attic", 5)
        radio.reach = true
        c.resume()
        assertEquals(State.Idle(null), c.state)
        assertTrue(radio.backs.isEmpty())
        store.saved = pending
        radio.on = Network("Attic", 5)
        radio.reach = false
        c.resume()
        advance(60_000)
        assertEquals("back on the old one", home, radio.on)
        assertNull(store.saved)
    }

    @Test fun aRestartDuringANewerJoinThatDidntWorkGoesBack() {
        store.saved = pending.copy(step = WifiChange.Step.OTHER, other = "Studio")
        radio.on = null
        c.resume()
        assertEquals(State.Waiting("Garden Shed", home), c.state)
        advance(60_000)
        assertEquals(State.Idle(Last.Back("Garden Shed", home.name, Why.REPLACED)), c.state)
    }

    /** Finding 3: the old network is gone when the change fails, and Android is on the new one again. */
    @Test fun stuckOnTheNewNetworkKeepsTryingUntilTheOldOneIsBack() {
        startAndJoin()
        radio.on = Network("Garden Shed", 7)
        radio.joinDone!!(Joined.Ok)
        radio.backOk = false
        advance(86_000)
        assertEquals(State.Idle(Last.Stuck("Garden Shed", home.name, Why.NO_HOME_ASSISTANT)), c.state)
        assertEquals("not settled: the change stays saved", WifiChange.Step.RETURNING, store.saved?.step)
        advance(20 * 60_000)
        val tries = radio.backs.size
        assertTrue("tried again, less and less often: $tries", tries in 3..5)
        assertEquals("the hotspot's wait isn't started over each time", 2, radio.hotspotArms)
        radio.backOk = true
        advance(10 * 60_000)
        assertEquals(State.Idle(Last.Back("Garden Shed", home.name, Why.NO_HOME_ASSISTANT)), c.state)
        assertEquals(home, radio.on)
        assertNull(store.saved)
        val asks = radio.reachAsks
        advance(60 * 60_000)
        assertEquals("then nothing is watched", asks, radio.reachAsks)
        assertTrue(timers.isEmpty())
    }

    /** The old network is gone for good (a new router), and Home Assistant comes up on the new one minutes later. */
    @Test fun whileStuckTheNewNetworkGetsATurnToo() {
        startAndJoin()
        radio.targetUp = true
        radio.on = Network("Garden Shed", 7)
        radio.joinDone!!(Joined.Ok)
        radio.backOk = false
        advance(86_000)
        assertTrue((c.state as State.Idle).last is Last.Stuck)
        assertTrue("still saved: the old one isn't back", "Garden Shed" in radio.saved)
        advance(5 * 60_000)
        assertNull("not left on a network without Home Assistant, or the hotspot would never open", radio.on)
        radio.reach = true
        advance(10 * 60_000)
        assertEquals(State.Idle(Last.Joined("Garden Shed")), c.state)
        assertEquals("Garden Shed", radio.on?.name)
        assertEquals("kept, and saved for the next restart", "Garden Shed" to true, radio.settles.last())
        assertNull(store.saved)
    }

    /** A turn on the new network makes the panel online for a moment, and the hotspot stops counting. */
    @Test fun aTurnOnTheNewNetworkLeavesTimeForTheHotspot() {
        startAndJoin()
        radio.targetUp = true
        radio.on = Network("Garden Shed", 7)
        radio.joinDone!!(Joined.Ok)
        radio.backOk = false
        advance(86_000)
        val stuck = now
        val turns = ArrayList<Long>()
        var arms = radio.hotspotArms
        while (now < stuck + 30 * 60_000) {
            advance(10_000)
            if (radio.hotspotArms > arms) { turns += now; arms = radio.hotspotArms }
        }
        assertEquals("armed after each turn", radio.savedUsed.size, turns.size)
        for ((a, b) in turns.zipWithNext()) assertTrue("3 minutes offline fit between two turns", b - a > 3 * 60_000)
    }

    @Test fun aNewNetworkWithAWrongPasswordGetsNoTurn() {
        startAndJoin()
        radio.on = null
        radio.backOk = false
        radio.joinDone!!(Joined.Failed(Why.PASSWORD))
        advance(20 * 60_000)
        assertTrue(radio.savedUsed.isEmpty())
        assertTrue("the old one still does", radio.backs.size > 2)
    }

    @Test fun theOldNetworkComingBackByItselfSettlesTheChange() {
        startAndJoin()
        radio.on = null
        radio.backOk = false
        radio.joinDone!!(Joined.Failed(Why.NO_CONNECTION))
        assertTrue((c.state as State.Idle).last is Last.Stuck)
        radio.on = home.copy(id = 0)
        advance(60_000)
        assertEquals(State.Idle(Last.Back("Garden Shed", home.name, Why.NO_CONNECTION)), c.state)
        assertNull(store.saved)
    }

    /** Whatever network Home Assistant answers on is one that works: the panel isn't taken off it. */
    @Test fun whileStuckAnyNetworkWithHomeAssistantSettlesIt() {
        startAndJoin()
        radio.backOk = false
        radio.joinDone!!(Joined.Failed(Why.NO_CONNECTION))
        radio.on = Network("Attic", 5)
        radio.reach = true
        val tries = radio.backs.size
        advance(60_000)
        assertEquals(State.Idle(null), c.state)
        assertEquals(tries, radio.backs.size)
        assertNull(store.saved)
    }

    /** The hotspot stops counting once the panel has been online a while, so going offline again starts it again. */
    @Test fun whileStuckGoingOfflineArmsTheHotspotAgain() {
        startAndJoin()
        radio.backOk = false
        radio.joinDone!!(Joined.Failed(Why.NO_CONNECTION))
        radio.on = Network("Attic", 5)
        advance(10 * 60_000)
        val arms = radio.hotspotArms
        radio.on = null
        advance(60_000)
        assertEquals(arms + 1, radio.hotspotArms)
        advance(20 * 60_000)
        assertEquals("once, or it would never open", arms + 1, radio.hotspotArms)
    }

    /** Finding 3: after a reboot Wi-Fi can come up late (the Mirror's driver), and the clock waits for it. */
    @Test fun aRestartWithWifiOffWaitsForIt() {
        store.saved = pending
        radio.wifiOn = false
        radio.on = null
        c.resume()
        advance(100_000)
        assertTrue("longer than the minute it would get", c.state is State.Joining && radio.backs.isEmpty())
        radio.wifiOn = true
        radio.on = Network("Garden Shed", 7)
        advance(30_000)
        assertTrue("a minute from now", c.state is State.Joining)
        radio.reach = true
        advance(5_000)
        assertEquals(State.Idle(Last.Joined("Garden Shed")), c.state)
    }

    @Test fun wifiThatStaysOffIsStillWatched() {
        store.saved = pending
        radio.wifiOn = false
        radio.on = null
        c.resume()
        advance(4 * 60_000)
        assertEquals(State.Idle(Last.Stuck("Garden Shed", home.name, Why.INTERRUPTED)), c.state)
        assertTrue("nothing selected while it is off, and a hotspot that is on isn't stopped", radio.backs.isEmpty() && radio.hotspotArms == 0)
        advance(60 * 60_000)
        radio.wifiOn = true
        radio.on = Network("Garden Shed", 7)
        advance(60_000)
        assertEquals(State.Idle(Last.Back("Garden Shed", home.name, Why.INTERRUPTED)), c.state)
        assertEquals(home, radio.on)
    }

    /** Location switched off meanwhile: which network the panel is on can't be told, so it stays where it is. */
    @Test fun whileTheNetworkCantBeToldThePanelIsntMoved() {
        store.saved = pending
        radio.on = null
        radio.backOk = false
        c.resume()
        advance(3 * 60_000)
        assertTrue((c.state as State.Idle).last is Last.Stuck)
        radio.block = WifiChange.Block.NO_LOCATION
        val (backs, used) = radio.backs.size to radio.savedUsed.size
        advance(60 * 60_000)
        assertEquals("left alone", backs to used, radio.backs.size to radio.savedUsed.size)
        radio.block = null
        radio.on = home
        advance(60_000)
        assertEquals("settled once it can be told again", Last.Back("Garden Shed", home.name, Why.TIMED_OUT), (c.state as State.Idle).last)
    }

    /** A restart part way through a newer join, and Wi-Fi off for long: that network comes up by itself, not the change's. */
    @Test fun aNewerJoinsNetworkGetsItsTimeOnceWifiIsBack() {
        store.saved = pending.copy(step = WifiChange.Step.OTHER, other = "Attic")
        radio.saved += listOf("Garden Shed", "Attic")
        radio.wifiOn = false
        radio.on = null
        c.resume()
        advance(10 * 60_000)
        radio.wifiOn = true
        advance(60_000)
        assertTrue("nothing selected yet", radio.savedUsed.isEmpty() && radio.backs.isEmpty())
        radio.on = Network("Attic", 9)
        advance(60_000)
        assertNull("it is the panel's network now", store.saved)
        assertTrue(radio.savedUsed.isEmpty() && radio.backs.isEmpty())
    }

    /** After a reboot the hotspot can open while the change is still being finished: arming it again would close it. */
    @Test fun aHotspotSomeoneIsUsingIsntClosed() {
        store.saved = pending
        radio.on = null
        radio.backOk = false
        c.resume()
        advance(50_000)
        radio.wifiOn = false // parked: the hotspot is on
        advance(10_000)
        assertTrue((c.state as State.Idle).last is Last.Stuck)
        assertEquals(0, radio.hotspotArms)
        advance(10 * 60_000)
        assertEquals(0, radio.hotspotArms)
        radio.wifiOn = true // it closed, and nobody sent Wi-Fi
        advance(60_000)
        assertEquals("now it counts again", 1, radio.hotspotArms)
    }

    /** A restart after the decision doesn't give the new network another minute. */
    @Test fun aRestartOnTheWayBackGoesOnGoingBack() {
        store.saved = pending.copy(step = WifiChange.Step.RETURNING, why = Why.NO_HOME_ASSISTANT)
        radio.on = Network("Garden Shed", 7)
        c.resume()
        assertEquals(State.Idle(Last.Back("Garden Shed", home.name, Why.NO_HOME_ASSISTANT)), c.state)
    }

    /** Finding 4: a change Android couldn't save isn't reported as kept. */
    @Test fun aChangeThatCouldntBeSavedSaysSo() {
        radio.settleOk = false
        startAndJoin()
        radio.on = Network("Garden Shed", 7)
        radio.reach = true
        radio.joinDone!!(Joined.Ok)
        assertEquals(State.Idle(Last.Joined("Garden Shed", saved = false)), c.state)
        assertNull("it works: there is nothing to go back from", store.saved)
    }

    /** Finding 4: a change picked up after a restart is saved as one without it. */
    @Test fun aChangeKeptAfterARestartIsSavedToo() {
        store.saved = pending
        radio.on = Network("Garden Shed", 7)
        radio.reach = true
        c.resume()
        assertEquals(listOf("Garden Shed" to true), radio.settles)
    }

    /** Finding 10: how an old change ended says nothing about a network joined since. */
    @Test fun aLaterJoinClearsHowTheLastChangeEnded() {
        startAndJoin()
        radio.joinDone!!(Joined.Failed(Why.PASSWORD))
        c.otherJoinStarted("Studio")
        c.otherJoinEnded(worked = false)
        assertEquals("a failed one doesn't", State.Idle(Last.Back("Garden Shed", home.name, Why.PASSWORD)), c.state)
        c.otherJoinStarted("Studio")
        c.otherJoinEnded(worked = true)
        assertEquals(State.Idle(null), c.state)
        radio.backOk = false
        startAndJoin()
        radio.joinDone!!(Joined.Failed(Why.PASSWORD))
        assertTrue((c.state as State.Idle).last is Last.Stuck)
        c.otherJoinStarted("Studio")
        c.otherJoinEnded(worked = true)
        assertEquals("also when the old network never came back", State.Idle(null), c.state)
        assertNull(store.saved)
    }

    @Test fun aNewChangeUndoesOneThatIsntSettled() {
        startAndJoin()
        radio.backOk = false
        radio.joinDone!!(Joined.Failed(Why.PASSWORD))
        radio.on = Network("Attic", 5)
        assertNull(c.start("Studio", "x"))
        assertEquals("Garden Shed" to false, radio.settles.last())
        assertEquals("Studio", store.saved?.target)
        assertEquals("back to where it is now", "Attic", store.saved?.previous?.name)
    }

    /** Finding 7: a saved network's password can't be read back, so an empty one means the saved one. */
    @Test fun anEmptyPasswordForASavedNetworkUsesTheSavedOne() {
        radio.saved += "Garden Shed"
        startAndJoin(password = "")
        assertEquals(listOf("Garden Shed"), radio.savedUsed.map { it.name })
        assertTrue("no new entry, and the saved password stays", radio.joins.isEmpty())
        radio.on = Network("Garden Shed", 7)
        radio.reach = true
        radio.joinDone!!(Joined.Ok)
        assertEquals(State.Idle(Last.Joined("Garden Shed")), c.state)
    }

    /** The last try saved it, and it couldn't be undone yet: an empty password means that one, not an open network. */
    @Test fun anEmptyPasswordAfterATryThatSavedTheNetworkUsesThatOne() {
        radio.backOk = false
        startAndJoin()
        radio.joinDone!!(Joined.Failed(Why.NO_CONNECTION))
        assertTrue((c.state as State.Idle).last is Last.Stuck)
        radio.on = home
        val used = radio.savedUsed.size
        assertNull(c.start("Garden Shed", ""))
        advance(2_000)
        assertEquals("the first join only", listOf("Garden Shed"), radio.joins)
        assertEquals(used + 1, radio.savedUsed.size)
        assertTrue("undoing it still forgets it", store.saved?.before?.kept?.isEmpty() != false)
    }

    @Test fun anEmptyPasswordForANewNetworkJoinsItAsOpen() {
        startAndJoin(password = "")
        assertEquals(listOf("Garden Shed"), radio.joins)
        assertTrue(radio.savedUsed.isEmpty())
    }

    /** A change to Garden Shed stayed in boot 1; now it is boot 2, and Android came up on the old network. */
    private fun rebootedOnTheOldNetwork() {
        radio.boot = "count:1"
        startAndJoin()
        radio.on = Network("Garden Shed", 7)
        radio.reach = true
        radio.joinDone!!(Joined.Ok)
        assertEquals(WifiChange.Choice(Network("Garden Shed", 7), home, "count:1"), store.chosen)
        radio.joinDone = null
        radio.on = home
        radio.boot = "count:2"
    }

    /** Finding 5: one router can have both networks, and Android picks by signal after a reboot. */
    @Test fun afterARebootOnTheOldNetworkTheChosenOneIsSelectedAgain() {
        rebootedOnTheOldNetwork()
        val again = change()
        again.resume()
        assertEquals("a change like any other: saved, with its way back", "Garden Shed" to home, store.saved?.let { it.target to it.previous })
        assertEquals(setOf("PSK"), store.saved?.before?.kept)
        assertEquals("Garden Shed", radio.savedUsed.single().name)
        radio.on = Network("Garden Shed", 7)
        radio.joinDone!!(Joined.Ok)
        assertEquals(State.Idle(Last.Joined("Garden Shed")), again.state)
        assertNull(store.saved)
        change().resume()
        radio.on = home
        change().resume()
        assertEquals("once per boot, also when the app restarts", 1, radio.savedUsed.size)
    }

    @Test fun aChosenNetworkThatDoesntWorkEndsOnTheOldOneAndIsntChosenAgain() {
        rebootedOnTheOldNetwork()
        val again = change()
        again.resume()
        radio.on = Network("Garden Shed", 7)
        radio.reach = false
        radio.joinDone!!(Joined.Ok)
        advance(88_000)
        assertEquals(State.Idle(Last.Back("Garden Shed", home.name, Why.NO_HOME_ASSISTANT)), again.state)
        assertEquals(home, radio.on)
        assertTrue("it was chosen, so it stays saved", "Garden Shed" in radio.saved)
        assertNull("Home Assistant answered on the old one: the choice was wrong", store.chosen)
    }

    /** Android moved the panel while Home Assistant was asked: a way back to where it was before that would be wrong. */
    @Test fun aPanelThatMovesDuringTheCheckIsLeftWhereItIs() {
        rebootedOnTheOldNetwork()
        radio.whileAsked = { radio.on = Network("Attic", 9) }
        change().resume()
        assertNull("no change to the chosen network", store.saved)
        advance(60_000)
        assertTrue(radio.savedUsed.isEmpty() && radio.backs.isEmpty())
        assertEquals("it doesn't look again in this boot", "count:2", store.chosen?.boot)
    }

    /** After a power cut Home Assistant can start after the panel: that isn't held against the chosen network. */
    @Test fun itWaitsForHomeAssistantBeforeLeavingANetworkThatMayWork() {
        rebootedOnTheOldNetwork()
        radio.reach = false
        val again = change()
        again.resume()
        advance(40_000)
        assertTrue("not yet", radio.savedUsed.isEmpty())
        advance(15_000)
        assertEquals("nothing to lose after 45 seconds", 1, radio.savedUsed.size)
        radio.joinDone!!(Joined.Failed(Why.NO_CONNECTION))
        assertEquals(home, radio.on)
        assertEquals("the next boot may try again", "count:2", store.chosen?.boot)
    }

    /** Selecting the chosen network brings the panel there, but Home Assistant is silent on it too. */
    private fun silentThere() { radio.on = Network("Garden Shed", 7); radio.joinDone!!(Joined.Ok) }

    /** After a power cut Home Assistant may take minutes: a silent one uses up no try, and the panel mustn't hop meanwhile. */
    @Test fun aHomeAssistantThatIsDownForAnHourMovesThePanelOnlyAFewTimes() {
        rebootedOnTheOldNetwork()
        radio.reach = false
        val again = change()
        again.resume()
        val movedAt = ArrayList<Long>()
        val start = now
        while (now - start < 60 * 60_000) {
            advance(1_000)
            if (radio.savedUsed.size > movedAt.size) { movedAt += now - start; silentThere() }
        }
        assertEquals("each pause longer than the one before: $movedAt", 4, movedAt.size)
        val pauses = movedAt.zipWithNext { a, b -> b - a }
        assertTrue("$pauses", pauses.zipWithNext().all { (a, b) -> b > a + 60_000 } && pauses.first() > 5 * 60_000)
        assertEquals("back on the old network in between", home, radio.on)
        assertNotNull("the choice is kept", store.chosen)
        radio.reach = true
        advance(15_000)
        assertEquals("it answers: at once, whatever is left of the pause", 5, radio.savedUsed.size)
        silentThere()
        assertEquals(State.Idle(Last.Joined("Garden Shed")), again.state)
        advance(3 * 60 * 60_000)
        assertEquals(5, radio.savedUsed.size)
    }

    /** One that never comes back: the tries end, and nothing is left running. */
    @Test fun aHomeAssistantThatStaysDownEndsTheTriesForThisBoot() {
        rebootedOnTheOldNetwork()
        radio.reach = false
        change().resume()
        var tries = 0
        repeat(6 * 60 * 60) { advance(1_000); if (radio.savedUsed.size > tries) { tries++; silentThere() } }
        assertEquals("the first and one after each pause", 1 + WifiChange.AGAIN_MS.size, tries)
        assertTrue("nothing left running", timers.isEmpty())
        assertEquals("count:2", store.chosen?.boot)
    }

    @Test fun aChangeSomeoneStartsEndsTheTries() {
        rebootedOnTheOldNetwork()
        radio.reach = false
        val again = change()
        again.resume()
        advance(55_000)
        silentThere()
        advance(2 * 60_000)
        assertEquals(home, radio.on)
        radio.joins.clear()
        assertNull(again.start("Attic", "battery staple"))
        advance(2_000)
        assertEquals(listOf("Attic"), radio.joins)
        radio.joinDone!!(Joined.Failed(Why.PASSWORD))
        advance(3 * 60 * 60_000)
        assertEquals("only the first, before that change", 1, radio.savedUsed.size)
    }

    @Test fun theChosenNetworkIsLeftAloneWhenItCantBeHadOrIsntWanted() {
        rebootedOnTheOldNetwork()
        radio.near = emptySet()
        change().resume()
        advance(60 * 60_000)
        assertTrue("out of range: the panel stays on the network that works", radio.savedUsed.isEmpty() && timers.isEmpty())
        radio.near = setOf("Garden Shed")
        radio.on = Network("Attic", 5)
        change().resume()
        radio.on = home
        change().resume()
        assertTrue("up on a third network: nothing in this boot", radio.savedUsed.isEmpty())
        radio.boot = "count:3"
        radio.saved -= "Garden Shed"
        change().resume()
        assertNull("forgotten in Android's settings", store.chosen)
        rebootedOnTheOldNetwork()
        c.otherJoinStarted("Studio")
        c.otherJoinEnded(worked = true)
        assertNull("another network was chosen since", store.chosen)
    }

    /** Manage's threads read through [WifiChange.reading]: while the panel is busy they get what was read last. */
    @Test fun aPageMadeWhileThePanelIsBusyShowsWhatWasReadLast() {
        var busy = true
        val page = WifiChange(radio, store, clock = { now }, schedule = { _, _ -> {} }, reading = { if (busy) false else { it(); true } })
        assertEquals("nothing read yet", WifiChange.Block.NOT_READY, page.block())
        assertNull(page.current())
        busy = false
        assertNull(page.block())
        assertEquals(home, page.current())
        busy = true
        radio.on = null
        assertEquals("the radio isn't touched from another thread", home, page.current())
    }

    @Test fun refusalsChangeNothing() {
        radio.block = WifiChange.Block.SUGGESTIONS_ONLY
        assertEquals(Refusal.Blocked(WifiChange.Block.SUGGESTIONS_ONLY), c.start("Garden Shed", "x"))
        radio.block = null
        assertEquals(Refusal.Same, c.start(home.name, "x"))
        radio.on = null
        assertEquals("no network to come back to", Refusal.NotOnWifi, c.start("Garden Shed", "x"))
        radio.on = home
        store.writable = false
        assertEquals("without the saved change a restart would lose the way back", Refusal.NotSaved, c.start("Garden Shed", "x"))
        store.writable = true
        assertEquals(State.Idle(null), c.state)
        assertTrue(radio.joins.isEmpty() && timers.isEmpty() && store.saved == null)

        assertNull(c.start("Garden Shed", "x"))
        assertEquals("one change at a time", Refusal.Busy, c.start("Attic", "y"))
    }

    @Test fun aRestartOnTheNewNetworkWithHomeAssistantStays() {
        store.saved = pending
        radio.on = Network("Garden Shed", 7)
        radio.reach = true
        c.resume()
        assertEquals(State.Idle(Last.Joined("Garden Shed")), c.state)
        assertNull(store.saved)
    }

    @Test fun aRestartBackOnTheOldNetworkForgetsWhatTheChangeSaved() {
        store.saved = pending
        radio.saved += "Garden Shed"
        c.resume()
        assertTrue("it is there already", radio.backs.isEmpty())
        assertEquals(setOf(home.name), radio.saved)
        assertNull(store.saved)
        assertEquals(State.Idle(Last.Back("Garden Shed", home.name, Why.INTERRUPTED)), c.state)
    }

    /** Android numbers its saved networks again at a reboot. */
    @Test fun aRebootThatRenumberedTheNetworksKnowsTheOldOneByName() {
        store.saved = pending
        radio.on = Network(home.name, 0)
        c.resume()
        assertEquals("at once, not after a minute", State.Idle(Last.Back("Garden Shed", home.name, Why.INTERRUPTED)), c.state)
    }

    @Test fun aRestartOfflineWaitsAMinuteThenGoesBack() {
        store.saved = pending.copy(before = WifiChange.Before(setOf("PSK")))
        radio.on = null
        c.resume()
        advance(55_000)
        assertTrue(c.state is State.Joining)
        advance(5_000)
        assertEquals(State.Idle(Last.Back("Garden Shed", home.name, Why.TIMED_OUT)), c.state)
        assertEquals(listOf(Triple(home, "Garden Shed", false)), radio.backs)
    }

    @Test fun nothingSavedNothingToResume() {
        c.resume()
        assertEquals(State.Idle(null), c.state)
        assertTrue(timers.isEmpty())
    }

    @Test fun noLogLineHasANetworkNameOrThePassword() {
        startAndJoin("Garden Shed", "correct horse")
        radio.joinDone!!(Joined.Failed(Why.PASSWORD))
        startAndJoin("Attic", "battery staple")
        radio.joinDone!!(Joined.Ok)
        advance(120_000)
        assertTrue(logs.isNotEmpty())
        for (l in logs) for (secret in listOf("Brightside", "Garden Shed", "Attic", "correct horse", "battery staple")) {
            assertFalse("$secret in: $l", l.contains(secret))
        }
        assertFalse("the saved change never prints a name", pending.toString().contains("Garden"))
    }

    @Test fun theOtherSavedNetworksCanBeForgotten() {
        radio.saved += "Attic"
        assertEquals("not the one it is on", listOf("Attic"), c.saved())
        assertEquals(WifiChange.Forgot.DONE, c.forget("Attic"))
        assertTrue(c.saved().isEmpty())
        assertTrue("no name in the log", logs.none { "Attic" in it })
    }

    @Test fun noneIsForgottenWhileAChangeIsntSettled() {
        radio.saved += "Attic"
        startAndJoin()
        assertTrue("none offered", c.saved().isEmpty())
        assertEquals(WifiChange.Forgot.BUSY, c.forget("Attic"))
        radio.backOk = false
        radio.on = null
        radio.joinDone!!(Joined.Failed(Why.NO_CONNECTION))
        assertTrue("stuck: over, but still looking for a network", c.state is State.Idle)
        assertEquals(WifiChange.Forgot.BUSY, c.forget(home.name))
        assertTrue(radio.forgets.isEmpty())
    }

    @Test fun aDeviceThatCantSwitchOffersNoneToForget() {
        radio.saved += "Attic"
        radio.block = WifiChange.Block.SUGGESTIONS_ONLY
        assertTrue(c.saved().isEmpty())
    }

    /** After a restart the panel would otherwise go back to a network that somebody forgot. */
    @Test fun forgettingTheChosenOrTheLeftNetworkDropsTheChoice() {
        val shed = Network("Garden Shed", 7)
        for (name in listOf(shed.name, home.name)) {
            store.chosen = WifiChange.Choice(shed, home, "count:0")
            assertEquals(WifiChange.Forgot.DONE, c.forget(name))
            assertNull(name, store.chosen)
        }
        store.chosen = WifiChange.Choice(shed, home, "count:0")
        c.forget("Attic")
        assertNotNull("another network's says nothing about it", store.chosen)
        radio.forgot = WifiChange.Forgot.REFUSED
        assertEquals(WifiChange.Forgot.REFUSED, c.forget(shed.name))
        assertNotNull("it is still saved", store.chosen)
    }

    /** [WifiChange.resume] is still waiting for Home Assistant on the old network when the chosen one is forgotten. */
    @Test fun aMoveThatWasStillToComeAfterARestartIsDropped() {
        radio.saved += "Garden Shed"
        store.chosen = WifiChange.Choice(Network("Garden Shed", 7), home, "count:0")
        c.resume()
        assertTrue("waiting", timers.isNotEmpty())
        c.forget("Garden Shed")
        assertTrue("nothing left to wait for", timers.isEmpty())
        radio.reach = true
        advance(20 * 60_000L)
        assertTrue(radio.savedUsed.isEmpty())
        assertNull(store.chosen)
    }

    @Test fun theRowStopsNamingANetworkThatIsForgotten() {
        startAndJoin()
        radio.joinDone!!(Joined.Failed(Why.PASSWORD))
        assertTrue((c.state as State.Idle).last is Last.Back)
        c.forget("Garden Shed")
        assertEquals(State.Idle(), c.state)
    }
}
