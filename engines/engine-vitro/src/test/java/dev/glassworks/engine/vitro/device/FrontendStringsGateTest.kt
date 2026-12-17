/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A screen of another HA release waits for Vitro's strings of that release's frontend build (#2882). */
class FrontendStringsGateTest {
    private var clock = 0L
    private val slept = ArrayList<Long>()
    private fun gate(want: String?, applied: () -> String?, timeoutMs: Long = 1_000) =
        FrontendStringsGate.await(want, applied, { clock }, { slept += it; clock += it }, timeoutMs)

    @Test fun theCachedBuildOfTheReleaseBeforeWaitsForTheServedOne() {
        // The cached start installs the default release's build, then the connection's read installs the served one.
        val seen = ArrayList<String?>()
        val answers = ArrayDeque(listOf("old", "old", "old", "new"))
        assertNull(gate("new", { answers.removeFirst().also { seen += it } }))
        assertEquals(listOf("old", "old", "old", "new"), seen)
        assertEquals(300L, clock)
    }

    @Test fun stringsThatNeverComeLeaveTheScreenNotReadyAndSaySo() {
        val why = gate("new", { "old" })
        assertTrue(why, why!!.contains("old") && why.contains("new"))
        assertTrue(clock >= 1_000)
    }

    @Test fun noStringsYetIsNotTheServedBuild() {
        val why = gate("new", { null })
        assertTrue(why, why!!.contains("none"))
    }

    @Test fun aScreenOfTheDefaultReleaseNamesNoBuildAndDoesNotWait() {
        assertNull(gate(null, { error("not asked") }))
        assertEquals(emptyList<Long>(), slept)
    }
}
