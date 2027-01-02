/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.platform

import dev.glassworks.platform.PermissionAnswer.CLOSED
import dev.glassworks.platform.PermissionAnswer.NO
import dev.glassworks.platform.PermissionAnswer.NOT_SHOWN
import org.junit.Assert.assertEquals
import org.junit.Test

/** The ways Android says "denied", told apart. */
class PermissionAnswerTest {
    private fun of(before: Boolean, after: Boolean, shown: Boolean = true, level: Int = 34) = PermissionAnswer.of(before, after, shown, PlatformApi(level))

    @Test fun eachWayIsItsOwn() {
        assertEquals("the first no", NO, of(before = false, after = true))
        assertEquals("the second, for good", NO, of(before = true, after = false))
        assertEquals("closed after an earlier no", CLOSED, of(before = true, after = true))
        assertEquals("up to Android 10 that's a no as well", NO, of(before = true, after = true, level = 29))
        assertEquals("closed, and nothing was ever said", CLOSED, of(before = false, after = false))
        assertEquals("for good already", NOT_SHOWN, of(before = false, after = false, shown = false))
        assertEquals("whatever else says so, a recorded no is one", NO, of(before = false, after = true, shown = false))
    }
}
