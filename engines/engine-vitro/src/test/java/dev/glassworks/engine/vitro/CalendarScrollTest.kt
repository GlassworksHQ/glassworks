/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import dev.glassworks.engine.vitro.cards.CalendarCardView
import dev.glassworks.engine.vitro.cards.MonthScroll
import dev.glassworks.engine.vitro.cards.MonthScroll.Window.FINAL
import dev.glassworks.engine.vitro.cards.MonthScroll.Window.NARROW_NAMES
import dev.glassworks.engine.vitro.cards.MonthScroll.Window.WIDE_HEADER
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
 * Where the month grid's weeks stop scrolling, as GeckoView left HA's card on the API 29 emulator (2026-12-02,
 * docs/research/vitro-device-parity.md, "The calendar's scroll"): the device run's `s-calendar-title-living-room` and
 * `s-calendar-base` at their four widths, 376 px tall, today the 12th (the week of the 8th, the grid's second).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CalendarScrollTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val tz = TimeZone.getDefault()
    private val now = 1_794_500_880_000L // the parity fake's instant, 2026-11-12

    @Before
    fun zone() {
        TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"))
        dev.glassworks.engine.vitro.data.HaLocale.deviceZoneChanged(null)
    }

    @After
    fun back() {
        TimeZone.setDefault(tz)
        dev.glassworks.engine.vitro.data.HaLocale.deviceZoneChanged(null)
    }

    private fun card(title: String?): CalendarCardView {
        val store = EntityStore()
        store.putLocal(EntityState("calendar.family", "on", mapOf("friendly_name" to "Family")))
        val events = JSONArray("""[
            {"start": "2026-11-12", "end": "2026-11-13", "summary": "Recycling pickup"},
            {"start": "2026-11-13T09:30:00-08:00", "end": "2026-11-13T10:15:00-08:00", "summary": "Dentist"},
            {"start": "2026-11-18", "end": "2026-11-19", "summary": "Garden waste"}
        ]""")
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            subscribeWs = { _, onEvent, _ -> onEvent(JSONObject().put("events", events)); {} },
            now = { now },
        )
        val config = JSONObject().put("type", "calendar").put("entities", JSONArray().put("calendar.family"))
        title?.let { config.put("title", it) }
        return CalendarCardView(ctx, LovelaceParser.parseCard(config))
    }

    private fun laidOut(title: String?, w: Int, hold: MonthScroll.Window? = null): CalendarCardView {
        val c = card(title)
        activity.setContentView(c)
        val dp = activity.resources.displayMetrics.density
        // The window lays the card out at its own size when the looper runs: the card's own measure comes last.
        fun lay() {
            c.measure(View.MeasureSpec.makeMeasureSpec((w * dp).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec((376 * dp).toInt(), View.MeasureSpec.EXACTLY))
            c.layout(0, 0, c.measuredWidth, c.measuredHeight)
        }
        lay()
        shadowOf(Looper.getMainLooper()).idle()
        lay()
        if (hold != null) {
            c.monthScrollHold = hold
            lay()
        }
        return c
    }

    private fun scrollAt(title: String?, w: Int): Float = laidOut(title, w).monthScrollCss

    private fun assertOutcomes(expect: Map<MonthScroll.Window, Float>, c: CalendarCardView) {
        assertEquals(expect.keys, c.monthScrollOutcomes.keys)
        for ((k, v) in expect) assertEquals("$k", v, c.monthScrollOutcomes.getValue(k), 0.35f)
    }

    @Test
    fun aTitledMonthStopsWhereTheWideHeadersWindowClampedIt() {
        // HA's wide header wraps "November 2026" on two lines at 150 and 324 px (97.77 px), and the weeks (210.33 px
        // at their least height) already overflow its 207.17 px window: FullCalendar scrolls to today's week, 31.87,
        // clamped to 3.17, and the narrow header's switch changes no row, so the scroll stays there.
        assertEquals(3.17f, scrollAt("Living Room", 324), 0.35f)
        // At 150 px GeckoView ended there in 3 runs of 5 and on today's week (31.87) in 2: HA's switch races its title's
        // row there. Vitro takes the outcome its rule gives, the more common one.
        assertEquals(3.17f, scrollAt("Living Room", 150), 0.35f)
        // At 498 and 672 px the wide header is one line (68.97 px): the rows stretch to fill its window, shrink at the
        // switch, and the scroll goes to today's week clamped to the narrow window, 210.33 - 198.97 and - 195.6.
        assertEquals(11.37f, scrollAt("Living Room", 498), 0.35f)
        assertEquals(14.73f, scrollAt("Living Room", 672), 0.35f)
    }

    @Test
    fun anUntitledMonthScrollsToTodaysWeekWhenItScrolls() {
        // No title: the weeks overflow only the narrow window at 150 px (178 px), and the scroll is today's week's top
        // and the line above it, 30.87 + 1. At the wider widths nothing scrolls.
        assertEquals(31.87f, scrollAt(null, 150), 0.35f)
        assertEquals(0f, scrollAt(null, 324), 0f)
        assertEquals(0f, scrollAt(null, 672), 0f)
    }

    @Test
    fun aTitledMonthKnowsFullCalendarsOtherOutcomes() {
        // HA's page ends the titled month at either of these from run to run (#1453; run 47303335908's web dumps: 11.37
        // at 324 px, 31.87 at 150, 11.37 at 672), and the device run draws Vitro at the one HA's shows.
        assertOutcomes(mapOf(WIDE_HEADER to 3.17f, FINAL to 31.87f), laidOut("Living Room", 150))
        assertOutcomes(mapOf(WIDE_HEADER to 3.17f, FINAL to 11.37f), laidOut("Living Room", 324))
        assertOutcomes(mapOf(FINAL to 11.37f), laidOut("Living Room", 498))
        assertOutcomes(mapOf(FINAL to 14.73f, NARROW_NAMES to 11.37f), laidOut("Living Room", 672))
        // The untitled month has one place to end at every width.
        assertOutcomes(mapOf(FINAL to 31.87f), laidOut(null, 150))
        assertOutcomes(mapOf(FINAL to 0f), laidOut(null, 672))
    }

    @Test
    fun aHeldOutcomeDrawsTheGridThere() {
        val c = laidOut("Living Room", 324, hold = FINAL)
        assertEquals(FINAL, c.monthScrollWindow)
        assertEquals(11.37f, c.monthScrollCss, 0.35f)
        assertEquals(NARROW_NAMES, laidOut("Living Room", 672, hold = NARROW_NAMES).monthScrollWindow)
        assertEquals(11.37f, laidOut("Living Room", 672, hold = NARROW_NAMES).monthScrollCss, 0.35f)
        // A hold the grid has no such outcome for leaves it on its own rule.
        val d = laidOut("Living Room", 498, hold = WIDE_HEADER)
        assertEquals(FINAL, d.monthScrollWindow)
        assertEquals(11.37f, d.monthScrollCss, 0.35f)
    }
}
