/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CalendarCardView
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.TimeZone

/** HA 2026's calendar card: the ranges it subscribes to, the month grid's overflow, the list and the toggle. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CalendarCardTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val tz = TimeZone.getDefault()
    private val now = 1_795_543_680_000L // 2026-11-24 10:08 in Los Angeles
    private val asked = ArrayList<JSONObject>()

    @Before
    fun zone() {
        TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"))
        dev.glassworks.engine.vitro.data.HaLocale.deviceZoneChanged(null) // as the device's broadcast says it
    }

    @After
    fun back() {
        TimeZone.setDefault(tz)
        dev.glassworks.engine.vitro.data.HaLocale.deviceZoneChanged(null)
    }

    private fun card(config: String, at: Long = now, version: String = "2026.12.4", registry: JSONObject? = null): CalendarCardView {
        val store = EntityStore()
        store.putLocal(EntityState("calendar.maintenance", "off", mapOf("friendly_name" to "Maintenance")))
        val events = JSONArray("""[
            {"start": "2026-11-26", "end": "2026-11-27", "summary": "Pre Filter Clean"},
            {"start": "2026-11-24", "end": "2026-11-25", "summary": "Oil Boards"}
        ]""")
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            subscribeWs = { msg, onEvent, _ ->
                asked += msg
                if (msg.optString("type") == "config/entity_registry/subscribe_entries") onEvent(requireNotNull(registry))
                else onEvent(JSONObject().put("events", events))
                ({ })
            },
            now = { at }, haConfig = { JSONObject().put("version", version) },
            callWs = { _, done -> done(registry != null, registry, null) },
        )
        return CalendarCardView(ctx, LovelaceParser.parseCard(JSONObject(config)))
    }

    /** `MIN_WHITE_TEXT_CONTRAST`: these two of HA's own colors are the ones that change. */
    @Test
    fun textOnMidToneEventsIsWhiteFromJanuary() {
        val black = android.graphics.Color.BLACK
        val white = android.graphics.Color.WHITE
        for ((color, before, after) in listOf(
            Triple("#9c6b4e", black, white), Triple("#d84f3e", black, white),
            Triple("#4269d0", white, white), Triple("#f4bd4a", black, black), Triple("#ff725c", black, black),
        )) for ((version, want) in listOf("2026.12.4" to before, "2027.1.0" to after)) {
            val entry = JSONObject("""{"calendar.maintenance": {"options": {"calendar": {"color": "$color"}}}}""")
            val c = card("""{"type": "calendar", "entities": ["calendar.maintenance"]}""", version = version, registry = entry)
            show(c, w = 900, h = 700)
            val event = all(c).filterIsInstance<TextView>().first { it.isShown && it.text.toString() == "Oil Boards" }
            assertEquals("$color on $version", want, event.currentTextColor)
        }
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun texts(v: View) = all(v).filterIsInstance<TextView>().filter { it.visibility == View.VISIBLE }.map { it.text.toString() }

    private fun show(c: View, w: Int = 500, h: Int = 376) {
        activity.setContentView(c)
        val dp = activity.resources.displayMetrics.density
        c.measure(View.MeasureSpec.makeMeasureSpec((w * dp).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec((h * dp).toInt(), View.MeasureSpec.EXACTLY))
        c.layout(0, 0, c.measuredWidth, c.measuredHeight)
        shadowOf(Looper.getMainLooper()).idle()
        c.measure(View.MeasureSpec.makeMeasureSpec((w * dp).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec((h * dp).toInt(), View.MeasureSpec.EXACTLY))
        c.layout(0, 0, c.measuredWidth, c.measuredHeight)
    }

    @Test fun aWeekAcrossDecemberStillShowsNovemberWithTheUsersFirstWeekday() {
        val previous = HaLocale.current
        try {
            for ((first, start, end) in listOf(
                Triple("sunday", "2026-11-01T07:00:00.000Z", "2026-12-13T08:00:00.000Z"),
                Triple("monday", "2026-10-26T07:00:00.000Z", "2026-12-07T08:00:00.000Z"),
            )) {
                HaLocale.set(previous.copy(firstWeekday = first), notify = false)
                val c = card("""{"type":"calendar","entities":["calendar.maintenance"],"initial_view":"dayGridWeek"}""", now + 6 * 86_400_000L)
                show(c)
                assertTrue("November 2026" in texts(c))
                assertEquals(first, start, asked.last().getString("start"))
                assertEquals(first, end, asked.last().getString("end"))
            }
        } finally {
            HaLocale.set(previous, notify = false)
        }
    }

    @Test
    fun theMonthAsksHasRangeAndOverflowsShortDaysIntoMoreLinks() {
        val c = card("""{"type": "calendar", "entities": ["calendar.maintenance"]}""")
        show(c)
        val msg = asked.last()
        assertEquals("calendar/event/subscribe", msg.getString("type"))
        assertEquals("calendar.maintenance", msg.getString("entity_id"))
        assertEquals("2026-11-01T07:00:00.000Z", msg.getString("start"))
        assertEquals("2026-12-13T08:00:00.000Z", msg.getString("end"))
        val shown = texts(c)
        assertTrue(shown.toString(), "November 2026" in shown)
        // 6 weeks: November's 30 days and 12 of December's; the 376 px card's rows are too short for an event.
        assertEquals(2, shown.count { it == "+1 more" })
        assertTrue(shown.none { it == "Oil Boards" })
    }

    @Test
    fun aMoreLinkTellsTheDeviceRunItsCssLine() {
        // The "+N" says its CSS line to the device run's dump: 11 px text on a 12 px line when the month is narrow, 16 px
        // wide (CalendarCardView.moreLinkTop's lines). Its own layout line is the font's, so the link says the CSS one
        // (CssLineHeight). Both lines are over 0.9 of the font size, so the dump keeps the glyph box, as the web probe
        // does (RunBoxTest).
        val dp = activity.resources.displayMetrics.density
        for ((w, line) in listOf(700 to 16f, 500 to 12f, 324 to 12f)) {
            val c = card("""{"type": "calendar", "entities": ["calendar.maintenance"]}""")
            show(c, w = w)
            val links = all(c).filter { it.tag == "more" && it.visibility == View.VISIBLE }
            assertTrue("$w: ${texts(c)}", links.isNotEmpty())
            for (l in links) assertEquals("$w", line * dp, (l as dev.glassworks.engine.vitro.ui.CssLineHeight).cssLineHeightPx, 0.001f)
        }
    }

    @Test
    fun theListShowsSevenDaysFromTodayByDay() {
        val c = card("""{"type": "calendar", "entities": ["calendar.maintenance"], "initial_view": "listWeek"}""")
        show(c)
        assertEquals("2026-11-24T08:00:00.000Z", asked.last().getString("start"))
        assertEquals("2026-12-01T08:00:00.000Z", asked.last().getString("end"))
        val shown = texts(c)
        assertTrue(shown.toString(), shown.containsAll(listOf("Nov 24 – 30, 2026", "Tuesday", "November 24, 2026", "All-day", "Oil Boards", "Thursday", "Pre Filter Clean")))
        assertTrue(shown.indexOf("Oil Boards") < shown.indexOf("Pre Filter Clean"))
    }

    @Test
    fun theListsOwnWordsFollowTheProfileLanguage() {
        dev.glassworks.engine.vitro.data.HaLocale.set(dev.glassworks.engine.vitro.data.FrontendLocale(language = "de"), notify = false)
        try {
            val c = card("""{"type": "calendar", "entities": ["calendar.maintenance"], "initial_view": "listWeek"}""")
            show(c)
            val shown = texts(c)
            assertTrue(shown.toString(), shown.count { it == "Ganztägig" } == 2 && "All-day" !in shown)
            // The week after has no events: FullCalendar's German empty list.
            all(c).first { it.contentDescription == "Next" }.performClick()
            show(c)
            assertTrue(texts(c).toString(), "Keine Ereignisse anzuzeigen" in texts(c))
        } finally {
            dev.glassworks.engine.vitro.data.HaLocale.reset()
        }
    }

    @Test
    fun theToggleAndNextMoveTheView() {
        val c = card("""{"type": "calendar", "entities": ["calendar.maintenance"]}""")
        show(c)
        all(c).first { it.contentDescription == "List (7 days)" }.performClick()
        show(c)
        assertTrue(texts(c).contains("Nov 24 – 30, 2026"))
        assertEquals("2026-11-24T08:00:00.000Z", asked.last().getString("start"))
        all(c).first { it.contentDescription == "Next" }.performClick()
        show(c)
        assertTrue(texts(c).contains("Dec 1 – 7, 2026"))
        assertEquals("2026-12-01T08:00:00.000Z", asked.last().getString("start"))
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun aMonthEventsTitleIsClippedWithNoMarker() {
        // FullCalendar 7.1.5's classic theme: a day grid event's title is `white-space: nowrap; overflow: hidden` with
        // no `text-overflow` (themes/classic/index.js:114), so GeckoView clips it at its box, through a glyph.
        val c = card("""{"type": "calendar", "entities": ["calendar.maintenance"]}""")
        show(c)
        val event = all(c).filterIsInstance<dev.glassworks.engine.vitro.ui.GeckoCutText>().single { it.text.toString() == "Pre Filter Clean" }
        assertTrue(event.clip)
        event.measure(View.MeasureSpec.makeMeasureSpec(40, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(30, View.MeasureSpec.EXACTLY))
        event.layout(0, 0, 40, 30)
        assertEquals("the whole title on one line, no …", "Pre Filter Clean", event.layout.text.toString())
        assertEquals(0, event.layout.getEllipsisCount(0))
        assertTrue(event.layout.getLineWidth(0) > 40)
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun theTitleStaysOnOneLineAndRunsPastANarrowCard() {
        // `.header`: `white-space: nowrap` and no `overflow` (hui-calendar-card.ts:322-332): ha-card cuts it, unwrapped.
        val c = card("""{"type": "calendar", "entities": ["calendar.maintenance"], "title": "Living Room Downstairs"}""")
        show(c, w = 150)
        val title = all(c).filterIsInstance<TextView>().single { it.text.toString() == "Living Room Downstairs" }
        assertEquals(1, title.lineCount)
        assertTrue("${title.width} px against the card's ${c.width}", title.width > c.width)
        val dp = activity.resources.displayMetrics.density
        // 24 px on --ha-line-height-condensed (1.2), under 16 px.
        assertEquals((28.8f * dp).toDouble(), title.height.toDouble(), 1.0)
        assertEquals((16 * dp).toDouble(), title.top.toDouble(), 1.0)
    }

    @Test
    fun aBarSitsInItsDayAsFullCalendarSizesTheDays() {
        // A 500 px card's grid is 484 px: its box's 1 px border on each side, then seven days of one inner width, each
        // after the first behind a 1 px line (computeSpanWidth), (484 - 2 - 6) / 7 = 68 px. Narrow days (68 <= 80): a
        // rounded start and end 1 px in, so Thursday the 26th's all-day event is 66 px from 1 + 4 * 69 + 1.
        val c = card("""{"type": "calendar", "entities": ["calendar.maintenance"]}""")
        show(c, h = 632)
        val dp = activity.resources.displayMetrics.density
        val bar = all(c).filterIsInstance<dev.glassworks.engine.vitro.ui.GeckoCutText>().single { it.text.toString() == "Pre Filter Clean" }
        assertEquals(View.VISIBLE, bar.visibility)
        assertEquals((278 * dp).toDouble(), bar.left.toDouble(), 1.0)
        assertEquals((66 * dp).toDouble(), bar.width.toDouble(), 1.0)
    }

    /** Seven columns need 8 CSS px for the box's border and the six lines between days; under it a day is 0 wide, not negative. */
    @Test
    fun aGridUnderEightDpGivesItsDaysNoWidthNotANegativeOne() {
        assertEquals(68f, CalendarCardView.cellCss(484, 1f, 7), 0.001f)
        assertEquals(0f, CalendarCardView.cellCss(8, 1f, 7), 0.001f)
        assertEquals(0f, CalendarCardView.cellCss(4, 1f, 7), 0f)
        assertEquals(0f, CalendarCardView.cellCss(6, 1.5f, 7), 0f) // 4 CSS px at 1.5x
        assertEquals(0f, CalendarCardView.cellCss(1, 1f, 1), 0f)
        // And the card itself lays out at 4 dp with no day or name of negative size.
        val c = card("""{"type": "calendar", "entities": ["calendar.maintenance"]}""")
        show(c, w = 4)
        assertTrue(all(c).all { it.width >= 0 && it.height >= 0 && it.measuredWidth >= 0 })
    }
}
