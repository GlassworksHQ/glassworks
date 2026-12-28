/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import org.junit.Assert.assertEquals
import org.junit.Test

/** VoiceShowing forwards Assist visibility changes and invokes [VoiceShowing.onReveal] once per run reveal. */
class VoiceShowingTest {
    @Test fun reportsChangesAndRevealsOncePerRun() {
        val heard = ArrayList<Boolean>()
        var reveals = 0
        val s = VoiceShowing(onReveal = { reveals++ }) { heard += it }
        s.showing(true)
        s.showing(true) // duplicate true within the same run does not re-trigger onReveal
        assertEquals(listOf(true), heard)
        assertEquals(1, reveals)

        s.showing(false)
        s.showing(false)
        assertEquals(listOf(true, false), heard)
        assertEquals(1, reveals)

        s.showing(true)
        assertEquals(listOf(true, false, true), heard)
        assertEquals(2, reveals)
    }
}
