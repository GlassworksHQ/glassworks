/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import dev.glassworks.engine.vitro.device.ScreenReadiness.ready
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the device parity run captures a screen (DeviceParityRun's rule), on made-up polls. */
class ScreenReadinessTest {
    @Test
    fun aScreenWithItsSlotsIsReadyAtOnce() {
        assertTrue(ready(slots = 3, expect = 3, waitedMs = 500, loaded = false, otherSlots = null))
        assertFalse(ready(slots = 2, expect = 3, waitedMs = 5_000, loaded = true, otherSlots = null))
        // Short of the count, whatever there is after 15 s: a card one side doesn't draw is a finding.
        assertTrue(ready(slots = 2, expect = 3, waitedMs = 15_500, loaded = true, otherSlots = null))
        // A whole view's case has no count: after 15 s.
        assertFalse(ready(slots = 5, expect = -1, waitedMs = 10_000, loaded = true, otherSlots = null))
        assertTrue(ready(slots = 5, expect = -1, waitedMs = 15_500, loaded = false, otherSlots = null))
    }

    @Test
    fun aLoadingPageWithNoSlotsIsNeverReady() {
        // The reported case: HA answers probes but hasn't made a slot yet. Before, 15 s was enough to capture it empty.
        for (waited in listOf(500L, 15_500L, 59_500L)) {
            assertFalse(ready(slots = 0, expect = 3, waitedMs = waited, loaded = false, otherSlots = null))
            assertFalse(ready(slots = 0, expect = -1, waitedMs = waited, loaded = false, otherSlots = null))
            // Vitro's side after a web capture with slots: still not.
            assertFalse(ready(slots = 0, expect = 3, waitedMs = waited, loaded = false, otherSlots = 3))
        }
    }

    @Test
    fun noSlotsIsReadyOnceLoadedOrWhenTheOtherSideIsEmptyToo() {
        // Loaded with no card shown: a finding, after the 15 s a view gets to lay its cards out.
        assertFalse(ready(slots = 0, expect = 3, waitedMs = 10_000, loaded = true, otherSlots = null))
        assertTrue(ready(slots = 0, expect = 3, waitedMs = 15_500, loaded = true, otherSlots = null))
        // The web's capture was empty too: the same screen on both sides.
        assertTrue(ready(slots = 0, expect = 3, waitedMs = 15_500, loaded = false, otherSlots = 0))
        assertTrue(ready(slots = 0, expect = -1, waitedMs = 15_500, loaded = false, otherSlots = 0))
    }

    @Test
    fun aBatchHaDrawsNothingForIsReadyOnceLoadedOrAfterFiveSeconds() {
        assertTrue(ready(slots = 0, expect = 0, waitedMs = 500, loaded = true, otherSlots = null))
        assertTrue(ready(slots = 0, expect = 0, waitedMs = 500, loaded = false, otherSlots = 0))
        assertFalse(ready(slots = 0, expect = 0, waitedMs = 500, loaded = false, otherSlots = null))
        assertTrue(ready(slots = 0, expect = 0, waitedMs = 5_500, loaded = false, otherSlots = null))
        // A slot there anyway: ready, and the report says the web draws a card HA's reference doesn't.
        assertTrue(ready(slots = 1, expect = 0, waitedMs = 500, loaded = false, otherSlots = null))
    }
}
