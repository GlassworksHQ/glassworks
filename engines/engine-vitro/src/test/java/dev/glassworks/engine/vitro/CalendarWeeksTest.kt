/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.CalendarCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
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
import java.util.TimeZone

/**
 * The month's weeks as FullCalendar sizes them in GeckoView at 1.5x, from the web probe's rows in the device run
 * (2026-12-02, `s-calendar-base` and `s-calendar-title-living-room`, the corpus's fixture on Thursday 12 November):
 * GeckoView draws each 1 px line one device px (0.667 CSS px), and FullCalendar's weeks share the body with those lines.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CalendarWeeksTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val tz = TimeZone.getDefault()
    private val line = 1f / 1.5f

    @Before
    fun zone() {
        TimeZone.setDefault(TimeZone.getTimeZone("America/Chicago"))
        dev.glassworks.engine.vitro.data.HaLocale.deviceZoneChanged(null)
    }

    @After
    fun back() {
        TimeZone.setDefault(tz)
        dev.glassworks.engine.vitro.data.HaLocale.deviceZoneChanged(null)
    }

    /** The corpus's `calendar.family` events around 2026-11-12 10:08 in Chicago. */
    private fun card(): CalendarCardView {
        val now = java.time.ZonedDateTime.of(2026, 11, 12, 10, 8, 0, 0, java.time.ZoneId.of("America/Chicago")).toInstant().toEpochMilli()
        val events = JSONArray("""[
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
        return CalendarCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "calendar", "entities": ["calendar.family"]}""")))
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private class Weeks(val tops: FloatArray, val heights: FloatArray, val scroll: Float, val gridCss: Float, val headerCss: Float)

    /** The texts of the card [cssWidth] by 632 px (ten rows of a section), as `calendar-month-bars` shows it. */
    private fun tenRows(cssWidth: Int): List<String> {
        val c = card()
        activity.setContentView(c)
        repeat(2) {
            c.measure(View.MeasureSpec.makeMeasureSpec((cssWidth * 1.5f).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(948, View.MeasureSpec.EXACTLY))
            c.layout(0, 0, c.measuredWidth, c.measuredHeight)
            if (it == 0) shadowOf(Looper.getMainLooper()).idle()
        }
        return all(c).filterIsInstance<android.widget.TextView>().filter { it.isShown }.map { it.text.toString() }
    }

    /**
     * A week's events have its height less its day top, 1 px and its own bottom line (FullCalendar's `computeFgDims`: the
     * shortest day's `main` box). At 672 px a week of `calendar-month-bars` is 82.85 px with its events 34.2 px down:
     * 46.98 px, and Thursday's two take 47.07, so HA hides both behind "+2 more". With the line counted in (47.65) they
     * fit. At 324 px they take 43.87 of 47.53.
     */
    @Test
    fun aWeeksBottomLineIsntRoomForItsEvents() {
        val wide = tenRows(672)
        assertEquals(wide.toString(), listOf("+2 more"), wide.filter { it.startsWith("+") })
        assertEquals("November 12's only", 1, wide.count { it == "Recycling pickup" })
        val narrow = tenRows(324)
        assertEquals(narrow.toString(), emptyList<String>(), narrow.filter { it.startsWith("+") })
        assertEquals(2, narrow.count { it == "Recycling pickup" })
    }

    /** The card [cssWidth] wide, its month grid measured [gridPx] device px tall (HA's grid at that width). */
    private fun weeks(cssWidth: Int, gridPx: Int): Weeks {
        val c = card()
        activity.setContentView(c)
        repeat(2) {
            c.measure(View.MeasureSpec.makeMeasureSpec((cssWidth * 1.5f).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(564, View.MeasureSpec.EXACTLY))
            c.layout(0, 0, c.measuredWidth, c.measuredHeight)
            shadowOf(Looper.getMainLooper()).idle()
        }
        val grid = all(c).first { it.javaClass.simpleName == "MonthGrid" }
        // The grid at the card's width, inside its two 1 device px borders and 8 px of padding each side: the looper's
        // layout above leaves it at the test window's width when the card is wider than the window (672 px), and the
        // scroll then reads the wide header at that width (two lines, not one).
        val gridW = (cssWidth * 1.5f).toInt() - 2 - 2 * 12
        val gridH = gridPx
        grid.measure(View.MeasureSpec.makeMeasureSpec(gridW, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(gridH, View.MeasureSpec.EXACTLY))
        grid.layout(grid.left, grid.top, grid.left + grid.measuredWidth, grid.top + gridH)
        fun f(n: String) = grid.javaClass.getDeclaredField(n).apply { isAccessible = true }.get(grid)
        // The grid's exact height: from its exact top (a fraction off its view's, the header's unrounded height) down.
        return Weeks(f("rowTops") as FloatArray, f("rowHs") as FloatArray, f("scrollCss") as Float, (gridH - f("shift") as Float) / 1.5f, f("headerCss") as Float)
    }

    @Test
    fun weeksShareTheBodyWithGeckoViewsLines() {
        // HA's w324 body is 243.78 px, its weeks 40.733 and 40.75 apart by turns: (243.78 + 0.667) / 6. A 1 CSS px line gave 40.789.
        val w = weeks(324, 391)
        val body = w.gridCss - 2 * line - w.headerCss
        val week = (body + line) / 6
        for (k in 0 until 5) assertEquals("week $k", week, w.heights[k], 0.001f)
        assertEquals(week - line, w.heights[5], 0.001f)
        for (k in 0 until 6) assertEquals("week $k's top", k * week, w.tops[k], 0.001f)
        assertEquals(0f, w.scroll)
    }

    @Test
    fun weeksThatDontFitKeepHasMinimumsAndScrollToTodaysWeekPlusOne() {
        // A month that doesn't fit: each week its day top, 1 px and its line, as HA's rows measure: 30.867 (the first,
        // with no 5 px over its numbers), 36.667 (today's 26 px disc), 35.867, and the last 35.2 (no line).
        // The 150 px card's grid in a 376 px card (292 px, HA's 178 px window): short of the weeks, and the wide header's
        // window holds them, so FullCalendar's scroll to today's week stands (CalendarScrollTest). A grid shorter than
        // the wide window too (226 px) stays where that window clamped it, as GeckoView does under a title.
        val w = weeks(150, 292)
        val heights = floatArrayOf(30.867f, 36.667f, 35.867f, 35.867f, 35.867f, 35.2f)
        for (k in 0 until 6) assertEquals("week $k", heights[k], w.heights[k], 0.001f)
        // FullCalendar's updateScrollY: today's week's top, plus 1 (HA's 31.867 at w150 when it scrolls there).
        assertEquals(30.867f + 1f, w.scroll, 0.001f)
        // A body too short to scroll that far stops at the end: HA's 14.733 px at w672 (a 195.6 px body, 210.333 of weeks).
        val short = weeks(672, 319)
        val body = short.gridCss - 2 * line - short.headerCss
        assertEquals(210.333f - body, short.scroll, 0.002f)
    }
}
