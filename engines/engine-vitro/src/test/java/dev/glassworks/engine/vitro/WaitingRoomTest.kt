/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HistoryGraphCardView
import dev.glassworks.engine.vitro.cards.TodoListCardView
import dev.glassworks.engine.vitro.cards.WeatherCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.FirstStates
import dev.glassworks.engine.vitro.ui.LoadingSlot
import dev.glassworks.engine.vitro.ui.Piece
import dev.glassworks.engine.vitro.ui.StandInShapes
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Only the part a card doesn't know yet waits: the rest is drawn from the first frame, and the shapes stay in that part (#5278). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WaitingRoomTest {
    private var open: FirstReadPage? = null

    private fun page(density: Float = 1f, version: String = "2027.1.0", dark: Boolean = true, language: String? = null): FirstReadPage {
        open?.close()
        val states = listOf(
            EntityState("todo.home", "3", mapOf("friendly_name" to "Home", "supported_features" to 15)),
            EntityState("weather.home", "sunny", mapOf("friendly_name" to "Garden", "temperature" to 12.2, "temperature_unit" to "°C", "humidity" to 76)),
            EntityState("sensor.office", "21", mapOf("friendly_name" to "Office", "unit_of_measurement" to "°C")),
        )
        return FirstReadPage(version, """{"type":"todo-list","entity":"todo.home","title":"Shopping"},
            {"type":"weather-forecast","entity":"weather.home","forecast_type":"daily"},
            {"type":"history-graph","title":"Today","entities":["sensor.office"]}""", density, states = states, dark = dark, language = language).also { open = it }
    }

    @After fun close() { open?.close() }

    private fun FirstReadPage.cards(): Map<CardSurface, View> = all().mapNotNull {
        when (it) {
            is TodoListCardView -> it to it.standIn
            is WeatherCardView -> it to it.standIn
            is HistoryGraphCardView -> it to it.standIn
            else -> null
        }
    }.toMap()

    private fun FirstReadPage.box(v: View) = Rect(0, 0, v.width, v.height).also { root.offsetDescendantRectToMyCoords(v, it) }
    private fun Bitmap.values() = IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) }
    private fun FirstReadPage.reads() = all().filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString().trim() }.toList()

    @Test fun whatIsKnownShowsAtOnceAndTheShapesStayInTheRest() {
        for (density in listOf(1f, 1.5f)) for (dark in listOf(true, false)) {
            val p = page(density, dark = dark)
            val cards = p.cards()
            assertEquals(3, cards.size)
            for (text in listOf("Shopping", "Sunny", "Garden", "12.2", "Today")) assertTrue("$text in ${p.reads()}", text in p.reads())
            val first = p.picture()
            val pixels = first.values()
            for ((card, room) in cards) {
                val at = p.box(card)
                val surface = first.getPixel(at.centerX(), at.top + 4)
                assertTrue("a background", surface != first.getPixel(1, first.height - 2))
                assertTrue("${card.javaClass.simpleName} has a room", room.height > 40 * density)
            }
            p.idle(600)
            val later = p.picture().values()
            val rooms = cards.values.map { p.box(it) }
            val changed = pixels.indices.filter { pixels[it] != later[it] }
            for (room in rooms) assertTrue("shapes in $room", changed.any { room.contains(it % first.width, it / first.width) })
            val out = changed.firstOrNull { i -> rooms.none { it.contains(i % first.width, i / first.width) } }
            assertEquals("nothing outside the rooms changes ($density, dark $dark)", null, out?.let { "${it % first.width},${it / first.width}" })
        }
    }

    @Test fun theKnownPartTakesTapsFocusAndTalkBack() {
        val p = page()
        p.idle(600)
        for ((card, room) in p.cards()) {
            assertFalse(card.actionsBlocked)
            assertTrue(card.importantForAccessibility != View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)
            assertFalse(p.all(room).any { it.isShown })
            assertFalse(room.requestFocus())
        }
        assertTrue(p.cards().keys.filterIsInstance<WeatherCardView>().single().performClick())
        assertTrue(p.all().filterIsInstance<android.widget.EditText>().single().requestFocus())
    }

    @Test fun loadingIsSaidOnceForThePage() {
        val from = SystemClock.uptimeMillis()
        val p = page()
        val manager = shadowOf(p.activity.getSystemService(AccessibilityManager::class.java)).apply { setEnabled(true) }
        fun said() = manager.sentAccessibilityEvents.count { it.eventType == AccessibilityEvent.TYPE_ANNOUNCEMENT }
        // Making the page took some of the half second.
        p.idle((from + 490 - SystemClock.uptimeMillis()).coerceAtLeast(0))
        assertEquals(0, said())
        p.idle(200)
        assertEquals(1, said())
        p.idle(5_000)
        assertEquals(1, said())
    }

    @Test fun leavingAfterScrollingPastACardClearsItsShapes() {
        val p = page()
        val todo = p.cards().keys.filterIsInstance<TodoListCardView>().single()
        p.idle(600)
        assertTrue(todo.room.shows)
        todo.setCulled(true)
        p.page.cover.set(true)
        assertFalse(todo.room.shows)
        p.page.cover.set(false)
        todo.setCulled(false)
        assertFalse(todo.room.shows)
        p.idle(600)
        assertTrue(todo.room.shows)
    }

    @Test fun detachingWhileTheShapesShowClearsThem() {
        val p = page()
        val todo = p.cards().keys.filterIsInstance<TodoListCardView>().single()
        p.idle(600)
        assertTrue(todo.room.shows)
        p.root.removeView(p.page)
        assertFalse(todo.room.shows)
    }

    @Test fun aNewSessionClearsTheOldCardsEvenBeforeDetach() {
        for (delay in listOf(100L, 600L)) {
            val p = page()
            val todo = p.cards().keys.filterIsInstance<TodoListCardView>().single()
            p.idle(delay)
            assertEquals(delay >= 500, todo.room.shows)
            p.page.useTestSession(haConfig = { JSONObject().put("version", "2027.1.0") })
            assertTrue(todo.isAttachedToWindow)
            assertFalse(todo.room.shows)
            p.idle(700)
            assertFalse(todo.room.shows)
            assertTrue(p.page.scheduler.loading.waits.isEmpty())
        }
    }

    @Test fun shapesAreCollectedOnRevealAndResizeOutsideDraw() {
        val p = page()
        val todo = p.cards().keys.filterIsInstance<TodoListCardView>().single()
        var visits = 0
        val probe = object : View(p.activity), StandInShapes {
            override fun shapes(): List<Piece> {
                visits++
                return emptyList()
            }
        }
        todo.standIn.addView(probe, 20, 20)
        p.idle(600)
        assertTrue(visits > 0)
        val first = visits
        p.picture()
        assertEquals(first, visits)
        probe.layoutParams = probe.layoutParams.apply { height = 40 }
        p.idle()
        assertTrue(visits > first)
        val resized = visits
        p.picture()
        assertEquals(resized, visits)
    }

    @Test fun errorTilesRemoveAllThreeOverlays() {
        val p = page()
        val cards = p.cards().keys
        val rooms = listOf(cards.filterIsInstance<TodoListCardView>().single().room,
            cards.filterIsInstance<HistoryGraphCardView>().single().room,
            cards.filterIsInstance<WeatherCardView>().single().room)
        p.idle(600)
        assertTrue(rooms.all { it.shows })
        for (card in cards) card.fail("test", IllegalStateException("test"))
        p.idle()
        assertTrue(rooms.none { it.shows })
        p.picture()
    }

    @Test fun drawingAfterTheWaitingPartWasRemovedIsSafe() {
        val p = page()
        val todo = p.cards().keys.filterIsInstance<TodoListCardView>().single()
        p.idle(600)
        assertTrue(todo.room.shows)
        todo.removeAllViews()
        p.picture()
        assertTrue(todo.failure == null)
    }

    @Test fun aConditionCanHideAndShowTheCardBeforeItsSubscriptionEnds() {
        val gate = "input_boolean.gate"
        val p = FirstReadPage("2027.1.0", """{"type":"todo-list","entity":"todo.home",
            "visibility":[{"condition":"state","entity":"input_boolean.gate","state":"on"}]}""",
            states = listOf(EntityState("todo.home", "1", emptyMap()), EntityState(gate, "on", emptyMap()))).also { open = it }
        val manager = shadowOf(p.activity.getSystemService(AccessibilityManager::class.java)).apply { setEnabled(true) }
        val todo = p.cards().keys.filterIsInstance<TodoListCardView>().single()
        fun switch(state: String, ms: Long) {
            p.store.putLocal(EntityState(gate, state, emptyMap()))
            p.idle(ms)
        }
        switch("off", 700)
        assertFalse(todo.isShown)
        assertFalse(todo.room.shows)
        assertFalse(manager.sentAccessibilityEvents.any { it.eventType == AccessibilityEvent.TYPE_ANNOUNCEMENT })
        switch("on", 600)
        assertTrue(todo.room.shows)
        assertEquals(1, p.subscriptions("todo/item/subscribe").size)
        switch("off", 700)
        assertFalse(todo.room.shows)
        p.idle(5_000)
        assertFalse(todo.room.shows)
    }

    @Test fun missingEntitiesStayClearWhenThePageComesBack() {
        val p = page()
        val cards = p.cards().keys
        val todo = cards.filterIsInstance<TodoListCardView>().single()
        val weather = cards.filterIsInstance<WeatherCardView>().single()
        val ids = setOf("todo.home", "weather.home")
        val states = ids.map { requireNotNull(p.store[it]) }
        p.store.markSnapshot(ids)
        p.store.applyCompressedEvent(JSONObject().put("r", JSONArray(ids)))
        p.idle(600)
        assertTrue(todo.entityNotFoundView != null && weather.entityNotFoundView != null)
        p.page.cover.set(true)
        p.page.cover.set(false)
        p.idle(600)
        assertFalse(todo.room.shows || weather.room.shows)
        states.forEach(p.store::putLocal)
        p.idle(600)
        assertTrue(todo.room.shows && weather.room.shows)
    }

    @Test fun answersBeforeHalfASecondShowNoShapes() {
        val p = page()
        p.asked.first { it.type == "todo/item/subscribe" }.event(JSONObject("""{"items":[]}"""))
        p.idle(600)
        val todo = p.cards().keys.filterIsInstance<TodoListCardView>().single()
        assertFalse(todo.room.shows)
        assertTrue(p.cards().keys.filterIsInstance<WeatherCardView>().single().room.shows)
    }

    /** The page gave up waiting for the states, so the cards wait for those and for their first read. */
    private fun withoutStates() = FirstReadPage("2027.1.0", """{"type":"todo-list","entity":"todo.home"},
        {"type":"weather-forecast","entity":"weather.home","forecast_type":"daily"}""", states = emptyList()).also { open = it }

    private fun FirstReadPage.state() {
        store.putLocal(EntityState("todo.home", "1", mapOf("supported_features" to 15)))
        store.putLocal(EntityState("weather.home", "sunny", mapOf("temperature" to 12.2, "humidity" to 76)))
        idle()
    }

    private fun FirstReadPage.answer() {
        asked.first { it.type == "todo/item/subscribe" }.event(JSONObject("""{"items":[{"uid":"1","summary":"Milk","status":"needs_action"}]}"""))
        asked.first { it.type == "weather/subscribe_forecast" }.event(JSONObject().put("forecast", JSONArray((0 until 5).map {
            JSONObject().put("datetime", java.time.Instant.ofEpochMilli(VitroClock.now() + it * 86_400_000L).toString()).put("condition", "cloudy").put("temperature", 14 + it).put("templow", 6)
        })))
        idle()
    }

    private fun FirstReadPage.settled() {
        idle(700)
        for ((card, room) in cards()) {
            assertEquals(View.VISIBLE, room.visibility)
            assertTrue(card.importantForAccessibility != View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)
            assertFalse(card.actionsBlocked)
        }
        assertFalse(cards().keys.filterIsInstance<TodoListCardView>().single().room.shows)
        assertFalse(cards().keys.filterIsInstance<WeatherCardView>().single().room.shows)
        assertTrue("Milk" in reads() && "14°" in reads())
    }

    @Test fun theStateAndThenTheAnswer() {
        val p = withoutStates()
        p.idle(700)
        assertFalse("nothing is known to be on its way", p.cards().keys.filterIsInstance<TodoListCardView>().single().room.shows)
        p.state()
        p.idle(450)
        assertFalse(p.cards().keys.filterIsInstance<TodoListCardView>().single().room.shows)
        p.idle(100)
        assertTrue("half a second after the state", p.cards().keys.filterIsInstance<TodoListCardView>().single().room.shows)
        assertTrue(p.cards().keys.filterIsInstance<WeatherCardView>().single().room.shows)
        val at = p.below()
        p.answer()
        assertEquals(at, p.below())
        p.settled()
    }

    @Test fun theAnswerAndThenTheState() {
        val p = withoutStates()
        p.answer()
        p.idle(700)
        p.state()
        p.settled()
    }

    /** A slot of [dev.glassworks.engine.vitro.ui.LoadingSlots] over a card with a room of its own: each lets go of what it held. */
    @Test fun aSlotAndARoomOnOneCardLetGoInEitherOrder() {
        for (slotFirst in listOf(true, false)) {
            val p = page()
            val card = p.cards().keys.filterIsInstance<TodoListCardView>().single()
            val access = card.importantForAccessibility
            val waiting = FirstStates(p.page, "", hashSetOf("sensor.none"), android.util.LruCache(1), plainView = true)
            val slot = LoadingSlot(waiting, card, LovelaceParser.parseCard(JSONObject("""{"type":"todo-list","entity":"sensor.none"}""")), "sensor.none")
            card.loadingSlot = slot
            p.idle(600)
            assertTrue(card.room.shows)
            assertTrue(card.actionsBlocked)
            val answer = { p.asked.first { it.type == "todo/item/subscribe" }.event(JSONObject("""{"items":[{"uid":"1","summary":"Milk","status":"needs_action"}]}""")); p.idle() }
            val state = { p.store.putLocal(EntityState("sensor.none", "1", emptyMap())); slot.updated("sensor.none") }
            if (slotFirst) {
                state()
                assertFalse(card.actionsBlocked)
                assertEquals(access, card.importantForAccessibility)
                assertTrue("the list is still on its way", card.room.shows)
                answer()
            } else {
                answer()
                assertFalse(card.room.shows)
                assertTrue("still held by the other", card.actionsBlocked)
                assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, card.importantForAccessibility)
                state()
            }
            assertFalse(card.actionsBlocked || card.room.shows)
            assertEquals(access, card.importantForAccessibility)
            assertEquals(View.VISIBLE, card.standIn.visibility)
        }
    }
}
