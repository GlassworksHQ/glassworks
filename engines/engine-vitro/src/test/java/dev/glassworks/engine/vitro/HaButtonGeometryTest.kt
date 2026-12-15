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
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ConfirmView
import dev.glassworks.engine.vitro.cards.HaButton
import dev.glassworks.engine.vitro.cards.HaConfirmDialog
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The English dialog-confirm fixtures at 1.5× in GeckoView, relative to the panel (#2531). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1080dp-h720dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HaButtonGeometryTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun checkFooter(dark: Boolean) {
        val ctx = testContext(activity, theme = testTheme(dark))
        val dialog = ConfirmView(ctx, HaConfirmDialog.Words("Confirm", "Continue?", "Cancel", "OK"), {}, {})
        val panel = dialog.panel
        panel.measure(MeasureSpec.makeMeasureSpec(870, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(1080, MeasureSpec.AT_MOST))
        panel.layout(0, 0, panel.measuredWidth, panel.measuredHeight)
        val footer = dialog.footerChromeView
        val bitmap = Bitmap.createBitmap(footer.width, footer.height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(if (dark) Color.rgb(28, 28, 28) else Color.WHITE)
        footer.draw(Canvas(bitmap))
        fun ink(button: HaButton): IntRange {
            val label = button.getChildAt(0) as TextView
            val mid = (button.top + button.bottom) / 2
            val background = bitmap.getPixel(button.left + 15, mid)
            val xs = (button.left + 16 until button.right - 16).filter { x ->
                (mid - 13 until mid + 13).any { y ->
                    val color = bitmap.getPixel(x, y)
                    (0..16 step 8).any { kotlin.math.abs((color shr it and 255) - (background shr it and 255)) > 100 }
                }
            }
            println("${label.text} button=${button.left}..${button.right} label=${label.left}..${label.right} desired=${label.paint.measureText(label.text.toString())} line=${label.layout.getLineLeft(0)}..${label.layout.getLineRight(0)} ink=${xs.first()}..${xs.last()}")
            return xs.first()..xs.last()
        }
        assertEquals(listOf(662..723, 794..820), listOf(ink(dialog.dismissButton), ink(dialog.confirmButton)))
    }

    @Test fun lightFooter() = checkFooter(false)
    @Test fun darkFooter() = checkFooter(true)
}
