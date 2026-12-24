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
import dev.glassworks.engine.vitro.cards.DialogShadow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The shadow behind every centred More Info dialog (`--ha-box-shadow-l`): around the dialog, never a card under it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MoreInfoDialogShadowTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun drawn(alpha: Float): Bitmap {
        val bmp = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888)
        val panel = View(activity).apply { layout(100, 100, 300, 300); this.alpha = alpha }
        DialogShadow(dark = false, dp = 1f, radiusPx = 28f, surface = Color.WHITE).draw(Canvas(bmp), panel)
        return bmp
    }

    @Test
    fun aDialogFadingInFromNothingCastsNothing() {
        val bmp = drawn(0f)
        assertEquals(0, Color.alpha(bmp.getPixel(200, 200)))
        assertEquals(0, Color.alpha(bmp.getPixel(200, 310)))
    }

    @Test
    fun theShadowFallsAroundTheDialogAndNeverUnderIt() {
        val bmp = drawn(1f)
        assertEquals("nothing under the dialog, which fades over it", 0, Color.alpha(bmp.getPixel(200, 200)))
        assertTrue("the shadow under the dialog's bottom edge", Color.alpha(bmp.getPixel(200, 310)) > 0)
    }
}
