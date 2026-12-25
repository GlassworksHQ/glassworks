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
        vv.useTestSession(
            accessToken = { FakeHaServer.TOKEN },
            now = { now },
        )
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

    // ---- The panel's screensaver over the dashboard (#3942)

    @Test
    fun theScreensaverPausesTheCardsAndTheyCatchUpBeforeItGoes() =
        pausesAndCatchesUp { vv, hidden -> vv.cover.set(hidden) }

    @Test
    fun aClockAndTheConditionsWaitUnderTheScreensaver() {
        VitroClock.freeze(NOW)
        val vv = vitroView(EntityStore(), """{"views": [{"title": "One", "path": "one", "cards": [{"type": "clock"},
            {"type": "markdown", "content": "Morning", "visibility": [{"condition": "time", "before": "${hhmm(NOW + 60_000L)}"}]}]}]}""")
        val clock = all(vv).filterIsInstance<ClockCardView>().single()
        val markdown = all(vv).single { it is dev.glassworks.engine.vitro.cards.MarkdownCardView }
        fun shown() = generateSequence(markdown) { it.parent as? View }.takeWhile { it !== vv }.all { it.visibility == View.VISIBLE }
        val before = clock.renderedTime
        assertTrue(shown())
        vv.cover.set(true)
        now = NOW + 61 * 60_000L
        VitroClock.freeze(now)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(90))
        assertEquals("no tick under the screensaver", before, clock.renderedTime)
        vv.cover.set(false)
        assertNotEquals("the time before anyone sees it", before, clock.renderedTime)
        assertFalse("and what shows by the time", shown())
    }

    @Test
    fun theCardsGoOnUnderTheScreensaverWhileMoreInfoIsOpen() {
        val store = EntityStore()
        put(store, "sensor.kitchen", "20.0")
        val vv = vitroView(store, oneView)
        val card = all(vv).filterIsInstance<EntitiesCardView>().single()
        vv.openMoreInfo("sensor.kitchen")
        idle()
        val sheet = vv.openSheet
        assertTrue("it's open", sheet != null)
        vv.cover.set(true)
        put(store, "sensor.kitchen", "21.0")
        idle()
        assertTrue("21.0" in texts(card))
        assertTrue("the dialog stays", vv.openSheet === sheet)
        vv.cover.set(false)
        assertTrue(vv.openSheet === sheet)
    }

    /** An edit in Home Assistant, a reconnect or a command to show another view, while the photos are up. */
    @Test
    fun aViewBuiltUnderTheScreensaverWaitsTooAndIsCompleteWhenItGoes() {
        val store = EntityStore()
        val rooms = (1..24).map { "sensor.room_$it" }
        for (id in rooms + "sensor.kitchen") put(store, id, "20.0")
        val vv = vitroView(store, oneView)
        vv.cover.set(true)
        val cards = rooms.joinToString { """{"type": "entities", "entities": ["$it"]}""" }
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"title": "New", "path": "new", "cards": [$cards]},
            {"title": "Two", "path": "two", "cards": [{"type": "entities", "entities": ["sensor.kitchen"]}]}]}""")), null)
        // Its first cards, then the rest a slice at a time.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
        fun made() = all(vv).filterIsInstance<EntitiesCardView>().filter { "20.0" in texts(it) || "21.0" in texts(it) }
        val new = made()
        assertEquals("all there", rooms.size, new.size)
        val renders = new.map { it.rendersRun }
        for (id in rooms) put(store, id, "21.0")
        idle()
        assertEquals("and waiting", renders, new.map { it.rendersRun })
        vv.navigateToView("two")
        idle()
        put(store, "sensor.kitchen", "21.0")
        idle()
        val second = made().single { it !in new }
        assertFalse("another view shown meanwhile waits", "21.0" in texts(second))
        vv.navigateToView("new")
        idle()
        vv.cover.set(false)
        // Those below the screen aren't drawn, so they catch up as they're scrolled to, as ever ([ViewportCull]).
        val (below, seen) = new.partition { it.culled }
        assertTrue("some on screen", seen.isNotEmpty())
        for (card in seen) assertTrue(texts(card).toString(), "21.0" in texts(card))
        for (card in below) assertTrue(card.paused)
    }

    @Test
    fun moreInfoThatOpensOrClosesUnderTheScreensaverLeavesTheCardsCurrentAsItGoes() {
        for (openFirst in listOf(true, false)) {
            val store = EntityStore()
            put(store, "sensor.kitchen", "20.0")
            val vv = vitroView(store, oneView)
            val card = all(vv).filterIsInstance<EntitiesCardView>().single()
            if (openFirst) vv.openMoreInfo("sensor.kitchen")
            idle()
            vv.cover.set(true)
            put(store, "sensor.kitchen", "21.0")
            idle()
            if (openFirst) vv.closeMoreInfo() else vv.openMoreInfo("sensor.kitchen")
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
            put(store, "sensor.kitchen", "22.0")
            idle()
            vv.cover.set(false)
            assertTrue("open first: $openFirst, ${texts(card)}", "22.0" in texts(card))
            put(store, "sensor.kitchen", "23.0")
            idle()
            assertTrue("and live again", "23.0" in texts(card))
        }
    }

    /** It may be playing something, and a stopped page can show an empty frame as it comes back. */
    @Test
    fun aWebCardRunsOnUnderTheScreensaver() {
        class Web(ctx: android.content.Context, override val islandConfig: dev.glassworks.engine.vitro.model.CardConfig) :
            View(ctx), dev.glassworks.engine.vitro.cards.IslandCard {
            val shown = ArrayList<Boolean>()
            override fun holds(pages: Set<dev.glassworks.engine.Page>) = false
            override fun setShown(shown: Boolean) { this.shown += shown }
            override fun handOff(): dev.glassworks.engine.vitro.cards.WebIslandCardView.Island? = null
            override fun release() = Unit
        }
        val store = EntityStore()
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.holdFirstBuildForStatesMs = 0
        vv.useTestSession(accessToken = { FakeHaServer.TOKEN }, now = { now })
        vv.testCards = { card, _ -> if (card.type == "markdown") Web(activity, card) else null }
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"cards": [{"type": "markdown", "content": "Radio"}]}]}""")), null)
        activity.setContentView(vv)
        idle()
        val web = all(vv).filterIsInstance<Web>().single()
        web.shown.clear()
        vv.cover.set(true)
        idle()
        assertFalse(web.shown.toString(), false in web.shown)
        vv.activityShown = false
        assertEquals("the screen off does stop it", false, web.shown.last())
    }

    @Test
    fun theScreenGoingOffAndOnUnderTheScreensaverLeavesTheCardsWaiting() {
        val store = EntityStore()
        put(store, "sensor.kitchen", "20.0")
        val vv = vitroView(store, oneView)
        val card = all(vv).filterIsInstance<EntitiesCardView>().single()
        vv.cover.set(true)
        vv.activityShown = false
        vv.activityShown = true
        put(store, "sensor.kitchen", "21.0")
        idle()
        assertFalse("21.0" in texts(card))
        vv.cover.set(false)
        assertTrue("21.0" in texts(card))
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

    // ---- The device's order on a wake: the activity starts (activityShown) while Android still has the window's decor
    // INVISIBLE, and shows it only after onResume. What the card catches up must not wait for a tick after that.

    private val decor: View get() = activity.window.decorView

    /** Screen off as on a device: the activity stops, and Android hides the window's decor. */
    private fun sleep(vv: VitroView) {
        vv.activityShown = false
        decor.visibility = View.INVISIBLE
    }

    @Test
    fun aRelativeTimeIsCurrentOnWakeWhileTheDecorIsStillInvisible() {
        val store = EntityStore()
        put(store, "sensor.next_alarm", isoUtc(NOW + 120_000L), "device_class" to "timestamp")
        val vv = vitroView(store, """{"views": [{"title": "One", "path": "one", "cards": [{"type": "entities", "entities": ["sensor.next_alarm"]}]}]}""")
        val row = all(vv).filterIsInstance<EntityRowView>().first { it.stateText.toString() == "In 2 minutes" }
        sleep(vv)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_100))
        assertTrue(TimestampText.isWaiting(row))
        now = NOW + 90_000L
        vv.activityShown = true
        assertEquals("current from onStart on, decor still invisible", "In 30 seconds", row.stateText.toString())
        decor.visibility = View.VISIBLE
        assertEquals("In 30 seconds", row.stateText.toString())
        now = NOW + 110_000L
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_100))
        assertEquals("In 10 seconds", row.stateText.toString())
    }

    @Test
    fun aClockIsCurrentOnWakeWhileTheDecorIsStillInvisible() {
        VitroClock.freeze(NOW)
        val vv = vitroView(EntityStore(), """{"views": [{"title": "One", "path": "one", "cards": [{"type": "clock"}]}]}""")
        val clock = all(vv).filterIsInstance<ClockCardView>().single()
        val before = clock.renderedTime
        sleep(vv)
        VitroClock.freeze(NOW + 61 * 60_000L)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(30))
        assertEquals(before, clock.renderedTime)
        vv.activityShown = true
        val woke = clock.renderedTime
        assertNotEquals("current from onStart on", before, woke)
        decor.visibility = View.VISIBLE
        VitroClock.freeze(NOW + 122 * 60_000L)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(6))
        assertNotEquals("and ticking once shown", woke, clock.renderedTime)
    }

    @Test
    fun aTilePulseStopsWhileTheScreenIsOffAndRunsAgainOnWake() {
        val store = EntityStore()
        put(store, "lock.front_door", "jammed")
        val vv = vitroView(store, """{"views": [{"title": "One", "path": "one", "cards": [{"type": "tile", "entity": "lock.front_door"}]}]}""")
        val tile = all(vv).filterIsInstance<dev.glassworks.engine.vitro.cards.TileCardView>().single()
        assertTrue(tile.isPulseRunning)
        sleep(vv)
        assertFalse("no pulse with the screen off", tile.isPulseRunning)
        vv.activityShown = true
        decor.visibility = View.VISIBLE
        assertTrue("pulsing again once shown", tile.isPulseRunning)
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land")
    fun mediaProgressStopsWhileTheScreenIsOffAndIsCurrentOnWake() {
        val store = EntityStore()
        store.putLocal(EntityState("media_player.lounge", "playing", mapOf(
            "friendly_name" to "Lounge", "supported_features" to 8321599, "media_title" to "Song",
            "media_duration" to 200, "media_position" to 0, "media_position_updated_at" to isoUtc(NOW),
        )))
        val vv = vitroView(store, """{"views": [{"title": "One", "path": "one", "cards": [{"type": "media-control", "entity": "media_player.lounge"}]}]}""")
        val bar = all(vv).single { it.javaClass.simpleName == "MediaProgressBar" }
        fun fraction() = bar.javaClass.getDeclaredMethod("getFraction").apply { isAccessible = true }.invoke(bar) as Float
        assertEquals(View.VISIBLE, bar.visibility)
        sleep(vv)
        val asleep = fraction()
        now = NOW + 100_000L
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
        assertEquals("no tick with the screen off", asleep, fraction(), 0f)
        vv.activityShown = true
        decor.visibility = View.VISIBLE
        assertEquals("half way, at once", 0.5f, fraction(), 0.001f)
        now = NOW + 120_000L
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_100))
        assertEquals("and ticking again", 0.6f, fraction(), 0.001f)
    }

    /** A capture with the screen off (a notification's backdrop) draws the cards current, and they wait again after. */
    @Test
    fun aCaptureWithTheScreenOffDrawsCurrentCards() = aCaptureDrawsCurrentCards(::sleep)

    /** Manage's picture of a panel that sleeps under black (#3986): it leaves the black out, so it shows the cards. */
    @Test
    fun aCaptureUnderTheBlackDrawsCurrentCards() = aCaptureDrawsCurrentCards { vv -> vv.cover.setDark(true); vv.cover.set(true) }

    private fun aCaptureDrawsCurrentCards(hide: (VitroView) -> Unit) {
        val store = EntityStore()
        put(store, "sensor.kitchen", "20.0")
        val vv = vitroView(store, oneView)
        val card = all(vv).filterIsInstance<EntitiesCardView>().single()
        hide(vv)
        put(store, "sensor.kitchen", "22.0")
        idle()
        assertFalse("22.0" in texts(card))
        var drawn = emptyList<String>()
        vv.drawCurrent { drawn = texts(card) }
        assertTrue(drawn.toString(), "22.0" in drawn)
        val renders = card.rendersRun
        put(store, "sensor.kitchen", "23.0")
        idle()
        assertEquals("waiting again after the capture", renders, card.rendersRun)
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
