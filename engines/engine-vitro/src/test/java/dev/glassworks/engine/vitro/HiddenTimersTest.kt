/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.MotionEvent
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
import org.junit.Rule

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
    @get:Rule val graphWork = GraphWorkDrainRule()
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private var now = NOW

    /** Every `callWs` message the cards sent (the statistic card's reads). */
    private val wsSent = ArrayList<JSONObject>()

    @After fun unfreeze() = VitroClock.reset()

    private fun setNow(ms: Long) {
        now = ms
        VitroClock.freeze(ms)
    }

    private fun vitroView(store: EntityStore, cards: String, view: String = """{"title": "One", "path": "one", "cards": [$cards]}"""): VitroView {
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.holdFirstBuildForStatesMs = 0
        vv.useTestSession(
            accessToken = { FakeHaServer.TOKEN },
            callWs = { msg, done -> wsSent += msg; done(false, null, null) },
            fetchHistory = { _, _, done -> done(emptyMap()) },
            now = { now },
        )
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [$view]}""")), null)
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
    fun anEntitiesCardsGraphFootersRedrawWaitsWhileTheScreenIsOff() {
        // The entities card passes its waiting on to its graph header and footer (#861).
        val store = EntityStore()
        store.putLocal(EntityState("sensor.kitchen", "20.0", mapOf("friendly_name" to "Kitchen", "unit_of_measurement" to "°C")))
        val vv = vitroView(store, """{"type": "entities", "entities": ["sensor.kitchen"], "footer": {"type": "graph", "entity": "sensor.kitchen"}}""")
        val footer = only<GraphFooterView>(vv)
        assertTrue(footer.redrawPosted)
        sleep(vv)
        assertFalse("nothing posted with the screen off", footer.redrawPosted)
        vv.activityShown = true
        assertTrue(footer.redrawPosted)
    }

    @Test
    fun aTilesTrendGraphsRedrawWaitsWhileTheScreenIsOff() = withGraphWork {
        // Codacy on #1933: the tile passes its waiting on to its trend graph, as the entities card to its footer.
        val store = EntityStore()
        store.putLocal(EntityState("sensor.kitchen", "20.0", mapOf("friendly_name" to "Kitchen", "unit_of_measurement" to "°C")))
        val vv = vitroView(store, """{"type": "tile", "entity": "sensor.kitchen", "features": [{"type": "trend-graph"}]}""")
        val graph = only<dev.glassworks.engine.vitro.cards.TrendGraphFeatureView>(vv)
        assertTrue(graph.redrawPostedForTests)
        sleep(vv)
        assertFalse("nothing posted with the screen off", graph.redrawPostedForTests)
        vv.activityShown = true
        assertTrue(graph.redrawPostedForTests)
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

    private fun swipeToSecondPage(resetAfter: String, holdMs: Long = 0): SwipeCardView {
        val vv = vitroView(EntityStore(), """{"type":"custom:swipe-card","reset_after":$resetAfter,"parameters":{"speed":0},
            "cards":[{"type":"markdown","content":"First"},{"type":"markdown","content":"Next"}]}""")
        val swipe = only<SwipeCardView>(vv)
        fun touch(action: Int, fraction: Float) {
            val event = MotionEvent.obtain(0, 0, action, swipe.width * fraction, 10f, 0)
            try { swipe.dispatchTouchEvent(event) } finally { event.recycle() }
        }
        touch(MotionEvent.ACTION_DOWN, 0.95f)
        touch(MotionEvent.ACTION_MOVE, 0.4f)
        if (holdMs > 0) idleFor(Duration.ofMillis(holdMs))
        touch(MotionEvent.ACTION_MOVE, 0.05f)
        touch(MotionEvent.ACTION_UP, 0.05f)
        idleFor(Duration.ofMillis(50))
        return swipe
    }

    @Test
    fun zeroResetLeavesTheSelectedPageVisible() {
        val swipe = swipeToSecondPage("0")
        assertTrue(swipe.width > 0)
        idleFor(Duration.ofSeconds(10))
        assertEquals(0, swipe.getChildAt(1).left)
    }

    @Test
    fun quotedZeroAlsoLeavesTheSelectedPageVisible() {
        val swipe = swipeToSecondPage(""""0"""")
        assertEquals(0, swipe.getChildAt(1).left)
        idleFor(Duration.ofSeconds(10))
        assertEquals(0, swipe.getChildAt(1).left)
    }

    @Test
    fun aParentTakingTheGestureRestartsTheResetDelay() {
        val swipe = swipeToSecondPage("0.5")
        assertEquals(0, swipe.getChildAt(1).left)
        // A vertical scroll hands this child a cancel instead of an up.
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL)) {
            val event = MotionEvent.obtain(0, 0, action, 10f, 10f, 0)
            try { swipe.dispatchTouchEvent(event) } finally { event.recycle() }
        }
        idleFor(Duration.ofSeconds(1))
        assertEquals(0, swipe.getChildAt(0).left)
    }

    @Test
    fun autoplayAlsoStartsTheResetDelay() {
        val vv = vitroView(EntityStore(), """{"type":"custom:swipe-card","reset_after":0.5,
            "parameters":{"speed":0,"autoplay":{"delay":2000}},
            "cards":[{"type":"markdown","content":"First"},{"type":"markdown","content":"Next"}]}""")
        val swipe = only<SwipeCardView>(vv)
        idleFor(Duration.ofMillis(2100))
        assertEquals(0, swipe.getChildAt(1).left)
        idleFor(Duration.ofMillis(600))
        assertEquals(0, swipe.getChildAt(0).left)
    }

    @Test
    fun aPositiveResetReturnsToTheStartAfterTheDelay() {
        val swipe = swipeToSecondPage("0.5", holdMs = 600)
        assertEquals(0, swipe.getChildAt(1).left)
        idleFor(Duration.ofSeconds(1))
        assertEquals(0, swipe.getChildAt(0).left)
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

    /**
     * A card shown on wake by its `time` condition, alone in an untitled section that was hidden because its only card
     * was: the section comes back with it, at once. Nobody saw the change happen, so neither fades in, and a capture
     * with the screen off doesn't draw the section at zero opacity.
     */
    @Test
    fun aSectionShownOnWakeByItsCardsTimeConditionComesBackWithNoFade() {
        setNow(NOW)
        val store = EntityStore()
        store.putLocal(EntityState("sensor.kitchen", "20.0", mapOf("friendly_name" to "Kitchen")))
        store.putLocal(EntityState("sensor.hall", "15.0", mapOf("friendly_name" to "Hall")))
        // The hall's card is shown only from NOW + 1 min; its section has no title, so it's hidden with it until then.
        val vv = vitroView(store, "", """{"title": "One", "path": "one", "type": "sections", "sections": [
            {"type": "grid", "cards": [{"type": "entities", "entities": ["sensor.kitchen"]}]},
            {"type": "grid", "cards": [{"type": "entities", "entities": ["sensor.hall"],
              "visibility": [{"condition": "time", "after": "${hhmm(NOW + 60_000L)}"}]}]}]}""")
        val hall = all(vv).filterIsInstance<EntitiesCardView>().single { "15.0" in texts(it) }
        assertFalse(shownWithin(hall, vv))
        sleep(vv)
        setNow(NOW + 5 * 60_000L)
        idleFor(Duration.ofMinutes(3))
        vv.activityShown = true
        assertTrue("shown before the first frame", shownWithin(hall, vv))
        val faded = generateSequence(hall as View) { it.parent as? View }.takeWhile { it !== vv }.filter { it.alpha < 1f }.toList()
        assertEquals("nothing between the card and the view fades in", emptyList<View>(), faded)
    }

    /** One `time` check that throws on wake stops neither the others nor the minute tick after it. */
    @Test
    fun aCatchUpCheckThatThrowsOnWakeStopsNeitherTheOthersNorTheMinuteTick() {
        setNow(NOW)
        val vv = vitroView(EntityStore(), """{"type": "markdown", "content": "a"}""")
        val ran = ArrayList<Boolean>()
        vv.periodicChecks += { throw IllegalStateException("check boom") }
        vv.periodicChecks += { catchUp -> ran += catchUp }
        sleep(vv)
        vv.activityShown = true
        assertEquals("the other check caught up on wake", listOf(true), ran)
        setNow(NOW + 61_000L)
        idleFor(Duration.ofSeconds(61))
        assertEquals("and the minute tick goes on", listOf(true, false), ran.take(2))
    }

    /** One that throws in a capture with the screen off: the capture still draws, and the cards wait again after it. */
    @Test
    fun aCatchUpCheckThatThrowsInAScreenOffCaptureStillDrawsAndEndsTheCapture() {
        setNow(NOW)
        val vv = vitroView(EntityStore(), """{"type": "markdown", "content": "a"}""")
        sleep(vv)
        vv.periodicChecks += { throw IllegalStateException("check boom") }
        var drawn = false
        vv.drawCurrent { drawn = true }
        assertTrue("the capture drew", drawn)
        assertFalse("and ended", vv.drawingCurrent)
    }

    private fun hhmm(ms: Long): String =
        java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date(ms))

    private companion object {
        /** 2026-11-12 10:08 UTC, on a whole minute. */
        const val NOW = 1_794_391_680_000L
    }
}
