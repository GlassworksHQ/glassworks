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
import dev.glassworks.engine.vitro.cards.CalendarWeekPacking
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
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
import java.util.TimeZone

/**
 * HA's desktop calendar: a card 870 px or wider draws `ha-full-calendar` with `narrow` false (hui-calendar-card.ts:
 * 300-302), as `calendar-month-bars` does on the S1 and the tablet (an 896 px card, #1860). The device run can't see
 * it (its widest card is 672 px), so its layout rules are checked here, at 1.5x, on the corpus's fixture: the toolbar
 * on one row, each timed event its start time and title after its dot, and School holiday one bar over the 25th to
 * the 27th with Recycling pickup under it, nothing cut to "+N more". Under 870 px the card stays the narrow calendar.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1400dp-h900dp-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CalendarDesktopMonthTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val tz = TimeZone.getDefault()

    @Before
    fun zone() {
        TimeZone.setDefault(TimeZone.getTimeZone("America/Chicago"))
        HaLocale.deviceZoneChanged(null)
    }

    @After
    fun back() {
        TimeZone.setDefault(tz)
        HaLocale.deviceZoneChanged(null)
    }

    /** `calendar-month-bars`' card, [cssWidth] wide and [cssHeight] px tall, laid out in a window. */
    private fun card(cssWidth: Int, events: JSONArray = barsEvents(), cssHeight: Int = 632): CalendarCardView {
        val now = java.time.ZonedDateTime.of(2026, 11, 12, 10, 8, 0, 0, java.time.ZoneId.of("America/Chicago")).toInstant().toEpochMilli()
        val store = EntityStore()
        store.putLocal(EntityState("calendar.family", "on", mapOf("friendly_name" to "Family")))
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            subscribeWs = { _, onEvent, _ -> onEvent(JSONObject().put("events", events)); {} },
            now = { now },
        )
        val c = CalendarCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "calendar", "entities": ["calendar.family"]}""")))
        val root = FrameLayout(activity)
        root.addView(c, FrameLayout.LayoutParams((cssWidth * 1.5f).toInt(), (cssHeight * 1.5f).toInt()))
        activity.setContentView(root)
        repeat(2) { shadowOf(Looper.getMainLooper()).idle() }
        return c
    }

    /** The corpus's `calendar.family` events around 2026-11-12 10:08 in Chicago (`calendar-month-bars`). */
    private fun barsEvents() = JSONArray("""[
          {"summary": "Recycling pickup", "start": "2026-11-12", "end": "2026-11-13"},
          {"summary": "Dentist", "start": "2026-11-13T09:30:00-06:00", "end": "2026-11-13T10:15:00-06:00"},
          {"summary": "Book club", "start": "2026-11-15T19:00:00-06:00", "end": "2026-11-15T21:00:00-06:00"},
          {"summary": "Garden waste", "start": "2026-11-18", "end": "2026-11-19"},
          {"summary": "Piano lesson", "start": "2026-11-10T16:00:00-06:00", "end": "2026-11-10T17:00:00-06:00"},
          {"summary": "Boiler service", "start": "2026-11-23", "end": "2026-11-24"},
          {"summary": "School holiday", "start": "2026-11-25", "end": "2026-11-28"},
          {"summary": "Recycling pickup", "start": "2026-11-26", "end": "2026-11-27"},
          {"summary": "Window cleaner", "start": "2026-11-06T11:00:00-06:00", "end": "2026-11-06T12:00:00-06:00"}
        ]""")

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun shown(c: View, text: String): List<TextView> = all(c).filterIsInstance<TextView>().filter { it.isShown && it.text.toString() == text }

    /** [v]'s box in the card's coordinates (device px), its translation included. */
    private fun box(c: View, v: View): FloatArray {
        val a = IntArray(2).also { c.getLocationInWindow(it) }
        val b = IntArray(2).also { v.getLocationInWindow(it) }
        val x = (b[0] - a[0]).toFloat()
        val y = (b[1] - a[1]).toFloat()
        return floatArrayOf(x, y, x + v.width, y + v.height)
    }

    @Test
    fun theDesktopToolbarIsOneRow() {
        val c = card(896)
        assertTrue("an 896 px card is HA's desktop calendar", c.desktop)
        val today = shown(c, "Today").single()
        val title = shown(c, "November 2026").single()
        val t = box(c, today)
        val h = box(c, title)
        // Today, the arrows, the title and the toggle on one row, centered on it: HA's Today text is 23.47 px down, the
        // title's 17.08 (a 28.8 px line between 16.08 px margins), both centered at 31.15 px (ref s1).
        assertEquals("Today and the title on one row", (h[1] + h[3]) / 2f, (t[1] + t[3]) / 2f, 1.5f)
        assertTrue("Today before the title", t[2] < h[0])
        // The header is that one row: the weekday names start under it (HA's at 73.95 px).
        val sun = shown(c, "Sun").single()
        assertEquals(73.95f * 1.5f, box(c, sun)[1], 6f)
        // Today sits at the card's padding, with no header padding beside it (HA's text at 22 px).
        assertEquals(22f * 1.5f, t[0] + today.paddingLeft, 3f)
    }

    @Test
    fun timedEventsShowTheirTimeAndTitle() {
        val c = card(896)
        for ((time, title) in listOf("11:00 AM" to "Window cleaner", "4:00 PM" to "Piano lesson", "9:30 AM" to "Dentist", "7:00 PM" to "Book club")) {
            val tv = shown(c, time).single()
            val ttv = shown(c, title).single()
            val a = box(c, tv)
            val b = box(c, ttv)
            assertEquals("$time and $title on one line", a[1], b[1], 1.5f)
            assertTrue("$title after $time", b[0] >= a[2])
            assertTrue("$title bold", ttv.paint.typeface?.weight?.let { it >= 600 } ?: ttv.paint.isFakeBoldText)
        }
        // "7:00 PM" 20 px into Sunday the 15th (HA's 30 px from the card's edge), under the 15's day top.
        assertEquals(30f * 1.5f, box(c, shown(c, "7:00 PM").single())[0], 3f)
    }

    @Test
    fun aLongTitleIsClippedOnTheTimesLine() {
        // A title far wider than its 125 px day (Friday the 13th): FullCalendar's list-item event keeps the time and the
        // title on one `white-space: nowrap` line, the title shrinking first (flex-shrink 100 to the time's 1) and
        // clipped at its box, never wrapped.
        val long = "Quarterly boiler service and chimney sweep"
        val c = card(896, JSONArray("""[{"summary": "$long", "start": "2026-11-13T16:00:00-06:00", "end": "2026-11-13T17:00:00-06:00"}]"""))
        val time = shown(c, "4:00 PM").single()
        val title = shown(c, long).single()
        assertEquals("the time on one line", 1, time.layout.lineCount)
        assertEquals("the title on one line", 1, title.layout.lineCount)
        val t = box(c, time)
        val h = box(c, title)
        assertEquals("time and title on one line", t[1], h[1], 1f)
        assertTrue("the title after the time", h[0] >= t[2])
        // The time whole: its box holds its text (the 1 : 100 shrink takes a fraction of a px from it at most).
        assertTrue("the time whole", time.width >= time.paint.measureText("4:00 PM") - 1.5f)
        // The title partly shown: some of it in its box, the rest past it, clipped where its box ends, 3 px before the
        // day's: the event is the day less its 2 px margins, and the title's box ends at its 1 px of padding.
        assertTrue("some of the title shows", title.width > 10f * 1.5f)
        assertTrue("the title runs past its box", title.layout.getLineWidth(0) > title.width)
        val event = box(c, title.parent as View)
        // The grid inside the card's two 1 device px borders and 8 px of padding each side.
        val day = CalendarCardView.cellCss(896 * 3 / 2 - 2 - 2 * 12, 1.5f, 7)
        assertEquals("the event is its day less 2 px each side", (day - 4f) * 1.5f, event[2] - event[0], 2f)
        assertEquals("the title's box ends at the event's padding", event[2] - 1.5f, h[2], 1.5f)
    }

    @Test
    fun aMultiDayEventIsOneBarAcrossItsDays() {
        val c = card(896)
        val holiday = shown(c, "School holiday").single()
        val recycling = shown(c, "Recycling pickup")
        assertEquals("both Recycling pickups show", 2, recycling.size)
        val h = box(c, holiday)
        // HA's bar runs from the 25th to the 27th: 3 days and their 2 lines, less its 2 px margins (ref: its text at
        // 389.84 px, the next day's at 515.13 px, 125.28 px a day).
        assertEquals(3 * 125.28f * 1.5f - 4f * 1.5f, h[2] - h[0] + holiday.paddingLeft, 6f)
        // Recycling pickup on the 26th goes under it (HA's text 24.19 px lower).
        val under = recycling.maxBy { box(c, it)[1] }
        assertEquals(24.19f * 1.5f, box(c, under)[1] - h[1], 2f)
        assertTrue("nothing cut to +N more", all(c).filterIsInstance<TextView>().none { it.isShown && it.text.startsWith("+") })
    }

    @Test
    fun underEightHundredSeventyPxItStaysTheNarrowCalendar() {
        val c = card(869)
        assertFalse(c.desktop)
        assertTrue("no time text under 870 px", shown(c, "11:00 AM").isEmpty())
        val t = box(c, shown(c, "Today").single())
        val h = box(c, shown(c, "November 2026").single())
        assertTrue("the narrow toolbar: Today under the title", t[1] >= h[3])
        assertTrue(card(870).desktop)
    }

    @Test
    fun aDesktopCardFillsTheGapAnEarlierBarLeft() {
        // Monday-Tuesday, then Tuesday-Wednesday under it, then Wednesday alone: FullCalendar's order isn't strict on a
        // desktop card, so Wednesday's event takes the free first level, level with the first bar (HA's narrow month
        // would put it under the second).
        val c = card(896, JSONArray("""[
          {"summary": "Aa", "start": "2026-11-16", "end": "2026-11-18"},
          {"summary": "Bb", "start": "2026-11-17", "end": "2026-11-19"},
          {"summary": "Cc", "start": "2026-11-18", "end": "2026-11-19"}
        ]"""))
        val a = box(c, shown(c, "Aa").single())
        val b = box(c, shown(c, "Bb").single())
        val cc = box(c, shown(c, "Cc").single())
        assertEquals(a[1], cc[1], 1f)
        assertTrue("the second bar under the first", b[1] > a[1] + 20f)
    }

    @Test
    fun theDesktopOrderFillsAGapTheNarrowOneLeaves() {
        // A over days 0-1, B over 1-2 (under A), C on day 2 alone: strict, it goes under B; not strict, level 0.
        fun levels(strict: Boolean): List<Int> {
            val taken = List(3) { HashSet<Int>() }
            return listOf(0 to 1, 1 to 2, 2 to 2).map { (f, t) -> CalendarWeekPacking.placeLevel(taken, f, t, strict) }
        }
        assertEquals(listOf(0, 1, 2), levels(strict = true))
        assertEquals(listOf(0, 1, 0), levels(strict = false))
    }

    @Test
    fun aMultiDayEventHiddenBehindMoreMovesUpOnLaterDays() {
        // #3475: Alpha and Beta span Sun-Mon (Nov 15-16), pushing Mon-Wed "Trip" (Nov 16-18) to level 2.
        // At cssHeight = 590 each week fits 1 event + "+N more" (not 2 events), so Sun shows Alpha + "+1 more" and
        // Mon shows Alpha + "+2 more". On Tue-Wed levels 0..1 are free, so Trip must slice and move up to level 0
        // with no "+1 more" on Tue or Wed.
        val events = JSONArray("""[
          {"summary": "Alpha", "start": "2026-11-15", "end": "2026-11-17"},
          {"summary": "Beta", "start": "2026-11-15", "end": "2026-11-17"},
          {"summary": "Trip", "start": "2026-11-16", "end": "2026-11-19"}
        ]""")
        val c = card(896, events, cssHeight = 590)
        val alpha = shown(c, "Alpha").single()
        val trip = shown(c, "Trip")
        assertEquals("Trip appears on Tuesday-Wednesday", 1, trip.size)
        val a = box(c, alpha)
        val t = box(c, trip.single())
        assertEquals("Trip moved up to Alpha's level (level 0)", a[1], t[1], 1.5f)
        assertTrue("Trip starts past Monday", t[0] > a[2])
        val mores = all(c).filterIsInstance<TextView>().filter { it.isShown && it.tag == "more" }.map { it.text.toString() }
        assertEquals("only Sunday and Monday have +N more links", listOf("+1 more", "+2 more"), mores)
    }

    @Test
    fun aSplitMultiDayBarDrawsEachPieceAtItsOwnLevelOpensTheEventAndAddsNoViewsOnRemeasure() {
        // Mirrors oracle week `bar-split-across-two-levels` (#3475): Block spans Sun-Wed (Nov 15-18) at level 0,
        // SplitBar spans Mon-Sat (Nov 16-21), and Crowd1/Crowd2 crowd Wed (Nov 18). At cssHeight = 660 (room ~60 px:
        // fits 2 bars or 1 bar + "+N more", not 2 bars + "+N more"), Wed's "+3 more" cuts SplitBar into two visible
        // pieces at DIFFERENT levels: Mon-Tue at level 1 (under Block) and Thu-Sat at level 0 (aligned with Block).
        val events = JSONArray("""[
          {"summary": "Block", "start": "2026-11-15", "end": "2026-11-19"},
          {"summary": "SplitBar", "start": "2026-11-16", "end": "2026-11-22"},
          {"summary": "Crowd1", "start": "2026-11-18", "end": "2026-11-19"},
          {"summary": "Crowd2", "start": "2026-11-18", "end": "2026-11-19"}
        ]""")
        val c = card(896, events, cssHeight = 660)
        val block = box(c, shown(c, "Block").single())
        val pieces = shown(c, "SplitBar").sortedBy { box(c, it)[0] }
        assertEquals("SplitBar renders two visible pieces", 2, pieces.size)
        val leftPiece = box(c, pieces[0])
        val rightPiece = box(c, pieces[1])
        assertEquals("Mon-Tue piece sits at level 1 under Block", block[1] + 24.19f * 1.5f, leftPiece[1], 1.5f)
        assertEquals("Thu-Sat piece moves up to level 0 aligned with Block", block[1], rightPiece[1], 1.5f)
        assertTrue("gap between pieces on crowded Wednesday", rightPiece[0] > leftPiece[2] + 100f)
        val mores = all(c).filterIsInstance<TextView>().filter { it.isShown && it.tag == "more" }.map { it.text.toString() }
        assertEquals("only Wednesday has +3 more", listOf("+3 more"), mores)

        // Clicking each piece opens CalendarEventDialog for SplitBar.
        for ((idx, piece) in pieces.withIndex()) {
            piece.performClick()
            shadowOf(Looper.getMainLooper()).idle()
            val dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog()
            assertTrue("piece $idx opens event details dialog", dialog != null && dialog.isShowing)
            val texts = all(dialog!!.window!!.decorView).filterIsInstance<TextView>().map { it.text.toString() }
            assertTrue("piece $idx dialog shows SplitBar (got $texts)", "SplitBar" in texts)
            dialog.dismiss()
            shadowOf(Looper.getMainLooper()).idle()
        }

        // A second measure + layout pass (and a resize and back) adds zero views to the card.
        val beforeCount = all(c).size
        val wSpec = View.MeasureSpec.makeMeasureSpec(c.width, View.MeasureSpec.EXACTLY)
        val hSpec = View.MeasureSpec.makeMeasureSpec(c.height, View.MeasureSpec.EXACTLY)
        c.measure(wSpec, View.MeasureSpec.makeMeasureSpec((590 * 1.5f).toInt(), View.MeasureSpec.EXACTLY))
        c.layout(c.left, c.top, c.right, c.top + (590 * 1.5f).toInt())
        c.measure(wSpec, hSpec)
        c.layout(c.left, c.top, c.right, c.bottom)
        assertEquals("remeasuring adds no views", beforeCount, all(c).size)
    }
}
