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
import org.robolectric.annotation.GraphicsMode
import java.util.TimeZone
import kotlin.math.roundToInt

/**
 * The month card's geometry as GeckoView lays HA's page out at 1.5x, from the device run's web probe (2026-12-02,
 * `s-calendar-base` and `s-calendar-title-living-room`, the corpus's fixture on Thursday 12 November; device px from
 * the card's top and left):
 *
 * - The weekday row ends in GeckoView's one-device-px line, so it's 23.365 device px narrow (14.91 CSS px and 0.667),
 *   not Chromium's 15.91 CSS px: HA's first week starts 184.325 into the card at 324 px, 189.375 at 672.
 * - The header above the grid isn't a whole number of device px: HA's grid starts at 159.95 (324 px) and 258.65 (150
 *   px, the title on two lines and the buttons on two rows), 227.15 under a card title.
 * - Text baselines go where GeckoView snaps them: the h1's 59 (59.225), the names' 177 (177.15).
 * - The days share the row's width with one-device-px lines (27.286 device px each at 150 px), and text is drawn at its
 *   fractional x: HA's narrow "+1" is centered in its day, 14 + 28.286c + 13.643 device px from the card's left.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CalendarGeckoGeometryTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val tz = TimeZone.getDefault()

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

    /** The corpus's `calendar.family` events around 2026-11-12 10:08 in Chicago, the card [cssWidth] wide in its 564 px slot ([height]). */
    private fun card(cssWidth: Int, title: String? = null, height: Int = 564, dark: Boolean = true): CalendarCardView {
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
            theme = ThemeResolver.resolve(ThemeCatalog(), dark), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            subscribeWs = { _, onEvent, _ -> onEvent(JSONObject().put("events", events)); {} },
            now = { now },
        )
        val config = JSONObject().put("type", "calendar").put("entities", JSONArray().put("calendar.family"))
        if (title != null) config.put("title", title)
        val c = CalendarCardView(ctx, LovelaceParser.parseCard(config))
        // In a box of its own size, so the window's own layout passes keep the card at the slot's width and height.
        val box = android.widget.FrameLayout(activity)
        box.addView(c, android.widget.FrameLayout.LayoutParams((cssWidth * 1.5f).toInt(), height))
        activity.setContentView(box)
        shadowOf(Looper.getMainLooper()).idle()
        check(c.width == (cssWidth * 1.5f).toInt() && c.height == height) { "the card is ${c.width} x ${c.height}" }
        return c
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** [v]'s top and left in [card], device px. */
    private fun at(card: View, v: View): Pair<Int, Int> {
        var x = 0; var y = 0
        var p: View = v
        while (p !== card) { x += p.left; y += p.top; p = p.parent as View }
        return x to y
    }

    private fun grid(c: View): ViewGroup = all(c).first { it.javaClass.simpleName == "MonthGrid" } as ViewGroup

    private fun field(o: Any, n: String): Any = o.javaClass.getDeclaredField(n).apply { isAccessible = true }.get(o)!!

    /** The month body's exact top in the card (device px): the grid's view, its shift, its border and the weekday row. */
    private fun bodyTop(c: View): Float {
        val g = grid(c)
        return at(c, g).second + field(g, "shift") as Float + 1f + (field(g, "headerCss") as Float) * 1.5f
    }

    private fun texts(c: View, s: String): List<TextView> {
        val shown = all(c).filterIsInstance<TextView>().filter { it.visibility == View.VISIBLE && it.isShown }
        return shown.filter { it.text.toString() == s }.also { check(it.isNotEmpty()) { "no \"$s\" in ${shown.map { t -> t.text.toString() }}" } }
    }

    /** Line [line]'s baseline in the card, device px. */
    private fun baseline(c: View, t: TextView, line: Int = 0): Int = at(c, t).second + t.totalPaddingTop + t.layout.getLineBaseline(line)

    /** Where [t]'s line is drawn in the card (device px, unrounded): its view, its translation and its start. */
    private fun drawnX(c: View, t: TextView): Float =
        at(c, t).first + t.translationX + t.totalPaddingLeft + minOf(t.layout.getPrimaryHorizontal(0), t.layout.getPrimaryHorizontal(t.text.length))

    @Test
    fun theFirstWeekStartsWhereHasDoes() {
        // HA's first week: 184.325 at 324 and 498 px, 189.375 at 672 (the wide weekday row); the body under the names at
        // 283.02 at 150 px, where the month scrolls. Vitro's were 0.54 device px lower: Chromium's 1 px under the names.
        assertEquals(184.325f, bodyTop(card(324)), 0.03f)
        assertEquals(184.325f, bodyTop(card(498)), 0.03f)
        assertEquals(189.375f, bodyTop(card(672)), 0.03f)
        assertEquals(283.02f, bodyTop(card(150)), 0.03f)
        // Under a card title (16 px over its 28.8 px line): HA's body at 251.515 (its grid at 227.15).
        assertEquals(251.515f, bodyTop(card(498, "Living Room")), 0.03f)
    }

    @Test
    fun theHeadersBaselinesLandOnHasRows() {
        // "November 2026": HA's baseline at 59.225 (59) on one line, and 102.425 (102) on its second at 150 px, where the
        // Blink-style split put it on 58 and 101, a row high. Its weekday names at 177.15 (177) at 324 px, 179.65 (180)
        // at 672, where they were a row high too.
        val narrow = card(324)
        val h1 = texts(narrow, "November 2026").single()
        assertEquals(59, baseline(narrow, h1))
        assertEquals(177, baseline(narrow, texts(narrow, "S").first()))
        val wide = card(672)
        assertEquals(59, baseline(wide, texts(wide, "November 2026").single()))
        assertEquals(180, baseline(wide, texts(wide, "Sun").single()))
        val micro = card(150)
        val two = texts(micro, "November 2026").single()
        assertEquals(2, two.lineCount)
        assertEquals(59, baseline(micro, two, 0))
        assertEquals(102, baseline(micro, two, 1))
        // The card's own title: HA's "Living Room" at 59.1 (59), its month at 126.425 (126).
        val titled = card(498, "Living Room")
        assertEquals(59, baseline(titled, texts(titled, "Living Room").single()))
        assertEquals(126, baseline(titled, texts(titled, "November 2026").single()))
    }

    @Test
    fun theFirstWeeksNumbersSitOnHasRow() {
        // HA's first-week numbers at 324 px: boxes at 192.22, so baselines at 209.22 (209); Vitro's were 210.
        val c = card(324)
        assertEquals(209, baseline(c, texts(c, "4").first()))
        // Today's (12, on its disc): HA's baseline 33.0 under its week's top (245.425), so 278.
        assertEquals(278, baseline(c, texts(c, "12").first()))
    }

    @Test
    fun aNarrowLinksTextIsCenteredInItsDayAtAFractionalX() {
        // HA's days at 150 px: 27.286 device px each, a device px apart, from 14 px into the card (its 1 px border, 8 px
        // of padding, the grid's 1 px border). The "+1" is centered in its day: 14 + 28.286c + 13.643.
        val c = card(150)
        val links = texts(c, "+1")
        check(links.isNotEmpty())
        val cell = (197f - 6f) / 7f
        for (l in links) {
            val center = drawnX(c, l) + l.layout.getLineWidth(0) / 2f
            val col = ((center - 14f) / (cell + 1f)).toInt()
            assertEquals("the link in day $col", 14f + col * (cell + 1f) + cell / 2f, center, 0.01f)
        }
        // A day number too, at 324 px (64.571 device px a day).
        val wide = card(324)
        val n = texts(wide, "18").first()
        val wc = (458f - 6f) / 7f
        val center = drawnX(wide, n) + n.layout.getLineWidth(0) / 2f
        assertEquals(14f + 3 * (wc + 1f) + wc / 2f, center, 0.01f)
    }

    @Test
    fun aBarsEdgesAndTitleSnapAsGeckoViewSnapsThem() {
        // HA's Thursday-the-12th bar at 324 px: 277.775 device px into the card, 61.575 wide (a 64.571 px day less its
        // 1 px margins), so GeckoView's box runs from 278 to 339 (61 px, where rounding the width alone gave 62), and its
        // title starts past the 1 px border and 1 px of padding, at 280.275: 280. (A taller card, so the bar shows in its
        // day: the days' widths don't depend on the card's height.)
        val c = card(324, height = 900)
        val bar = all(c).filterIsInstance<dev.glassworks.engine.vitro.ui.GeckoCutText>().first { it.text.toString() == "Recycling pickup" && it.visibility == View.VISIBLE }
        val (x, _) = at(c, bar)
        assertEquals(278, x)
        assertEquals(61, bar.width)
        assertEquals(280, x + bar.paddingLeft)
    }

    @Test
    fun aWeekScrolledUnderTheNamesIsOutsideTheWeeksBox() {
        // At 672 px under a card title HA's month scrolls 14.733 px (its body 195.6 px, the weeks 210.333): the first
        // week's numbers go under the names, and HA's page shows none of them. They're in the weeks' box, above its top,
        // so Android's clip, not a drawn one, cuts them, and Vitro's dump drops them as the web's probe does.
        val c = card(672, "Living Room")
        val g = grid(c)
        val nov4 = texts(c, "4").first()
        val box = nov4.parent as View
        check(box.parent === g)
        assertEquals(256.575f, at(c, box).second.toFloat(), 0.5f)
        assertTrue("Nov 4 at ${nov4.top}..${nov4.bottom} in the weeks' box", nov4.bottom <= nov4.height / 2)
    }

    @Test
    fun theWeekdayRowIsFilledUnderItsLineAsHasTableHeaderIs() {
        // HA's `.ha-fc-table-header` paints `--table-header-background-color` (5% white in dark) over the card: luma 39
        // to 40 in the row against the card's 28, and its bottom line (the 12% divider) 62 over the fill where a week's is
        // 52 over the card (device run 2026-12-02, `s-calendar-title-living-room` at 498 px). Vitro's row was 28.
        val c = card(498, "Living Room")
        val g = grid(c)
        val bmp = android.graphics.Bitmap.createBitmap(c.width, c.height, android.graphics.Bitmap.Config.ARGB_8888)
        c.draw(android.graphics.Canvas(bmp))
        val (gx, gy) = at(c, g)
        fun luma(x: Int, y: Int) = bmp.getPixel(gx + x, gy + y).let { (android.graphics.Color.red(it) * 299 + android.graphics.Color.green(it) * 587 + android.graphics.Color.blue(it) * 114) / 1000f }
        // The row's line ends at its exact bottom (24.515 device px into the grid). The device draws it on one row; this
        // canvas spreads a line at a fractional y over the two rows it crosses, so the line is checked by its ink: one
        // line of the 12% divider is 22.6 over the fill (39.6 to 62.2) and 24 over the card (28 to 52).
        val headerBottom = (field(g, "shift") as Float + 1f + (field(g, "headerCss") as Float) * 1.5f).roundToInt()
        // 10 px into the first day, left of its centered name, from under the box's border to the line's rows.
        for (y in 1 until headerBottom - 2) assertEquals("the row at $y", 39.6f, luma(10, y), 1f)
        assertEquals("the row's line, over the fill", 22.6f, (headerBottom - 2 until headerBottom).sumOf { (luma(10, it) - 39.6f).toDouble() }.toFloat(), 2f)
        for (y in headerBottom until headerBottom + 3) assertEquals("under the row at $y", 28f, luma(10, y), 0.5f)
        // The line between the first two days, on the row's third row (over the names' glyphs) and under the row.
        val line = (8 until g.width / 4).filter { luma(it, 3) > 41f }
        check(line.isNotEmpty() && line.last() - line.first() < 2) { "the day line at $line" }
        assertEquals("the day line in the row", 22.6f, line.sumOf { (luma(it, 3) - 39.6f).toDouble() }.toFloat(), 2f)
        assertEquals("the day line under it", 24f, line.sumOf { (luma(it, headerBottom + 2) - 28f).toDouble() }.toFloat(), 2f)
    }

    @Test
    fun theLightWeekdayRowIsOpaqueF5F5F5WithRoundedTopCorners() {
        // In the light theme `--input-fill-color` is #f5f5f5, opaque, over the card's white: the row is that color itself,
        // not a blend. Its top corners follow the box's inner radius (4 CSS px less the 1 px border: 5 device px).
        val c = card(498, "Living Room", dark = false)
        val g = grid(c)
        val bmp = android.graphics.Bitmap.createBitmap(c.width, c.height, android.graphics.Bitmap.Config.ARGB_8888)
        c.draw(android.graphics.Canvas(bmp))
        val (gx, gy) = at(c, g)
        fun px(x: Int, y: Int) = bmp.getPixel(gx + x, gy + y)
        val headerBottom = (field(g, "shift") as Float + 1f + (field(g, "headerCss") as Float) * 1.5f).roundToInt()
        for (y in 1 until headerBottom - 2) assertEquals("the row at $y", 0xFFF5F5F5.toInt(), px(10, y))
        for (y in headerBottom until headerBottom + 3) assertEquals("under the row at $y", 0xFFFFFFFF.toInt(), px(10, y))
        // The top-left corner: the first pixel inside the border is the card's white where a square fill would be #f5f5f5,
        // and the row's first line is filled from the end of the radius on.
        assertEquals("the rounded corner's first pixel", 0xFFFFFFFF.toInt(), px(1, 1))
        assertEquals("the row's first line past the radius", 0xFFF5F5F5.toInt(), px(6, 1))
    }

    @Test
    fun aWeeksNumbersDrawOverTheLinksOfTheWeekAbove() {
        // HA paints the weeks in order, so the 26th's "+2 more", which overflows its week onto December 3rd's number in
        // the next, draws before that number: the number dims the link's "e" where they cross.
        val c = card(672, "Living Room")
        val box = grid(c).getChildAt(grid(c).childCount - 1) as ViewGroup
        val order = (0 until box.childCount).map { box.getChildAt(it) }
        val link = texts(c, "+2 more").single()
        val dec3 = texts(c, "3").last()
        val nov26 = texts(c, "26").single()
        assertTrue(order.indexOf(nov26) < order.indexOf(link))
        assertTrue("December 3rd draws after the link above it", order.indexOf(link) < order.indexOf(dec3))
    }
}
