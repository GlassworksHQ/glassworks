/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ClockCardView
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.EntityRowView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.TimestampText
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
 * The native cards render live changes only while someone can see them: with the activity behind (the screen off all
 * night) or HA's frontend in front of the dashboard, no card renders a change or ticks a timer of its own, and each is
 * current again the moment the dashboard shows, before it draws.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PausedCardsTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private var now = NOW

    @After fun unfreeze() = VitroClock.reset()

    private fun vitroView(store: EntityStore, dashboard: String): VitroView {
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.holdFirstBuildForStatesMs = 0
        vv.contextFactory = { theme ->
            VitroCardContext(
                context = activity, haBase = FakeHaServer.BASE, store = store, theme = theme, resources = emptyList(),
                accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
                fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, now = { now },
            )
        }
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject(dashboard)), null)
        activity.setContentView(vv)
        idle()
        return vv
    }

    private fun idle() = ShadowLooper.idleMainLooper()
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun put(store: EntityStore, id: String, state: String, vararg attrs: Pair<String, Any?>) =
        store.putLocal(EntityState(id, state, mapOf("friendly_name" to "Kitchen", *attrs)))
    private fun texts(v: View) = all(v).flatMap(::drawnWords)

    /** Counts every text set on [v]'s TextViews and on its rows that draw their own text, from now. */
    private fun textSets(v: View): () -> Int {
        val n = IntArray(1)
        val rows = all(v).filterIsInstance<EntityRowView>()
        val before = rows.sumOf { it.textSets }
        all(v).filterIsInstance<TextView>().forEach { tv ->
            tv.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { n[0]++ }
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }
        return { n[0] + rows.sumOf { it.textSets } - before }
    }

    private val oneView = """{"views": [{"title": "One", "path": "one", "cards": [{"type": "entities", "entities": ["sensor.kitchen"]}]}]}"""

    /** Hides the dashboard one way, then shows it again. */
    private fun pausesAndCatchesUp(hide: (VitroView, Boolean) -> Unit) {
        val store = EntityStore()
        put(store, "sensor.kitchen", "20.0")
        val vv = vitroView(store, oneView)
        val card = all(vv).filterIsInstance<EntitiesCardView>().single()
        assertTrue("20.0" in texts(card))
        hide(vv, true)
        val sets = textSets(card)
        val renders = card.rendersRun
        for (v in listOf("20.1", "20.2", "20.3")) {
            put(store, "sensor.kitchen", v)
            idle()
        }
        assertEquals("no view changes while hidden", 0, sets())
        assertEquals("no render while hidden", renders, card.rendersRun)
        // Shown again: the newest state before anything else runs (no idle), so its first frame is current.
        hide(vv, false)
        assertTrue(texts(card).toString(), "20.3" in texts(card))
        assertFalse("20.1" in texts(card) || "20.2" in texts(card))
        assertEquals("one render catches up three changes", renders + 1, card.rendersRun)
        // And it follows live changes again.
        put(store, "sensor.kitchen", "20.4")
        idle()
        assertTrue("20.4" in texts(card))
    }

    @Test
    fun theActivityBehindPausesTheCardsAndTheyCatchUpAsItStarts() =
        pausesAndCatchesUp { vv, hidden -> vv.activityShown = !hidden }

    @Test
    fun homeAssistantsFrontendInFrontPausesTheCardsAndTheyCatchUpAsTheDashboardShows() =
        pausesAndCatchesUp { vv, hidden ->
            // As the engine's page does: the native view goes, HA's frontend takes the page.
            vv.visibility = if (hidden) View.GONE else View.VISIBLE
            vv.dashboardShown = !hidden
        }

    @Test
    fun aCachedViewStaysPausedWhenTheActivityStartsAgain() {
        val store = EntityStore()
        put(store, "sensor.kitchen", "20.0")
        val vv = vitroView(store, """{"views": [
            {"title": "One", "path": "one", "cards": [{"type": "entities", "entities": ["sensor.kitchen"]}]},
            {"title": "Two", "path": "two", "cards": [{"type": "entities", "entities": ["sensor.kitchen"]}]}]}""")
        val first = all(vv).filterIsInstance<EntitiesCardView>().single()
        vv.navigateToView("two")
        idle()
        val second = all(vv).filterIsInstance<EntitiesCardView>().single { it !== first }
        vv.activityShown = false
        put(store, "sensor.kitchen", "21.0")
        idle()
        val firstRenders = first.rendersRun
        vv.activityShown = true
        assertTrue("the view on screen catches up", "21.0" in texts(second))
        assertEquals("the cached view behind it doesn't", firstRenders, first.rendersRun)
        assertFalse("21.0" in texts(first))
    }

    @Test
    fun aPinnedCardPausesWithItsView() {
        val store = EntityStore()
        put(store, "sensor.kitchen", "20.0")
        put(store, "sensor.hall", "15.0")
        val vv = vitroView(store, """{"views": [{"title": "One", "path": "one", "cards": [
            {"type": "entities", "entities": ["sensor.kitchen"]},
            {"type": "entities", "entities": ["sensor.hall"],
             "card_mod": {"style": "ha-card { position: fixed; right: 24px; bottom: 24px; width: 160px; }"}}]}]}""")
        val pinned = all(vv).filterIsInstance<EntitiesCardView>().single { "15.0" in texts(it) }
        assertTrue("it's in the overlay, not the view's tree", vv.currentScroll()?.let { pinned !in all(it) } ?: true)
        vv.activityShown = false
        val renders = pinned.rendersRun
        put(store, "sensor.hall", "16.0")
        idle()
        assertEquals(renders, pinned.rendersRun)
        vv.activityShown = true
        assertTrue("16.0" in texts(pinned))
    }

    @Test
    fun aClockStopsTickingWhileTheScreenIsOffAndShowsTheTimeAtOnceOnWake() {
        VitroClock.freeze(NOW)
        val vv = vitroView(EntityStore(), """{"views": [{"title": "One", "path": "one", "cards": [{"type": "clock"}]}]}""")
        val clock = all(vv).filterIsInstance<ClockCardView>().single()
        val shownBefore = clock.renderedTime
        vv.activityShown = false
        VitroClock.freeze(NOW + 61 * 60_000L)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(30))
        assertEquals("no tick while the screen is off", shownBefore, clock.renderedTime)
        vv.activityShown = true
        assertNotEquals("the current time before the first frame", shownBefore, clock.renderedTime)
        // And it ticks again.
        val woke = clock.renderedTime
        VitroClock.freeze(NOW + 122 * 60_000L)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(6))
        assertNotEquals(woke, clock.renderedTime)
    }

    @Test
    fun aRelativeTimeStopsTickingWhileTheScreenIsOffAndIsCurrentOnWake() {
        val store = EntityStore()
        put(store, "sensor.next_alarm", isoUtc(NOW + 120_000L), "device_class" to "timestamp")
        val vv = vitroView(store, """{"views": [{"title": "One", "path": "one", "cards": [{"type": "entities", "entities": ["sensor.next_alarm"]}]}]}""")
        val row = all(vv).filterIsInstance<EntityRowView>().first { it.stateText.toString() == "In 2 minutes" }
        assertTrue(TimestampText.isTicking(row))
        vv.activityShown = false
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_100))
        assertTrue("its ticker stopped", TimestampText.isWaiting(row))
        now = NOW + 90_000L
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
        assertEquals("no text set while the screen is off", "In 2 minutes", row.stateText.toString())
        vv.activityShown = true
        assertEquals("current before the first frame", "In 30 seconds", row.stateText.toString())
        assertFalse(TimestampText.isWaiting(row))
        now = NOW + 110_000L
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_100))
        assertEquals("and it ticks again", "In 10 seconds", row.stateText.toString())
    }

    @Test
    fun aTimeConditionalRowIsLaidOutForNowOnWake() {
        val store = EntityStore()
        put(store, "sensor.kitchen", "20.0")
        put(store, "sensor.hall", "15.0")
        // A row shown only before NOW + 1 min (UTC, as the test runs in it).
        val vv = vitroView(store, """{"views": [{"title": "One", "path": "one", "cards": [{"type": "entities", "entities": [
            "sensor.kitchen",
            {"type": "conditional", "conditions": [{"condition": "time", "before": "${hhmm(NOW + 60_000L)}"}],
             "row": {"entity": "sensor.hall"}}]}]}]}""")
        val card = all(vv).filterIsInstance<EntitiesCardView>().single()
        val hallRow = { all(card).filterIsInstance<EntityRowView>().firstOrNull { it.stateText.toString().startsWith("15") } }
        // Shown within the card: the row and every view between it and the card visible.
        val shown = { generateSequence(hallRow() as View?) { it.parent as? View }.takeWhile { it !== card }.all { it.visibility == View.VISIBLE } }
        assertTrue(shown())
        vv.activityShown = false
        now = NOW + 5 * 60_000L
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
        assertTrue("not checked while the screen is off", shown())
        vv.activityShown = true
        assertFalse("checked before the first frame", shown())
    }

    private fun isoUtc(ms: Long): String =
        java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'+00:00'", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date(ms))

    private fun hhmm(ms: Long): String =
        java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date(ms))

    private companion object {
        /** 2026-11-12 10:08 UTC, on a whole minute. */
        const val NOW = 1_794_391_680_000L
    }
}
