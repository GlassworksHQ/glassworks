/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Setup's glass takes the color of somebody's home, whatever that is, and its words stay easy to read. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LitGlassTest {
    @After fun reset() { SetupLight.now = SetupLight.BRAND }

    /** The light under the glass at its brightest, as setup's design has it: a luminance of .165. */
    private val bright = 0xFF707070.toInt()

    @Test fun wordsOnATileThatsOnReadWellInAnyHome() {
        assertEquals("the brightest there is", .165f, LitGlass.luminance(bright), .01f)
        for (home in listOf("#fbbf6b", "#ffeb3b", "#03a9f4", "#fff3c0", "#80ffea", "#ff5252", "#7c4dff")) {
            SetupLight.now = SetupLight.of(home, home) ?: continue
            val b = Bitmap.createBitmap(200, 60, Bitmap.Config.ARGB_8888)
            val c = Canvas(b)
            c.drawColor(bright)
            LitGlass(1f, 18f).apply { setBounds(0, 0, 200, 60); lit(true) }.draw(c)
            var worst = 21f
            for (x in 20 until 180 step 8) for (y in 6 until 54 step 6) worst = minOf(worst, LitGlass.contrast(Glass.TX, b.getPixel(x, y)))
            assertTrue("$home: a name reads at $worst to 1", worst >= 3f)
        }
    }

    @Test fun aPaleHomesColorIsTakenDownAndADarkOneLeftAlone() {
        assertTrue(LitGlass.luminance(LitGlass.tint(0xFFFFF3C0.toInt())) <= .301f)
        assertEquals(0xFF7C4DFF.toInt(), LitGlass.tint(0xFF7C4DFF.toInt()))
    }

    @Test fun contrastIsTheUsualOne() {
        assertEquals(21f, LitGlass.contrast(0xFFFFFFFF.toInt(), 0xFF000000.toInt()), .01f)
        assertEquals(1f, LitGlass.contrast(0xFF336699.toInt(), 0xFF336699.toInt()), .001f)
    }
}
