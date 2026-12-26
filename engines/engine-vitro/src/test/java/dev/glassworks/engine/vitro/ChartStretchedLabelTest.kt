/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import dev.glassworks.engine.vitro.cards.ChartScene
import dev.glassworks.engine.vitro.cards.ChartView
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.cssTypeface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs
import kotlin.math.max

/**
 * A chart label on a canvas GeckoView stretches (#1306): `history-graph-timeline` at w672, whose 639 CSS px chart is a
 * 958 px bitmap shown 959 px wide at 1.5x. HA's "8:00 PM", in the bitmap's middle, lands half a device px from its own
 * raster and comes out filtered over the next column (on the device, its strokes' edges a column wider and their peaks about 205 where a sharp one's reach 225), while
 * the labels near either edge stay nearly sharp. Vitro drew every label sharp, straight under the stretch, and the shape
 * gate read that one label at SSIM 0.47 on every CI run.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class ChartStretchedLabelTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val density = 1.5f

    /** A chart [widthPx] device px wide and 60 CSS px tall with one 12 px label centered at [xCss], 40 CSS px down. */
    private fun chart(widthPx: Int, xCss: Float): Bitmap {
        val v = ChartView(activity, density)
        v.heightCss = 60f
        v.setSizedScene { _, _ ->
            ChartScene().apply { text(ChartScene.Text("8:00 PM", xCss, 40f, Paint.Align.CENTER, Color.WHITE, false)) }
        }
        v.measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(90, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, widthPx, 90)
        settleChartLabels()
        return Bitmap.createBitmap(widthPx + 2, 90, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it)) }
    }

    /**
     * What GeckoView shows: the label drawn by zrender into the canvas' whole bitmap ([bitmapW] px, at the density), and
     * that bitmap shown filtered over [shownW] device px.
     */
    private fun gecko(bitmapW: Int, shownW: Int, xCss: Float): Bitmap {
        val whole = Bitmap.createBitmap(bitmapW, 90, Bitmap.Config.ARGB_8888)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            cssTypeface = VitroFonts.system(400); textSize = 12f; color = Color.WHITE; textAlign = Paint.Align.CENTER
        }
        val d = density
        Canvas(whole).apply { scale(d, d) }.drawText("8:00 PM", xCss, ChartView.baselineY(40f, 12f, d), p)
        val out = Bitmap.createBitmap(bitmapW + 2, 90, Bitmap.Config.ARGB_8888)
        Canvas(out).apply { scale(shownW.toFloat() / bitmapW, 1f) }.drawBitmap(whole, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
        return out
    }

    private fun maxDiff(a: Bitmap, b: Bitmap): Int {
        var d = 0
        // White text on a transparent canvas: its coverage is the alpha.
        for (y in 0 until a.height) for (x in 0 until a.width) d = max(d, abs(Color.alpha(a.getPixel(x, y)) - Color.alpha(b.getPixel(x, y))))
        return d
    }

    /** Where the label's ink sits across, its coverage-weighted mean column center (px). */
    private fun centroid(b: Bitmap): Double {
        var m = 0.0; var sum = 0.0
        for (y in 0 until b.height) for (x in 0 until b.width) {
            val a = Color.alpha(b.getPixel(x, y)).toDouble()
            m += a; sum += a * (x + 0.5)
        }
        return sum / m
    }

    /** Where a column center [c] of a [bitmapW] px bitmap lands shown [shownW] px wide: GeckoView samples each px at its center. */
    private fun shown(c: Double, bitmapW: Int, shownW: Int) = c * shownW / bitmapW

    @Test
    fun aLabelInAStretchedCanvasMiddleIsDrawnAsGeckoViewComposites() {
        // 958 device px: a 638.67 CSS px box, which ECharts takes as 639; its bitmap 958 px, shown 959 wide.
        val mid = 639f / 2f
        val vitro = chart(958, mid)
        val raster = gecko(958, 958, mid)
        // The glyphs move with the bitmap, half a px here (479 * 1/958), not to the next whole px.
        val want = shown(centroid(raster), 958, 959)
        assertEquals("moved ${want - centroid(raster)} px", want, centroid(vitro), 0.03)
        assertTrue("half a px: ${want - centroid(raster)}", want - centroid(raster) in 0.45..0.55)
        // And filtered: the strokes' edges spread over the next column, where the raster alone is sharp.
        assertTrue("filtered: it differs from the raster by ${maxDiff(vitro, shifted(raster))}", maxDiff(vitro, shifted(raster)) > 24)
    }

    /** [b] moved a whole px right: the raster where Android would put it, sharp, drawn straight under the stretch. */
    private fun shifted(b: Bitmap): Bitmap = Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888).also { Canvas(it).drawBitmap(b, 1f, 0f, null) }

    @Test
    fun aLabelNearTheCanvasStartMovesAsLittleAsItsBitmapDoes() {
        // 30 CSS px in: the stretch moves its glyphs a few hundredths of a px, and they stay as sharp as they're drawn.
        val vitro = chart(958, 30f)
        val raster = gecko(958, 958, 30f)
        assertEquals(shown(centroid(raster), 958, 959), centroid(vitro), 0.03)
        assertTrue("nearly the raster: ${maxDiff(vitro, raster)}", maxDiff(vitro, raster) <= 24)
    }

    @Test
    fun aCanvasThatIsntStretchedDrawsItsLabelsStraight() {
        // 696 device px: a 464 CSS px box, a whole 696 px bitmap, no stretch; the label is drawn as before.
        val vitro = chart(696, 232f)
        assertTrue("max diff ${maxDiff(vitro, gecko(696, 696, 232f))}", maxDiff(vitro, gecko(696, 696, 232f)) <= 2)
    }
}
