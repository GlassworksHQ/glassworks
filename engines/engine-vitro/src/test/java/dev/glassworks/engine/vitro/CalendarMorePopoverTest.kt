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
import android.widget.PopupWindow
import android.widget.TextView
import android.graphics.Rect
import dev.glassworks.engine.vitro.cards.CalendarCardView
import dev.glassworks.engine.vitro.cards.CalendarMorePopover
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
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
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.TimeZone

/** Calendar "+N more" popover behavior (#3478). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1400dp-h900dp-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CalendarMorePopoverTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val tz = TimeZone.getDefault()
    private val now = ZonedDateTime.of(2026, 11, 12, 10, 8, 0, 0, ZoneId.of("America/Chicago")).toInstant().toEpochMilli()

    @Before
    fun setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone("America/Chicago"))
        HaLocale.deviceZoneChanged(null)
    }

    @After
    fun tearDown() {
        shadowOf(activity.application).latestPopupWindow?.dismiss()
        ShadowDialog.getLatestDialog()?.dismiss()
        TimeZone.setDefault(tz)
        HaLocale.deviceZoneChanged(null)
        HaLocale.reset()
    }

    private var pushEvents: ((String) -> Unit)? = null

    private fun card(
        view: String,
        cssWidth: Int,
        events: String,
        cssHeight: Int = 376,
    ): CalendarCardView {
        val store = EntityStore()
        store.putLocal(EntityState("calendar.family", "on", mapOf("friendly_name" to "Family")))
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            subscribeWs = { msg, onEvent, _ ->
                if (msg.optString("type") == "calendar/event/subscribe") {
                    pushEvents = { json -> onEvent(JSONObject().put("events", JSONArray(json))); idle() }
                    onEvent(JSONObject().put("events", JSONArray(events)))
                }
                {}
            },
            now = { now },
        )
        val c = CalendarCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "calendar", "entities": ["calendar.family"], "initial_view": "$view"}""")))
        val root = FrameLayout(activity)
        root.addView(c, FrameLayout.LayoutParams((cssWidth * 1.5f).toInt(), (cssHeight * 1.5f).toInt()))
        activity.setContentView(root)
        idle()
        return c
    }

    private fun idle() = repeat(3) { shadowOf(Looper.getMainLooper()).idle() }

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun texts(v: View) = all(v).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }

    private fun latestPopup(): PopupWindow? = shadowOf(activity.application).latestPopupWindow

    private fun moreLink(c: View): TextView =
        all(c).filterIsInstance<TextView>().first { it.isShown && it.tag == "more" }

    @Test
    fun monthMoreLinkOpensPopoverWithAllEventsWithoutLeavingMonthView() {
        val events = """[
            {"summary": "All-day kickoff", "start": "2026-11-12", "end": "2026-11-13"},
            {"summary": "Team standup", "start": "2026-11-12T09:00:00-06:00", "end": "2026-11-12T09:30:00-06:00"},
            {"summary": "Dentist", "start": "2026-11-12T11:00:00-06:00", "end": "2026-11-12T12:00:00-06:00"},
            {"summary": "Dinner", "start": "2026-11-12T18:30:00-06:00", "end": "2026-11-12T20:00:00-06:00"}
        ]"""
        val c = card("dayGridMonth", 896, events, cssHeight = 376)
        moreLink(c).performClick()
        idle()
        assertTrue("card stays in month view", "November 2026" in texts(c))
        val popup = latestPopup()
        assertNotNull("popover opened", popup)
        assertTrue("popover is showing", popup!!.isShowing)
        val shown = texts(popup.contentView)
        assertTrue("header shows day's full date: $shown", "November 12, 2026" in shown)
        for (title in listOf("All-day kickoff", "Team standup", "Dentist", "Dinner")) {
            assertTrue("popover lists $title: $shown", title in shown)
        }
        // Tapping a hidden event opens its details dialog and dismisses the popover.
        val dinner = all(popup.contentView).first { it.isClickable && it.contentDescription?.contains("Dinner") == true }
        dinner.performClick()
        idle()
        assertFalse("popover dismissed on event tap", popup.isShowing)
        assertNotNull("event dialog opened", ShadowDialog.getLatestDialog())
    }

    @Test
    fun narrowMonthPopoverListsTimedEventsWithTimeAndTitleAndNoPastDimming() {
        // Past day (Nov 6 < today Nov 12) in narrow month: dots on the grid, full time+title in the popover without opacity dimming.
        val events = """[
            {"summary": "Early gym", "start": "2026-11-06T07:00:00-06:00", "end": "2026-11-06T08:00:00-06:00"},
            {"summary": "Window cleaner", "start": "2026-11-06T11:00:00-06:00", "end": "2026-11-06T12:00:00-06:00"},
            {"summary": "Lunch", "start": "2026-11-06T13:00:00-06:00", "end": "2026-11-06T14:00:00-06:00"},
            {"summary": "Coffee", "start": "2026-11-06T15:00:00-06:00", "end": "2026-11-06T16:00:00-06:00"},
            {"summary": "Call mom", "start": "2026-11-06T17:00:00-06:00", "end": "2026-11-06T18:00:00-06:00"}
        ]"""
        val c = card("dayGridMonth", 324, events, cssHeight = 376)
        assertFalse("narrow calendar", c.desktop)
        moreLink(c).performClick()
        idle()
        assertTrue("stays in month view", "November 2026" in texts(c))
        val popup = latestPopup()
        assertNotNull("popover opened in narrow month", popup)
        assertTrue(popup!!.isShowing)
        val shown = texts(popup.contentView)
        assertTrue("header date: $shown", "November 6, 2026" in shown)
        assertTrue("timed event shows time: $shown", "11:00 AM" in shown)
        assertTrue("timed event shows title: $shown", "Window cleaner" in shown)
        val row = all(popup.contentView).first { it.isClickable && it.contentDescription?.contains("Window cleaner") == true }
        assertEquals("past day events in popover are not dimmed", 1f, row.alpha, 0.001f)
    }

    @Test
    fun dayViewMoreLinkOpensPopoverWithoutSwitchingToList() {
        val many = (7..21).joinToString(",", "[", "]") { h ->
            """{"summary": "Event $h", "start": "2026-11-12T%02d:00:00-06:00", "end": "2026-11-12T%02d:45:00-06:00"}""".format(h, h)
        }
        val c = card("dayGridDay", 324, many, cssHeight = 376)
        val link = moreLink(c)
        assertEquals("+7 more", link.text.toString())
        link.performClick()
        idle()
        assertTrue("stays in day view (day header still shown)", "Thursday 12" in texts(c))
        val popup = latestPopup()
        assertNotNull("day view +N more opens popover", popup)
        assertTrue(popup!!.isShowing)
        val shown = texts(popup.contentView)
        assertTrue("popover header shows date: $shown", "November 12, 2026" in shown)
        assertTrue("popover includes first visible event: $shown", "Event 7" in shown)
        assertTrue("popover includes hidden event: $shown", "Event 21" in shown)
    }

    @Test
    fun closeButtonOutsideTapViewChangeAndDetachDismissPopover() {
        val events = (7..14).joinToString(",", "[", "]") { h ->
            """{"summary": "Item $h", "start": "2026-11-12T%02d:00:00-06:00", "end": "2026-11-12T%02d:30:00-06:00"}""".format(h, h)
        }
        val c = card("dayGridMonth", 896, events, cssHeight = 376)
        moreLink(c).performClick()
        idle()
        val p1 = latestPopup()!!
        assertTrue(p1.isShowing)
        val close = all(p1.contentView).first { it.isClickable && it.contentDescription?.toString()?.equals("Close", ignoreCase = true) == true }
        close.performClick()
        idle()
        assertFalse("close button dismissed popover", p1.isShowing)

        // Switching views dismisses an open popover.
        moreLink(c).performClick()
        idle()
        val p2 = latestPopup()!!
        assertTrue(p2.isShowing)
        all(c).first { it.contentDescription == "Next" }.performClick()
        idle()
        assertFalse("navigation dismissed popover", p2.isShowing)
    }

    @Test
    fun rtlPopoverFormatsDateAndMirrorsHeader() {
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        // Nov 10 (Tuesday) is column 2 in Sun-first week, well inside the right side in RTL (not clamped to left edge).
        val events = (7..14).joinToString(",", "[", "]") { h ->
            """{"summary": "Event $h", "start": "2026-11-10T%02d:00:00-06:00", "end": "2026-11-10T%02d:30:00-06:00"}""".format(h, h)
        }
        val c = card("dayGridMonth", 896, events, cssHeight = 376)
        moreLink(c).performClick()
        idle()
        val popup = latestPopup()!!
        assertTrue(popup.isShowing)
        val backdrop = popup.contentView as ViewGroup
        // Ensure Robolectric has laid out the popup window's contentView at full root size.
        val rootW = c.rootView.width
        val rootH = c.rootView.height
        backdrop.measure(
            View.MeasureSpec.makeMeasureSpec(rootW, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(rootH, View.MeasureSpec.EXACTLY),
        )
        backdrop.layout(0, 0, rootW, rootH)
        val popCard = backdrop.getChildAt(0)
        val close = all(popCard).first { it.isClickable && it.tag == "popover-close" }
        val title = all(popCard).filterIsInstance<TextView>().first { it.tag == "popover-title" }
        val closeLoc = IntArray(2).also { close.getLocationInWindow(it) }
        val titleLoc = IntArray(2).also { title.getLocationInWindow(it) }
        assertTrue("RTL puts title right of close button: titleX=${titleLoc[0]} closeRight=${closeLoc[0] + close.width}", titleLoc[0] >= closeLoc[0] + close.width)
        val weeks = all(c).filterIsInstance<ViewGroup>().first { it.accessibilityNodeProvider != null }
        val cellRect = Rect().also { weeks.accessibilityNodeProvider!!.createAccessibilityNodeInfo(10)!!.getBoundsInScreen(it) }
        val weeksWin = IntArray(2).also { weeks.getLocationInWindow(it) }
        val weeksScr = IntArray(2).also { weeks.getLocationOnScreen(it) }
        val cellRightWin = cellRect.right - (weeksScr[0] - weeksWin[0])
        val popRight = popCard.right
        assertEquals("RTL popover right edge sits on cell's right edge", cellRightWin.toFloat(), popRight.toFloat(), 2f)
    }

    @Test
    fun popoverWidthFitsContentBetweenMinAndScreenEdges() {
        fun openPopoverWidth(events: String): Int {
            val c = card("dayGridMonth", 896, events, cssHeight = 376)
            moreLink(c).performClick()
            idle()
            val popup = latestPopup()!!
            val backdrop = popup.contentView as ViewGroup
            val w = (backdrop.getChildAt(0).layoutParams as FrameLayout.LayoutParams).width
            popup.dismiss()
            idle()
            return w
        }
        val dp = 1.5f
        val minPx = (220f * dp).toInt()
        val maxPx = activity.window.decorView.width - (20f * dp).toInt()

        // Short timed events stay at FullCalendar's 220 px minimum width (not screen width).
        val shortEvents = (7..12).joinToString(",", "[", "]") { h ->
            """{"summary": "Ev $h", "start": "2026-11-12T%02d:00:00-06:00", "end": "2026-11-12T%02d:30:00-06:00"}""".format(h, h)
        }
        assertEquals("short timed events keep 220 dp min-width", minPx, openPopoverWidth(shortEvents))

        // One moderately long timed title grows the popover past 220 dp without hitting screen width.
        val longTitle = "Quarterly neighborhood association planning meeting"
        val mediumEvents = """[
            {"summary": "$longTitle", "start": "2026-11-12T08:00:00-06:00", "end": "2026-11-12T09:00:00-06:00"},
            {"summary": "Lunch", "start": "2026-11-12T12:00:00-06:00", "end": "2026-11-12T13:00:00-06:00"},
            {"summary": "Walk", "start": "2026-11-12T15:00:00-06:00", "end": "2026-11-12T16:00:00-06:00"},
            {"summary": "Dinner", "start": "2026-11-12T18:00:00-06:00", "end": "2026-11-12T19:00:00-06:00"}
        ]"""
        val medW = openPopoverWidth(mediumEvents)
        assertTrue("long title grows popover past 220 dp ($medW > $minPx)", medW > minPx + 30)
        assertTrue("long title stays well below screen edge ($medW < $maxPx)", medW < maxPx - 100)

        // A very long title stops at screenWidth - 20 dp.
        val hugeTitle = "Extremely long calendar event title ".repeat(20)
        val hugeEvents = """[
            {"summary": "$hugeTitle", "start": "2026-11-12T08:00:00-06:00", "end": "2026-11-12T09:00:00-06:00"},
            {"summary": "Lunch", "start": "2026-11-12T12:00:00-06:00", "end": "2026-11-12T13:00:00-06:00"},
            {"summary": "Walk", "start": "2026-11-12T15:00:00-06:00", "end": "2026-11-12T16:00:00-06:00"},
            {"summary": "Dinner", "start": "2026-11-12T18:00:00-06:00", "end": "2026-11-12T19:00:00-06:00"}
        ]"""
        assertEquals("very long title caps at screen width minus 20 dp", maxPx, openPopoverWidth(hugeEvents))
    }

    @Test
    fun feedUpdateKeepsPopoverOpenWithNewEventsAndClosesWhenOverflowClears() {
        val initial = """[
            {"summary": "Alpha", "start": "2026-11-12T08:00:00-06:00", "end": "2026-11-12T09:00:00-06:00"},
            {"summary": "Beta", "start": "2026-11-12T10:00:00-06:00", "end": "2026-11-12T11:00:00-06:00"},
            {"summary": "Gamma", "start": "2026-11-12T12:00:00-06:00", "end": "2026-11-12T13:00:00-06:00"},
            {"summary": "Delta", "start": "2026-11-12T14:00:00-06:00", "end": "2026-11-12T15:00:00-06:00"}
        ]"""
        val c = card("dayGridMonth", 896, initial, cssHeight = 590)
        moreLink(c).performClick()
        idle()
        val popup = latestPopup()!!
        assertTrue("popover opens", popup.isShowing)

        // Push a new feed answer adding "Epsilon": popover stays open and lists the new event.
        val added = """[
            {"summary": "Alpha", "start": "2026-11-12T08:00:00-06:00", "end": "2026-11-12T09:00:00-06:00"},
            {"summary": "Beta", "start": "2026-11-12T10:00:00-06:00", "end": "2026-11-12T11:00:00-06:00"},
            {"summary": "Gamma", "start": "2026-11-12T12:00:00-06:00", "end": "2026-11-12T13:00:00-06:00"},
            {"summary": "Delta", "start": "2026-11-12T14:00:00-06:00", "end": "2026-11-12T15:00:00-06:00"},
            {"summary": "Epsilon", "start": "2026-11-12T16:00:00-06:00", "end": "2026-11-12T17:00:00-06:00"}
        ]"""
        pushEvents!!.invoke(added)
        assertTrue("popover stays open across feed update", popup.isShowing)
        assertTrue("popover lists newly added event: ${texts(popup.contentView)}", "Epsilon" in texts(popup.contentView))

        // Push a feed answer with only one event so the day no longer has "+N more": popover closes.
        pushEvents!!.invoke("""[{"summary": "Alpha", "start": "2026-11-12T08:00:00-06:00", "end": "2026-11-12T09:00:00-06:00"}]""")
        assertFalse("popover closes when day no longer has +N more", popup.isShowing)
    }

    @Test
    fun unchangedLayoutAndOtherDayUpdateKeepCardAndScrollWhileSameDayUpdateKeepsScroll() {
        fun nov12Events(count: Int, extra: String = ""): String {
            val items = (0 until count).map { i ->
                val totalMin = i * 15
                val h = totalMin / 60
                val m = totalMin % 60
                val endMin = totalMin + 10
                val eh = endMin / 60
                val em = endMin % 60
                """{"summary": "Item $i", "start": "2026-11-12T%02d:%02d:00-06:00", "end": "2026-11-12T%02d:%02d:00-06:00"}""".format(h, m, eh, em)
            }.toMutableList()
            if (extra.isNotEmpty()) items += extra
            return items.joinToString(",", "[", "]")
        }

        val c = card("dayGridMonth", 896, nov12Events(45), cssHeight = 590)
        moreLink(c).performClick()
        idle()
        val popup = latestPopup()!!
        val backdrop = popup.contentView as ViewGroup
        val initialCard = backdrop.getChildAt(0)
        val initialScroll = all(initialCard).filterIsInstance<android.widget.ScrollView>().single()
        assertTrue(
            "45 events overflow the popover so it can scroll (child=${initialScroll.getChildAt(0).height}, view=${initialScroll.height})",
            initialScroll.getChildAt(0).height > initialScroll.height + 100,
        )
        val targetScroll = 150
        initialScroll.scrollTo(0, targetScroll)
        assertEquals("scroll applied before updates", targetScroll, initialScroll.scrollY)

        // (a) A layout pass plus a feed update touching only another day leaves the popover card and scroll untouched.
        c.requestLayout()
        idle()
        pushEvents!!.invoke(
            nov12Events(
                45,
                """{"summary": "Other Day", "start": "2026-11-15T09:00:00-06:00", "end": "2026-11-15T10:00:00-06:00"}""",
            ),
        )
        assertTrue("popover remains open", popup.isShowing)
        assertSame("unchanged day keeps the exact same card view instance", initialCard, backdrop.getChildAt(0))
        assertEquals("unchanged day keeps scrollY", targetScroll, initialScroll.scrollY)

        // (b) A feed update adding an event to the shown day lists the new event and preserves scrollY.
        pushEvents!!.invoke(
            nov12Events(
                45,
                """{"summary": "Late Addition", "start": "2026-11-12T20:00:00-06:00", "end": "2026-11-12T20:30:00-06:00"}""",
            ),
        )
        assertTrue("popover stays open on same-day addition", popup.isShowing)
        assertTrue("popover lists added event", "Late Addition" in texts(popup.contentView))
        val afterAddScroll = all(popup.contentView).filterIsInstance<android.widget.ScrollView>().single()
        assertEquals("same-day addition keeps scrollY", targetScroll, afterAddScroll.scrollY)

        // (c) Shrinking the day's events (still overflowing "+N more") clamps scrollY to the new height.
        pushEvents!!.invoke(nov12Events(4))
        assertTrue("popover stays open when day still overflows", popup.isShowing)
        val afterShrinkScroll = all(popup.contentView).filterIsInstance<android.widget.ScrollView>().single()
        assertEquals("shrinking list clamps scrollY", 0, afterShrinkScroll.scrollY)
    }

    @Test
    fun placementFollowsFullCalendarAndClampsToScreenEdgesInLtrAndRtl() {
        val dp = 1f
        // Normal LTR cell: left = cell.left, top = alignTop - 1.
        assertEquals(200 to 149, CalendarMorePopover.place(Rect(200, 150, 320, 220), 150, 220, 180, 1000, 800, dp, rtl = false))
        // Right-edge LTR cell: clamped to screenWidth - 10 - width.
        assertEquals(770 to 149, CalendarMorePopover.place(Rect(880, 150, 990, 220), 150, 220, 180, 1000, 800, dp, rtl = false))
        // Normal RTL cell: right-aligned to cell.right.
        assertEquals(580 to 149, CalendarMorePopover.place(Rect(680, 150, 800, 220), 150, 220, 180, 1000, 800, dp, rtl = true))
        // Left-edge RTL cell: clamped to >= 10.
        assertEquals(10 to 149, CalendarMorePopover.place(Rect(10, 150, 120, 220), 150, 220, 180, 1000, 800, dp, rtl = true))
        // Top-edge cell: clamped to >= 10.
        assertEquals(200 to 10, CalendarMorePopover.place(Rect(200, 4, 320, 74), 4, 220, 180, 1000, 800, dp, rtl = false))
        // Bottom-edge cell: shifted up to stay within screenHeight - 10.
        assertEquals(200 to 610, CalendarMorePopover.place(Rect(200, 700, 320, 770), 700, 220, 180, 1000, 800, dp, rtl = false))
    }
}
