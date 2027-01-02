/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.notifications

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Future

/** A live activity as the panel keeps it: a badge in the list that Home Assistant updates in place and ends. */
class LiveActivitiesTest {
    private var t = 0L
    private var wall = 1_800_000_000_000L
    private var dnd = false
    private val woke = mutableListOf<Boolean>()
    private val played = mutableListOf<Sound>()
    private val reports = mutableListOf<ActionReport>()
    private var cards: List<NotificationStore.Entry> = emptyList()
    private var page: NotificationStore.Entry? = null
    private var list: List<NotificationStore.Entry> = emptyList()
    private val timers = mutableListOf<Pair<Long, () -> Unit>>()

    private val out = object : NotificationOutputs {
        override fun render(cards: List<NotificationStore.Entry>, page: NotificationStore.Entry?, list: List<NotificationStore.Entry>) {
            this@LiveActivitiesTest.cards = cards; this@LiveActivitiesTest.page = page; this@LiveActivitiesTest.list = list
        }
        override fun wake(overNight: Boolean) { woke += overNight }
        override fun play(sound: Sound, critical: Boolean) { played += sound }
    }

    private val store = NotificationStore({ t })
    private val center = NotificationCenter(
        store, out, { reports += it }, { dnd }, { "http://homeassistant.local:8123" }, { t },
        { delay, action -> timers += delay to action; CompletableFuture<Unit>() as Future<*> }, wall = { wall },
    )

    private val state get() = NotificationsHub.State(cards, page, list, dnd)
    private val badges get() = state.live.map { it.notification.title }

    private fun live(title: String, tag: String, extra: String = "") =
        center.handle("m", title, """{"live_update":true,"tag":"$tag"$extra}""")

    private fun idOf(title: String) = list.first { it.notification.title == title }.id

    @Test
    fun aLiveActivityIsABadgeAndNeverACardOrAPage() {
        live("Washer", "washer", ""","url":"/lovelace/laundry","actions":[{"action":"pause","title":"Pause"}]""")
        assertTrue(cards.isEmpty())
        assertNull("its url waits for a tap", page)
        assertEquals(listOf("Washer"), badges)
        assertEquals(listOf("Washer"), list.map { it.notification.title })
        assertEquals(0, state.waiting)
    }

    @Test
    fun anUpdateWithTheSameTagChangesItInPlaceAndKeepsItsSpot() {
        live("Washer", "washer", ""","progress":10,"progress_max":100""")
        live("Dryer", "dryer")
        live("Delivery", "parcel")
        assertEquals(listOf("Delivery", "Dryer", "Washer"), badges)
        t = 5_000
        live("Washer: 50%", "washer", ""","progress":50,"progress_max":100""")
        assertEquals("the washer stays at the back", listOf("Delivery", "Dryer", "Washer: 50%"), badges)
        assertEquals(0.5f, state.live.last().notification.live!!.progress)
        assertEquals("one activity per tag", 3, list.size)
    }

    @Test
    fun aNewActivityGoesInFront() {
        live("Washer", "washer")
        live("Dryer", "dryer")
        assertEquals(listOf("Dryer", "Washer"), badges)
    }

    @Test
    fun aSwipeHidesTheBadgeAndTheNextUpdatesStayHidden() {
        live("Washer", "washer")
        center.dismiss(idOf("Washer"))
        assertTrue(badges.isEmpty())
        assertEquals("it stays in the list", listOf("Washer"), list.map { it.notification.title })
        live("Washer: 50%", "washer")
        assertTrue("the update stays hidden", badges.isEmpty())
        assertEquals(listOf("Washer: 50%"), list.map { it.notification.title })
    }

    @Test
    fun openingItFromTheListBringsTheBadgeBack() {
        live("Washer", "washer")
        center.dismiss(idOf("Washer"))
        center.show(idOf("Washer"))
        assertEquals(listOf("Washer"), badges)
        live("Washer: 50%", "washer")
        assertEquals(listOf("Washer: 50%"), badges)
    }

