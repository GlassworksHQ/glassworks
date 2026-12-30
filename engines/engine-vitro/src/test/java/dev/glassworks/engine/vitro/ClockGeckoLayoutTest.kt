/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ClockCardView
import dev.glassworks.engine.vitro.cards.GeckoMiddleIcon
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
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

/**
 * Where the clock card's parts start across, against HA's page on the device run (46917921912, S1 frame, 1.5x): the
 * x of each text run in its dump, in device px from the card's left (#1347). `s-clock-border-true` and
 * `s-clock-clock_size-medium` failed ink at w150 only, where the parts' whole-px widths and Android's floored centering
 * moved them by more than a px.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class ClockGeckoLayoutTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val dp: Float get() = activity.resources.displayMetrics.density

    // The card writes the time in the device's zone: hold it at UTC, where the run's 10:08 is built.
    private val zone = java.util.TimeZone.getDefault()

    // HaLocale keeps the device's zone once read: cleared with the default, or a zone an earlier test class left there
    // (CalendarCardTest's Los Angeles, read after its own reset) puts 10:08 UTC at 2:08.
    @Before
    fun utc() {
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"))
        dev.glassworks.engine.vitro.data.HaLocale.deviceZoneChanged(null)
    }

    @After
    fun restore() {
        VitroClock.reset()
        java.util.TimeZone.setDefault(zone)
        dev.glassworks.engine.vitro.data.HaLocale.deviceZoneChanged(null)
    }

    private fun clock(card: String, wCss: Int, hCss: Int, rtl: Boolean = false): ClockCardView {
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = EntityStore(),
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN },
            callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            haConfig = { JSONObject().put("time_zone", "UTC") },
        )
        val c = ClockCardView(ctx, LovelaceParser.parseCard(JSONObject(card)))
        val holder = FrameLayout(activity).apply {
            if (rtl) layoutDirection = View.LAYOUT_DIRECTION_RTL
            addView(c, FrameLayout.LayoutParams((wCss * dp).toInt(), (hCss * dp).toInt()))
        }
        activity.setContentView(holder)
        val tenOhEight = java.util.GregorianCalendar(java.util.TimeZone.getTimeZone("UTC"), java.util.Locale.US).apply {
            clear(); set(2026, java.util.Calendar.NOVEMBER, 12, 10, 8)
        }.time
        VitroClock.freeze(tenOhEight.time)
        c.renderAt(tenOhEight)
        org.robolectric.shadows.ShadowLooper.idleMainLooper(50, java.util.concurrent.TimeUnit.MILLISECONDS)
        return c
    }

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** Where [v] draws from across [root], device px: its layout and its translation, and each parent's, up to [root]. */
    private fun xIn(v: View, root: View): Float {
        var x = 0f
        var c: View = v
        while (c !== root) {
            x += c.left + c.translationX
            c = c.parent as View
        }
        return x
    }

    private fun startOf(c: ClockCardView, text: String): Float = xIn(textView(c, text), c)

    private fun textView(c: ClockCardView, text: String): TextView {
        val views = all(c).filterIsInstance<TextView>()
        return views.firstOrNull { it.text.toString() == text }
            ?: throw AssertionError("no \"$text\" in ${views.map { it.text.toString() }}")
    }

    /** The device row [text]'s baseline is drawn on, from the card's top: its view's top and baseline, and each parent's. */
    private fun baselineOf(c: ClockCardView, text: String): Float {
        val v = textView(c, text)
        var y = v.baseline.toFloat()
        var p: View = v
        while (p !== c) {
            y += p.top + p.translationY
            p = p.parent as View
        }
        return y
    }

    @Test
    fun aSmallClockInANarrowCellStartsItsPartsWhereGeckoViewDoes() {
        // w150, `border: true` (a 56 px row). HA's runs: "10" at 236.85, "08" at 274.48 and "AM" at 305.75 CSS px, the card
        // at 204: 49.28, 105.72 and 152.63 device px in. Vitro's were 48, 105 and 152: its parts 41, 10 and 24 px wide,
        // where GeckoView's are 40.9, 9.55 and 23.1, and the 1.55 px wider group centered by a floored half.
        val c = clock("""{"type": "clock", "border": true}""", 150, 56)
        assertEquals("10", 49.28f, startOf(c, "10"), 0.2f)
        assertEquals("08", 105.72f, startOf(c, "08"), 0.2f)
        assertEquals("AM", 152.63f, startOf(c, "AM"), 0.2f)
    }

    @Test
    fun aMediumClockWiderThanItsCellOverflowsBothEdgesAsGeckoViewDoes() {
        // w150, `clock_size: medium` (a 120 px row): the 48 px digits are wider than the card, centered with the
        // overflow on both sides. HA's runs: "10" at 548.75, "08" at 620.05 and "AM" at 680.62 CSS px, the card at 552:
        // -4.88, 102.08 and 192.93 device px in. Vitro's were -5, 103 and 194: the minutes a px right of HA's.
        val c = clock("""{"type": "clock", "clock_size": "medium"}""", 150, 120)
        assertEquals("10", -4.88f, startOf(c, "10"), 0.2f)
        assertEquals("08", 102.08f, startOf(c, "08"), 0.2f)
        assertEquals("AM", 192.93f, startOf(c, "AM"), 0.2f)
    }

    @Test
    fun aWideCellPutsTheClockOnHasRunsToo() {
        // w324 passed the gates 0.78 px left of HA's: "10" at 845.85 and "AM" at 914.75 CSS px, the card at 726
        // (179.78 and 283.13 device px in), where Vitro's were 179 and 283.
        val c = clock("""{"type": "clock", "border": true}""", 324, 56)
        assertEquals("10", 179.78f, startOf(c, "10"), 0.2f)
        assertEquals("AM", 283.13f, startOf(c, "AM"), 0.2f)
    }

    // Down: where GeckoView draws each part's baseline. HA's dump (run 46932897871, frontend 20261125.1) gives each
    // run's line box: its top and its `line-height` (0.8 for the digits, 0.9 for AM/PM). GeckoView puts the baseline
    // under the line's top by the face's ascent rounded out to a device px plus half the leading, unrounded, and draws it
    // on the nearest device px (CssLineBoxSpan.geckoAbove). Roboto at 1.5x: ascent 1900 and descent 500 of 2048 units.

    @Test
    fun aSmallClocksAmPmSitsOnTheDigitsBaselineAsInGeckoView() {
        // w150, border: true. The digits' line (36 px, 28.8 high) starts at 27.60: 27.60 + 34 + (28.8 - 43) / 2 = 54.5,
        // drawn on 55. AM's (15 px, 13.5 high) at 42.90, the grid's bottom: 42.90 + 14 + (13.5 - 18) / 2 = 54.65, on 55.
        // Vitro's AM sat a px under its digits (the device's strips: AM's ink a row lower than HA's at w150 and w324).
        val c = clock("""{"type": "clock", "border": true}""", 150, 56)
        assertEquals("10", 55f, baselineOf(c, "10"), 0.01f)
        assertEquals("AM", 55f, baselineOf(c, "AM"), 0.01f)
    }

    @Test
    fun aMediumClocksAmPmSitsTwoPxUnderItsDigitsAsInGeckoView() {
        // w150, clock_size: medium. Digits (72 px, 57.6 high) from 61.20: 61.20 + 67 + (57.6 - 85) / 2 = 114.5, on 115.
        // AM (24 px, 21.6 high) from 97.20: 97.20 + 23 + (21.6 - 29) / 2 = 116.5, on 117. Vitro's AM was on 116.
        val c = clock("""{"type": "clock", "clock_size": "medium"}""", 150, 120)
        assertEquals("10", 115f, baselineOf(c, "10"), 0.01f)
        assertEquals("AM", 117f, baselineOf(c, "AM"), 0.01f)
    }

    @Test
    fun aLargeClocksAmPmSitsTwoPxUnderItsDigitsAsInGeckoView() {
        // w324, clock_size: large. Digits (96 px, 76.8 high) from 51.60: 51.60 + 90 + (76.8 - 114) / 2 = 123.0. AM (36 px,
        // 32.4 high) from 96.00: 96.00 + 34 + (32.4 - 43) / 2 = 124.7, on 125. Vitro's AM was on 124 (a row high in the
        // strips, under the gates).
        val c = clock("""{"type": "clock", "clock_size": "large"}""", 324, 120)
        assertEquals("10", 123f, baselineOf(c, "10"), 0.01f)
        assertEquals("AM", 125f, baselineOf(c, "AM"), 0.01f)
    }

    @Test
    fun aClockWithADateCentersTheTimeAndTheDateTogetherAsInGeckoView() {
        // clock-date at w324: a large 12-hour clock over "Thursday November 12". HA centers the digits' line, the date
        // container's 4 px margin and the date's line together: the digits' line starts at 27.30, AM's at 71.70 and the
        // date's text box (its 34 px ascent over the baseline) at 111.40. Vitro centered the digits as if there were no date
        // and hung the date under them: 24 px lower (the digits at 33 + ..., the date's box at 136).
        //
        // The date's line: `.date { line-height: 1.1 }` around `ha-marquee-text`, whose `.marquee-text` is an inline-block
        // with `vertical-align: middle`. The block is the 39.6 px line; its middle sits half the rounded x-height (19 px)
        // over the line's baseline, and it reaches past the strut (32.3 over, 7.3 under) below: the line box is
        // max(32.3, 9.5 + 19.8) + max(7.3, 19.8 - 9.5) = 42.6. The column is 76.8 + 6 + 42.6 = 125.4, centered in 132 under
        // the 24 px padding: 27.30. Digits 27.30 + 71.4 = 98.7, on 99; AM 71.70 + 28.7 = 100.4, on 100; the date's baseline
        // 111.40 + 34 = 145.4, on 145.
        val c = clock(
            """{"type": "clock", "clock_size": "large", "time_format": "12", "date_format": ["weekday-long", "month-long", "day-numeric"]}""",
            324, 120,
        )
        assertEquals("10", 99f, baselineOf(c, "10"), 0.01f)
        assertEquals("AM", 100f, baselineOf(c, "AM"), 0.01f)
        assertEquals("date", 145f, baselineOf(c, "Thursday November 12"), 0.01f)
        // Across: HA's date starts at 56.88 (372.22 px of text centered in 438), where Vitro's whole-px width and floored
        // half put it at 56.
        assertEquals("date x", 56.88f, startOf(c, "Thursday November 12"), 0.2f)
        assertEquals("10 x", 84.38f, startOf(c, "10"), 0.2f)
    }

    @Test
    fun aRightToLeftDashboardPutsAStartClockAtTheRightAndAnEndClockAtTheLeft() {
        // A Hebrew or Arabic dashboard: `justify-content: flex-start` is the container's right edge and `flex-end` its
        // left, as LinearLayout places the grid. The fraction Vitro adds to Android's whole px took START for LEFT and
        // END for RIGHT, and moved the grid back across the card. Each one in right-to-left is the other in left-to-right.
        activity.applicationInfo.flags = activity.applicationInfo.flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
        fun at(justify: String, rtl: Boolean): ClockCardView = clock(
            """{"type": "clock", "border": true, "card_mod": {"style": {"hui-clock-card-digital$": "div.clock-container { justify-content: $justify; }"}}}""",
            324, 56, rtl,
        )
        val rtlStart = at("flex-start", rtl = true)
        assertEquals(View.LAYOUT_DIRECTION_RTL, rtlStart.layoutDirection)
        val rtlStartX = startOf(rtlStart, "10")
        val rtlCenterX = startOf(at("center", rtl = true), "10")
        val rtlEndX = startOf(at("flex-end", rtl = true), "10")
        val ltrStartX = startOf(at("flex-start", rtl = false), "10")
        val ltrCenterX = startOf(at("center", rtl = false), "10")
        val ltrEndX = startOf(at("flex-end", rtl = false), "10")
        assertTrue("left to right: start $ltrStartX, center $ltrCenterX, end $ltrEndX", ltrStartX < ltrCenterX && ltrCenterX < ltrEndX)
        assertEquals("start, right to left, is end left to right", ltrEndX, rtlStartX, 0.01f)
        assertEquals("center either way", ltrCenterX, rtlCenterX, 0.01f)
        assertEquals("end, right to left, is start left to right", ltrStartX, rtlEndX, 0.01f)
        // On a panel no app declares `supportsRtl`: the views stay left to right, and the language says it.
        dev.glassworks.engine.vitro.data.HaLocale.set(dev.glassworks.engine.vitro.data.FrontendLocale(language = "he", timeFormat = "12"), notify = false)
        try {
            val start = at("flex-start", rtl = false)
            assertEquals(View.LAYOUT_DIRECTION_LTR, start.layoutDirection)
            assertTrue("a Hebrew page starts at the right: ${startOf(start, "10")}, center $ltrCenterX", startOf(start, "10") > ltrCenterX + 20)
            assertTrue("and ends at the left", startOf(at("flex-end", rtl = false), "10") < ltrCenterX - 20)
        } finally {
            dev.glassworks.engine.vitro.data.HaLocale.set(dev.glassworks.engine.vitro.data.FrontendLocale(), notify = false)
        }
    }

    @Test
    fun theDatesMiddleIsHalfItsOwnFontsXHeight() {
        // `.marquee-text`'s `vertical-align: middle` sits half the parent's x-height over the baseline, rounded to a device
        // px: Roboto's 1082 of 2048 (19 px at 36 px, the clock-date numbers above). Inter's follows its optical size: 1118
        // at `opsz` 14 (20 px at 36 px), 1083.6 at 24 (19 px), where the date read Roboto's whatever its font.
        val roboto = android.graphics.Paint().apply { typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL); textSize = 36f }
        assertEquals(1082f / 2048f * 36f, GeckoMiddleIcon.xHeight(roboto), 0.05f)
        assertEquals(19, Math.round(GeckoMiddleIcon.xHeight(roboto)))
        fun inter(opsz: Float) = android.graphics.Paint().apply { typeface = dev.glassworks.ui.Inter.typeface(activity, dev.glassworks.ui.Inter.REGULAR, opsz); textSize = 36f }
        assertEquals(1118f / 2048f * 36f, GeckoMiddleIcon.xHeight(inter(14f)), 0.05f)
        assertEquals(20, Math.round(GeckoMiddleIcon.xHeight(inter(14f))))
        assertEquals(1083.56f / 2048f * 36f, GeckoMiddleIcon.xHeight(inter(24f)), 0.05f)
    }

    @Test
    fun aDateWiderThanItsCardScrollsUntilHeldAtItsStartAndShowsOnlyWhatItsBoxCuts() {
        // clock-date and locale-fr-clock at w150 (#1347): the date is wider than the card, so HA's `ha-marquee-text`
        // scrolls it, by requestAnimationFrame, which the run's web probe stops at its start (`freeze`). Vitro's line kept
        // scrolling (CI: HA's "Thursday No…" against Vitro's "…y November"), and the dump read the whole date because the
        // line cut it inside its own draw, where nothing reading the view's clips could see it.
        val c = clock(
            """{"type": "clock", "clock_size": "large", "time_format": "12", "date_format": ["weekday-long", "month-long", "day-numeric"]}""",
            150, 120,
        )
        val date = textView(c, "Thursday November 12")
        val line = date.parent as View
        assertTrue("the date is wider than its line: ${date.width} > ${line.width}", date.width > line.width)
        // A date too long for its box starts at the box's start, and the marquee moves it left from there.
        assertEquals(0, date.left)
        org.robolectric.shadows.ShadowLooper.idleMainLooper(3, java.util.concurrent.TimeUnit.SECONDS)
        assertTrue("it scrolls: ${date.translationX}", date.translationX < -dp)
        (line as dev.glassworks.engine.vitro.ui.HoldsStill).holdStill()
        assertEquals("held at its start", 0f, date.translationX, 0f)
        org.robolectric.shadows.ShadowLooper.idleMainLooper(5, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals("and kept there", 0f, date.translationX, 0f)
        // `overflow: hidden` as the line's clip bounds, across the whole box, so the dump reads the date where it's cut.
        val clip = line.clipBounds
        assertTrue("a clip", clip != null)
        assertEquals(0, clip!!.left)
        assertEquals(line.width, clip.right)
        assertTrue("the line box: ${clip.top}..${clip.bottom} in ${line.height}", clip.top >= 0 && clip.bottom <= line.height + 1 && clip.height() > 0)
    }

    @Test
    fun aGlyphThatReachesLeftOfTheDatesStartIsDrawnWhole() {
        // locale-fr-clock at w324 and w672 (#1347): the hook of "jeudi"'s "j" reaches left of the text's start, under the
        // baseline. HA's page draws it; Vitro cut the text at its own view's left edge, so those few device px held only
        // the card's background (CI: web #7c7c7c, Vitro #1c1c1c), outside every text box and so in the ink gate.
        dev.glassworks.engine.vitro.data.HaLocale.set(dev.glassworks.engine.vitro.data.FrontendLocale(language = "fr"), notify = false)
        try {
            val c = clock(
                """{"type": "clock", "clock_size": "large", "date_format": ["weekday-long", "day-numeric", "month-long", "year-numeric"]}""",
                324, 120,
            )
            val date = textView(c, "jeudi 12 novembre 2026")
            val bmp = android.graphics.Bitmap.createBitmap(c.width, c.height, android.graphics.Bitmap.Config.ARGB_8888)
            c.draw(android.graphics.Canvas(bmp))
            val left = Math.round(xIn(date, c))
            val base = Math.round(baselineOf(c, "jeudi 12 novembre 2026"))
            val bg = bmp.getPixel(left - 6, base - 20)
            fun lum(p: Int) = (android.graphics.Color.red(p) + android.graphics.Color.green(p) + android.graphics.Color.blue(p)) / 3
            // The columns left of the view, from the baseline down through the descender.
            var ink = 0
            for (x in left - 4 until left) for (y in base until base + 12) if (lum(bmp.getPixel(x, y)) - lum(bg) > 40) ink++
            val glyph = android.graphics.Rect().also { date.paint.getTextBounds("j", 0, 1, it) }
            assertTrue("the j reaches left of its origin: ${glyph.left}", glyph.left < 0)
            assertTrue("the j's hook is drawn left of the text's start ($ink px of ink)", ink > 0)
            // Still at HA's opacity: `.date { opacity: 0.8 }`, the text's color (#e1e1e1) over the card's background.
            assertEquals(0.8f, (date.parent as View).alpha * date.alpha, 1e-4f)
        } finally {
            dev.glassworks.engine.vitro.data.HaLocale.set(dev.glassworks.engine.vitro.data.FrontendLocale(), notify = false)
        }
    }
}
