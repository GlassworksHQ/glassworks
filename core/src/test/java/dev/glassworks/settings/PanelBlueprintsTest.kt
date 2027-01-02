/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import dev.glassworks.pane.BlueprintAccess
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class PanelBlueprintsTest {
    @Test
    fun closeStopsTheBackgroundThreadAndSubsequentAccessDoesNotThrow() {
        val ran = CountDownLatch(1)
        val worker = AtomicReference<Thread?>()
        val bp = PanelBlueprints(
            catalog = { emptyList() },
            ref = "v1.3.0",
            haBase = { "http://homeassistant.local:8123" },
            check = {
                worker.set(Thread.currentThread())
                ran.countDown()
                BlueprintAccess.Admin(emptyList())
            },
            clock = { 1_000L },
        )
        assertEquals(BlueprintAccess.Checking, bp.access())
        assertTrue("worker ran", ran.await(5, TimeUnit.SECONDS))
        val thread = worker.get()!!
        assertEquals("gw-blueprints", thread.name)

        bp.close()
        thread.join(5_000)
        assertFalse("gw-blueprints thread terminated after close()", thread.isAlive)

        // Calling access() after close() must not throw RejectedExecutionException.
        bp.access()
    }
}
