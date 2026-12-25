/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ScrollView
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
import org.junit.Assert.assertNotEquals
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
import kotlin.math.roundToInt

/**
 * The calendar card's day and list views as HA draws them (#3359), at 1.5x: every expected box is HA's own page's,
 * measured in Firefox at 1.5 (GeckoView's layout) on the same events, CSS px from the card's edge.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1400dp-h900dp-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CalendarDayListTest {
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
        HaLocale.reset()
    }

    private var push: ((JSONObject) -> Unit)? = null

    /** The card showing [view], [cssWidth] wide and [cssHeight] tall (6 rows' 376), on 2026-11-12 10:08 in Chicago. */
    private fun card(view: String, cssWidth: Int, events: String, entities: String = """["calendar.family"]""", cssHeight: Int = 376, more: String = "", vars: Map<String, String> = emptyMap()): CalendarCardView {
        val now = java.time.ZonedDateTime.of(2026, 11, 12, 10, 8, 0, 0, java.time.ZoneId.of("America/Chicago")).toInstant().toEpochMilli()
        val store = EntityStore()
        store.putLocal(EntityState("calendar.family", "on", mapOf("friendly_name" to "Family")))
        store.putLocal(EntityState("calendar.work", "on", mapOf("friendly_name" to "Work")))
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(defaultTheme = "own", themes = mapOf("own" to ThemeCatalog.ThemeDefinition(vars))), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            subscribeWs = { msg, onEvent, _ ->
                if (msg.has("entity_id")) push = onEvent
                val mine = msg.optString("entity_id", "calendar.family").let { it == "calendar.family" || "work" !in entities }
                onEvent(JSONObject().put("events", if (mine) JSONArray(events) else JSONArray("""[{"summary": "Planning", "start": "2026-11-12", "end": "2026-11-13"}]""")));
                {}
            },
            now = { now },
        )
        val c = CalendarCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "calendar", "entities": $entities, "initial_view": "$view"$more}""")))
        val root = FrameLayout(activity)
        root.addView(c, FrameLayout.LayoutParams((cssWidth * 1.5f).toInt(), cssHeight * 3 / 2))
        activity.setContentView(root)
        repeat(2) { shadowOf(Looper.getMainLooper()).idle() }
        return c
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** The texts shown, their lines joined by "|", direction marks left out. */
    private fun texts(c: View) = all(c).filterIsInstance<TextView>().filter { it.isShown && it.text.isNotEmpty() }.associateWith { plain(it) }

    private fun plain(v: TextView): String {
        val l = v.layout ?: return v.text.toString()
        return (0 until l.lineCount).joinToString("|") { l.text.substring(l.getLineStart(it), l.getLineEnd(it)).trim { ch -> ch.isWhitespace() || ch == '\u200F' || ch == '\u200E' } }
    }

    private fun text(c: View, s: String): TextView = texts(c).entries.firstOrNull { it.value == s }?.key ?: throw AssertionError("no “$s” in ${texts(c).values}")

    /** Where [v]'s first line starts and its first baseline, device px in the card, to a fraction. */
    private fun origin(c: View, v: TextView): Pair<Float, Float> {
        var x = v.totalPaddingLeft + v.layout.getLineLeft(0)
        var y = v.baseline.toFloat()
        var p: View = v
        while (p !== c) {
            x += p.x
            y += p.y
            p = p.parent as View
            x -= p.scrollX
            y -= p.scrollY
        }
        return x to y
    }

    /** [s] drawn from [left] CSS px, its first line box's [top] CSS px down and [line] CSS px tall, as HA's page has it. */
    private fun assertAt(c: View, s: String, left: Float, top: Float, line: Float) {
        val v = text(c, s)
        val (x, y) = origin(c, v)
        assertEquals("“$s” left", left * 1.5f, x, 0.75f)
        val fm = v.paint.fontMetrics
        val base = (top * 1.5f + dev.glassworks.engine.vitro.cards.CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, v.textSize, line * 1.5f)).roundToInt()
        assertEquals("“$s” baseline", base.toFloat(), y, 0.01f)
    }

    private val list = """[
        {"summary": "Autumn break", "start": "2026-11-11", "end": "2026-11-15"},
        {"summary": "Recycling pickup", "start": "2026-11-12", "end": "2026-11-13"},
        {"summary": "Planning", "start": "2026-11-12T08:30:00-06:00", "end": "2026-11-12T09:15:00-06:00"},
        {"summary": "Bring the signed permission slip and a packed lunch for the museum trip", "start": "2026-11-12T10:00:00-06:00", "end": "2026-11-12T14:30:00-06:00"},
        {"summary": "Night train to the coast", "start": "2026-11-12T21:30:00-06:00", "end": "2026-11-14T07:15:00-06:00"}
    ]"""

    @Test
    fun theListsRowsTakeHasBoxes() {
        val c = card("listWeek", 324, list)
        assertAt(c, "Thursday", 20.667f, 115.3f, 22.857f)
        assertAt(c, "November 12, 2026", 164.933f, 115.3f, 22.857f)
        assertAt(c, "All-day", 20.667f, 158.15f, 20f)
        assertAt(c, "Autumn break", 124.667f, 158.15f, 20f)
        assertAt(c, "Recycling pickup", 124.667f, 202.15f, 20f)
        // The time wraps in a quarter of the row, the row takes its two lines, and the title sits in the middle of them.
        assertAt(c, "8:30 AM -|9:15 AM", 20.667f, 246.15f, 20f)
        assertAt(c, "Planning", 124.667f, 256.15f, 20f)
        assertAt(c, "Bring the signed permission|slip and a packed lunch for|the museum trip", 124.667f, 310.15f, 20f)
    }

    @Test
    fun inANarrowListHeadersWrapAndTitlesBreakAnywhere() {
        val c = card("listWeek", 150, list)
        val shown = texts(c).values
        for (s in listOf("Thursday", "November|12, 2026", "All-|day", "Autum|n break", "Recycli|ng|pickup", "8:30|AM|-|9:15|AM", "Plannin|g")) assertTrue("$s in $shown", s in shown)
        // A time wider than its quarter is cut on its own line (`overflow: hidden; text-overflow: ellipsis`).
        assertTrue("$shown", "10…|AM|-|2:30|PM" in shown)
        assertAt(c, "Thursday", 20.667f, 221.3f, 22.857f)
        assertAt(c, "November|12, 2026", 110.683f, 209.9f, 22.857f)
    }

    @Test
    fun aTitleWrapsAtTheWidthOfItsLettersApart() {
        // The title has 268.0 px at 324 px. "Museumsausflug mitbringen" is 267.6 px with Roboto's "fl" joined and 268.1
        // with its letters apart, as GeckoView sets them (#2809), so HA's page has four lines (device run of #3495).
        val events = """[{"summary": "Unterschriebenes Formular und Lunchpaket für den Museumsausflug mitbringen", "start": "2026-11-12T13:00:00-06:00", "end": "2026-11-13T00:00:00-06:00"}]"""
        text(card("listWeek", 324, events), "Unterschriebenes Formular|und Lunchpaket für den|Museumsausflug|mitbringen")
    }

    @Test
    fun aWideListKeepsEachEventOnOneLine() {
        val c = card("listWeek", 1020, list)
        assertAt(c, "8:30 AM - 9:15 AM", 20.667f, 209.15f, 20f)
        // The time's 200 px at most, then the dot and its margins.
        assertAt(c, "Planning", 254f, 209.15f, 20f)
        assertAt(c, "Bring the signed permission slip and a packed lunch for the museum trip", 254f, 253.15f, 20f)
    }

    @Test
    fun anEventOverSeveralDaysSaysEachDaysHours() {
        val c = card("listWeek", 1020, list)
        val shown = texts(c).values.toList()
        val nights = shown.indices.filter { shown[it] == "Night train to the coast" }.map { shown[it - 1] }
        assertEquals(listOf("9:30 PM - 12:00 AM", "All-day", "12:00 AM - 7:15 AM"), nights)
    }

    @Test
    fun aDaysHeaderStaysOnTopWhileItsEventsScroll() {
        val c = card("listWeek", 324, list)
        val scroll = all(c).filterIsInstance<ScrollView>().single()
        val top = origin(c, text(c, "Thursday")).second
        scroll.scrollTo(0, 150)
        assertEquals("Thursday stays", top, origin(c, text(c, "Thursday")).second, 1f)
        // Friday's pushes it out, then takes its place.
        scroll.scrollTo(0, scroll.getChildAt(0).height)
        assertNotEquals(top, origin(c, text(c, "Thursday")).second, 20f)
        // The same week's events again keep the list where it was scrolled.
        scroll.scrollTo(0, 150)
        push!!(JSONObject().put("events", JSONArray(list)))
        repeat(2) { shadowOf(Looper.getMainLooper()).idle() }
        assertEquals(150, all(c).filterIsInstance<ScrollView>().single().scrollY)
    }

    @Test
    fun anEmptyListSaysSoOnAMutedBackground() {
        val c = card("listWeek", 324, "[]")
        assertAt(c, "No events to display", 99.183f, 225.78f, 22.4f)
        val bmp = draw(c)
        val card = bmp.getPixel(4 * 3 / 2, 300 * 3 / 2)
        val muted = bmp.getPixel(40 * 3 / 2, 300 * 3 / 2)
        assertTrue("the list's ${hex(muted)} is lighter than the card's ${hex(card)}", Color.red(muted) > Color.red(card) + 8)
    }

    /** Its words keep their 60 px in less room than they and it take, as a narrow card's under a title leaves. */
    @Test
    fun anEmptyListWithLittleRoomKeepsTheRoomOverItsWords() {
        for (height in listOf(240, 220)) assertAt(card("listWeek", 324, "[]", cssHeight = height), "No events to display", 99.183f, 166.97f, 22.4f)
    }

    /** With no height of its own, as in a stack: Home Assistant cuts it off by its title's height (docs/vitro-differences.md). */
    @Test
    fun aCalendarWithATitleInAStackShowsAllOfItself() {
        for (title in listOf("", """, "title": "Family"""")) {
            val c = card("listWeek", 324, "[]", more = title)
            c.measure(View.MeasureSpec.makeMeasureSpec(486, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            c.layout(0, 0, c.measuredWidth, c.measuredHeight)
            val list = all(c).single { it.javaClass.simpleName == "CalendarEmptyList" }
            assertEquals("400 px of it$title", 600, list.height)
            assertEquals("8 px and the border under it$title", 13f, c.height - IntArray(2).also(list::getLocationInWindow)[1] + IntArray(2).also(c::getLocationInWindow)[1] - list.height.toFloat(), 1f)
        }
    }

    /** `--header-height` is of `--ha-font-size-2xl`, which grows with the theme's font scale: a title of spaces leaves that room under the calendar. */
    @Test
    fun aTitleOfSpacesLeavesTheRoomOfItsLineAtEveryFontScale() {
        for ((scale, line) in listOf("1" to 43f, "1.25" to 54f)) {
            val c = card("listWeek", 324, "[]", more = """, "title": " """", vars = mapOf("ha-font-size-scale" to scale))
            val list = all(c).single { it.javaClass.simpleName == "CalendarEmptyList" }
            fun bottom(v: View) = IntArray(2).also(v::getLocationInWindow)[1] + v.height
            assertEquals("at $scale", 13f + line, bottom(c) - bottom(list).toFloat(), 1.1f)
        }
    }

    private val day = """[
        {"summary": "Autumn break", "start": "2026-11-11", "end": "2026-11-15"},
        {"summary": "Recycling pickup", "start": "2026-11-12", "end": "2026-11-13"},
        {"summary": "Release window", "start": "2026-11-12", "end": "2026-11-13", "status": "tentative"},
        {"summary": "Planning", "start": "2026-11-12T08:30:00-06:00", "end": "2026-11-12T09:15:00-06:00"},
        {"summary": "Bring the signed permission slip and a packed lunch for the museum trip", "start": "2026-11-12T10:00:00-06:00", "end": "2026-11-12T14:30:00-06:00"},
        {"summary": "Dentist", "start": "2026-11-12T16:00:00-06:00", "end": "2026-11-12T16:45:00-06:00", "status": "tentative"},
        {"summary": "Night train to the coast", "start": "2026-11-12T21:30:00-06:00", "end": "2026-11-14T07:15:00-06:00"}
    ]"""

    @Test
    fun theDayIsOneColumnUnderItsNameAndNumber() {
        val c = card("dayGridDay", 324, day)
        val shown = texts(c).values
        assertTrue("$shown", shown.any { it.equals("Thursday 12", ignoreCase = true) } && "12" !in shown)
        assertAt(c, "Autumn break", 10.333f, 131.917f, 19.2f)
        assertAt(c, "Recycling pickup", 13f, 155.45f, 19.2f)
        assertAt(c, "Release window", 13f, 178.983f, 19.2f)
        assertAt(c, "8:30 AM - 9:15 AM", 29.333f, 202.85f, 19.2f)
        assertAt(c, "Planning", 131.35f, 202.85f, 19.2f)
        assertAt(c, "4:00 PM - 4:45 PM", 29.333f, 251.25f, 19.2f)
        assertAt(c, "9:30 PM - 7:15 AM", 13f, 275.117f, 19.2f)
        assertAt(c, "Night train to the coast", 118.483f, 275.117f, 19.2f)
        assertTrue("the bar's time is bold", text(c, "9:30 PM - 7:15 AM").paint.typeface.weight >= 600)
    }

    @Test
    fun aDaysBarsEndWhereTheirExactBottomsRound() {
        // 33.8 px tall each at 1.5x, 35.3 apart: 33 or 34 px by where both edges fall (GeckoView's own pixels, #3495).
        val events = """[
            {"summary": "Autumn break", "start": "2026-11-11", "end": "2026-11-15"},
            {"summary": "Recycling pickup", "start": "2026-11-12", "end": "2026-11-13"},
            {"summary": "Release window", "start": "2026-11-12", "end": "2026-11-13"}
        ]"""
        fun bars(width: Int): List<Pair<Int, Int>> {
            val c = card("dayGridDay", width, events)
            return listOf("Autumn break", "Recycling pickup", "Release window").map { name ->
                var bar = text(c, name).parent as View
                var top = 0
                val height = bar.height
                while (bar !== c) { top += bar.top; bar = bar.parent as View }
                top to top + height
            }
        }
        assertEquals(listOf(195 to 229, 231 to 264, 266 to 300), bars(672))
        assertEquals(listOf(294 to 328, 329 to 363, 365 to 398), bars(150))
    }

    @Test
    fun aFullDayLinksToTheEventsItHides() {
        val many = (7..21).joinToString(",", "[", "]") { h -> """{"summary": "Event $h", "start": "2026-11-12T%02d:00:00-06:00", "end": "2026-11-12T%02d:45:00-06:00"}""".format(h, h) }
        val c = card("dayGridDay", 324, many)
        val more = texts(c).entries.single { it.value.startsWith("+") }
        assertEquals("+7 more", more.value)
        more.key.performClick()
        repeat(2) { shadowOf(Looper.getMainLooper()).idle() }
        val popup = shadowOf(activity.application).latestPopupWindow
        assertTrue("the popover opens with all events", popup != null && popup.isShowing && "Event 21" in texts(popup.contentView).values)
        popup?.dismiss()
    }

    @Test
    fun theDaysHeaderReadsAsFullCalendarWritesIt() {
        for ((language, want) in listOf("de" to "Donnerstag 12", "he" to "יום חמישי ה-12", "en" to "Thursday 12")) {
            HaLocale.set(FrontendLocale(language = language), notify = false)
            val shown = texts(card("dayGridDay", 324, "[]")).values
            assertTrue("$language: $shown", want.lowercase() in shown.map { it.lowercase() })
        }
    }

    @Test
    fun theWeeksTitleAndTimesAreWrittenAsTheBrowserWritesThem() {
        // Intl.DateTimeFormat(language, {year: "numeric", month: "short", day: "numeric"}).formatRange, and HA's 2-digit hour
        // on a 24-hour clock.
        val nov = java.time.ZonedDateTime.of(2026, 11, 12, 10, 8, 0, 0, java.time.ZoneId.of("America/Chicago")).toInstant().toEpochMilli()
        val day = 86_400_000L
        for ((language, want) in listOf(
            "en" to listOf("Nov 12 – 18, 2026", "Nov 27 – Dec 3, 2026", "Dec 27, 2026 – Jan 2, 2027"),
            "en-GB" to listOf("12 – 18 Nov 2026", "27 Nov – 3 Dec 2026", "27 Dec 2026 – 2 Jan 2027"),
            "de" to listOf("12.–18. Nov. 2026", "27. Nov. – 3. Dez. 2026", "27. Dez. 2026 – 2. Jan. 2027"),
            "fr" to listOf("12–18 nov. 2026", "27 nov. – 3 déc. 2026", "27 déc. 2026 – 2 janv. 2027"),
            "he" to listOf("12–18 בנוב׳ 2026"),
            "it" to listOf("12–18 nov 2026", "27 nov – 03 dic 2026"),
            // GeckoView / Firefox 159 range formats (#3477).
            "ar" to listOf("12–18 نوفمبر 2026", "27 نوفمبر – 3 ديسمبر 2026", "27 ديسمبر 2026 – 2 يناير 2027"),
            "cs" to listOf("12.–18. 11. 2026", "27. 11. – 3. 12. 2026", "27. 12. 2026 – 2. 1. 2027"),
            "ja" to listOf("2026年11月12日～18日", "2026年11月27日～12月3日", "2026年12月27日～2027年1月2日"),
            "ko" to listOf("2026년 11월 12일~18일", "2026년 11월 27일~12월 3일", "2026년 12월 27일~2027년 1월 2일"),
            "lt" to listOf("2026 lapkr. 12–18", "2026 lapkr. 27 – gruod. 3", "2026 gruod. 27 – 2027 saus. 2"),
            "sk" to listOf("12. – 18. 11. 2026", "27. 11. – 3. 12. 2026", "27. 12. 2026 – 2. 1. 2027"),
            "zh-Hans" to listOf("2026年11月12日 – 18日", "2026年11月27日 – 12月3日", "2026年12月27日 – 2027年1月2日"),
            "zh-Hant" to listOf("2026年11月12日至18日", "2026年11月27日至12月3日", "2026年12月27日至2027年1月2日"),
        )) {
            HaLocale.set(FrontendLocale(language = language), notify = false)
            val zone = TimeZone.getDefault()
            for ((i, at) in listOf(nov, nov + 15 * day, nov + 45 * day).withIndex()) if (i < want.size) {
                assertEquals(want[i], CalendarCardView.title("listWeek", at, zone))
            }
            if (language == "de") assertTrue("09:30 - 10:15" in texts(card("listWeek", 1020, """[{"summary": "Zahnarzt", "start": "2026-11-12T09:30:00-06:00", "end": "2026-11-12T10:15:00-06:00"}]""")).values)
        }
    }

    @Test
    fun aTentativeEventIsStriped() {
        val c = card("dayGridDay", 324, day)
        val bmp = draw(c)
        // The all-day bar: its color a quarter strong with stripes over it, inside a 1 px border of the whole color.
        val row = (0 until 60).map { bmp.getPixel(((150 + it) * 1.5f).toInt(), (190 * 1.5f).toInt()) }.toSet()
        assertTrue("stripes: ${row.map(::hex)}", row.size > 1)
        assertEquals("#4269D0", hex(bmp.getPixel(300, (177.317f * 1.5f).roundToInt())))
        assertTrue(row.none { hex(it) == "#4269D0" })
        // A confirmed one is one color.
        assertEquals(setOf("#4269D0"), (0 until 60).map { hex(bmp.getPixel(((150 + it) * 1.5f).toInt(), (165 * 1.5f).toInt())) }.toSet())
    }

    @Test
    fun aMonthBarSaysWhenItsEventStarts() {
        val c = card("dayGridMonth", 1020, """[{"summary": "Night train to the coast", "start": "2026-11-12T21:30:00-06:00", "end": "2026-11-16T07:15:00-06:00"}]""", cssHeight = 800)
        // The bar goes on in the next week without its time, as FullCalendar's does.
        val shown = texts(c).values
        assertEquals("$shown", 1, shown.count { it == "9:30 PM" })
    }

    @Test
    fun aCalendarsColorFollowsItsPlaceInTheCard() {
        // getCalendarColors(…, idx): the first calendar the card lists is the palette's first color, whatever its name.
        val c = card("dayGridDay", 324, """[{"summary": "Recycling pickup", "start": "2026-11-12", "end": "2026-11-13"}]""", """["calendar.work", "calendar.family"]""")
        val bmp = draw(c)
        val (x, y) = origin(c, text(c, "Planning"))
        assertEquals("work's", "#4269D0", hex(bmp.getPixel(x.toInt() + 200, y.toInt())))
        val (fx, fy) = origin(c, text(c, "Recycling pickup"))
        assertEquals("family's", "#F4BD4A", hex(bmp.getPixel(fx.toInt() + 200, fy.toInt())))
    }

    private fun draw(v: View): Bitmap = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it)) }

    private fun hex(c: Int) = "#%06X".format(c and 0xFFFFFF)
}
