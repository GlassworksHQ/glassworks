/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Who gets asked "How will you use Glassworks?" ([FirstRun]): a fresh install by hand on an ordinary device, and nobody else. */
class FirstRunFactsTest {
    private fun facts(
        offered: Boolean = true, touch: Boolean = true, recognized: Boolean = false, updated: Boolean = false,
        ranBefore: Boolean = false, setUp: Boolean = false, prepared: Boolean = false, wasPocket: Boolean = false,
    ) = FirstRun.Facts(offered, touch, recognized, updated, ranBefore, setUp, prepared, wasPocket)

    @Test fun oneReasonNotToIsEnough() {
        assertTrue(FirstRun.asks(facts()))
        assertFalse("an app that is only a wall panel, the legacy build too", FirstRun.asks(facts(offered = false)))
        assertFalse("no touch: the Mirror, a TV", FirstRun.asks(facts(touch = false)))
        assertFalse("a frame", FirstRun.asks(facts(recognized = true)))
        assertFalse("updated", FirstRun.asks(facts(updated = true)))
        assertFalse("opened before", FirstRun.asks(facts(ranBefore = true)))
        assertFalse("set up", FirstRun.asks(facts(setUp = true)))
        assertFalse("Kiln's", FirstRun.asks(facts(prepared = true)))
    }

    @Test fun aPhoneThatWasPocketMayHaveBeenUpdatedAndNothingElse() {
        assertTrue(FirstRun.asks(facts(updated = true, wasPocket = true)))
        for (f in listOf(
            facts(offered = false, wasPocket = true), facts(touch = false, wasPocket = true), facts(recognized = true, wasPocket = true),
            facts(ranBefore = true, wasPocket = true), facts(setUp = true, wasPocket = true), facts(prepared = true, wasPocket = true),
        )) assertFalse(FirstRun.asks(f))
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
