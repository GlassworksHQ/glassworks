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
import android.view.ViewGroup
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
 * ink at w324 and w672 on the device run (46917921912, S1 frame, 1.5x) with the thermometer the worst square. HA's
 * numbers here are that run's: its dump's text boxes and its screenshot's pixels.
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

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun offsetIn(v: View, root: View): Pair<Int, Int> {
        var x = 0; var y = 0
        var c: View = v
        while (c !== root) { x += c.left; y += c.top; c = c.parent as View }
        return x to y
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
    fun theSmallDialsThermometerSitsInHasColumns() {
        // w150, the small dial: a 14 px icon (21 device px) by 14 px text, its line 64.51 px in, drawn from 65. HA's ink
        // spans columns 71 to 79 of the card; Vitro's spanned 70 to 78. (Its rows, 333 to 350 in HA, stay a row high:
        // the whole small dial sits about half a px above HA's, its ring too, which this fix doesn't touch.)
        val b = render(heatPump(150f))
        val box = inkBox(b, 56, 322, 92, 360)
        assertEquals(listOf(71, 79), listOf(box[0], box[2]))
    }

    @Test
    fun theCurrentTemperaturesDotStartsHalfAUnitBeforeItsValueAsHasDashDoes() {
        // `_strokeCircleDashArc`: a zero-length dash at `-(p·L - 0.5)`, so its center is 0.5 of the ring's 320 units
        // before 17.5 °C's angle: 135 + 270 × 1.5 / 15 = 162°, less 0.198°. On the device Vitro's dot sat 0.85 px
        // clockwise of HA's at w324 and w672.
        val card = heatPump(324f)
        val dial = all(card).filterIsInstance<ThermostatDialView>().single()
        val (ox, oy) = offsetIn(dial, card)
        val size = minOf(dial.width, dial.height).toDouble()
        val r = size * 145.0 / 320.0
        val cx = ox + dial.width / 2.0
        val cy = oy + dial.height / 2.0 + dial.centerShiftY
        val a = Math.toRadians(162.0 - Math.toDegrees(0.5 / 145.0))
        val ex = cx + r * cos(a)
        val ey = cy + r * sin(a)
        val (x, y) = centroid(render(card), (ex - 10).toInt(), (ey - 10).toInt(), (ex + 11).toInt(), (ey + 11).toInt())
        assertEquals("x", ex, x, 0.1)
        assertEquals("y", ey, y, 0.1)
    }
}
