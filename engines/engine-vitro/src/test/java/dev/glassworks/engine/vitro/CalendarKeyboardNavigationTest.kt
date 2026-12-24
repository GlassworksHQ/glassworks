/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Looper
import android.view.FocusFinder
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CalendarCardView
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
import org.junit.Assert.assertNull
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

/** Month-view keyboard navigation (arrows, Tab, Enter, visible focus ring) across days, events and "+N more" (#3568). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1400dp-h900dp-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CalendarKeyboardNavigationTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val tz = TimeZone.getDefault()
    private val now = ZonedDateTime.of(2026, 11, 12, 10, 8, 0, 0, ZoneId.of("America/Chicago")).toInstant().toEpochMilli()
    private val theme by lazy { ThemeResolver.resolve(ThemeCatalog(), true) }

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
        cssWidth: Int,
        events: String = "[]",
        cssHeight: Int = 376,
    ): CalendarCardView {
        val store = EntityStore()
        store.putLocal(EntityState("calendar.family", "on", mapOf("friendly_name" to "Family")))
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = theme, resources = emptyList(),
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
        val c = CalendarCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "calendar", "entities": ["calendar.family"], "initial_view": "dayGridMonth"}""")))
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

    private fun weeksView(c: View): ViewGroup =
        all(c).filterIsInstance<ViewGroup>().first { it.accessibilityNodeProvider != null }

    private fun sendKey(target: View, keyCode: Int, meta: Int = 0, cancelUp: Boolean = false): Boolean {
        val down = KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, keyCode, 0, meta)
        val d = target.dispatchKeyEvent(down)
        var up = KeyEvent(0L, 0L, KeyEvent.ACTION_UP, keyCode, 0, meta)
        if (cancelUp) up = KeyEvent.changeFlags(up, KeyEvent.FLAG_CANCELED)
        val u = target.dispatchKeyEvent(up)
        idle()
        return d || u
    }

    private fun focusedDayDescription(weeks: ViewGroup): String? =
        weeks.accessibilityNodeProvider?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.contentDescription?.toString()

    private fun countFocusColorPixels(weeks: ViewGroup, rect: Rect): Int {
        val bmp = Bitmap.createBitmap(weeks.width.coerceAtLeast(1), weeks.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        weeks.draw(Canvas(bmp))
        val target = theme.color("ha-color-focus")
        val l = rect.left.coerceIn(0, bmp.width)
        val t = rect.top.coerceIn(0, bmp.height)
        val r = rect.right.coerceIn(l, bmp.width)
        val b = rect.bottom.coerceIn(t, bmp.height)
        var count = 0
        for (y in t until b) {
            for (x in l until r) {
                if (bmp.getPixel(x, y) == target) count++
            }
        }
        bmp.recycle()
        return count
    }

    @Test
    fun arrowsNavigateMonthDaysAndEnterOpensFocusedDay() {
        val c = card(896)
        val weeks = weeksView(c)
        assertTrue("month weeks takes keyboard focus", weeks.requestFocusFromTouch())
        assertTrue("weeks itself is focused on entry", weeks.isFocused)
        assertEquals("November 1, 2026", focusedDayDescription(weeks))

        // getFocusedRect reports the focused virtual day cell's bounds, not the entire weeks container.
        val focusedRect = Rect().also { weeks.getFocusedRect(it) }
        val node1Rect = Rect().also { weeks.accessibilityNodeProvider!!.createAccessibilityNodeInfo(1)!!.getBoundsInParent(it) }
        assertEquals(node1Rect, focusedRect)
        assertTrue("node 1 reports isFocused", weeks.accessibilityNodeProvider!!.createAccessibilityNodeInfo(1)!!.isFocused)

        // Edges return false so FocusFinder can exit the calendar grid.
        assertFalse("DPAD_UP on top row exits", sendKey(weeks, KeyEvent.KEYCODE_DPAD_UP))
        assertFalse("DPAD_LEFT on first column exits", sendKey(weeks, KeyEvent.KEYCODE_DPAD_LEFT))

        // Navigate across columns and rows.
        assertTrue(sendKey(weeks, KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals("November 2, 2026", focusedDayDescription(weeks))
        assertTrue(sendKey(weeks, KeyEvent.KEYCODE_DPAD_DOWN))
        assertEquals("November 9, 2026", focusedDayDescription(weeks))
        assertTrue(sendKey(weeks, KeyEvent.KEYCODE_DPAD_LEFT))
        assertEquals("November 8, 2026", focusedDayDescription(weeks))
        assertTrue(sendKey(weeks, KeyEvent.KEYCODE_DPAD_UP))
        assertEquals("November 1, 2026", focusedDayDescription(weeks))
        assertTrue(sendKey(weeks, KeyEvent.KEYCODE_DPAD_RIGHT))
        assertTrue(sendKey(weeks, KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals("November 3, 2026", focusedDayDescription(weeks))

        // Cancelled Enter does not open the day.
        assertTrue(sendKey(weeks, KeyEvent.KEYCODE_ENTER, cancelUp = true))
        assertTrue("cancelled Enter stayed in month view", "November 2026" in texts(c))

        // Enter opens the focused day in day view.
        assertTrue(sendKey(weeks, KeyEvent.KEYCODE_ENTER))
        assertTrue("Enter opened Nov 3: ${texts(c)}", "November 3, 2026" in texts(c))
    }

    @Test
    fun tabReachesDayCellsEventsAndMoreLinkAndEnterOpensEach() {
        val events = """[
            {"summary": "Alpha", "start": "2026-11-01", "end": "2026-11-02"},
            {"summary": "Beta", "start": "2026-11-01", "end": "2026-11-02"},
            {"summary": "Gamma", "start": "2026-11-01", "end": "2026-11-02"},
            {"summary": "Delta", "start": "2026-11-01", "end": "2026-11-02"}
        ]"""
        val c = card(896, events, cssHeight = 620)
        val weeks = weeksView(c)
        assertTrue(weeks.requestFocusFromTouch())
        assertEquals("November 1, 2026", focusedDayDescription(weeks))

        // Tab moves from virtual Nov 1 to Nov 1's first visible event bar.
        assertTrue(sendKey(weeks, KeyEvent.KEYCODE_TAB))
        assertFalse("focus moved from weeks to a real child", weeks.isFocused)
        val firstEvent = weeks.focusedChild
        assertNotNull("first event child is focused", firstEvent)
        assertTrue("event bar focused: ${firstEvent!!.contentDescription}", firstEvent.contentDescription?.contains("Alpha") == true)

        // Pressing Enter on the focused event opens its details dialog and stays in month view.
        sendKey(weeks, KeyEvent.KEYCODE_ENTER)
        assertNotNull("Enter on event opened details dialog", ShadowDialog.getLatestDialog())
        ShadowDialog.getLatestDialog()?.dismiss()
        idle()
        assertTrue("still in month view after event dialog", "November 2026" in texts(c))

        // Tab continues to the "+N more" link in Nov 1.
        var more: View? = null
        for (step in 0 until 6) {
            assertTrue(sendKey(weeks, KeyEvent.KEYCODE_TAB))
            val cur = weeks.focusedChild
            if (cur is TextView && cur.text.toString().startsWith("+")) {
                more = cur
                break
            }
        }
        assertNotNull("Tab reached +N more link", more)

        // Pressing Enter on the focused "+N more" link opens the popover and stays in month view.
        sendKey(weeks, KeyEvent.KEYCODE_ENTER)
        val popup = shadowOf(activity.application).latestPopupWindow
        assertTrue("Enter on +N more opened popover", popup?.isShowing == true)
        popup?.dismiss()
        idle()

        // One more Tab moves from Nov 1's "+N more" link to virtual Nov 2.
        assertTrue(sendKey(weeks, KeyEvent.KEYCODE_TAB))
        assertTrue("focus returned to weeks for Nov 2", weeks.isFocused)
        assertEquals("November 2, 2026", focusedDayDescription(weeks))

        // Shift+Tab walks right back to Nov 1's "+N more" link.
        assertTrue(sendKey(weeks, KeyEvent.KEYCODE_TAB, meta = KeyEvent.META_SHIFT_ON))
        assertSame("Shift+Tab returned to +N more link", more, weeks.focusedChild)
    }

    @Test
    fun dpadArrowsReachEventsAndMoreLinkVerticallyAndDotsHorizontally() {
        // Wide month: DPAD_DOWN steps day -> event(s) -> "+N more" -> next week, and DPAD_UP mirrors it.
        val wideEvents = """[
            {"summary": "Alpha", "start": "2026-11-01", "end": "2026-11-02"},
            {"summary": "Beta", "start": "2026-11-01", "end": "2026-11-02"},
            {"summary": "Gamma", "start": "2026-11-01", "end": "2026-11-02"},
            {"summary": "Delta", "start": "2026-11-01", "end": "2026-11-02"}
        ]"""
        val wide = card(896, wideEvents, cssHeight = 620)
        val wideWeeks = weeksView(wide)
        assertTrue(wideWeeks.requestFocusFromTouch())
        assertEquals("November 1, 2026", focusedDayDescription(wideWeeks))

        var sawEvent = false
        var sawMore = false
        for (step in 0 until 8) {
            assertTrue(sendKey(wideWeeks, KeyEvent.KEYCODE_DPAD_DOWN))
            if (wideWeeks.isFocused) {
                assertEquals("November 8, 2026", focusedDayDescription(wideWeeks))
                break
            }
            val child = wideWeeks.focusedChild
            if (child is TextView && child.text.toString().startsWith("+")) sawMore = true
            else if (child?.contentDescription?.contains("Alpha") == true) sawEvent = true
        }
        assertTrue("DPAD_DOWN visited event bar", sawEvent)
        assertTrue("DPAD_DOWN visited +N more link", sawMore)
        assertEquals("DPAD_DOWN reached Nov 8 after cell children", "November 8, 2026", focusedDayDescription(wideWeeks))

        // DPAD_UP from Nov 8 enters Nov 1's "+N more" link, then walks back up to Nov 1.
        assertTrue(sendKey(wideWeeks, KeyEvent.KEYCODE_DPAD_UP))
        assertTrue("DPAD_UP landed on +N more", (wideWeeks.focusedChild as? TextView)?.text?.toString()?.startsWith("+") == true)
        for (step in 0 until 6) {
            if (wideWeeks.isFocused) break
            assertTrue(sendKey(wideWeeks, KeyEvent.KEYCODE_DPAD_UP))
        }
        assertEquals("DPAD_UP returned to Nov 1", "November 1, 2026", focusedDayDescription(wideWeeks))

        // Narrow month: DPAD_DOWN enters dot 1, DPAD_RIGHT steps to dot 2 then Nov 2, DPAD_UP returns to Nov 1.
        val dots = """[
            {"summary": "First", "start": "2026-11-01T09:00:00-06:00", "end": "2026-11-01T09:30:00-06:00"},
            {"summary": "Second", "start": "2026-11-01T11:00:00-06:00", "end": "2026-11-01T11:30:00-06:00"}
        ]"""
        val narrow = card(324, dots, cssHeight = 520)
        val narrowWeeks = weeksView(narrow)
        assertTrue(narrowWeeks.requestFocusFromTouch())
        assertEquals("November 1, 2026", focusedDayDescription(narrowWeeks))
        assertTrue(sendKey(narrowWeeks, KeyEvent.KEYCODE_DPAD_DOWN))
        assertTrue("first dot focused", narrowWeeks.focusedChild?.contentDescription?.contains("First") == true)
        assertTrue(sendKey(narrowWeeks, KeyEvent.KEYCODE_DPAD_RIGHT))
        assertTrue("second dot focused", narrowWeeks.focusedChild?.contentDescription?.contains("Second") == true)
        assertTrue(sendKey(narrowWeeks, KeyEvent.KEYCODE_DPAD_UP))
        assertEquals("DPAD_UP from dot returned to Nov 1", "November 1, 2026", focusedDayDescription(narrowWeeks))
    }

    @Test
    fun rtlMirrorsLeftRightArrowNavigation() {
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        val c = card(896)
        val weeks = weeksView(c)
        assertTrue(weeks.requestFocusFromTouch())
        val firstDay = focusedDayDescription(weeks)
        assertNotNull(firstDay)
        // In RTL, column 0 sits at the right edge, so DPAD_RIGHT exits while DPAD_LEFT advances to day 2.
        assertFalse("DPAD_RIGHT on RTL col 0 exits", sendKey(weeks, KeyEvent.KEYCODE_DPAD_RIGHT))
        assertTrue("DPAD_LEFT advances in RTL", sendKey(weeks, KeyEvent.KEYCODE_DPAD_LEFT))
        val secondDay = focusedDayDescription(weeks)
        assertNotNull(secondDay)
        assertTrue("moved to a different day: $firstDay -> $secondDay", firstDay != secondDay)
        assertTrue("DPAD_RIGHT returns to col 0 in RTL", sendKey(weeks, KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals(firstDay, focusedDayDescription(weeks))
    }

    @Test
    fun focusFinderExitsMonthGridOnTabPastEndAndEntersAtLastItemOnShiftTab() {
        // Put an event on day 0 (Nov 1) and day 41 (Dec 12) and place focusable buttons before and after the card.
        val events = """[
            {"summary": "StartEvent", "start": "2026-11-01", "end": "2026-11-02"},
            {"summary": "EndEvent", "start": "2026-12-12", "end": "2026-12-13"}
        ]"""
        val store = EntityStore()
        store.putLocal(EntityState("calendar.family", "on", mapOf("friendly_name" to "Family")))
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = theme, resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            subscribeWs = { msg, onEvent, _ ->
                if (msg.optString("type") == "calendar/event/subscribe") {
                    onEvent(JSONObject().put("events", JSONArray(events)))
                }
                { }
            },
            now = { now },
        )
        val cal = CalendarCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "calendar", "entities": ["calendar.family"], "initial_view": "dayGridMonth"}""")))
        val before = Button(activity).apply { text = "Before"; isFocusable = true }
        val after = Button(activity).apply { text = "After"; isFocusable = true }
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(before, LinearLayout.LayoutParams(200, 60))
            addView(cal, LinearLayout.LayoutParams((896 * 1.5f).toInt(), (520 * 1.5f).toInt()))
            addView(after, LinearLayout.LayoutParams(200, 60))
        }
        activity.setContentView(root)
        idle()

        val weeks = weeksView(cal)
        // Leave touch mode on 'after' (as keyboard Shift+Tab does), then enter weeks with FOCUS_BACKWARD.
        assertTrue(after.requestFocusFromTouch())
        assertTrue(weeks.requestFocus(View.FOCUS_BACKWARD, null))
        val endEvent = weeks.focusedChild
        assertNotNull(endEvent)
        assertTrue("FOCUS_BACKWARD landed on last day's event", endEvent!!.contentDescription?.contains("EndEvent") == true)

        // Pressing Tab on the last item returns false and FocusFinder advances to 'after' instead of looping inside weeks.
        assertFalse("Tab past last item exits weeks", sendKey(weeks, KeyEvent.KEYCODE_TAB))
        assertSame("FocusFinder moves to button after calendar", after, FocusFinder.getInstance().findNextFocus(root, endEvent, View.FOCUS_FORWARD))

        // Shift+Tab from first item (Nov 1) returns false and FocusFinder moves back out of weeks.
        assertTrue(weeks.requestFocus(View.FOCUS_FORWARD, null))
        assertEquals("November 1, 2026", focusedDayDescription(weeks))
        assertFalse("Shift+Tab before first item exits weeks", sendKey(weeks, KeyEvent.KEYCODE_TAB, meta = KeyEvent.META_SHIFT_ON))
        val prev = FocusFinder.getInstance().findNextFocus(root, weeks, View.FOCUS_BACKWARD)
        assertNotNull(prev)
        assertFalse("FocusFinder left weeks on Shift+Tab", prev === weeks || prev!!.parent === weeks)
    }

    @Test
    fun focusRingDrawsAroundFocusedDayEventAndMoreLinkAndNotWhenUnfocused() {
        val events = """[
            {"summary": "Alpha", "start": "2026-11-01", "end": "2026-11-02"},
            {"summary": "Beta", "start": "2026-11-01", "end": "2026-11-02"},
            {"summary": "Gamma", "start": "2026-11-01", "end": "2026-11-02"},
            {"summary": "Delta", "start": "2026-11-01", "end": "2026-11-02"}
        ]"""
        val c = card(896, events, cssHeight = 620)
        val weeks = weeksView(c)
        val cell1 = Rect().also { weeks.accessibilityNodeProvider!!.createAccessibilityNodeInfo(1)!!.getBoundsInParent(it) }

        // Unfocused: zero focus-ring pixels inside day 1.
        weeks.clearFocus()
        idle()
        assertEquals("unfocused grid draws no focus ring", 0, countFocusColorPixels(weeks, cell1))

        // Virtual day focused: visible focus ring drawn inside day 1.
        assertTrue(weeks.requestFocusFromTouch())
        assertTrue("focused day draws visible focus ring", countFocusColorPixels(weeks, cell1) > 20)

        // Real event child focused: visible focus ring drawn around the event bar.
        assertTrue(sendKey(weeks, KeyEvent.KEYCODE_TAB))
        val eventChild = weeks.focusedChild!!
        val eventArea = Rect(eventChild.left - 6, eventChild.top - 6, eventChild.right + 6, eventChild.bottom + 6)
        assertTrue("focused event draws visible focus ring", countFocusColorPixels(weeks, eventArea) > 20)

        // "+N more" link focused: visible focus ring drawn around the link.
        var moreChild: View? = null
        for (step in 0 until 6) {
            assertTrue(sendKey(weeks, KeyEvent.KEYCODE_TAB))
            val cur = weeks.focusedChild
            if (cur is TextView && cur.text.toString().startsWith("+")) {
                moreChild = cur
                break
            }
        }
        assertNotNull(moreChild)
        val moreArea = Rect(moreChild!!.left - 6, moreChild.top - 6, moreChild.right + 6, moreChild.bottom + 6)
        assertTrue("focused +N more link draws visible focus ring", countFocusColorPixels(weeks, moreArea) > 20)
    }

    @Test
    fun providerFocusActionsAndSpaceKeyOpenFocusedDay() {
        val c = card(896)
        val weeks = weeksView(c)
        val provider = weeks.accessibilityNodeProvider!!
        assertNull("no virtual input focus initially", provider.findFocus(AccessibilityNodeInfo.FOCUS_INPUT))

        assertTrue(provider.performAction(15, AccessibilityNodeInfo.ACTION_FOCUS, null))
        idle()
        assertEquals("November 15, 2026", focusedDayDescription(weeks))
        assertTrue(provider.createAccessibilityNodeInfo(15)!!.isFocused)

        assertTrue(provider.performAction(15, AccessibilityNodeInfo.ACTION_CLEAR_FOCUS, null))
        idle()
        assertNull("ACTION_CLEAR_FOCUS cleared input focus", provider.findFocus(AccessibilityNodeInfo.FOCUS_INPUT))

        // Focus again and activate with Space.
        assertTrue(provider.performAction(15, AccessibilityNodeInfo.ACTION_FOCUS, null))
        idle()
        assertTrue(sendKey(weeks, KeyEvent.KEYCODE_SPACE))
        assertTrue("Space opened Nov 15: ${texts(c)}", "November 15, 2026" in texts(c))
    }
}
