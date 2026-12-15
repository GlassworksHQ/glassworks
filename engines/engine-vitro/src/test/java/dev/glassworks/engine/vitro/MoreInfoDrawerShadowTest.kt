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
        sheet.surface.layout(0, 72, 1440, 720)
        return sheet
    }

    private fun MoreInfoSheet.strip(): Bitmap {
        val bitmap = Bitmap.createBitmap(width, 135, Bitmap.Config.ARGB_8888)
        draw(Canvas(bitmap))
        return bitmap
    }

    // Check the shadow itself. The software canvas truncates black-over-grey while the GPU rounds
    // to nearest. At y = 45, 65 and 71 the resulting tile levels on device are 173/171/169 and 19/18/18.
    private fun tileAlpha(dark: Boolean): List<Int> {
        val sheet = sheet(dark)
        sheet.background = null
        val strip = sheet.strip()
        return listOf(45, 65, 71).map { Color.alpha(strip.getPixel(600, it)) }
    }

    @Test fun theLightTileDarkensOnlyNearTheDrawer() {
        assertEquals(listOf(0, 3, 6), tileAlpha(false))
    }

    @Test fun theDarkTileUsesTheDarkShadowLayers() {
        assertEquals(listOf(1, 8, 17), tileAlpha(true))
    }

    @Test fun theShadowFollowsTheDrawerAndStopsAtItsRectangularEdge() {
        val sheet = sheet(false)
        sheet.background = null
        val panel = sheet.surface
        panel.translationY = 30f
        val strip = sheet.strip()
        fun alpha(x: Int, y: Int) = Color.alpha(strip.getPixel(x, y))
        assertEquals(0, alpha(600, 71))
        assertEquals(6, alpha(600, 101))
        // The body has rounded corners. The outer wa-drawer has square ones.
        assertTrue(alpha(0, 101) in 1..4)
        assertEquals(alpha(0, 101), alpha(1439, 101))
        assertEquals(0, alpha(0, 102))
        panel.alpha = 0f
        assertEquals(0, Color.alpha(sheet.strip().getPixel(600, 101)))
    }
}
