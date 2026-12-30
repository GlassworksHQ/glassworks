/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class RootAdbCoverWatcherTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun coversOncePerAskingTokenAndReTriggersOnReplug() {
        val token = AtomicReference<String?>(null)
        val count = AtomicInteger(0)
        val first = CountDownLatch(1)
        val second = CountDownLatch(2)
        val cleared = CountDownLatch(1)
        val clearCount = AtomicInteger(0)
        val watcher = RootAdbCoverWatcher(
            askingToken = { token.get() },
            onAsked = {
                count.incrementAndGet()
                first.countDown()
                second.countDown()
            },
            onCleared = {
                clearCount.incrementAndGet()
                cleared.countDown()
            },
            pollMs = 15L,
        )
        watcher.start()
        try {
            // Stays silent while no computer is asking
            Thread.sleep(45)
            assertEquals(0, count.get())
            assertEquals(0, clearCount.get())

            // Same token fires only once
            token.set("1000 AA:BB:CC")
            assertTrue(first.await(2, TimeUnit.SECONDS))
            Thread.sleep(60)
            assertEquals(1, count.get())

            // Re-plug / reconnect with new epoch fires again
            token.set("1005 AA:BB:CC")
            assertTrue(second.await(2, TimeUnit.SECONDS))
            assertEquals(2, count.get())

            // Clearing the pending request fires onCleared once
            token.set(null)
            assertTrue(cleared.await(2, TimeUnit.SECONDS))
            Thread.sleep(60)
            assertEquals(1, clearCount.get())
        } finally {
            watcher.stop()
        }
    }

    @Test fun agentAdbComputersAskingTokenTracksEpochAndFingerprint() {
        val pub = tmp.newFolder("pub")
        val line = TestAdbKeys.line(1, "user@host")
        val parsed = AdbKey.parse(line)!!
        val nowMs = 1_700_000_000_000L
        val epoch = nowMs / 1000 - 5
        File(pub, "adb-asking").writeText("$epoch ${parsed.fingerprint} $line\n")

        val computers = AgentAdbComputers(
            pub = pub,
            request = File(tmp.newFolder("req"), "request"),
            notes = File(tmp.newFolder("notes"), "notes.json"),
            event = {},
            clock = { nowMs },
        )
        assertEquals("$epoch ${parsed.fingerprint}", computers.askingToken())

        // Expired entry returns null
        File(pub, "adb-asking").writeText("${epoch - 3600} ${parsed.fingerprint} $line\n")
        assertNull(computers.askingToken())
    }
}
