/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CalendarCardView
import dev.glassworks.engine.vitro.cards.CalendarWeeksView
import dev.glassworks.engine.vitro.cards.HaSpinner
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.ui.ErrorCardRow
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** January's calendar card lays its days out while their events load, with gray shapes for the words, instead of a spinner. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CalendarFirstReadTest {
    private var open: FirstReadPage? = null
    private val views = listOf("dayGridMonth", "dayGridDay", "listWeek")

    private fun page(view: String, version: String? = "2027.1.0", density: Float = 1f, width: Int = 480, more: String = "", sections: Boolean = false, language: String? = null): FirstReadPage {
        open?.close()
        val states = listOf("calendar.a" to "Family", "calendar.b" to "Work").map { (id, name) -> EntityState(id, "off", mapOf("friendly_name" to name)) }
        return FirstReadPage(version, """{"type":"calendar","entities":["calendar.a","calendar.b"],"initial_view":"$view"$more}""", density, width, states = states, sections = sections, language = language)
            .also { open = it }
    }

    @After fun close() { open?.close() }

    private val FirstReadPage.card get() = all().filterIsInstance<CalendarCardView>().single()
    private fun FirstReadPage.shown() = all(card).filter { it.isShown }
    private fun FirstReadPage.texts() = shown().filterIsInstance<TextView>().map { it.text.toString() }.toList()
    private fun FirstReadPage.spins() = shown().any { it is HaSpinner }
    private fun FirstReadPage.shapes() = all(card).filterIsInstance<StandInShapes>().single()
    private fun FirstReadPage.press(what: String) { all(card).first { it.contentDescription == what }.performClick(); idle() }

    private val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(VitroClock.now()))
    private fun event(title: String) = JSONObject().put("summary", title).put("start", "${today}T00:00:00").put("end", "${today}T23:00:00")

    private fun FirstReadPage.colors() {
        asked.last { it.type == "config/entity_registry/get_entries" || it.type == "config/entity_registry/subscribe_entries" }
            .event(JSONObject("""{"calendar.a":null,"calendar.b":null}"""))
        idle()
    }

    @Test fun aRefusedColorStreamWaitsForTheLegacyReadAndClosesWithTheCard() {
        val p = page("dayGridMonth")
        val stream = p.subscriptions("config/entity_registry/subscribe_entries").single()
        assertEquals("""["calendar.a","calendar.b"]""", stream.message.getJSONArray("entity_ids").toString())
        p.answer("calendar.a")
        p.answer("calendar.b")
        stream.failed(JSONObject().put("code", "unknown_command"))
        p.idle(600)
        assertTrue(stream.ended)
        assertTrue(p.card.room.shows)
        val read = p.subscriptions("config/entity_registry/get_entries").single()
        read.event(JSONObject())
        p.idle()
        assertFalse(p.card.room.shows)
        p.close()
        open = null
        assertTrue(p.subscriptions("subscribe_events").all { it.ended })
    }
    private fun FirstReadPage.answer(id: String, vararg titles: String) {
        subscriptions("calendar/event/subscribe").last { !it.ended && it.message.getString("entity_id") == id }
            .event(JSONObject().put("events", JSONArray(titles.map(::event))))
        idle()
    }
    private fun FirstReadPage.answerAll(vararg titles: String) { colors(); answer("calendar.a", *titles); answer("calendar.b") }

    @Test fun theDaysStandThereAtTheWholeDensities() = theDaysStandThere(listOf(1f, 2f))
    @Test fun theDaysStandThereAtTheUnevenDensities() = theDaysStandThere(listOf(1.33125f, 1.5f, 2.625f))

    private fun theDaysStandThere(densities: List<Float>) {
        for (density in densities) for (view in views) for (width in listOf(320, 480, 960)) {
            val p = page(view, density = density, width = width, more = ""","title":"Our calendar"""")
            val what = "$view at $density, $width"
            assertFalse(what, p.spins())
            assertTrue("$what: the header shows at once", p.texts().containsAll(listOf("Our calendar", "Today")))
            val words = p.texts()
            assertTrue("$what: $words", words.none { it == "No events to display" || it.toIntOrNull() != null })
            assertFalse(what, p.card.room.shows)
            p.idle(400)
            assertFalse(what, p.card.room.shows)
            p.idle(200)
            assertTrue(what, p.card.room.shows)
            // A shape for each weekday and day, the day's name, or the list's message, all inside the days' box.
            val room = p.shapes() as View
            val pieces = p.shapes().shapes()
            if (view == "dayGridMonth") assertTrue("$what: ${pieces.size}", pieces.size in 35..49 && (width < 480 || pieces.size == 49)) else assertEquals(what, 1, pieces.size)
            for (piece in pieces) assertTrue("$what: $piece in ${room.width} x ${room.height}",
                piece.x >= 0 && piece.y >= 0 && piece.x + piece.width <= room.width + 1 && piece.y + piece.height <= room.height + 1 && piece.width > 0)
            p.answerAll("Fair")
            assertFalse(what, p.card.room.shows)
            assertTrue("$what: ${p.texts()}", view != "listWeek" || "Fair" in p.texts())
            assertTrue(what, p.texts().size > words.size)
            assertEquals("$what: ${p.places}", 1, p.places.size)
        }
    }

    @Test fun theShapesStandWhereTheWordsCome() {
        for (language in listOf(null, "he")) for (view in views) {
            val p = page(view, density = 1.5f, language = language)
            p.idle(600)
            val pieces = p.shapes().shapes()
            val at = IntArray(2).also((p.shapes() as View)::getLocationInWindow)
            p.answerAll()
            val body = p.all(p.card).filterIsInstance<TextView>().filter { it.isShown && it.layout != null && it.text.isNotEmpty() }.map { v ->
                val xy = IntArray(2).also(v::getLocationInWindow)
                xy[0] - at[0] + v.totalPaddingLeft + v.layout.getLineLeft(0) to xy[1] - at[1] + v.totalPaddingTop + v.layout.height / 2f
            }.toList()
            for (piece in pieces) assertTrue("$view $language: $piece among $body", body.any { (x, middle) ->
                kotlin.math.abs(x - piece.x) <= 1.5f && kotlin.math.abs(middle - piece.y - piece.height / 2) <= 1.5f
            })
        }
    }

    @Test fun theEventsComeOnceEveryCalendarHasAnswered() {
        for (view in views) {
            val p = page(view)
            p.idle(600)
            val days = p.shapes()
            p.colors()
            p.answer("calendar.a", "Fair")
            assertTrue("$view: ${p.texts()}", p.card.room.shows && "Fair" !in p.texts())
            assertTrue("$view: the days that wait aren't drawn again", days === p.shapes())
            p.answer("calendar.b")
            assertFalse(view, p.card.room.shows)
            assertTrue(view, p.all(p.card).none { it is StandInShapes })
        }
    }

    @Test fun otherDaysWaitAgainAndTheShapesStayWhileYouMoveOn() {
        val p = page("dayGridMonth")
        p.answerAll("Fair")
        val before = p.texts()
        p.press("Next")
        assertFalse(p.spins())
        assertTrue("the month's name is already the next one's", p.texts().isNotEmpty() && p.texts().first() != before.first())
        assertFalse("half a second first", p.card.room.shows)
        p.idle(600)
        assertTrue(p.card.room.shows)
        p.press("Next")
        assertTrue("another step keeps them", p.card.room.shows)
        p.press("Day")
        assertTrue(p.card.room.shows)
        assertEquals("the day's own", 1, p.shapes().shapes().size)
        p.answerAll()
        assertFalse(p.card.room.shows)
        assertEquals(1, p.places.size)
    }

    @Test fun aHiddenDayTakesNoFingerOrTalkBack() {
        val p = page("dayGridMonth")
        val weeks = p.all(p.card).filterIsInstance<CalendarWeeksView>().single()
        assertEquals(View.INVISIBLE, weeks.visibility)
        assertTrue("the grid itself stays", (weeks.parent as ViewGroup).isShown)
        p.answerAll()
        assertTrue(p.all(p.card).filterIsInstance<CalendarWeeksView>().single().isShown)
    }

    @Test fun aRefusedCalendarEndsTheWait() {
        val p = page("dayGridMonth")
        p.colors()
        p.answer("calendar.a")
        p.subscriptions("calendar/event/subscribe").last { it.message.getString("entity_id") == "calendar.b" }.failed(JSONObject().put("code", "not_found"))
        p.idle(600)
        assertFalse(p.card.room.shows)
        assertTrue("the warning", p.shown().any { it is ErrorCardRow })
        assertTrue("${p.texts()}", "15" in p.texts())
    }

    @Test fun outOfSightNothingWaits() {
        val p = page("dayGridMonth")
        p.idle(600)
        p.page.visibility = View.INVISIBLE
        p.idle(600)
        assertFalse(p.card.room.shows)
        p.page.visibility = View.VISIBLE
        p.idle(600)
        assertTrue(p.card.room.shows)
        p.answerAll()
        assertFalse(p.card.room.shows)
    }

    /** `rows: auto`: as tall as its events, so it can only know once they're in. Other days keep the height until then. */
    @Test fun aCardAsTallAsItsEventsMovesOnce() {
        val p = page("dayGridMonth", sections = true, more = ""","grid_options":{"rows":"auto"}""")
        p.idle(600)
        assertTrue(p.card.room.shows)
        p.answerAll("One", "Two", "Three", "Four", "Five", "Six")
        assertTrue("${p.places}", p.places.size <= 2)
        val steps = p.places.size
        val tall = p.card.height
        p.press("Next")
        p.idle(600)
        assertEquals("while it waits", tall, p.card.height)
        assertEquals(steps, p.places.size)
        p.answerAll()
        assertTrue("${p.card.height} of $tall", p.card.height < tall)
        assertEquals(steps + 1, p.places.size)
    }

    @Test fun olderAndUnknownReleasesKeepTheSpinner() {
        for (version in listOf("2026.12.4", null)) for (view in views) {
            val p = page(view, version = version)
            assertTrue("$version $view", p.spins())
            assertEquals("$version $view", emptyList<String>(), p.texts())
            p.idle(600)
            assertFalse("$version $view", p.card.room.shows)
            p.answerAll()
            assertFalse("$version $view", p.spins())
            p.press("Next")
            assertTrue("$version $view", p.spins())
        }
    }
}
