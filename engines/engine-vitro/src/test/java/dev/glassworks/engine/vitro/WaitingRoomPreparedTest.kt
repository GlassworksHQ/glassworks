/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HistoryGraphCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.TodoListCardView
import dev.glassworks.engine.vitro.cards.WeatherCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.IdleViewPreparer
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/** A page made while the panel rests opens with what its cards know. They ask only then, and the answers move nothing (#5278). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w480dp-h1600dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WaitingRoomPreparedTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().visible().get()
    private val store = EntityStore()
    private val page = VitroView(activity, store, BACKDROP)
    private val asked = ArrayList<Pair<String, (JSONObject) -> Unit>>()

    private fun idle(ms: Long = 0) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)
    private fun layout() {
        page.measure(View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY))
        page.layout(0, 0, 480, 1600)
    }

    private fun all(v: View): Sequence<View> =
        sequenceOf(v) + if (v is ViewGroup) (0 until v.childCount).asSequence().flatMap { all(v.getChildAt(it)) } else emptySequence()

    private fun top(v: View) = IntArray(2).also(v::getLocationInWindow)[1]
    private fun picture() = Bitmap.createBitmap(480, 1600, Bitmap.Config.ARGB_8888).also { page.draw(Canvas(it)) }

    private fun prepare(sections: Boolean, initialCount: String = "2", graphFirst: Boolean = false) {
        for ((id, state, more) in listOf(
            Triple("todo.home", initialCount, mapOf("supported_features" to 15)),
            Triple("weather.home", "sunny", mapOf("friendly_name" to "Garden", "temperature" to 12.2, "temperature_unit" to "°C", "humidity" to 76)),
            Triple("sensor.office", "21", mapOf("friendly_name" to "Office", "unit_of_measurement" to "°C")),
            Triple("light.below", "on", mapOf("friendly_name" to "Below")),
        )) store.putLocal(EntityState(id, state, more))
        page.useTestSession(testSession(store = store, haConfig = { JSONObject().put("version", "2027.1.0") }, haConnected = { true },
            callWs = { msg, done -> asked += msg.getString("type") to { done(true, it, null) } },
            subscribeWs = { msg, onEvent, _ -> asked += msg.getString("type") to onEvent; {} }))
        page.resourcesList = emptyList()
        page.holdFirstBuildForStatesMs = 0
        page.idlePreparer.runWarmup = { it() }
        page.idlePreparer.memoryInfo = { IdleViewPreparer.MemorySnapshot(1_024L shl 20, 128L shl 20, 2_048L shl 20, false) }
        activity.setContentView(page, FrameLayout.LayoutParams(480, 1600))
        layout()
        val home = """{"path":"home","cards":[{"type":"button","tap_action":{"action":"navigate","navigation_path":"/lovelace/room"}}]}"""
        val todo = """{"type":"todo-list","entity":"todo.home","title":"Shopping"}"""
        val weather = """{"type":"weather-forecast","entity":"weather.home","forecast_type":"daily"}"""
        val graph = """{"type":"history-graph","title":"Today","entities":["sensor.office"]}"""
        val below = """{"type":"tile","entity":"light.below"}"""
        val cards = if (graphFirst) "$graph,$below" else "$todo,$weather,$graph,$below"
        val room = if (sections) """{"path":"room","type":"sections","max_columns":1,"sections":[{"type":"grid","cards":[$cards]}]}""" else """{"path":"room","cards":[$cards]}"""
        page.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[$home,$room]}""")), "home")
        idle(6_000)
        layout()
        idle()
    }

    @After fun close() = page.closeIslands()

    @Test fun aPreparedListUsesTheCountAtOpening() {
        prepare(sections = false, initialCount = "1")
        store.putLocal(EntityState("todo.home", "2", mapOf("supported_features" to 15)))
        openAndAnswer()
    }

    @Test fun aPreparedGraphUsesTheChartKindAtOpening() {
        prepare(sections = false, graphFirst = true)
        val graph = all(page.viewCache[1]!!).filterIsInstance<HistoryGraphCardView>().single()
        assertTrue(graph.willBeExact)
        store.putLocal(EntityState("sensor.office", "warm", mapOf("friendly_name" to "Office")))
        idle()
        assertTrue(asked.isEmpty())
        page.navigateToView("room")
        layout()
        idle()
        layout()
        val below = all(page.viewCache[1]!!).filterIsInstance<TileCardView>().single()
        val place = top(below)
        answerAll()
        assertTrue(graph.standIn.isShown)
        assertEquals(place, top(below))
    }

    private fun opens(sections: Boolean) {
        prepare(sections)
        openAndAnswer()
    }

    private fun openAndAnswer() {
        assertTrue("prepared", 1 in page.viewCache.preparedViews)
        val waiting = all(page.viewCache[1]!!).filterIsInstance<TodoListCardView>().single()
        idle(20_000)
        assertEquals("nothing while it waits", emptyList<String>(), asked.map { it.first })
        assertFalse(waiting.room.shows)
        page.navigateToView("room")
        layout()
        idle()
        layout()
        assertEquals("the one that was prepared", waiting, all(page.viewCache[1]!!).filterIsInstance<TodoListCardView>().single())
        val cards = all(page.viewCache[1]!!).filter { it is TodoListCardView || it is WeatherCardView || it is HistoryGraphCardView }.toList()
        assertEquals(3, cards.size)
        val reads = all(page.viewCache[1]!!).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString().trim() }.toList()
        for (text in listOf("Shopping", "Sunny", "Garden", "12.2", "Today")) assertTrue("$text in $reads", text in reads)
        val first = picture()
        for (card in cards) {
            val at = IntArray(2).also(card::getLocationInWindow)
            val base = IntArray(2).also(page::getLocationInWindow)
            assertTrue("${card.javaClass.simpleName} has its background", first.getPixel(at[0] - base[0] + card.width / 2, at[1] - base[1] + 5) != first.getPixel(1, 1598))
            assertTrue((card as CardSurface).loadingSlot == null)
        }
        assertEquals(listOf("history/stream", "recorder/statistics_during_period", "todo/item/subscribe", "weather/subscribe_forecast"), asked.map { it.first }.sorted())
        val below = all(page.viewCache[1]!!).filterIsInstance<TileCardView>().single()
        val place = top(below)
        idle(700)
        layout()
        assertTrue(waiting.room.shows)
        answerAll()
        assertTrue(all(page.viewCache[1]!!).any { it is TextView && it.isShown && it.text.toString() == "Milk" })
        assertTrue(rooms().none { it.shows })
        assertEquals("nothing moved", place, top(below))
    }

    /** What "loading" is said by knows of no entity, so nothing that comes on the page later can wait in it, and it holds no timer. */
    @Test fun sayingItLoadsMakesNoSlots() {
        prepare(sections = false)
        page.navigateToView("room")
        layout()
        idle(700)
        val loading = page.scheduler.loading
        val said = loading.waits.getValue(1)
        assertEquals(emptySet<String>(), said.pending.toSet())
        assertFalse(page.mainHandler.hasCallbacks(said.reveal))
        val here = all(page.viewCache[1]!!).filterIsInstance<TileCardView>().single()
        val config = LovelaceParser.parseCard(JSONObject("""{"type":"tile","entity":"light.unknown"}"""))
        assertFalse(loading.inPlace(1, config))
        val late = TileCardView(here.surfaceContext, config)
        loading.bind(1, config, late)
        assertTrue(late.loadingSlot == null)
        page.navigateToView("home")
        idle(1_000)
        assertFalse(page.mainHandler.hasCallbacks(said.reveal))
    }

    private fun answerAll() {
        val now = VitroClock.now()
        for ((type, answer) in asked.toList()) answer(when (type) {
            "todo/item/subscribe" -> JSONObject("""{"items":[{"uid":"1","summary":"Milk","status":"needs_action"},{"uid":"2","summary":"Bread","status":"needs_action"}]}""")
            "weather/subscribe_forecast" -> JSONObject().put("type", "daily").put("forecast", JSONArray((0 until 5).map {
                JSONObject().put("datetime", java.time.Instant.ofEpochMilli(now + it * 86_400_000L).toString()).put("condition", "cloudy").put("temperature", 14 + it).put("templow", 6)
            }))
            "history/stream" -> JSONObject().put("states", JSONObject().put("sensor.office", JSONArray((0 until 5).map { JSONObject().put("s", "${20 + it}").put("lu", now / 1000.0 - 7_200 + it * 900) })))
            else -> JSONObject()
        })
        repeat(20) { idle(20); Thread.sleep(5); layout() }
    }

    private fun rooms() = all(page.viewCache[1]!!).mapNotNull {
        (it as? TodoListCardView)?.room ?: (it as? WeatherCardView)?.room ?: (it as? HistoryGraphCardView)?.room
    }.toList()
    private fun stands() = all(page.viewCache[1]!!).mapNotNull {
        (it as? TodoListCardView)?.standIn ?: (it as? WeatherCardView)?.standIn ?: (it as? HistoryGraphCardView)?.standIn
    }.toList()

    /** [leave] before the answers, which come meanwhile or once it's [back]: no shapes and nothing said for a page nobody sees. */
    private fun unseen(leave: () -> Unit, back: () -> Unit) {
        val manager = shadowOf(activity.getSystemService(AccessibilityManager::class.java)).apply { setEnabled(true) }
        fun said() = manager.sentAccessibilityEvents.count { it.eventType == AccessibilityEvent.TYPE_ANNOUNCEMENT }
        prepare(sections = false)
        page.navigateToView("room")
        layout()
        idle(100)
        leave()
        layout()
        idle(3_000)
        assertEquals(3, rooms().size)
        assertTrue(rooms().none { it.shows })
        assertEquals(0, said())
        back()
        layout()
        assertTrue("a half second of its own", rooms().none { it.shows })
        idle(600)
        assertTrue(rooms().all { it.shows })
        assertEquals("said once, now that somebody can hear it", 1, said())
        leave()
        assertTrue(rooms().none { it.shows })
        answerAll()
        back()
        layout()
        idle()
        assertTrue(rooms().none { it.shows })
        assertTrue("the answers, at once", stands().all { it.visibility == View.VISIBLE && it.isShown })
        assertTrue(all(page.viewCache[1]!!).any { it is TextView && it.isShown && it.text.toString() == "Milk" })
        idle(1_000)
        assertTrue(rooms().none { it.shows })
        assertEquals(1, said())
    }

    @Test fun aPageLeftBeforeItsAnswersShowsThemWhenItsBack() = unseen({ page.navigateToView("home") }, { page.navigateToView("room") })
    @Test fun soDoesOneTheScreensaverCovered() = unseen({ page.cover.set(true) }, { page.cover.set(false) })

    @Test fun aPreparedPageOpensWithWhatItKnows() = opens(sections = false)
    @Test fun soDoesOneWithSections() = opens(sections = true)

    private companion object {
        val BACKDROP = 0xff111111.toInt()
    }
}
