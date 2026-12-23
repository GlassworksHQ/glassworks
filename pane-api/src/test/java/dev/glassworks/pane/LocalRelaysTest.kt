/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pane

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** A relay's toggle on its pane's settings page (#3524). */
class LocalRelaysTest {
    private fun LocalRelay.switchTo(to: Boolean): String? {
        var problem: String? = null
        val done = CountDownLatch(1)
        setting("Relay", "").save(to) { problem = it; done.countDown() }
        assertTrue(done.await(5, TimeUnit.SECONDS))
        return problem
    }

    @Test fun aRelayThatFollowsIsNoProblem() {
        var on = false
        assertEquals(null, LocalRelay(1, { on }, { on = it }).switchTo(true))
        assertTrue(on)
    }

    @Test fun aRelayThatRefusesSaysSo() {
        assertEquals("It didn't work.", LocalRelay(1, { false }, {}).switchTo(true))
        assertEquals("unreadable after the write", "It didn't work.", LocalRelay(1, { null }, {}).switchTo(true))
        assertEquals("It didn't work.", LocalRelay(1, { false }, { error("no node") }).switchTo(true))
    }
}
