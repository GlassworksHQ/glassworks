/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.Chips
import dev.glassworks.engine.vitro.cards.CssFlex
import dev.glassworks.engine.vitro.cards.energyChartHeader
import dev.glassworks.engine.vitro.cards.energyChip
import dev.glassworks.engine.vitro.ui.CardSurface
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.ceil

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EnergyHeaderTest {
    @Test @Config(qualifiers = "mdpi") fun at1() = outlines()
    @Test @Config(qualifiers = "213dpi") fun at133() = outlines()
    @Test @Config(qualifiers = "hdpi") fun at15() = outlines()
    @Test @Config(qualifiers = "xhdpi") fun at2() = outlines()
    @Test @Config(qualifiers = "420dpi") fun at2625() = outlines()

    private fun outlines() {
        val ctx = testContext(Robolectric.buildActivity(Activity::class.java).setup().get())
        // Different fractional widths expose the rounding at different densities.
        val examples = listOf(listOf("8.45 kWh", "$0.67"), listOf("12.4 kWh", "$1.09"),
            listOf("23 kWh", "$2.15"), listOf("4.7 kWh", "$0.3"))
        for ((i, labels) in examples.withIndex()) {
            val chips = Chips(ctx)
            val totals = labels.map { energyChip(ctx, it, it).also { chip -> chips.addView(chip) } }
            val header = energyChartHeader(ctx, "Energy usage", chips) as ViewGroup
            val title = header.getChildAt(0) as TextView
            val fit = header.paddingLeft + header.paddingRight + ceil(CssFlex.width(title) + chips.natural()).toInt()
            val photo = ctx.px(324f) - 2 * CardSurface.borderPx(1f, ctx.dp)
            val narrow = ctx.px(210f)
            for (width in listOf(photo, fit, fit - 1, fit - 2, narrow)) {
                header.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), 0)
                header.layout(0, 0, width, header.measuredHeight)
                fun bitmap() = Bitmap.createBitmap(width, header.height, Bitmap.Config.ARGB_8888)
                val actual = bitmap().also { header.draw(Canvas(it)) }
                // Draw the same title and totals at their laid-out positions, without the row's clip.
                val expected = bitmap()
                val canvas = Canvas(expected)
                fun draw(view: View, x: Int, y: Int) {
                    canvas.save()
                    canvas.translate(x.toFloat(), y.toFloat())
                    canvas.clipRect(0, 0, view.width, view.height)
                    view.draw(canvas)
                    canvas.restore()
                }
                draw(title, title.left, title.top)
                for (v in totals) draw(v, chips.left + v.left, chips.top + v.top)
                val details = "${ctx.dp}x $labels at $width (fit=$fit)"
                if (width == fit) assertTrue(details, title.lineCount == 1 && totals.last().top == 0)
                if (width == narrow) assertTrue(details, title.lineCount == 2 && totals.last().top > 0)
                System.getProperty("vitro.mockupDir")?.let { dir ->
                    val file = File(File(dir).apply { mkdirs() }, "${ctx.dp}-$i-$width.png")
                    file.outputStream().use { actual.compress(Bitmap.CompressFormat.PNG, 100, it) }
                }
                assertTrue("Clipped outline at $details", expected.sameAs(actual))
            }
        }
    }
}
