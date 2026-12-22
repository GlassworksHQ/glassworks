/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Rect
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import android.widget.FrameLayout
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

/** Month-view day taps and TalkBack day cells (#3485). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1400dp-h900dp-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CalendarDayClickTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val tz = TimeZone.getDefault()
    private var now = at("America/Chicago", 2026, 11, 12, 10, 8)
    private val subs = ArrayList<JSONObject>()

    @Before
    fun setUp() {
        device("America/Chicago")
        subs.clear()
    }

    @After
    fun tearDown() {
        TimeZone.setDefault(tz)
        HaLocale.deviceZoneChanged(null)
        HaLocale.reset()
    }

    private fun device(zone: String) {
        TimeZone.setDefault(TimeZone.getTimeZone(zone))
        HaLocale.deviceZoneChanged(null)
    }

    private fun at(zone: String, y: Int, mo: Int, d: Int, h: Int, mi: Int) =
        ZonedDateTime.of(y, mo, d, h, mi, 0, 0, ZoneId.of(zone)).toInstant().toEpochMilli()

    private fun card(
        cssWidth: Int,
        events: String = "[]",
        view: String = "dayGridMonth",
        cssHeight: Int = 520,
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
                    subs += msg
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

    private fun centerIn(root: View, child: View): Pair<Float, Float> {
        val a = IntArray(2).also { root.getLocationInWindow(it) }
        val b = IntArray(2).also { child.getLocationInWindow(it) }
        return (b[0] - a[0] + child.width / 2f) to (b[1] - a[1] + child.height / 2f)
    }

    private fun dayNumber(c: View, day: String): TextView =
        all(c).filterIsInstance<TextView>().first { it.isShown && it.text.toString() == day }

    private fun tap(
        target: View,
        x: Float,
        y: Float,
        endX: Float = x,
        endY: Float = y,
        durationMs: Long = 50L,
        cancel: Boolean = false,
    ) {
        val down = MotionEvent.obtain(1000L, 1000L, MotionEvent.ACTION_DOWN, x, y, 0)
        target.dispatchTouchEvent(down)
        down.recycle()
        if (endX != x || endY != y) {
            val move = MotionEvent.obtain(1000L, 1000L + durationMs / 2, MotionEvent.ACTION_MOVE, endX, endY, 0)
            target.dispatchTouchEvent(move)
            move.recycle()
        }
        val endAction = if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP
        val up = MotionEvent.obtain(1000L, 1000L + durationMs, endAction, endX, endY, 0)
        target.dispatchTouchEvent(up)
        up.recycle()
        idle()
    }

    private fun weeksView(c: View): ViewGroup? =
        all(c).filterIsInstance<ViewGroup>().firstOrNull { it.accessibilityNodeProvider != null }

    @Test
    fun tappingADayInMonthViewOpensThatDay() {
        val c = card(896)
        assertTrue("starts in month view", "November 2026" in texts(c))
        val (x, y) = centerIn(c, dayNumber(c, "15"))
        tap(c, x, y)
        val shown = texts(c)
        assertTrue("title moved to tapped day: $shown", "November 15, 2026" in shown)
        assertTrue("day header shown: $shown", "Sunday 15" in shown)
        val last = subs.last()
        assertEquals("2026-11-15T06:00:00.000Z", last.getString("start"))
        assertEquals("2026-11-16T06:00:00.000Z", last.getString("end"))
    }

    @Test
    fun tappingADayUsesTheCalendarsTimeZone() {
        // Device is UTC while HA server zone is Pacific/Honolulu: 2026-11-12 22:30 HST is already 2026-11-13 UTC.
        device("UTC")
        HaLocale.applyConfig(JSONObject().put("time_zone", "Pacific/Honolulu"))
        HaLocale.set(FrontendLocale(language = "en", timeZone = "server"), notify = false)
        now = at("Pacific/Honolulu", 2026, 11, 12, 22, 30)
        val c = card(480)
        val (x, y) = centerIn(c, dayNumber(c, "20"))
        tap(c, x, y)
        val shown = texts(c)
        assertTrue("opened Nov 20 in Honolulu tz: $shown", "November 20, 2026" in shown)
        val last = subs.last()
        assertEquals("2026-11-20T10:00:00.000Z", last.getString("start"))
        assertEquals("2026-11-21T10:00:00.000Z", last.getString("end"))
    }

    @Test
    fun narrowMonthWithDotsOpensTheDayAndDotsStillOpenTheirEvent() {
        val events = """[{"summary": "Dentist", "start": "2026-11-15T09:30:00-06:00", "end": "2026-11-15T10:15:00-06:00"}]"""
        val c = card(324, events)
        assertFalse("narrow calendar", c.desktop)
        // Tapping the dot itself opens the event dialog and stays in month view.
        val dot = all(c).first { it.isShown && it.isClickable && it.contentDescription?.contains("Dentist") == true }
        val (dx, dy) = centerIn(c, dot)
        tap(c, dx, dy)
        assertNotNull("dot opened event details", ShadowDialog.getLatestDialog())
        ShadowDialog.getLatestDialog()?.dismiss()
        idle()
        assertTrue("still in month view after dot tap", "November 2026" in texts(c))
        // Tapping the day cell (on its day number, outside the dot) switches to day view.
        val (x, y) = centerIn(c, dayNumber(c, "15"))
        tap(c, x, y)
        assertTrue("switched to day view: ${texts(c)}", "November 15, 2026" in texts(c))
    }

    @Test
    fun tappingAnEventBarStaysInMonthViewAndOpensItsDetails() {
        val events = """[{"summary": "Recycling pickup", "start": "2026-11-12", "end": "2026-11-13"}]"""
        val c = card(896, events)
        val bar = all(c).first { it.isShown && it.isClickable && it.contentDescription?.contains("Recycling pickup") == true }
        val (bx, by) = centerIn(c, bar)
        tap(c, bx, by)
        assertNotNull("bar opened event details", ShadowDialog.getLatestDialog())
        ShadowDialog.getLatestDialog()?.dismiss()
        assertTrue("still in month view", "November 2026" in texts(c))
    }

    @Test
    fun scrollDragLongPressAndCancelDoNotOpenTheDay() {
        val c = card(896)
        val (x, y) = centerIn(c, dayNumber(c, "15"))
        val slop = ViewConfiguration.get(activity).scaledTouchSlop.toFloat()
        // Scroll / drag past touch slop
        tap(c, x, y, endX = x, endY = y + slop + 20f)
        assertTrue("drag stayed in month view", "November 2026" in texts(c))
        // Long press
        tap(c, x, y, durationMs = ViewConfiguration.getLongPressTimeout().toLong() + 50L)
        assertTrue("long press stayed in month view", "November 2026" in texts(c))
        // Cancelled touch
        tap(c, x, y, cancel = true)
        assertTrue("cancel stayed in month view", "November 2026" in texts(c))
        // Release on a different day
        val (x2, y2) = centerIn(c, dayNumber(c, "16"))
        tap(c, x, y, endX = x2, endY = y2)
        assertTrue("release on another day stayed in month view", "November 2026" in texts(c))
    }

    @Test
    fun rtlMonthMirrorsDayTapsAndVirtualBounds() {
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        val c = card(896)
        val d1 = dayNumber(c, "1")
        val d7 = dayNumber(c, "7")
        val (x1, y1) = centerIn(c, d1)
        val (x7, _) = centerIn(c, d7)
        assertTrue("in RTL Sunday (1) sits right of Saturday (7): $x1 vs $x7", x1 > x7)
        // Virtual bounds match RTL layout.
        val weeks = weeksView(c)
        assertNotNull("month grid exposes virtual day nodes in RTL", weeks)
        val p = weeks!!.accessibilityNodeProvider!!
        val r1 = Rect().also { p.createAccessibilityNodeInfo(1)!!.getBoundsInParent(it) }
        val r7 = Rect().also { p.createAccessibilityNodeInfo(7)!!.getBoundsInParent(it) }
        assertTrue("virtual node 1 sits right of virtual node 7 in RTL: $r1 vs $r7", r1.left > r7.left)
        // Tapping the mirrored position of day 1 opens November 1.
        tap(c, x1, y1)
        val last = subs.last()
        assertEquals("2026-11-01T05:00:00.000Z", last.getString("start"))
    }

    @Test
    fun talkBackExposesEachDayAsAButtonAndKeepsEventChildren() {
        val events = """[{"summary": "Recycling pickup", "start": "2026-11-12", "end": "2026-11-13"}]"""
        val c = card(896, events)
        val weeks = weeksView(c)
        assertNotNull("month weeks exposes AccessibilityNodeProvider", weeks)
        val provider = weeks!!.accessibilityNodeProvider!!
        val host = provider.createAccessibilityNodeInfo(AccessibilityNodeProvider.HOST_VIEW_ID)!!
        // 42 day cells plus the visible event bar child.
        assertTrue("host exposes all 42 day cells plus real interactive children (${host.childCount})", host.childCount >= 43)
        // Nov 1, 2026 is Sunday -> index 0 -> virtual id 1; Nov 15 -> index 14 -> virtual id 15.
        val nov15 = provider.createAccessibilityNodeInfo(15)!!
        assertEquals("android.widget.Button", nov15.className.toString())
        assertEquals("November 15, 2026", nov15.contentDescription.toString())
        assertTrue(nov15.isClickable)
        assertTrue(nov15.actionList.contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK))
        val box = Rect().also { nov15.getBoundsInParent(it) }
        assertTrue("non-empty bounds: $box", !box.isEmpty)
        // Clicking the virtual node switches to that day.
        assertTrue(provider.performAction(15, AccessibilityNodeInfo.ACTION_CLICK, null))
        idle()
        assertTrue("TalkBack click opened Nov 15: ${texts(c)}", "November 15, 2026" in texts(c))
        // Day view does not expose month day virtual nodes.
        assertNull("day view has no month day node provider", weeksView(c))
    }

    @Test
    fun tappingAnOutOfMonthDayOpensThatDate() {
        val c = card(896)
        // November 2026 has 30 days starting on Sunday; the second "1" in the grid is December 1.
        val dec1 = all(c).filterIsInstance<TextView>().filter { it.isShown && it.text.toString() == "1" }[1]
        val (x, y) = centerIn(c, dec1)
        tap(c, x, y)
        val shown = texts(c)
        assertTrue("opened Dec 1: $shown", "December 1, 2026" in shown)
        assertEquals("2026-12-01T06:00:00.000Z", subs.last().getString("start"))
    }
}
