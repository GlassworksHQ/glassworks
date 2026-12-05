/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.AlertCardView
import dev.glassworks.engine.vitro.cards.CustomButtonCardView
import dev.glassworks.engine.vitro.cards.DateCardView
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.GraphFooterView
import dev.glassworks.engine.vitro.cards.HaRelativeTime
import dev.glassworks.engine.vitro.cards.HistoryGraphCardView
import dev.glassworks.engine.vitro.cards.MoreInfoHistoryView
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.MushroomChipsCardView
import dev.glassworks.engine.vitro.cards.StatisticCardView
import dev.glassworks.engine.vitro.cards.SwipeCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.time.Duration

/**
 * The timers #1520's paused cards left running stop too while nobody can see the dashboard: custom:button-card's
 * endless animations, the minute redraws and refetches of the native cards, the chips' and the dashboard's `time`
 * checks, a swipe card's autoplay and an open More Info. Each runs nothing while the screen is off, and what it shows
 * is current on the first frame after the wake, in the device's order: the activity starts while Android still has
 * the window's decor INVISIBLE, and shows it after `onResume`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HiddenTimersTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private var now = NOW

    /** Every `callWs` message the cards sent (the statistic card's reads). */
    private val wsSent = ArrayList<JSONObject>()

    @After fun unfreeze() = VitroClock.reset()

    private fun setNow(ms: Long) {
        now = ms
        VitroClock.freeze(ms)
    }

    private fun vitroView(store: EntityStore, cards: String): VitroView {
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.holdFirstBuildForStatesMs = 0
        vv.contextFactory = { theme ->
            VitroCardContext(
                context = activity, haBase = FakeHaServer.BASE, store = store, theme = theme, resources = emptyList(),
                accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
                callWs = { msg, done -> wsSent += msg; done(false, null, null) },
                fetchHistory = { _, _, done -> done(emptyMap()) }, subscribeTemplate = { _, _ -> {} }, now = { now },
            )
        }
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"title": "One", "path": "one", "cards": [$cards]}]}""")), null)
        activity.setContentView(vv)
        idle()
        return vv
    }

    private fun idle() = ShadowLooper.idleMainLooper()
    private fun idleFor(d: Duration) = shadowOf(Looper.getMainLooper()).idleFor(d)
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun texts(v: View) = all(v).flatMap(::drawnWords)
    private inline fun <reified T : View> only(vv: View): T = all(vv).filterIsInstance<T>().single()

    /** [v] and every view between it and [root] are VISIBLE: shown within [root], whatever is above it. */
    private fun shownWithin(v: View, root: View): Boolean =
        generateSequence(v) { it.parent as? View }.takeWhile { it !== root }.all { it.visibility == View.VISIBLE }

    private val decor: View get() = activity.window.decorView

    /** Screen off as on a device: the activity stops, and Android hides the window's decor. */
    private fun sleep(vv: VitroView) {
        vv.activityShown = false
        decor.visibility = View.INVISIBLE
    }

    // ---- custom:button-card

    @Test
    fun aButtonCardsAnimationsStopWhileTheScreenIsOffAndResumeInPhase() {
        val store = EntityStore()
        store.putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk")))
        val vv = vitroView(store, """{"type": "custom:button-card", "entity": "light.desk", "icon": "mdi:fan",
            "styles": {"card": [{"animation": "blink 2s ease infinite"}], "icon": [{"animation": "rotating 3s linear infinite"}]}}""")
        val card = only<CustomButtonCardView>(vv)
        val blink = card.cardAnimation!!
        val turn = card.iconAnimation!!
        val icon = all(card).filterIsInstance<dev.glassworks.engine.vitro.ui.MdiIconView>().first()
        // Robolectric's idle plays a running animator to its end (it plays an INFINITE one twice only), so each wake
        // below is read at once, with no idle while it runs.
        fun wake() {
            vv.activityShown = true
            decor.visibility = View.VISIBLE
        }
        sleep(vv)
        wake()
        assertTrue("running on wake", blink.isStarted && turn.isStarted)
        val firstWake = SystemClock.uptimeMillis()
        val blinkAt = blink.currentPlayTime
        val turnAt = turn.currentPlayTime

        sleep(vv)
        assertFalse("no blink with the screen off", blink.isStarted)
        assertFalse("no turn with the screen off", turn.isStarted)
        val alpha = card.getChildAt(0).alpha
        val rotation = icon.rotation
        idleFor(Duration.ofMillis(5_300))
        assertFalse("nothing runs while it waits", blink.isStarted || turn.isStarted)
        assertEquals("nothing moves", alpha, card.getChildAt(0).alpha, 0f)
        assertEquals(rotation, icon.rotation, 0f)

        // The activity starts again (the decor still invisible): both run again where they would be had they never
        // stopped, as a CSS animation follows its document's timeline.
        vv.activityShown = true
        val slept = SystemClock.uptimeMillis() - firstWake
        assertTrue(blink.isStarted && turn.isStarted)
        assertInPhase("the blink", blinkAt + slept, blink.currentPlayTime, 2_000L)
        assertInPhase("the turn", turnAt + slept, turn.currentPlayTime, 3_000L)
        decor.visibility = View.VISIBLE
        assertTrue("and running once shown", blink.isStarted && turn.isStarted)
    }

    private val stateBlink = """{"type": "custom:button-card", "entity": "light.desk", "icon": "mdi:fan",
        "state": [{"value": "on", "styles": {"card": [{"animation": "blink 2s ease infinite"}]}}]}"""

    @Test
    fun aStateThatTurnsABlinkOnStartsItAtOnce() {
        val store = EntityStore()
        store.putLocal(EntityState("light.desk", "off", mapOf("friendly_name" to "Desk")))
        val vv = vitroView(store, stateBlink)
        val card = only<CustomButtonCardView>(vv)
        assertEquals(null, card.cardAnimation)
        val starts = card.animationStarts
        store.putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk")))
        idle()
        assertTrue("a blink now", card.cardAnimation != null)
        assertEquals("started with no pause or wake", starts + 1, card.animationStarts)
    }

    @Test
    fun aStateThatTurnsABlinkOnWhileTheScreenIsOffStartsItOnWake() {
        val store = EntityStore()
        store.putLocal(EntityState("light.desk", "off", mapOf("friendly_name" to "Desk")))
        val vv = vitroView(store, stateBlink)
        val card = only<CustomButtonCardView>(vv)
        sleep(vv)
        val starts = card.animationStarts
        store.putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk")))
        idleFor(Duration.ofSeconds(5))
        assertEquals("nothing starts while the card waits", starts, card.animationStarts)
        vv.activityShown = true
        assertTrue(card.cardAnimation != null)
        assertEquals("started on wake, before the first frame", starts + 1, card.animationStarts)
    }

    @Test
    fun aBlinkStoppedPartWayLeavesNoDimmedCardOnceItsRemoved() {
        val store = EntityStore()
        store.putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk")))
        val vv = vitroView(store, stateBlink)
        val card = only<CustomButtonCardView>(vv)
        val surface = card.getChildAt(0)
        assertEquals(1f, surface.alpha, 0f)
        assertTrue(card.cardAnimation != null)
        sleep(vv)
        // Where a blink cancelled part way leaves it.
        surface.alpha = 0.4f
        store.putLocal(EntityState("light.desk", "off", mapOf("friendly_name" to "Desk")))
        idle()
        vv.activityShown = true
        assertEquals("no blink for off", null, card.cardAnimation)
        assertEquals("the card at rest again", 1f, surface.alpha, 0f)
    }

    /** [actual] is [expected]'s point in a [cycle] ms loop, within a frame. */
    private fun assertInPhase(what: String, expected: Long, actual: Long, cycle: Long) {
        val off = Math.floorMod(actual - expected, cycle)
        assertTrue("$what: expected ${expected % cycle} of $cycle ms, got $actual", minOf(off, cycle - off) <= 20L)
    }

    @Test
    fun aButtonCardsLastChangedWaitsWhileTheScreenIsOffAndIsCurrentOnWake() {
        setNow(NOW)
        val store = EntityStore()
        val changed = NOW - 60_000L
        store.putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk"), lastChanged = changed / 1000.0))
        val vv = vitroView(store, """{"type": "custom:button-card", "entity": "light.desk", "show_last_changed": true}""")
        val card = only<CustomButtonCardView>(vv)
        val before = HaRelativeTime.format(changed, NOW)
        assertTrue(texts(card).toString(), before in texts(card))
        assertTrue(card.lastChangedTickPosted)
        sleep(vv)
        assertFalse("its minute tick waits", card.lastChangedTickPosted)
        setNow(NOW + 10 * 60_000L)
        idleFor(Duration.ofMinutes(3))
        assertTrue("not redrawn with the screen off", before in texts(card))
        vv.activityShown = true
        val after = HaRelativeTime.format(changed, now)
        assertNotEquals(before, after)
        assertTrue("current from onStart on, decor still invisible: ${texts(card)}", after in texts(card))
        decor.visibility = View.VISIBLE
        assertTrue("ticking again", card.lastChangedTickPosted)
    }

    // ---- The native cards' minute redraws and refetches

    @Test
    fun anAlertsRelativeTimeWaitsWhileTheScreenIsOffAndIsCurrentOnWake() {
        setNow(NOW)
        val store = EntityStore()
        store.putLocal(EntityState("lock.front_door", "unlocked", mapOf("friendly_name" to "Front door"), lastChanged = (NOW - 5 * 60_000L) / 1000.0))
        val vv = vitroView(store, """{"type": "alert", "entity": "lock.front_door"}""")
        val card = only<AlertCardView>(vv)
        assertTrue(texts(card).toString(), texts(card).any { "5 min" in it })
        assertTrue(card.tickPosted)
        sleep(vv)
        assertFalse(card.tickPosted)
        setNow(NOW + 10 * 60_000L)
        idleFor(Duration.ofMinutes(3))
        assertTrue("not redrawn with the screen off", texts(card).any { "5 min" in it })
        vv.activityShown = true
        assertTrue("current before the first frame: ${texts(card)}", texts(card).any { "15 min" in it })
        decor.visibility = View.VISIBLE
        assertTrue(card.tickPosted)
    }

    @Test
    fun aHistoryGraphsAndAGraphFootersMinuteRedrawsWaitWhileTheScreenIsOff() {
        val store = EntityStore()
        store.putLocal(EntityState("sensor.kitchen", "20.0", mapOf("friendly_name" to "Kitchen", "unit_of_measurement" to "°C")))
        val vv = vitroView(store, """{"type": "history-graph", "entities": ["sensor.kitchen"]},
            {"type": "sensor", "entity": "sensor.kitchen", "graph": "line"}""")
        val graph = only<HistoryGraphCardView>(vv)
        val footer = only<GraphFooterView>(vv)
        assertTrue(graph.redrawPosted && footer.redrawPosted)
        sleep(vv)
        assertFalse("nothing posted with the screen off", graph.redrawPosted || footer.redrawPosted)
        idleFor(Duration.ofMinutes(3))
        assertFalse(graph.redrawPosted || footer.redrawPosted)
        vv.activityShown = true
        // Due while it waited: redrawn at once, and the next one set.
        assertTrue(graph.redrawPosted && footer.redrawPosted)
        decor.visibility = View.VISIBLE
        assertTrue(graph.redrawPosted && footer.redrawPosted)
    }

    @Test
    fun aStatisticCardReadsNothingWhileTheScreenIsOffAndReadsOnWakeWhenItCameDue() {
        val store = EntityStore()
        store.putLocal(EntityState("sensor.kitchen", "20.0", mapOf("friendly_name" to "Kitchen")))
        val vv = vitroView(store, """{"type": "statistic", "entity": "sensor.kitchen", "stat_type": "mean", "period": {"calendar": {"period": "day"}}}""")
        val card = only<StatisticCardView>(vv)
        assertTrue(card.refetchPosted)
        sleep(vv)
        val sent = wsSent.size
        assertFalse(card.refetchPosted)
        idleFor(Duration.ofMinutes(12))
        assertEquals("no read with the screen off", sent, wsSent.size)
        vv.activityShown = true
        assertTrue("five minutes went by: read at once", wsSent.size > sent)
        assertTrue(card.refetchPosted)
    }

    @Test
    fun aStatisticCardCulledAndDrawnAgainBeforeItsReadIsDueReadsNothingExtra() {
        val store = EntityStore()
        store.putLocal(EntityState("sensor.kitchen", "20.0", mapOf("friendly_name" to "Kitchen")))
        val vv = vitroView(store, """{"type": "statistic", "entity": "sensor.kitchen", "stat_type": "mean", "period": {"calendar": {"period": "day"}}}""")
        val card = only<StatisticCardView>(vv)
        val sent = wsSent.size
        // Scrolled away and back within the five minutes: nothing is read for it, and the read comes on time.
        card.setCulled(true)
        idleFor(Duration.ofMinutes(1))
        card.setCulled(false)
        assertEquals(sent, wsSent.size)
        idleFor(Duration.ofMinutes(4).plusSeconds(1))
        assertTrue("read when it came due", wsSent.size > sent)
    }

    @Test
    fun aDateCardShowsTheNewDayOnWakeAfterAMidnightWithTheScreenOff() {
        setNow(NOW)
        val vv = vitroView(EntityStore(), """{"type": "date"}""")
        val card = only<DateCardView>(vv)
        val today = texts(card)
        assertTrue(card.midnightPosted)
        sleep(vv)
        assertFalse(card.midnightPosted)
        setNow(NOW + 24 * 3_600_000L)
        idleFor(Duration.ofHours(25))
        assertEquals("not redrawn with the screen off", today, texts(card))
        vv.activityShown = true
        assertNotEquals("tomorrow before the first frame", today, texts(card))
        assertTrue(card.midnightPosted)
    }

    @Test
    fun aDateCardFollowsAWallClockChangeWhileTheScreenWasOff() {
        setNow(NOW)
        val vv = vitroView(EntityStore(), """{"type": "date"}""")
        val card = only<DateCardView>(vv)
        val today = texts(card)
        sleep(vv)
        // The wall clock jumps a day (a time zone, NTP, a manual change) with no time passing for the timers.
        setNow(NOW + 24 * 3_600_000L)
        vv.activityShown = true
        assertNotEquals("the new date on wake", today, texts(card))
    }

    // ---- Views that aren't cards of their own: they wait while they aren't shown, and catch up as the decor shows

    @Test
    fun aTimedChipIsCheckedOnWakeBeforeTheFirstFrame() {
        setNow(NOW)
        val vv = vitroView(EntityStore(), """{"type": "custom:mushroom-chips-card", "chips": [
            {"type": "template", "content": "Always"},
            {"type": "conditional", "conditions": [{"condition": "time", "before": "${hhmm(NOW + 60_000L)}"}],
             "chip": {"type": "template", "content": "Morning"}}]}""")
        val chips = only<MushroomChipsCardView>(vv)
        val morning = { all(chips).first { it is android.widget.TextView && it.text.toString() == "Morning" } }
        assertTrue(shownWithin(morning(), chips))
        assertTrue(chips.timedTickPosted)
        sleep(vv)
        assertFalse("no checks with the screen off", chips.timedTickPosted)
        setNow(NOW + 5 * 60_000L)
        idleFor(Duration.ofMinutes(1))
        assertTrue("not checked with the screen off", shownWithin(morning(), chips))
        vv.activityShown = true
        decor.visibility = View.VISIBLE
        assertFalse("checked as the decor shows, before the first frame", shownWithin(morning(), chips))
        assertTrue(chips.timedTickPosted)
    }

    @Test
    fun aSwipeCardsAutoplayWaitsWhileTheScreenIsOff() {
        val store = EntityStore()
        store.putLocal(EntityState("sensor.kitchen", "20.0", mapOf("friendly_name" to "Kitchen")))
        val vv = vitroView(store, """{"type": "custom:swipe-card", "parameters": {"autoplay": {"delay": 3000}}, "cards": [
            {"type": "entities", "entities": ["sensor.kitchen"]}, {"type": "entities", "entities": ["sensor.kitchen"]}]}""")
        val swipe = only<SwipeCardView>(vv)
        assertTrue(swipe.autoplayPosted)
        sleep(vv)
        assertFalse("no page turns with the screen off", swipe.autoplayPosted)
        idleFor(Duration.ofSeconds(10))
        assertFalse(swipe.autoplayPosted)
        vv.activityShown = true
        decor.visibility = View.VISIBLE
        assertTrue("turning again once shown", swipe.autoplayPosted)
    }

    @Test
    fun anOpenMoreInfosTimersWaitWhileTheScreenIsOff() {
        val store = EntityStore()
        store.putLocal(EntityState("sensor.kitchen", "20.0", mapOf("friendly_name" to "Kitchen", "unit_of_measurement" to "°C")))
        val vv = vitroView(store, """{"type": "entities", "entities": ["sensor.kitchen"]}""")
        vv.openMoreInfo("sensor.kitchen")
        idle()
        val sheet = only<MoreInfoSheet>(decor)
        val histories = all(decor).filterIsInstance<MoreInfoHistoryView>()
        assertTrue(sheet.clockTickPosted)
        assertTrue(histories.all { it.tickPosted })
        sleep(vv)
        assertFalse("its relative times wait", sheet.clockTickPosted)
        assertTrue("its history waits", histories.none { it.tickPosted })
        idleFor(Duration.ofMinutes(2))
        assertFalse(sheet.clockTickPosted)
        vv.activityShown = true
        decor.visibility = View.VISIBLE
        assertTrue(sheet.clockTickPosted)
        assertTrue(histories.all { it.tickPosted })
    }

    // ---- The dashboard's own `time` checks

    @Test
    fun aCardsTimeVisibilityIsCheckedOnWakeWithNoFade() {
        setNow(NOW)
        val store = EntityStore()
        store.putLocal(EntityState("sensor.kitchen", "20.0", mapOf("friendly_name" to "Kitchen")))
        store.putLocal(EntityState("sensor.hall", "15.0", mapOf("friendly_name" to "Hall")))
        // The hall's card is shown only before NOW + 1 min.
        val vv = vitroView(store, """{"type": "entities", "entities": ["sensor.kitchen"]},
            {"type": "entities", "entities": ["sensor.hall"],
             "visibility": [{"condition": "time", "before": "${hhmm(NOW + 60_000L)}"}]}""")
        val hall = all(vv).filterIsInstance<EntitiesCardView>().single { "15.0" in texts(it) }
        assertTrue(shownWithin(hall, vv))
        sleep(vv)
        setNow(NOW + 5 * 60_000L)
        idleFor(Duration.ofMinutes(3))
        assertTrue("not checked with the screen off", shownWithin(hall, vv))
        vv.activityShown = true
        assertFalse("gone before the first frame, with no fade", shownWithin(hall, vv))
    }

    private fun hhmm(ms: Long): String =
        java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date(ms))

    private companion object {
        /** 2026-11-12 10:08 UTC, on a whole minute. */
        const val NOW = 1_794_391_680_000L
    }
}
