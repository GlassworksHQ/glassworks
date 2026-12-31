/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Who gets asked "How will you use Glassworks?" ([FirstRun]): someone on an ordinary device that nobody has set up, and nobody else. */
class FirstRunFactsTest {
    private fun facts(offered: Boolean = true, touch: Boolean = true, wall: Boolean = false, known: Boolean = false, prepared: Boolean = false, setUp: Boolean = false) =
        FirstRun.Facts(offered, touch, wall, known, prepared, setUp)

    @Test fun oneReasonNotToIsEnough() {
        assertTrue(FirstRun.asks(facts()))
        assertFalse("an app that is only a wall panel, the legacy build too", FirstRun.asks(facts(offered = false)))
        assertFalse("no touch: the Mirror, a TV", FirstRun.asks(facts(touch = false)))
        assertFalse("the Mirror, a Shelly", FirstRun.asks(facts(wall = true)))
        assertFalse("a Pixel Tablet", FirstRun.asks(facts(known = true)))
        assertFalse("Kiln's", FirstRun.asks(facts(prepared = true)))
        assertFalse("set up", FirstRun.asks(facts(setUp = true)))
    }

    /** The settings' way to Pocket: someone has to go there and confirm it, so what keeps the question away for a doubt doesn't count. */
    @Test fun aPanelThatIsSetUpStillHasTheWayToPocket() {
        for (f in listOf(facts(setUp = true), facts(prepared = true), facts(prepared = true, setUp = true), facts(known = true))) assertTrue(f.either)
        for (f in listOf(facts(offered = false), facts(touch = false), facts(wall = true))) assertFalse(f.either)
    }

    @Test fun wallPanelsAreKnownByTheirMaker() {
        // manufacturer, brand, device, model, as the frames' research notes have them
        assertTrue("Wall Display XL", FirstRun.wallHardware("rockchip", "Shelly", "Blake", "Blake"))
        assertTrue("Wall Display X1i", FirstRun.wallHardware("rockchip", "Shelly", "Cally", "Cally"))
        assertTrue("NSPanel Pro", FirstRun.wallHardware("rockchip", "rockchip", "px30_evb", "px30_evb"))
        assertTrue("NSPanel Pro, second generation", FirstRun.wallHardware("rockchip", "rockchip", "PX30_Android11", "NSPanel"))
        assertTrue("S1 Plus", FirstRun.wallHardware("Allwinner", "Allwinner", "peony-perf1", "Aqara S1 Plus"))
        assertFalse("a phone", FirstRun.wallHardware("Google", "google", "caiman", "Pixel 9 Pro"))
        assertFalse("a tablet", FirstRun.wallHardware("samsung", "samsung", "gts9", "SM-X710"))
    }
}
