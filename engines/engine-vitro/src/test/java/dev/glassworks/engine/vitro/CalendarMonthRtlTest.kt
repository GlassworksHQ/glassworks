/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CalendarCardView
import dev.glassworks.engine.vitro.cards.FullCalendarLocale
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import java.util.TimeZone
import kotlin.math.roundToInt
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * The calendar card's month view mirrors in a right-to-left HA language on a panel without `supportsRtl` (#3109):
 * prev/next sit on the left with mirrored chevrons, the view toggles mirror, day columns run from the right (day 1 on
 * the right of day 2 in the same week), and overflow links use FullCalendar's Hebrew text (`+N נוספים`). In English
 * it stays left to right.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class CalendarMonthRtlTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private val originalZone = TimeZone.getDefault()

    @Before
    fun chicago() {
        TimeZone.setDefault(TimeZone.getTimeZone("America/Chicago"))
        HaLocale.deviceZoneChanged(null)
    }

    @After
    fun restoreLocale() {
        TimeZone.setDefault(originalZone)
        HaLocale.deviceZoneChanged(null)
        english()
    }

    private fun english() = HaLocale.set(FrontendLocale(), notify = false)

    private fun hebrew() = HaLocale.set(FrontendLocale(language = "he"), notify = false)

    private fun card(events: JSONArray? = null, config: String = """{"type":"calendar","entities":["calendar.family"]}"""): CalendarCardView {
        val store = EntityStore().apply {
            putLocal(EntityState("calendar.family", "on", mapOf("friendly_name" to "Family")))
        }
        val shown = events ?: JSONArray()
            .put(JSONObject().put("summary", "A").put("start", "2026-11-17").put("end", "2026-11-18"))
            .put(JSONObject().put("summary", "B").put("start", "2026-11-17").put("end", "2026-11-18"))
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            subscribeWs = { _, onEvent, _ -> onEvent(JSONObject().put("events", shown)); {} },
            now = { 1794499680000L },
        )
        val raw = JSONObject(config)
        return CalendarCardView(ctx, CardConfig("calendar", raw))
    }

    private fun show(view: View, widthPx: Int = 750, heightPx: Int = 556): View {
        val host = FrameLayout(activity)
        activity.setContentView(host)
        host.addView(view, FrameLayout.LayoutParams(widthPx, heightPx))
        repeat(3) { ShadowLooper.idleMainLooper() }
        assertEquals("a panel lays every view out left to right", View.LAYOUT_DIRECTION_LTR, view.layoutDirection)
        return view
    }

    private fun x(v: View): Int = IntArray(2).also { v.getLocationInWindow(it) }[0]

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    @Test
    fun hebrewMirrorsToolbarGridAndMoreLinkText() {
        hebrew()
        assertEquals("נוספים", FullCalendarLocale.of("he").moreLink)
        val views = all(show(card()))
        val prev = views.first { it.contentDescription == "Previous" }
        val next = views.first { it.contentDescription == "Next" }
        val prevIcon = all(prev).filterIsInstance<MdiIconView>().single()
        val nextIcon = all(next).filterIsInstance<MdiIconView>().single()
        assertEquals("Previous points right in Hebrew", "mdi:chevron-right", prevIcon.icon)
        assertEquals("Next points left in Hebrew", "mdi:chevron-left", nextIcon.icon)
        assertTrue("Previous sits right of Next in Hebrew (${x(prev)} vs ${x(next)})", x(prev) > x(next))

        val day15 = views.filterIsInstance<TextView>().first { it.text.toString() == "15" }
        val day21 = views.filterIsInstance<TextView>().first { it.text.toString() == "21" }
        assertTrue("Sunday (15) sits right of Saturday (21) in Hebrew (${x(day15)} vs ${x(day21)})", x(day15) > x(day21))
        val monthToggle = views.first { it.contentDescription?.toString()?.isNotEmpty() == true && (it.tag == "mdi:view-module") }
        val listToggle = views.first { it.contentDescription?.toString()?.isNotEmpty() == true && (it.tag == "mdi:view-agenda") }
        assertTrue("Month toggle sits right of List toggle in Hebrew (${x(monthToggle)} vs ${x(listToggle)})", x(monthToggle) > x(listToggle))
    }

    @Test
    fun englishKeepsToolbarAndGridLeftToRight() {
        assertEquals("more", FullCalendarLocale.of("en").moreLink)
        val views = all(show(card()))
        val prev = views.first { it.contentDescription == "Previous" }
        val next = views.first { it.contentDescription == "Next" }
        val prevIcon = all(prev).filterIsInstance<MdiIconView>().single()
        val nextIcon = all(next).filterIsInstance<MdiIconView>().single()
        assertEquals("mdi:chevron-left", prevIcon.icon)
        assertEquals("mdi:chevron-right", nextIcon.icon)
        assertTrue("Previous sits left of Next in English (${x(prev)} vs ${x(next)})", x(prev) < x(next))

        val day15 = views.filterIsInstance<TextView>().first { it.text.toString() == "15" }
        val day21 = views.filterIsInstance<TextView>().first { it.text.toString() == "21" }
        assertTrue("Sunday (15) sits left of Saturday (21) in English (${x(day15)} vs ${x(day21)})", x(day15) < x(day21))
    }

    @Test
    fun aTimedEventsHoursReadFromTheRightInHebrew() {
        val events = JSONArray().put(JSONObject().put("summary", "C").put("start", "2026-11-12T09:30:00-06:00").put("end", "2026-11-12T10:15:00-06:00"))
        fun hours(): TextView = all(show(card(events, """{"type":"calendar","entities":["calendar.family"],"initial_view":"dayGridDay"}"""))).filterIsInstance<TextView>().single { " - " in it.text }
        val english = hours()
        assertTrue("the start is at the left in English", english.layout.getPrimaryHorizontal(0) < english.layout.getPrimaryHorizontal(english.layout.text.indexOf('-')))
        hebrew()
        val hebrew = hours()
        assertEquals("09:30 - 10:15", hebrew.text.toString())
        assertEquals("the paragraph has the page's direction", -1, hebrew.layout.getParagraphDirection(0))
    }

    @Test
    fun hebrewTitleKeepsLogicalStartInset() {
        hebrew()
        val store = EntityStore().apply {
            putLocal(EntityState("calendar.family", "on", mapOf("friendly_name" to "Family")))
        }
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            subscribeWs = { _, onEvent, _ -> onEvent(JSONObject().put("events", JSONArray())); ({}) },
            now = { 1794499680000L },
        )
        val raw = JSONObject("""{"type":"calendar","title":"Family","entities":["calendar.family"]}""")
        val view = show(CalendarCardView(ctx, CardConfig("calendar", raw)), widthPx = 486, heightPx = 556)
        val title = all(view).filterIsInstance<TextView>().first { it.text.toString() == "Family" }
        val wrapper = title.parent as View
        val inset = wrapper.width - title.right
        assertEquals("Hebrew title keeps its 8 CSS px (12 px at 1.5x) inset from the right edge", 12, inset)
    }

    @Test
    fun hebrewEventBarAlignsRightAndUsesFractionalEdgePadding() {
        hebrew()
        val store = EntityStore().apply {
            putLocal(EntityState("calendar.family", "on", mapOf("friendly_name" to "Family")))
        }
        val events = JSONArray()
            .put(JSONObject().put("summary", "Boiler service and seasonal checkup").put("start", "2026-11-17").put("end", "2026-11-19"))
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            subscribeWs = { _, onEvent, _ -> onEvent(JSONObject().put("events", events)); ({}) },
            now = { 1794499680000L },
        )
        val raw = JSONObject("""{"type":"calendar","entities":["calendar.family"]}""")
        // 324 CSS px at hdpi (1.5x) = 486 px, giving fractional day-cell widths; tall enough that the bar fits.
        val view = show(CalendarCardView(ctx, CardConfig("calendar", raw)), widthPx = 486, heightPx = 900)
        val bar = all(view).filterIsInstance<TextView>().first { it.text.toString() == "Boiler service and seasonal checkup" }
        assertEquals("event bar is visible", View.VISIBLE, bar.visibility)
        assertEquals("RTL event bar aligns title to physical right", Gravity.RIGHT, bar.gravity and Gravity.HORIZONTAL_GRAVITY_MASK)
        assertTrue("RTL event bar applies pageParagraph so English titles take RTL direction", (bar as GeckoCutText).pageParagraph)
        val shown = bar.transformationMethod?.getTransformation(bar.text, bar)?.toString().orEmpty()
        assertTrue("English title on Hebrew page starts with RLM (got '$shown')", shown.startsWith("\u200F"))
        assertTrue("RTL event bar puts start border+text padding on the right (L=${bar.paddingLeft}, R=${bar.paddingRight})",
            bar.paddingRight > bar.paddingLeft)
        assertTrue("event bar is clipped (shorter than its full text width)", bar.width < bar.paint.measureText(bar.text.toString()))
        // Verify measured width and placed x match the mirrored fractional edges (FullCalendar anchors to o.start with
        // inset-inline-start: 0 and computeSpanWidth) for Tue-Wed (cols 2..3) at 1.5x.
        val dp = 1.5f
        val weeks = bar.parent as View
        val wPx = weeks.width
        val lineCss = 1f / dp
        val cell = CalendarCardView.cellCss(wPx, dp, 7)
        val barMargin = 1f
        val barCss = 2 * (cell + 1f) - 1f - 2 * barMargin
        val ltrLeft = dp * (lineCss + 2 * (cell + lineCss)) + barMargin * dp
        val barPx = barCss * dp
        val expectedLeft = wPx - ltrLeft - barPx
        val expectedRight = expectedLeft + barPx
        assertEquals("placed x matches mirrored fractional edge", expectedLeft.roundToInt(), bar.left)
        assertEquals("measured width matches mirrored fractional edges", expectedRight.roundToInt() - expectedLeft.roundToInt(), bar.width)
    }

    @Test
    fun hebrewMultiDayBarsMirrorCompleteBoxAtFractionalDensity() {
        // CodeRabbit r4991828380: a 449 px grid at 1.5x, testing a 2-day run (cols 0..1) and a 7-day run (cols 0..6).
        hebrew()
        val store = EntityStore().apply {
            putLocal(EntityState("calendar.family", "on", mapOf("friendly_name" to "Family")))
        }
        val events = JSONArray()
            .put(JSONObject().put("summary", "TwoDay").put("start", "2026-11-15").put("end", "2026-11-17"))
            .put(JSONObject().put("summary", "SevenDay").put("start", "2026-11-22").put("end", "2026-11-29"))
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            subscribeWs = { _, onEvent, _ -> onEvent(JSONObject().put("events", events)); ({}) },
            now = { 1794499680000L },
        )
        val raw = JSONObject("""{"type":"calendar","entities":["calendar.family"]}""")
        // Card border (2 px at 1.5x) + col side padding (2 * 12 px) = 26 px: 449 + 26 = 475 px yields a 449 px grid.
        val view = show(CalendarCardView(ctx, CardConfig("calendar", raw)), widthPx = 475, heightPx = 900)
        val dp = 1.5f
        val lineCss = 1f / dp
        val twoDay = all(view).filterIsInstance<TextView>().first { it.text.toString() == "TwoDay" }
        val sevenDay = all(view).filterIsInstance<TextView>().first { it.text.toString() == "SevenDay" }
        val gridW = (twoDay.parent as View).width
        assertEquals(449, gridW)
        val cell = CalendarCardView.cellCss(gridW, dp, 7)
        val barMargin = 1f
        val ltrStart = dp * lineCss + barMargin * dp
        for ((bar, days) in listOf(twoDay to 2, sevenDay to 7)) {
            val barPx = (days * (cell + 1f) - 1f - 2 * barMargin) * dp
            val expectedLeft = gridW - ltrStart - barPx
            val expectedRight = expectedLeft + barPx
            assertEquals("$days-day bar left at 449px grid", expectedLeft.roundToInt(), bar.left)
            assertEquals("$days-day bar width at 449px grid", expectedRight.roundToInt() - expectedLeft.roundToInt(), bar.width)
        }
        // FullCalendar anchors RTL bars to o.start (inset-inline-start: 0): 7-day ends at x=0 (not +3), 2-day at x=322 (not 323).
        assertEquals("7-day RTL bar left edge at 449px grid", 0, sevenDay.left)
        assertEquals("2-day RTL bar left edge at 449px grid", 322, twoDay.left)
    }

    @Test
    fun persianOverflowLinkUsesFunctionTemplateWithoutDuplicatePrefix() {
        HaLocale.set(FrontendLocale(language = "fa"), notify = false)
        val store = EntityStore().apply {
            putLocal(EntityState("calendar.family", "on", mapOf("friendly_name" to "خانواده")))
        }
        val events = JSONArray()
            .put(JSONObject().put("summary", "A").put("start", "2026-11-17").put("end", "2026-11-18"))
            .put(JSONObject().put("summary", "B").put("start", "2026-11-17").put("end", "2026-11-18"))
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            subscribeWs = { _, onEvent, _ -> onEvent(JSONObject().put("events", events)); ({}) },
            now = { 1794499680000L },
        )
        val raw = JSONObject("""{"type":"calendar","entities":["calendar.family"]}""")
        val view = show(CalendarCardView(ctx, CardConfig("calendar", raw)), widthPx = 750, heightPx = 300)
        val texts = all(view).filterIsInstance<TextView>().filter { it.visibility == View.VISIBLE }.map { it.text.toString() }
        assertTrue("expected '+2 بیشتر' overflow link in Persian (got $texts)", "+2 بیشتر" in texts)
    }

    @Test
    fun toggleGroupSnapsCumulativeCssEdgesInBothDirections() {
        for (rtl in listOf(false, true)) {
            if (rtl) hebrew() else english()
            val views = all(show(card(), widthPx = 225, heightPx = 564))
            val month = views.first { it.tag == "mdi:view-module" }
            val day = views.first { it.tag == "mdi:view-day" }
            val list = views.first { it.tag == "mdi:view-agenda" }
            val group = month.parent as ViewGroup
            assertEquals("group width matches 138 CSS px (1 px border floor) at 1.5x", 207, group.width)
            if (!rtl) {
                assertEquals(0, month.left); assertEquals(68, month.right)
                assertEquals(70, day.left); assertEquals(138, day.right)
                assertEquals(139, list.left); assertEquals(207, list.right)
            } else {
                assertEquals(0, list.left); assertEquals(68, list.right)
                assertEquals(70, day.left); assertEquals(138, day.right)
                assertEquals(139, month.left); assertEquals(207, month.right)
            }
        }
        // At 2x (tablet), the 1 CSS px border is 2 device px, so each button is 46 CSS px (92 | 2 | 92 | 2 | 92 = 280 px).
        english()
        val tablet = dev.glassworks.engine.vitro.cards.CalendarToggleGroup(activity, 2f)
        repeat(3) { tablet.addView(View(activity)) }
        tablet.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        tablet.layout(0, 0, tablet.measuredWidth, tablet.measuredHeight)
        assertEquals(280, tablet.measuredWidth)
        assertEquals(0, tablet.getChildAt(0).left); assertEquals(92, tablet.getChildAt(0).right)
        assertEquals(94, tablet.getChildAt(1).left); assertEquals(186, tablet.getChildAt(1).right)
        assertEquals(188, tablet.getChildAt(2).left); assertEquals(280, tablet.getChildAt(2).right)
    }

    @Test
    fun persianShowsSolarHijriDayNumbersOnGregorianMonthGrid() {
        HaLocale.set(FrontendLocale(language = "fa"), notify = false)
        val theme = ThemeResolver.resolve(ThemeCatalog(), true)
        val views = all(show(card()))
        val texts = views.filterIsInstance<TextView>()
        assertTrue("month title is ۱۴۰۵ آبان", texts.any { it.text.toString() == "۱۴۰۵ آبان" })

        val todayView = texts.singleOrNull { it.background != null && it.text.toString() == "۲۱" }
        assertTrue(
            "expected today disc to show Persian ۲۱, saw ${texts.firstOrNull { it.background != null && it.text.isNotEmpty() }?.text}",
            todayView != null,
        )
        // Row 0 starts Sat Oct 31 (۹, dimmed) then Sun Nov 1 (۱۰, bright); Nov 22 is ۱ Azar (still bright).
        val firstNine = texts.first { it.text.toString() == "۹" }
        val firstTen = texts.first { it.text.toString() == "۱۰" }
        val fifteen = texts.first { it.text.toString() == "۱۵" }
        val azarOne = texts.first { it.text.toString() == "۱" }
        assertTrue("Saturday (۹) sits right of Friday (۱۵) in Persian RTL", x(firstNine) > x(fifteen))
        assertTrue("Oct 31 (۹) stays dimmed outside Gregorian November", firstNine.currentTextColor != theme.primaryTextColor)
        assertEquals("Nov 1 (۱۰) stays bright inside Gregorian November", theme.primaryTextColor, firstTen.currentTextColor)
        assertEquals("Nov 22 (۱ Azar) stays bright inside Gregorian November", theme.primaryTextColor, azarOne.currentTextColor)
        val expected = ((9..30) + (1..20)).map { day ->
            day.toString().map { '۰' + (it - '0') }.joinToString("")
        }
        val dates = texts.map { it.text.toString() }.filter { it.isNotEmpty() && it.all(Char::isDigit) }
        assertEquals("all 42 dates from ۹ Aban through ۲۰ Azar", expected, dates)
    }
}
