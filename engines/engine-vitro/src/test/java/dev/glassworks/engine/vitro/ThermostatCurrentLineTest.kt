/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.View.MeasureSpec
import dev.glassworks.engine.vitro.cards.GeckoDialBox
import dev.glassworks.engine.vitro.cards.GeckoInfoColumn
import dev.glassworks.engine.vitro.cards.GeckoMiddleIcon
import dev.glassworks.engine.vitro.cards.ThermostatCardView
import dev.glassworks.engine.vitro.cards.ThermostatDialView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.cos
import kotlin.math.sin

/**
 * The thermostat's current-temperature line and dot, off (#1314): `thermostat` and `m-thermostat-climate-off` failed
 * ink at w324 and w672 on the device run (46917921912, S1 frame, 1.5x) with the thermometer the worst square, and at
 * w150 with the whole small dial half a px high (46932897871). HA's numbers here are those runs': their dumps' text
 * boxes and their screenshots' pixels.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class ThermostatCurrentLineTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val dp: Float get() = activity.resources.displayMetrics.density

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    /** `thermostat`'s fixture: the heat pump, off, 17.5 °C on a 16 to 31 ring, in a sections cell 312 px tall. */
    private fun heatPump(widthCss: Float): ThermostatCardView {
        store.putLocal(
            EntityState(
                "climate.heat_pump", "off",
                mapOf(
                    "friendly_name" to "Heat Pump", "hvac_modes" to listOf("off", "heat", "cool", "auto", "dry", "fan_only"),
                    "min_temp" to 16, "max_temp" to 31, "target_temp_step" to 0.5, "current_temperature" to 17.5,
                    "hvac_action" to "off", "supported_features" to 395,
                ),
            ),
        )
        val c = ThermostatCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "thermostat", "entity": "climate.heat_pump"}""")))
        c.measure(
            MeasureSpec.makeMeasureSpec((widthCss * dp).toInt(), MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec((312f * dp).toInt(), MeasureSpec.EXACTLY),
        )
        c.layout(0, 0, c.measuredWidth, c.measuredHeight)
        return c
    }

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun render(v: View): Bitmap =
        Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it)) }

    private fun luma(c: Int) = 0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)

    /**
     * The ink centroid (device px, pixel centers at +0.5) of what's lighter than the card in [x0, x1) × [y0, y1):
     * each pixel weighed by how far it's above the window's background (its darkest edge pixel), as the run's
     * screenshots were read.
     */
    private fun centroid(b: Bitmap, x0: Int, y0: Int, x1: Int, y1: Int): Pair<Double, Double> {
        var bg = Double.MAX_VALUE
        for (x in x0 until x1) { bg = minOf(bg, luma(b.getPixel(x, y0)), luma(b.getPixel(x, y1 - 1))) }
        var sw = 0.0; var sx = 0.0; var sy = 0.0
        for (y in y0 until y1) for (x in x0 until x1) {
            // Over 20 of luma: the glyph and the dot, not the ring's track (13 over the card) they cross.
            val d = luma(b.getPixel(x, y)) - bg
            val w = if (d > 20.0) d else 0.0
            sw += w; sx += w * (x + 0.5); sy += w * (y + 0.5)
        }
        return sx / sw to sy / sw
    }

    /**
     * The box (left, top, right, bottom, inclusive device px) of what's well above the window's background (its darkest
     * edge pixel, by more than 40 of luma) in [x0, x1) × [y0, y1): the run's screenshots were read so.
     */
    private fun inkBox(b: Bitmap, x0: Int, y0: Int, x1: Int, y1: Int): List<Int> {
        var bg = Double.MAX_VALUE
        for (x in x0 until x1) { bg = minOf(bg, luma(b.getPixel(x, y0)), luma(b.getPixel(x, y1 - 1))) }
        var l = Int.MAX_VALUE; var t = Int.MAX_VALUE; var r = -1; var bt = -1
        for (y in y0 until y1) for (x in x0 until x1) {
            if (luma(b.getPixel(x, y)) - bg > 40.0) { l = minOf(l, x); t = minOf(t, y); r = maxOf(r, x); bt = maxOf(bt, y) }
        }
        return listOf(l, t, r, bt)
    }

    @Test
    fun aGeckoMiddleIconSitsHalfARoundedXHeightOverTheBaselineAndFivePercentOfItsLineUp() {
        // 16 px Roboto at 1.5x: an x-height of 12.68 px that GeckoView rounds to 13, a 24 px icon, a 38.4 px line.
        // 27.7 down a line at 324.0 (HA's: its "17.5 °C" box at 219.13 CSS px under the card's top, 23 px of ascent):
        // 351.7 - 6.5 - 12 - 1.92 = 331.28, drawn at 331.
        assertEquals(331.28f, GeckoMiddleIcon.top(351.7f, 24f, 24f, 38.4f), 0.01f)
        assertEquals(331f, GeckoMiddleIcon.snap(331.28f))
        // 14 px (the small dial, w150): 11.09 rounds to 11; 21 px icon, 33.6 px line: 348.2 - 5.5 - 10.5 - 1.68 = 330.52.
        assertEquals(330.52f, GeckoMiddleIcon.top(348.2f, 21f, 21f, 33.6f), 0.01f)
        assertEquals(331f, GeckoMiddleIcon.snap(330.52f))
        // A half px goes down the page, as HA's w150 line's left (88.5) went right to 89.
        assertEquals(89f, GeckoMiddleIcon.snap(88.5f))
    }

    @Test
    fun theThermometerSitsOnTheDevicePxHaDrawsItOn() {
        // w324: HA's line is 16 + 4.08 + 52.98 = 73.07 CSS px about the card's middle (162), so the icon starts at
        // 125.47 CSS px, 188.2 device px, and 331.28 px down (above): GeckoView draws it from (188, 331). In HA's
        // screenshot its ink spans columns 195 to 204 and rows 333 to 352 of the card, crisp. Vitro drew it from
        // (187.5, 330.3), its ink from column 194 and row 332: Android measured the space 7 px and the text 80, where
        // GeckoView has 6.09 and 79.47, and the icon was centered on the line, raised 5 % of itself.
        val b = render(heatPump(324f))
        assertEquals(listOf(195, 333, 204, 352), inkBox(b, 180, 322, 216, 362))
    }

    @Test
    fun theSmallDialsThermometerSitsWhereHaDrawsIt() {
        // w150, the small dial: a 14 px icon (21 device px) by 14 px text, its line 64.51 px in, drawn from 65. HA's ink
        // spans columns 71 to 79 of the card, its ink centroid 342.67 down (the glyph from 332.75 to 350.25, drawn from
        // 331). Vitro's sat a row higher: it centered the info's 0.33 px overflow, where HA's current line shrinks to
        // fit (GeckoInfoColumn), so its baseline sat at 347.95, not HA's 348.2, and the icon's 330.27 rounded to 330.
        // (The rows' ink box isn't compared: the round top's quarter-covered row is 39 over the card in GeckoView and
        // 49 here, either side of the 40 the box takes.)
        val b = render(heatPump(150f))
        val box = inkBox(b, 56, 322, 92, 360)
        assertEquals(listOf(71, 79), listOf(box[0], box[2]))
        assertEquals(342.67, centroid(b, 62, 322, 84, 360).second, 0.2)
    }

    /**
     * The track's coverage-weighted middle (pixel centers at +0.5) along row or column [line] over [from, to): luma
     * above the window's darkest end, the track's 13 over the card and its anti-aliased edges.
     */
    private fun trackMiddle(b: Bitmap, line: Int, from: Int, to: Int, across: Boolean): Double {
        fun at(i: Int) = luma(if (across) b.getPixel(i, line) else b.getPixel(line, i))
        val bg = minOf(at(from), at(to - 1))
        var sw = 0.0; var s = 0.0
        for (i in from until to) { val d = at(i) - bg; if (d > 0.5) { sw += d; s += d * (i + 0.5) } }
        return s / sw
    }

    @Test
    fun theRingIsDrawnFromHasSvgBoxRoundedToADevicePx() {
        // w324: the card's border is one device px, so its container is 394 px (262.67 CSS px) and HA caps the dial at
        // the container's clientHeight, 263 px: 394.5 device px, its box from (45.75, 72.75), drawn from (46, 73).
        // HA's ring is centered at (243.25, 270.25), radius 178.76: on the device run its track's middle crossed row
        // 270 at 64.50 and 422.07. Vitro's whole-px 394 px dial was centered at (243, 270), radius 178.53: 64.47 and
        // 421.53, half a px narrower.
        val b = render(heatPump(324f))
        assertEquals("left", 243.25 - 178.76, trackMiddle(b, 270, 44, 86, true), 0.1)
        assertEquals("right", 243.25 + 178.76, trackMiddle(b, 270, 402, 442, true), 0.1)
        // w150: a 199 px dial whose box starts 182.5 px down, drawn from 183, so its middle is at 282.5 and the track's
        // middle crosses the card's middle column at 282.5 - 90.17 = 192.33. On the device HA's ring was 0.47 px below
        // Vitro's, which drew it from 182.5.
        val s = render(heatPump(150f))
        assertEquals("top", 282.5 - 90.17, trackMiddle(s, 112, 178, 206, false), 0.1)
    }

    @Test
    fun theCurrentTemperaturesDotStartsHalfAUnitBeforeItsValueOnHasRing() {
        // `_strokeCircleDashArc`: a zero-length dash at `-(p·L - 0.5)`, so its center is 0.5 of the ring's 320 units
        // before 17.5 °C's angle: 135 + 270 × 1.5 / 15 = 162°, less 0.198°, on HA's ring (above): (73.43, 326.08) at
        // w324. The device run's HA dot was at (73.35, 326.03); on Vitro's whole-px ring the dot was at (73.40, 325.75).
        val a = Math.toRadians(162.0 - Math.toDegrees(0.5 / 145.0))
        val ex = 243.25 + 178.76 * cos(a)
        val ey = 270.25 + 178.76 * sin(a)
        val (x, y) = centroid(render(heatPump(324f)), (ex - 10).toInt(), (ey - 10).toInt(), (ex + 11).toInt(), (ey + 11).toInt())
        assertEquals("x", ex, x, 0.1)
        assertEquals("y", ey, y, 0.1)
    }

    @Test
    fun hasDialBoxComesFromTheContainersRoundedHeight() {
        // w324 (a 484 px content box inside the border, which the container spans, 394 px tall) and w150 (223).
        assertEquals(394.5f, GeckoDialBox.size(484, 394, true, 1.5f), 0.001f)
        assertEquals(-0.25f, GeckoDialBox.top(394.5f, 394, 1.5f), 0.001f)
        assertEquals(44.75f, GeckoDialBox.left(394.5f, 484), 0.001f)
        assertEquals(199f, GeckoDialBox.size(223, 394, true, 1.5f), 0.001f)
        assertEquals(109.5f, GeckoDialBox.top(199f, 394, 1.5f), 0.001f)
        // A masonry column has no cap: 16 px narrower than the card, 320 px at most.
        assertEquals(480f, GeckoDialBox.size(700, 0, false, 1.5f), 0.001f)
        // Rounded half up, as the run's w150 dial went from 182.5 to 183 and w498's from 176.25 to 176.
        assertEquals(183f, GeckoDialBox.snap(182.5f))
        assertEquals(176f, GeckoDialBox.snap(176.25f))
        assertEquals(0f, GeckoDialBox.snap(-0.25f))
    }

    @Test
    fun anOverflowingInfoColumnShrinksItsLabelLinesFirst() {
        // w150 off: an empty label (21 CSS px, its min-height), "Off" (57.6) and the current line (22.4), 2 px gaps, in
        // 104.67: the current line gives the 0.33 px (0.5 device px), the empty label can't.
        val (label, cur) = GeckoInfoColumn.shrink(31.5f, 33.6f, 31.5f, 157f - 86.4f - 6f)
        assertEquals(31.5f, label, 0.001f)
        assertEquals(33.1f, cur, 0.001f)
        // Two lines of text share it by their heights; neither goes under 1.5 em, and what's left overflows.
        assertEquals(33.35f to 33.35f, GeckoInfoColumn.shrink(33.6f, 33.6f, 31.5f, 66.7f).let { (a, b) -> (Math.round(a * 100) / 100f) to (Math.round(b * 100) / 100f) })
        assertEquals(31.5f to 31.5f, GeckoInfoColumn.shrink(33.6f, 33.6f, 31.5f, 50f))
        // Room enough: nothing moves.
        assertEquals(33.6f to 33.6f, GeckoInfoColumn.shrink(33.6f, 33.6f, 31.5f, 80f))
    }

    @Test
    fun aHeatingDialWithNoRoomDrawsWithoutItsGlow() {
        // GeckoDialBox gives a dial 0 px when its container is under half a CSS px tall (1 device px at 3x) or the card
        // is narrower than the dial's 16 px of margin, while the dial's view can still have a px to draw in. The glow's
        // RadialGradient of radius 0 threw from onDraw.
        assertEquals(0f, GeckoDialBox.size((12 * dp).toInt(), (312 * dp).toInt(), fixed = true, dp = dp), 0f)
        assertEquals(0f, GeckoDialBox.size((324 * dp).toInt(), 1, fixed = true, dp = 3f), 0f)
        store.putLocal(
            EntityState(
                "climate.tiny", "heat",
                mapOf("friendly_name" to "Tiny", "hvac_modes" to listOf("off", "heat"), "min_temp" to 7, "max_temp" to 35,
                    "temperature" to 21, "current_temperature" to 19, "hvac_action" to "heating"),
            ),
        )
        val c = ThermostatCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "thermostat", "entity": "climate.tiny"}""")))
        c.measure(MeasureSpec.makeMeasureSpec((324 * dp).toInt(), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec((312 * dp).toInt(), MeasureSpec.EXACTLY))
        c.layout(0, 0, c.measuredWidth, c.measuredHeight)
        val dial = all(c).filterIsInstance<ThermostatDialView>().single()
        dial.layout(dial.left, dial.top, dial.left + 40, dial.top + 1)
        dial.setGeckoBox(0f, dial.left.toFloat(), dial.top.toFloat())
        Bitmap.createBitmap(40, 1, Bitmap.Config.ARGB_8888).also { dial.draw(Canvas(it)) }
    }
}