    @Test
    fun aButtonReportsAndNeverEndsTheActivity() {
        live("Washer", "washer", ""","actions":[{"action":"pause","title":"Pause"}]""")
        center.tapAction(idOf("Washer"), "pause")
        assertEquals(listOf("pause" to "washer"), reports.map { it.action to it.tag })
        assertEquals(listOf("Washer"), badges)
    }

    @Test
    fun onlyHomeAssistantOrTheTimeoutEndsIt() {
        live("Washer", "washer")
        center.handle("clear_notification", "", """{"tag":"washer"}""")
        assertTrue(list.isEmpty())

        live("Washer", "washer")
        center.handle("m", "Cycle finished", """{"tag":"washer"}""")
        assertTrue("the ordinary post replaces the badge", badges.isEmpty())
        assertEquals(listOf("Cycle finished"), cards.map { it.notification.title })
        assertEquals(listOf(Sound.CHIME), played)
    }

    @Test
    fun withoutATimeoutItEndsEightHoursAfterItsLastUpdate() {
        live("Washer", "washer")
        t = 7 * 3_600_000L
        live("Washer", "washer")
        assertEquals("an update starts the time again", 7 * 3_600_000L + Live.IDLE_MS, store.nextExpiry())
        t = 7 * 3_600_000L + Live.IDLE_MS - 1
        assertTrue(store.expire().isEmpty())
        t += 1
        assertEquals(listOf("Washer"), store.expire().map { it.notification.title })
        assertTrue(store.list().isEmpty())
    }

    @Test
    fun aCountdownEndsTenMinutesAfterItRanOut() {
        center.handle("m", "Washer", """{"live_update":true,"tag":"w","chronometer":true,"when":${wall / 1000 + 90}}""")
        assertEquals(90_000L + 600_000L, store.nextExpiry())
        center.handle("m", "Washer", """{"live_update":true,"tag":"w","chronometer":true,"when":${wall / 1000 + 90},"timeout":20}""")
        assertEquals("its own timeout counts from the last update", 20_000L, store.nextExpiry())
    }

    @Test
    fun theTimeoutEndsAHiddenOneToo() {
        live("Washer", "washer", ""","timeout":60""")
        center.dismiss(idOf("Washer"))
        t = 60_000
        assertEquals(1, store.expire().size)
        assertTrue(store.list().isEmpty())
    }

