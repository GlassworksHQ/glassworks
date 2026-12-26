/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.theme.Themes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Overview's lamp and drawing (#4449): each theme's lights as the page draws them, and the panel's shape. */
class ManageOverviewDrawingTest {
    @Test fun theDrawingHasThePanelsShape() {
        assertEquals(376 to 188, ManageOverview.fit(2f))
        assertEquals(210 to 210, ManageOverview.fit(1f))
        assertEquals(131 to 210, ManageOverview.fit(0.625f))
        for (odd in listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY)) assertEquals(376 to 188, ManageOverview.fit(odd))
    }

    /** Every theme's lights stand out on the page, night and day: at least 3 to 1, as lines and switches need. */
    @Test fun everyThemesLightsShow() {
        for (t in Themes.ALL + Themes.custom(Themes.Palette(0xff101010.toInt(), 0xff202020.toInt(), 0), Themes.Palette(0xfffafafa.toInt(), 0xffffff00.toInt(), 0))) {
            val css = ManageOverview.lights(t)
            val (night, day) = css.split("@media", limit = 2)
            for ((part, ground) in listOf(night to Themes.GLASSWORKS.dark.ground, day to Themes.GLASSWORKS.light.ground)) for (k in listOf("--a:", "--b:")) {
                val (r, g, b) = part.substringAfter(k).substringBefore(';').split(',').map { it.toInt() }
                val c = (0xff shl 24) or (r shl 16) or (g shl 8) or b
                assertTrue("${t.id} $k $r,$g,$b", Themes.contrast(c, ground) >= 2.99)
            }
        }
    }
}
