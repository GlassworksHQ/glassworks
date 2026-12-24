/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.View.MeasureSpec
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.cards.CssBox
import dev.glassworks.engine.vitro.cards.LightModeBar
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Where the light dialog's mode buttons stand, and how big its favorite colors are (#2244). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class LightModeBarTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    /** Each child's left and right in a dialog [across] px wide: button, line, three buttons. */
    private fun places(dp: Float, across: Int): List<Pair<Int, Int>> {
        val bar = LightModeBar(activity, dp).apply {
            addView(View(activity))
            addLine(Color.GRAY)
            repeat(3) { addView(View(activity)) }
        }
        val dialog = LinearLayout(activity).apply { addView(bar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)); orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        dialog.measure(MeasureSpec.makeMeasureSpec(across, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(100, MeasureSpec.EXACTLY))
        dialog.layout(0, 0, across, 100)
        return (0 until bar.childCount).map { bar.getChildAt(it).let { v -> bar.left + v.left to bar.left + v.right } }
    }

    @Test fun theLineTakesItsWholeRoom() {
        // Read off Home Assistant's own dialog at 1.5: its line is at 374 to 376, and what follows a pixel on from ours before.
        assertEquals(listOf(301 to 373, 374 to 376, 377 to 449, 449 to 521, 521 to 593), places(1.5f, 894))
        assertEquals(listOf(103 to 151, 152 to 153, 154 to 202, 202 to 250, 250 to 298), places(1f, 401))
    }

    @Test fun aTransparentBorderTakesNothingOffTheColor() {
        val b = Bitmap.createBitmap(60, 60, Bitmap.Config.ARGB_8888)
        CssBox(Color.RED, 999f, 1, Color.TRANSPARENT).apply { setBounds(0, 0, 60, 60) }.draw(Canvas(b))
        // Its outermost pixel is a little of the circle's curve; a fill half a pixel in leaves about half of it.
        assertEquals("out to its edge", 255, Color.alpha(b.getPixel(0, 30)), 25)
        CssBox(Color.RED, 999f, 1, 0x80000000.toInt()).apply { setBounds(0, 0, 60, 60) }.draw(Canvas(b.apply { eraseColor(0) }))
        assertEquals("the fill is under the border", 0x7F, Color.red(b.getPixel(0, 30)), 20)
        assertEquals(255, Color.alpha(b.getPixel(0, 30)), 25)
    }

    private fun assertEquals(a: Int, b: Int, by: Int) = assertEquals("", a, b, by)
    private fun assertEquals(what: String, a: Int, b: Int, by: Int) = org.junit.Assert.assertEquals(what, a.toFloat(), b.toFloat(), by.toFloat())
}