    @Test
    fun aLiveActivityIsSilentWakesNothingAndTakesNoPriority() {
        live("Washer", "washer", ""","priority":"high"""")
        assertTrue(woke.isEmpty())
        assertTrue(played.isEmpty())
        assertEquals(listOf("Washer"), badges)
        live("Washer", "washer", ""","sound":"chime"""")
        live("Washer", "washer", ""","sound":"chime"""")
        assertEquals("an explicit sound plays each time it is sent", listOf(Sound.CHIME, Sound.CHIME), played)
        assertTrue(woke.isEmpty())
    }

    @Test
    fun doNotDisturbHidesTheBadgesMutesThemAndGivesThemBack() {
        live("Washer", "washer")
        live("Dryer", "dryer")
        center.dismiss(idOf("Dryer"))
        dnd = true
        center.doNotDisturbChanged(true)
        assertTrue(badges.isEmpty())
        assertEquals("still in the list", 2, list.size)
        live("Washer: 50%", "washer", ""","sound":"chime"""")
        assertTrue("it keeps updating, hidden and mute", badges.isEmpty() && played.isEmpty())
        dnd = false
        center.doNotDisturbChanged(false)
        assertEquals("the washer comes back by itself", listOf("Washer: 50%"), badges)
        assertEquals("the one swiped away stays hidden", 2, list.size)
    }

    @Test
    fun oneOpenedFromTheListDuringDoNotDisturbStaysAcrossUpdates() {
        dnd = true
        live("Washer", "washer")
        assertTrue(badges.isEmpty())
        center.show(idOf("Washer"))
        assertEquals(listOf("Washer"), badges)
        live("Washer: 50%", "washer")
        assertEquals(listOf("Washer: 50%"), badges)
        center.doNotDisturbChanged(true)
        assertEquals("turning it on again doesn't take it back", listOf("Washer: 50%"), badges)
        dnd = false
        center.doNotDisturbChanged(false)
        dnd = true
        live("Washer: 60%", "washer")
        assertTrue("a new Do not disturb holds it again", badges.isEmpty())
    }

    @Test
    fun aCriticalAlertIsACardEvenWithLiveUpdate() {
        center.handle("m", "Smoke", """{"live_update":true,"tag":"smoke","priority":"critical"}""")
        assertEquals(listOf("Smoke"), cards.map { it.notification.title })
        assertTrue(badges.isEmpty())
        assertEquals(listOf(true), woke)
    }

    @Test
    fun theLimitOfTwentyHolds() {
        for (i in 1..21) live("A$i", "tag$i")
        assertEquals(20, list.size)
        assertFalse(list.any { it.notification.title == "A1" })
    }

    @Test
    fun ordinaryNotificationsAndViewsDoNotPushALiveActivityOut() {
        for (i in 1..20) live("A$i", "tag$i")
        for (i in 1..25) center.handle("m", "N$i", "")
        center.openPage("Laundry", "http://homeassistant.local:8123/lovelace/laundry")
        assertEquals(20, badges.size)
        assertEquals("twenty others, the newest", 20, list.count { !it.isLive })
        assertEquals("Laundry", page!!.notification.title)
    }

    @Test
    fun oneOpenedFromTheListComesFirstAndItsUpdatesKeepItThere() {
        for (s in listOf("Washer", "A", "B", "C")) live(s, s)
        assertEquals(listOf("C", "B", "A", "Washer"), badges)
        center.show(idOf("Washer"))
        assertEquals(listOf("Washer", "C", "B", "A"), badges)
        live("Washer", "Washer")
        live("C", "C")
        assertEquals(listOf("Washer", "C", "B", "A"), badges)
    }

    @Test
    fun theOldestGoesForATwentyFirstWhereverItIsInTheRow() {
        for (i in 1..20) live("A$i", "t$i")
        center.show(idOf("A1"))
        live("A21", "t21")
        assertEquals((2..21).map { "A$it" }.toSet(), badges.toSet())
    }

    @Test
    fun oneSentAgainAfterItsTimeoutIsNewAndShows() {
        live("Washer", "washer", ""","timeout":1""")
        center.dismiss(idOf("Washer"))
        t = 2_000 // the timer that ends it hasn't run yet
        live("Washer", "washer")
        assertEquals(listOf("Washer"), badges)
    }

    @Test
    fun oneSwipedAwayAndOpenedAgainDuringDoNotDisturbStaysShown() {
        dnd = true
        live("Washer", "washer")
        center.show(idOf("Washer"))
        center.dismiss(idOf("Washer"))
        assertTrue(badges.isEmpty())
        center.show(idOf("Washer"))
        live("Washer: 50%", "washer")
        assertEquals(listOf("Washer: 50%"), badges)
    }

    @Test
    fun onAScreenWithoutTouchALiveUrlDoesNotGetAViewTimeout() {
        val s = NotificationStore({ t })
        val c = NotificationCenter(
            s, out, { reports += it }, { dnd }, { "http://homeassistant.local:8123" }, { t },
            { delay, action -> timers += delay to action; CompletableFuture<Unit>() as Future<*> }, touch = { false }, wall = { wall },
        )
        c.handle("m", "Washer", """{"live_update":true,"tag":"w","url":"/lovelace/laundry"}""")
        assertNull(s.list().single().notification.timeoutS)
        assertEquals(Live.IDLE_MS, s.nextExpiry())
    }

    @Test
    fun clearAllHidesTheBadgesAndLeavesTheirRows() {
        val hub = NotificationsHub()
        hub.attach(center)
        live("Washer", "washer")
        center.handle("m", "Door", "")
        hub.publish(state)
        hub.clearAll()
        assertTrue(badges.isEmpty())
        assertEquals(listOf("Washer"), list.map { it.notification.title })
    }
}
