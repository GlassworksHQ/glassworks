/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CalendarCardView
import dev.glassworks.engine.vitro.cards.CalendarEvent
import dev.glassworks.engine.vitro.cards.inHaOrder
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.HaStringCompare
import dev.glassworks.engine.vitro.model.LovelaceParser
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import java.util.TimeZone

/** What a narrow month shows of its crowded days (#3866), and the order events at the same time come in (#3826). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1400dp-h900dp-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CalendarNarrowMonthTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val zone = TimeZone.getDefault()
    private val now = ms("2026-11-12T10:08", "America/Chicago")

    private fun ms(at: String, zone: String) = LocalDateTime.parse(at).atZone(ZoneId.of(zone)).toInstant().toEpochMilli()

    @Before fun setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone("America/Chicago"))
        HaLocale.deviceZoneChanged(null)
    }

    @After fun tearDown() {
        TimeZone.setDefault(zone)
        HaLocale.deviceZoneChanged(null)
        HaLocale.reset()
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun month(cssHeight: Int, events: List<Triple<String, String, String>>): CalendarCardView {
        val store = EntityStore()
        store.putLocal(EntityState("calendar.family", "on", mapOf("friendly_name" to "Family")))
        val json = JSONArray(events.map { (title, from, to) -> JSONObject().put("summary", title).put("start", from).put("end", to) })
        val session = testSession(store, subscribeWs = { msg, onEvent, _ ->
            if (msg.optString("type") == "calendar/event/subscribe") onEvent(JSONObject().put("events", json))
            ({})
        }, now = { now })
        val c = CalendarCardView(testContext(activity, store, session = session), LovelaceParser.parseCard(JSONObject("""{"type": "calendar", "entities": ["calendar.family"]}""")))
        val root = FrameLayout(activity)
        root.addView(c, FrameLayout.LayoutParams(486, (cssHeight * 1.5f).toInt()))
        activity.setContentView(root)
        repeat(3) { shadowOf(Looper.getMainLooper()).idle() }
        return c
    }

    /** Where an event shows: "Sun-Wed" for each of its pieces, by the columns they cover. */
    private fun days(c: View, title: String): List<String> {
        val names = listOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")
        return all(c).filter { it.isShown && it.isClickable && it.contentDescription?.toString() == title }.sortedBy { it.left }.map { v ->
            val cell = (v.parent as View).width / 7f
            val from = names[((v.left + 3) / cell).toInt()]
            val to = names[((v.right - 3) / cell).toInt()]
            if (from == to) from else "$from-$to"
        }
    }

    private fun links(c: View) = all(c).filterIsInstance<TextView>().filter { it.isShown && it.tag == "more" }.map { it.text.toString() }

    /** The issue's week: one line of bars fits, Home Assistant moves "Road works" up on the days "Autumn break" is over. */
    @Test fun anEventPushedOffAFullDayMovesUpOnItsOtherDays() {
        val c = month(
            568, listOf(
                Triple("Autumn break", "2026-11-15", "2026-11-19"), Triple("Grandma visits", "2026-11-15", "2026-11-17"),
                Triple("Recycling pickup", "2026-11-15", "2026-11-16"), Triple("Road works", "2026-11-18", "2026-11-22"),
            ),
        )
        assertEquals(listOf("Thu-Sat"), days(c, "Road works"))
        assertEquals(listOf("Tue"), days(c, "Autumn break"))
        assertEquals(emptyList<String>(), days(c, "Grandma visits"))
        assertEquals(listOf("+3", "+2", "+2"), links(c))
    }

    /** `String.localeCompare` with no language, on titles of events that start and end together. */
    @Test fun titlesGoByTheLanguagesAlphabet() {
        fun event(title: String) = CalendarEvent(title, now, now + 3_600_000, allDay = false, calendarId = "calendar.family")
        val titles = listOf("Zoo", "banana", "Room 2", "Apple", "\u00c4rzte", "Room 10", "apple")
        fun sorted(language: String) = titles.map(::event).inHaOrder(titles = HaStringCompare(Locale.forLanguageTag(language), numeric = false)).map { it.summary }
        assertEquals(listOf("apple", "Apple", "\u00c4rzte", "banana", "Room 10", "Room 2", "Zoo"), sorted("de"))
        // Swedish has its Ä after Z.
        assertEquals(listOf("apple", "Apple", "banana", "Room 10", "Room 2", "Zoo", "\u00c4rzte"), sorted("sv"))
    }

    /** FullCalendar's times are the calendar's: a day is 24 hours long on the one the clocks change too. */
    @Test fun aTimedEventAsLongAsAnAllDayOneComesFirst() {
        val berlin = TimeZone.getTimeZone("Europe/Berlin")
        fun order(day: String, next: String) = listOf(
            CalendarEvent("A day", ms("${day}T00:00", "Europe/Berlin"), ms("${next}T00:00", "Europe/Berlin"), allDay = true, calendarId = "calendar.family"),
            CalendarEvent("Shift", ms("${day}T00:00", "Europe/Berlin"), ms("${next}T00:00", "Europe/Berlin"), allDay = false, calendarId = "calendar.family"),
            CalendarEvent("Two days", ms("${day}T00:00", "Europe/Berlin"), ms("${next}T09:00", "Europe/Berlin"), allDay = false, calendarId = "calendar.family"),
        ).inHaOrder(berlin).map { it.summary }
        assertEquals(listOf("Two days", "Shift", "A day"), order("2026-11-11", "2026-11-12"))
        assertEquals(listOf("Two days", "Shift", "A day"), order("2026-10-25", "2026-10-26"))
        // Half past two comes twice that night: the calendar has them together, the longer one first.
        val twice = listOf(
            CalendarEvent("First", ms("2026-10-25T00:30", "UTC"), ms("2026-10-25T00:45", "UTC"), allDay = false, calendarId = "calendar.family"),
            CalendarEvent("Second", ms("2026-10-25T01:30", "UTC"), ms("2026-10-25T02:30", "UTC"), allDay = false, calendarId = "calendar.family"),
        )
        assertEquals(listOf("Second", "First"), twice.inHaOrder(berlin).map { it.summary })
    }

    /** A full day keeps the dots that fit over its "+N", as Home Assistant's does. */
    @Test fun aFullDayKeepsTheDotsThatFit() {
        fun lessons(day: String, n: Int) = List(n) { Triple("Lesson", "${day}T%02d:%02d:00-06:00".format(8 + it / 2, it % 2 * 30), "${day}T%02d:%02d:00-06:00".format(8 + it / 2, it % 2 * 30 + 20)) }
        val c = month(568, lessons("2026-11-24", 7) + lessons("2026-11-26", 17))
        val dots = all(c).filter { it.isShown && it.isClickable && it.contentDescription?.endsWith("Lesson") == true }
        fun day(dot: View) = ((dot.left + dot.right) / 2f / ((dot.parent as View).width / 7f)).toInt()
        assertEquals("GeckoView's link is 21.333 px, which leaves room for a fifth", mapOf(2 to 7, 4 to 5), dots.groupingBy(::day).eachCount())
        assertEquals(listOf("+12"), links(c))
        // Four to a line, 12 px under each other, and a line that isn't full in the middle of its day.
        val tuesday = dots.filter { day(it) == 2 }
        assertEquals(listOf(4, 3), tuesday.groupBy { it.top }.toSortedMap().values.map { it.size })
        assertEquals(18, tuesday.map { it.top }.distinct().sorted().let { it[1] - it[0] })
    }
}
