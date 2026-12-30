/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The dashboard's CSS px in device px, as GeckoView has them (measured on its page at nine densities, #4880). */
class CssPxTest {
    @Test fun itsAWholeNumberOfAppUnits() {
        for ((dpi, units) in mapOf(160 to 60, 213 to 45, 240 to 40, 280 to 34, 320 to 30, 360 to 27, 420 to 23, 480 to 20, 520 to 18, 560 to 17)) {
            assertEquals("$dpi dpi", 60f / units, CssPx.scale(dpi / 160f), 0f)
        }
    }

    @Test fun theAppsZoomTakesThePlaceOfTheScreens() {
        assertEquals("the screen's own", 1.5f, CssPx.scale(1.5f, zoom = 0f), 0f)
        assertEquals(60f / 23, CssPx.scale(1.5f, zoom = 2.625f), 0f)
        assertEquals("in whole dpi: 212.8 is 213", 60f / 45, CssPx.scale(3f, zoom = 1.33f), 0f)
    }

    /** Pocket's tip points at a menu button, which Home Assistant has on a page up to 870 px wide. At 420 dpi 2270 px are more, in dp they aren't. */
    @Test fun aPageJustWiderThan870() {
        assertTrue(2270 / CssPx.scale(2.625f) > 870 && 2270 / 2.625f < 870)
        assertTrue(2269 / CssPx.scale(2.625f) <= 870)
    }
}
