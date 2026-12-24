/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.radio.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RadioActionRowTest {

    @Test
    fun threeActionsStackOnEveryWidth() {
        // Join, Leave Zigbee network and Leave Thread network squeezed the last into one letter per line at 500 dp.
        assertTrue(stackActions(3, 500))
        assertTrue(stackActions(3, 960))
    }

    @Test
    fun twoActionsKeepTheRowUnlessTheScreenIsVeryNarrow() {
        assertFalse(stackActions(2, 500))
        assertFalse(stackActions(2, 960))
        assertTrue(stackActions(2, 320))
        assertFalse(stackActions(2, 0))
        assertFalse(stackActions(1, 320))
    }
}
