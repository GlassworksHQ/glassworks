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
import dev.glassworks.engine.vitro.ui.CardSurface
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

    @Test fun answersBeforeHalfASecondShowNoShapes() {
        val p = page()
        p.asked.first { it.type == "todo/item/subscribe" }.event(JSONObject("""{"items":[]}"""))
        p.idle(600)
        val todo = p.cards().keys.filterIsInstance<TodoListCardView>().single()
        assertFalse(todo.room.shows)
        assertTrue(p.cards().keys.filterIsInstance<WeatherCardView>().single().room.shows)
    }
}
