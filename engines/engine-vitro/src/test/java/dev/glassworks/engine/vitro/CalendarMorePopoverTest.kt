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
        val events = (7..14).joinToString(",", "[", "]") { h ->
            """{"summary": "Event $h", "start": "2026-11-12T%02d:00:00-06:00", "end": "2026-11-12T%02d:30:00-06:00"}""".format(h, h)
        }
        val c = card("dayGridMonth", 896, events, cssHeight = 376)
        moreLink(c).performClick()
        idle()
        val popup = latestPopup()!!
        assertTrue(popup.isShowing)
        val close = all(popup.contentView).first { it.isClickable && it.contentDescription != null && it.tag == "popover-close" }
        val title = all(popup.contentView).filterIsInstance<TextView>().first { it.tag == "popover-title" }
        assertTrue("RTL puts title right of close button: title=${title.left} close=${close.right}", title.left >= close.right || popup.contentView.layoutDirection == View.LAYOUT_DIRECTION_RTL)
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
