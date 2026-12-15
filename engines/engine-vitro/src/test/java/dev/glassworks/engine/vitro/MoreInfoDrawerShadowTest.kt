/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View.MeasureSpec
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** more-info-switch-on at 1.5× on API 29 in GeckoView, frontend 20261125.1 (#2499). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MoreInfoDrawerShadowTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun sheet(dark: Boolean): MoreInfoSheet {
        val sheet = MoreInfoSheet(testContext(activity, theme = testTheme(dark))) {}
        val exact = MeasureSpec.EXACTLY
        sheet.measure(MeasureSpec.makeMeasureSpec(1440, exact), MeasureSpec.makeMeasureSpec(720, exact))
        sheet.layout(0, 0, 1440, 720)
        // Fix the drawer at the measured edge, independent of the presenter's current contents.
        sheet.getChildAt(0).layout(0, 72, 1440, 720)
        return sheet
    }

    private fun MoreInfoSheet.strip(background: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(width, 135, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(background)
        draw(Canvas(bitmap))
        return bitmap
    }

    @Test fun theLightTileDarkensOnlyNearTheDrawer() {
        val strip = sheet(false).strip(Color.WHITE)
        assertEquals(listOf(173, 171, 169), listOf(45, 65, 71).map { Color.red(strip.getPixel(600, it)) })
    }

    @Test fun theDarkTileUsesTheDarkShadowLayers() {
        val strip = sheet(true).strip(Color.rgb(28, 28, 28))
        assertEquals(listOf(19, 18, 18), listOf(45, 65, 71).map { Color.red(strip.getPixel(600, it)) })
    }

    @Test fun theShadowFollowsTheDrawerAndStopsAtItsRectangularEdge() {
        val sheet = sheet(false)
        sheet.background = null
        val panel = sheet.getChildAt(0)
        panel.translationY = 30f
        val strip = sheet.strip(Color.TRANSPARENT)
        fun alpha(x: Int, y: Int) = Color.alpha(strip.getPixel(x, y))
        assertEquals(0, alpha(600, 71))
        assertEquals(6, alpha(600, 101))
        // The body has rounded corners. The outer wa-drawer has square ones.
        assertTrue(alpha(0, 101) in 1..4)
        assertEquals(alpha(0, 101), alpha(1439, 101))
        assertEquals(0, alpha(0, 102))
        panel.alpha = 0f
        assertEquals(0, Color.alpha(sheet.strip(Color.TRANSPARENT).getPixel(600, 101)))
    }
}
