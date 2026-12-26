/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The lamp behind the PIN's keys (Uplight, #4449). */
class PinLampTest {
    /** Each digit lifts it by the same, and the longest PIN leaves it well short of the top: no more than the dots say. */
    @Test fun theLampSaysNoMoreThanTheDots() {
        val steps = (0 until PinLock.LENGTH.last).map { PinPad.level(it + 1) - PinPad.level(it) }
        assertTrue("$steps", steps[0] > 0f)
        steps.forEach { assertEquals("$steps", steps[0], it, 0.0001f) }
        assertTrue(PinPad.level(PinLock.LENGTH.last) < 0.7f)
    }
}
