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
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CalendarCardView
import dev.glassworks.engine.vitro.cards.HaSpinner
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.time.Duration
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.TimeZone

/** The calendar card as it runs: midnight, answers that fail or come late, scrolling, its height, and an event's details. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1400dp-h900dp-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CalendarLiveTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val tz = TimeZone.getDefault()
    private var now = at("America/Chicago", 2026, 11, 12, 10, 8)

    @Before
    fun zone() = device("America/Chicago")

    @After
    fun back() {
        TimeZone.setDefault(tz)
        HaLocale.deviceZoneChanged(null)
        HaLocale.reset()
    }

    private fun device(zone: String) {
        TimeZone.setDefault(TimeZone.getTimeZone(zone))
        HaLocale.deviceZoneChanged(null)
    }

    private fun at(zone: String, y: Int, mo: Int, d: Int, h: Int, mi: Int) = ZonedDateTime.of(y, mo, d, h, mi, 0, 0, ZoneId.of(zone)).toInstant().toEpochMilli()

    private class Sub(val id: String, val msg: JSONObject, val event: (JSONObject) -> Unit, val error: (JSONObject?) -> Unit)

    private val subs = ArrayList<Sub>()
    private var registry: JSONObject = JSONObject()
    private val store = EntityStore()

    private fun card(config: String, layout: String? = null): CalendarCardView {
        for ((id, name) in listOf("calendar.a" to "Family", "calendar.b" to "Work")) store.putLocal(EntityState(id, "on", mapOf("friendly_name" to name)))
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            haUser = { JSONObject().put("is_admin", true) },
            callWs = { msg, done -> if (msg.getString("type") == "config/entity_registry/get_entries") done(true, registry, null) else done(false, null, null) },
            subscribeWs = { msg, onEvent, onError ->
                if (msg.getString("type") != "calendar/event/subscribe") ({ }) else {
                    val s = Sub(msg.getString("entity_id"), msg, onEvent, onError)
                    subs += s
                    ({ subs -= s })
                }
            },
            now = { now },
        )
        ctx.cardLayout = layout
        return CalendarCardView(ctx, LovelaceParser.parseCard(JSONObject(config)))
    }

    private fun idle() = repeat(3) { shadowOf(Looper.getMainLooper()).idle() }

    private fun show(c: View, w: Int = 486, h: Int = 564) {
        activity.setContentView(FrameLayout(activity).apply { addView(c, FrameLayout.LayoutParams(w, h)) })
        idle()
    }

    private fun answer(id: String, vararg events: String) {
        subs.last { it.id == id }.event(JSONObject().put("events", JSONArray("[${events.joinToString(",")}]")))
        idle()
    }

    private fun day(summary: String, date: String, end: String, more: String = "") = """{"summary": "$summary", "start": "$date", "end": "$end"$more}"""

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun texts(v: View) = all(v).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString().replace("\n", " ") }
    private fun list(v: View) = all(v).filterIsInstance<ScrollView>().single()

    private val oneList = """{"type": "calendar", "entities": ["calendar.a"], "initial_view": "listWeek"}"""
    private val twoList = """{"type": "calendar", "entities": ["calendar.a", "calendar.b"], "initial_view": "listWeek"}"""

    // ------------------------------------------------------------------ midnight

    @Test
    fun atMidnightACardShowingTodayMovesToTheNewDay() {
        for (view in listOf("dayGridDay", "listWeek", "dayGridMonth")) {
            now = at("America/Chicago", 2026, 11, 30, 23, 59)
            subs.clear()
            val c = card("""{"type": "calendar", "entities": ["calendar.a"], "initial_view": "$view"}""")
            show(c)
            answer("calendar.a")
            now += 61_000
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(61))
            answer("calendar.a")
            val want = mapOf("dayGridDay" to "December 1, 2026", "listWeek" to "Dec 1 – 7, 2026", "dayGridMonth" to "December 2026").getValue(view)
            assertTrue("$view: ${texts(c)}", want in texts(c))
            assertEquals(view, mapOf("dayGridDay" to "2026-12-01T06:00:00.000Z", "listWeek" to "2026-12-01T06:00:00.000Z", "dayGridMonth" to "2026-11-29T06:00:00.000Z").getValue(view),
                subs.single().msg.getString("start"))
        }
    }

    @Test
    fun aCardShowingAnotherDayStaysThereOverMidnight() {
        now = at("America/Chicago", 2026, 11, 12, 23, 59)
        val c = card("""{"type": "calendar", "entities": ["calendar.a"], "initial_view": "dayGridDay"}""")
        show(c)
        answer("calendar.a")
        all(c).first { it.contentDescription == "Next" }.also { it.performClick(); it.performClick() }
        idle()
        answer("calendar.a")
        now += 61_000
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(61))
        assertTrue("${texts(c)}", "November 14, 2026" in texts(c))
    }

    @Test
    fun aCardHiddenOverMidnightShowsTheNewDayWhenItsBack() {
        now = at("America/Chicago", 2026, 11, 12, 23, 0)
        val c = card("""{"type": "calendar", "entities": ["calendar.a"], "initial_view": "dayGridDay"}""")
        show(c)
        answer("calendar.a")
        c.setViewHidden(true)
        assertFalse("nothing posted while hidden", c.midnightPosted)
        now += 8 * 3_600_000L
        c.setViewHidden(false)
        idle()
        assertTrue("${texts(c)}", "November 13, 2026" in texts(c) || subs.last().msg.getString("start") == "2026-11-13T06:00:00.000Z")
        assertTrue(c.midnightPosted)
    }

    @Test
    fun aCardOnAViewLeftOverMidnightShowsTheNewDayToo() {
        now = at("America/Chicago", 2026, 11, 12, 23, 0)
        val c = card("""{"type": "calendar", "entities": ["calendar.a"], "initial_view": "dayGridDay"}""")
        show(c)
        answer("calendar.a")
        // Another view shown over it: the cached one stays attached, hidden, and lets its subscriptions go.
        (c.parent as View).visibility = View.GONE
        idle()
        assertTrue(subs.isEmpty() && !c.midnightPosted)
        now += 8 * 3_600_000L
        (c.parent as View).visibility = View.VISIBLE
        idle()
        answer("calendar.a")
        assertTrue("${texts(c)}", "November 13, 2026" in texts(c))
        assertEquals("2026-11-13T06:00:00.000Z", subs.single().msg.getString("start"))
    }

    // ------------------------------------------------------------------ answers

    @Test
    fun theCardShowsASpinnerUntilEveryCalendarHasAnswered() {
        val c = card(twoList)
        show(c)
        fun loading() = all(c).any { it is HaSpinner && it.isShown }
        assertTrue("before any answer", loading() && "No events to display" !in texts(c))
        answer("calendar.a")
        assertTrue("one of two", loading() && "No events to display" !in texts(c))
        answer("calendar.b")
        assertTrue("both", !loading() && "No events to display" in texts(c))
        // Another week loads again; the same one drawn again doesn't.
        all(c).first { it.contentDescription == "Next" }.performClick()
        idle()
        assertTrue("the next week", loading())
    }

    @Test
    fun aCalendarThatFailsIsSaidSoAboveTheOthersEvents() {
        val c = card(twoList)
        show(c)
        answer("calendar.a", day("Dentist", "2026-11-12", "2026-11-13"))
        subs.last { it.id == "calendar.b" }.error(JSONObject().put("code", "not_found"))
        idle()
        val warning = "Could not retrieve events for calendars"
        assertTrue("${texts(c)}", warning in texts(c) && "Dentist" in texts(c))
        // A null answer is a failure too, and a later one with events clears it.
        answer("calendar.b", day("Planning", "2026-11-12", "2026-11-13"))
        assertTrue("${texts(c)}", warning !in texts(c) && "Planning" in texts(c))
        subs.last { it.id == "calendar.b" }.event(JSONObject().put("events", JSONObject.NULL))
        idle()
        assertTrue("${texts(c)}", warning in texts(c) && "Planning" !in texts(c) && "Dentist" in texts(c))
        // 56 px, above the calendar's header.
        val w = all(c).filterIsInstance<TextView>().first { it.text.toString() == warning }.parent as View
        assertEquals(84f, w.height.toFloat(), 1f)
    }

    // ------------------------------------------------------------------ scrolling

    private val week = (12..18).map { day("Event $it", "2026-11-$it", "2026-11-${it + 1}") }.toTypedArray()

    /** Drags [root] from [fromY] up by [by] px, as a finger does. */
    private fun drag(root: View, x: Float, fromY: Float, by: Float) {
        val t = android.os.SystemClock.uptimeMillis()
        fun send(action: Int, y: Float, dt: Long) = MotionEvent.obtain(t, t + dt, action, x, y, 0).let { root.dispatchTouchEvent(it); it.recycle() }
        send(MotionEvent.ACTION_DOWN, fromY, 0)
        for (i in 1..20) send(MotionEvent.ACTION_MOVE, fromY - by * i / 20, 10L * i)
        send(MotionEvent.ACTION_UP, fromY - by, 400)
        idle()
    }

    @Test
    fun aDragInsideTheListScrollsItNotTheDashboard() {
        val c = card(oneList)
        val outer = ScrollView(activity)
        outer.addView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(c, LinearLayout.LayoutParams(486, 564))
            addView(View(activity), LinearLayout.LayoutParams(486, 3000))
        })
        activity.setContentView(outer)
        idle()
        answer("calendar.a", *week)
        drag(outer, 200f, 500f, 150f)
        assertTrue("the list scrolled: ${list(c).scrollY}", list(c).scrollY > 50)
        assertEquals("the dashboard stayed", 0, outer.scrollY)
        // At its end the dashboard takes over.
        list(c).scrollTo(0, 10_000)
        drag(outer, 200f, 500f, 300f)
        assertTrue("then the dashboard: ${outer.scrollY}", outer.scrollY > 50)
    }

    @Test
    fun twoCalendarsUpdatingTogetherKeepTheListScrolled() {
        val c = card(twoList)
        show(c)
        answer("calendar.a", *week)
        answer("calendar.b", day("Planning", "2026-11-13", "2026-11-14"))
        list(c).scrollTo(0, 120)
        // Both before the next layout.
        subs.last { it.id == "calendar.a" }.event(JSONObject().put("events", JSONArray("[${week.joinToString(",")}]")))
        subs.last { it.id == "calendar.b" }.event(JSONObject().put("events", JSONArray("[${day("Planning", "2026-11-13", "2026-11-14")}]")))
        idle()
        assertEquals(120, list(c).scrollY)
    }

    // ------------------------------------------------------------------ height

    private fun measured(c: View, w: Int): Int {
        activity.setContentView(ScrollView(activity).apply { addView(c, FrameLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT)) })
        idle()
        return c.height
    }

    @Test
    fun outsideAGridTheCalendarIsFourHundredPxTall() {
        for (view in listOf("listWeek", "dayGridDay", "dayGridMonth")) {
            val c = card("""{"type": "calendar", "entities": ["calendar.a"], "initial_view": "$view"}""")
            measured(c, 486)
            answer("calendar.a", *week)
            // HA's 324 px card in a vertical stack: 515.3 px, its header 105.967 of them.
            assertEquals(view, 515.3f * 1.5f, c.height.toFloat(), 1.5f)
        }
    }

    @Test
    fun withAutomaticRowsItGrowsToShowEveryEvent() {
        for (view in listOf("listWeek", "dayGridDay", "dayGridMonth")) {
            val c = card("""{"type": "calendar", "entities": ["calendar.a"], "initial_view": "$view", "grid_options": {"rows": "auto"}}""", layout = "grid")
            measured(c, 486)
            val many = (1..12).map { day("Event $it", "2026-11-12", "2026-11-13") }.toTypedArray()
            answer("calendar.a", *many)
            val shown = texts(c)
            assertTrue("$view: $shown", (1..12).all { "Event $it" in shown } && shown.none { it.startsWith("+") })
            if (view == "listWeek") {
                // The header, one day's header and twelve 44 px rows: nothing left to scroll.
                assertEquals(0, list(c).getChildAt(0).height - list(c).height)
                assertEquals((0.667f + 105.967f + 39.517f + 12 * 44f + 8.667f) * 1.5f, c.height.toFloat(), 2f)
            }
            // HA's month at 324 px: weeks of 37.7 px (the grid's 305.333 over 8.1), the week of the 12th as tall as its bars.
            if (view == "dayGridMonth") assertEquals((106.633f + 16.25f + 5 * 37.7f + (35f + 12 * 21.933f + 1.667f) + 0.667f + 8.667f) * 1.5f, c.height.toFloat(), 2.5f)
            if (view == "dayGridDay") assertEquals((106.633f + 0.667f + 18.95f + 4f + 12 * 23.533f + 1f + 0.667f + 8.667f) * 1.5f, c.height.toFloat(), 2.5f)
        }
    }

    // ------------------------------------------------------------------ days and zones

    @Test
    fun aWeekWithAMidnightClockChangeKeepsItsDays() {
        // Santiago's clocks skip midnight on Sunday 2026-09-06: that day starts at 01:00, the ones after it at 00:00.
        device("America/Santiago")
        now = at("America/Santiago", 2026, 9, 3, 10, 0)
        val c = card(oneList)
        show(c, h = 2400)
        answer("calendar.a", *(5..9).map { day("Event $it", "2026-09-0$it", if (it == 9) "2026-09-10" else "2026-09-0${it + 1}") }.toTypedArray())
        val shown = texts(c).filter { it.startsWith("Event") || it.startsWith("September") }
        assertEquals((5..9).flatMap { listOf("September $it, 2026", "Event $it") }, shown)
        val zone = TimeZone.getTimeZone("America/Santiago")
        assertEquals("the changed day is 23 hours", at("America/Santiago", 2026, 9, 6, 1, 0) to at("America/Santiago", 2026, 9, 7, 0, 0),
            CalendarCardView.range("dayGridDay", at("America/Santiago", 2026, 9, 6, 12, 0), zone))
        assertEquals(at("America/Santiago", 2026, 9, 10, 0, 0), CalendarCardView.range("listWeek", now, zone).second)
    }

    @Test
    fun theDaysAreTheServersWhenTheProfileSaysSo() {
        device("Asia/Tokyo")
        HaLocale.set(FrontendLocale(timeZone = "server"), notify = false)
        HaLocale.applyConfig(JSONObject().put("time_zone", "America/Chicago"))
        val c = card("""{"type": "calendar", "entities": ["calendar.a"], "initial_view": "dayGridDay"}""")
        show(c)
        answer("calendar.a", """{"summary": "Dentist", "start": "2026-11-12T09:30:00-06:00", "end": "2026-11-12T10:15:00-06:00"}""")
        // 2026-11-13 01:08 in Tokyo, still the 12th at home.
        assertTrue("${texts(c)}", texts(c).containsAll(listOf("November 12, 2026", "9:30 AM - 10:15 AM")))
        assertEquals("2026-11-12T06:00:00.000Z", subs.single().msg.getString("start"))
    }

    @Test
    fun previousAndNextMonthGoToTheFirst() {
        val c = card("""{"type": "calendar", "entities": ["calendar.a"]}""")
        show(c)
        all(c).first { it.contentDescription == "Next" }.performClick()
        idle()
        all(c).first { it.contentDescription == "Day" }.performClick()
        idle()
        assertEquals("2026-12-01T06:00:00.000Z", subs.single().msg.getString("start"))
    }

    // ------------------------------------------------------------------ colors

    private fun colorOf(c: View, title: String): Int {
        val v = all(c).filterIsInstance<TextView>().first { it.text.toString() == title }
        val bmp = android.graphics.Bitmap.createBitmap(c.width, c.height, android.graphics.Bitmap.Config.ARGB_8888).also { c.draw(android.graphics.Canvas(it)) }
        val a = IntArray(2).also { c.getLocationInWindow(it) }
        val b = IntArray(2).also { v.getLocationInWindow(it) }
        return bmp.getPixel(b[0] - a[0] + 300, b[1] - a[1] + v.height / 2) and 0xFFFFFF
    }

    @Test
    fun aCalendarsOwnColorIsUsedElseItsPlaceInTheCard() {
        registry = JSONObject().put("calendar.b", JSONObject().put("options", JSONObject().put("calendar", JSONObject().put("color", "#228844"))))
        val c = card("""{"type": "calendar", "entities": ["calendar.a", "calendar.b"], "initial_view": "dayGridDay"}""")
        show(c)
        answer("calendar.a", day("Dentist", "2026-11-12", "2026-11-13"))
        answer("calendar.b", day("Planning", "2026-11-12", "2026-11-13"))
        assertEquals("#4269D0", "#%06X".format(colorOf(c, "Dentist")))
        assertEquals("#228844", "#%06X".format(colorOf(c, "Planning")))
        // [a, a, b]: HA gives b the third color, and a its last place's.
        registry = JSONObject()
        subs.clear()
        val d = card("""{"type": "calendar", "entities": ["calendar.a", "calendar.a", "calendar.b"], "initial_view": "dayGridDay"}""")
        show(d)
        answer("calendar.a", day("Dentist", "2026-11-12", "2026-11-13"))
        answer("calendar.b", day("Planning", "2026-11-12", "2026-11-13"))
        assertEquals("#F4BD4A", "#%06X".format(colorOf(d, "Dentist")))
        assertEquals("#FF725C", "#%06X".format(colorOf(d, "Planning")))
    }

    // ------------------------------------------------------------------ an event's details

    private val trip = """{"summary": "Museum trip", "start": "2026-11-12T10:00:00-06:00", "end": "2026-11-12T14:30:00-06:00", "status": "tentative",
        "location": "North Entrance", "description": "Two forms:\nblue and white", "rrule": "FREQ=WEEKLY;INTERVAL=2;BYDAY=TH;COUNT=6"}"""

    @Test
    fun tappingAnEventShowsItsDetails() {
        for (view in listOf("listWeek", "dayGridDay", "dayGridMonth")) {
            subs.clear()
            val c = card("""{"type": "calendar", "entities": ["calendar.a"], "initial_view": "$view"}""")
            show(c, w = 1500, h = 1300)
            answer("calendar.a", trip)
            val event = all(c).first { it.isShown && it.isClickable && it.contentDescription?.contains("Museum trip") == true }
            val hours = if (view == "dayGridMonth") "10:00 AM" else "10:00 AM - 2:30 PM"
            assertEquals("$view: TalkBack hears when", "$hours, Museum trip", event.contentDescription.toString())
            event.performClick()
            idle()
            val dialog = ShadowDialog.getLatestDialog()
            assertTrue(view, dialog.isShowing)
            val said = texts(dialog.window!!.decorView)
            val want = listOf("Museum trip", "November 12, 2026 10:00 AM - 2:30 PM", "Every 2 weeks on Thursday for 6 times", "Tentative", "North Entrance", "Two forms: blue and white", "Family")
            assertEquals("$view: $said", want, said.filter { it in want })
            // It goes with its card's view.
            c.setViewHidden(true)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
            assertFalse("$view: closed", dialog.isShowing)
        }
    }

    @Test
    fun theDetailsSayTheDatesAsHaDoes() {
        fun range(json: String) = dev.glassworks.engine.vitro.cards.CalendarEventDialog.dates(CalendarCardView.parseEvents(JSONArray("[$json]"), "calendar.a").single())
        assertEquals("November 12, 2026", range(day("x", "2026-11-12", "2026-11-13")))
        assertEquals("November 12, 2026 - November 14, 2026", range(day("x", "2026-11-12", "2026-11-15")))
        assertEquals("November 12, 2026 at 9:30 PM - November 14, 2026 at 7:15 AM",
            range("""{"summary": "x", "start": "2026-11-12T21:30:00-06:00", "end": "2026-11-14T07:15:00-06:00"}"""))
    }

    @Test
    fun recurrenceRulesReadAsRruleJsWritesThem() {
        // rrule 2.8.1's `toText` with HA's words (recurrence.ts, renderRRuleAsText); "Repeat" for a rule it has none for.
        val said = mapOf(
            "FREQ=DAILY" to "Every day",
            "FREQ=DAILY;INTERVAL=3;COUNT=1" to "Every 3 days for 1 time",
            "FREQ=WEEKLY;BYDAY=MO,TU,WE,TH,FR" to "Every weekday",
            "FREQ=WEEKLY;BYDAY=SU,MO" to "Every week on Monday, Sunday",
            "FREQ=MONTHLY;BYDAY=2TU" to "Every month on the 2 Tuesday",
            "FREQ=MONTHLY;BYDAY=-1FR" to "Every month on the last Friday",
            "FREQ=MONTHLY;BYMONTHDAY=1,15" to "Every month on the 1 and 15",
            "FREQ=YEARLY;UNTIL=20281201T000000Z" to "Every year until December 1, 2028",
            "FREQ=YEARLY;BYMONTH=3;BYMONTHDAY=8" to "Every March on the 8",
            "FREQ=WEEKLY;INTERVAL=2;BYDAY=MO,TU,WE,TH,FR" to "Every 2 weeks on weekdays",
            "FREQ=MONTHLY;BYDAY=+2TU,TH" to "Every month on Thursday and on the 2 Tuesday",
            "FREQ=MONTHLY;BYMONTHDAY=-2,3,1" to "Every month on the 1, 3 and 2 last",
            "FREQ=MONTHLY;INTERVAL=2;BYMONTH=3,6,9;BYDAY=1MO" to "Every 2 months in March, June and September on the 1 Monday",
            "FREQ=MONTHLY;BYDAY=FR;BYMONTHDAY=13" to "Every month on Friday 13",
            "FREQ=YEARLY;BYYEARDAY=100;BYWEEKNO=20" to "Every year on the 100 day in week 20",
            "INTERVAL=2" to "Every 2 years",
            "BYSETPOS=1;FREQ=MONTHLY" to "Repeat",
            "FREQ=DAILY;UNTIL=20281201T000000Z;COUNT=3" to "Repeat",
            "FREQ=FOO" to "Repeat",
            "FREQ=SECONDLY" to "Repeat",
            "NONSENSE" to "Repeat",
        )
        for ((rule, want) in said) assertEquals(rule, want, dev.glassworks.engine.vitro.cards.CalendarRecurrence.text(rule))
    }
}
