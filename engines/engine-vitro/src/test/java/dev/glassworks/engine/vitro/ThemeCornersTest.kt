/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.vitro.cards.CssCorners
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * `--ha-tile-icon-border-radius` and `--ha-card-features-border-radius`, as Home Assistant's page took the same values in
 * 2026.10, 2026.11 and 2026.12 (#3878).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
class ThemeCornersTest {
    private fun corners(value: String) = CssCorners.parse(value, emCss = 14f)

    /** Top left, top right, bottom right, bottom left: across, down. */
    private fun check(value: String, w: Float, h: Float, vararg radii: Float) =
        assertArrayEquals(value, radii, corners(value)!!.radii(w, h, dp = 1f), 0.01f)

    @Test
    fun theValuesThemesUseAreRead() {
        assertEquals(12f, corners("12px")!!.even!!, 0f)
        assertEquals(10f, corners("calc(6px + 4px)")!!.even!!, 0f)
        assertEquals("of the 14 px text around it", 14f, corners("1em")!!.even!!, 0f)
        assertEquals(0f, corners("0")!!.even!!, 0f)
        check("8px 16px", 36f, 36f, 8f, 8f, 16f, 16f, 8f, 8f, 16f, 16f)
        check("1px 2px 3px 4px", 36f, 36f, 1f, 1f, 2f, 2f, 3f, 3f, 4f, 4f)
    }

    @Test
    fun aPercentageIsOfTheWidthAcrossAndOfTheHeightDown() {
        assertNull("known only with the box", corners("50%")!!.even)
        check("50%", 36f, 36f, 18f, 18f, 18f, 18f, 18f, 18f, 18f, 18f)
        check("30%", 300f, 40f, 90f, 12f, 90f, 12f, 90f, 12f, 90f, 12f)
    }

    @Test
    fun cornersThatWouldOverlapShrinkTogether() {
        // CSS Backgrounds 3, 4.5: all by the one factor that makes the tightest side fit.
        check("30px", 36f, 36f, 18f, 18f, 18f, 18f, 18f, 18f, 18f, 18f)
        check("40px 20px", 36f, 36f, 24f, 24f, 12f, 12f, 24f, 24f, 12f, 12f)
    }

    @Test
    fun whatCantBeReadIsHomeAssistantsOwnCorner() {
        for (value in listOf("none", "banana", "-4px", "12", "calc(50% - 2px)", "8px / 4px", "1px 2px 3px 4px 5px", "min(4px, 8px)")) assertNull(value, corners(value))
    }

    @Test
    fun aMediaPlayersPictureHasFourPixelsAtMost() {
        fun most(value: String) = corners(value)!!.atMost(4f, sizeCss = 36f).even!!
        assertEquals(4f, most("12px"), 0f)
        assertEquals(2f, most("2px"), 0f)
        assertEquals(4f, most("50%"), 0f)
        assertEquals(1.8f, most("5%"), 0.01f)
        assertEquals("min() takes no list: square, as in Home Assistant", 0f, most("8px 16px"), 0f)
    }
}
