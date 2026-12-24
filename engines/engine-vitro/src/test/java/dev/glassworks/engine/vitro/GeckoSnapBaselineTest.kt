/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.cards.geckoSnapBaseline
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The big number's baseline on GeckoView's grid (#2235, #2978 review): a whole number of app units a device px
 * (`GeckoTextCut.appUnitsPerDevPx`: 60 / density rounded), not 60 / density itself. At 1.5x both are 40; at 2.75x Gecko's
 * is 22 where 60 / 2.75 is 21.82, which puts a baseline that lands on a half px on the wrong side.
 */
class GeckoSnapBaselineTest {
    @Test fun aHalfPxOnGeckosWholeAppUnitGridGoesDownThePage() {
        // 100.4886 px at 2.75x: 2210.75 app units at 22 a px, so 2211 = 100.5 px, drawn at 101. On a 21.82 grid it
        // stays under the half (100.467) and is drawn a px higher.
        assertEquals(101f, geckoSnapBaseline(100.4886f, 2.75f))
        // At 1.5x the two grids agree (40 a px): ".0" at 300.5, drawn at 301.
        assertEquals(301f, geckoSnapBaseline(300.49985f, 1.5f))
        assertEquals(300f, geckoSnapBaseline(300.2f, 1.5f))
    }
}
