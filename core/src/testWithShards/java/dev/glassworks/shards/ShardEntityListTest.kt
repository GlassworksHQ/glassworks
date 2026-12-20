/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

/** The entity pickers' list of Home Assistant's entities (#2491): cached per sign-in, read in the background, one at a time. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ShardEntityListTest {
    private var time = 0L
    private var account: Any? = "http://homeassistant.local:8123" to 1L
    private val queued = ArrayList<Runnable>()
    private var answer: () -> List<Pair<String, String>>? = { listOf("light.porch" to "porch", "light.hall" to "Hallway", "light.attic" to "Hallway") }
    private var reads = 0

    private val list = ShardEntityList(
        read = { reads++; answer() }, scope = { account }, clock = { time }, maxAgeMs = 60_000, retryMs = 10_000,
        inBackground = { queued += it },
    )

    private fun runQueued() { val now = queued.toList(); queued.clear(); now.forEach { it.run() } }

    @Test fun `nothing until the first read, then the list sorted by name`() {
        assertNull(list.now())
        assertTrue(list.reading)
        runQueued()
        assertFalse(list.reading)
        assertEquals(listOf("light.attic" to "Hallway", "light.hall" to "Hallway", "light.porch" to "porch"), list.now())
    }

    @Test fun `one read at a time, and none again until it's old`() {
        list.now(); list.now(); list.now()
        assertEquals(1, queued.size)
        runQueued()
        time = 59_999
        list.now()
        assertTrue(queued.isEmpty())
        time = 60_000
        list.now()
        assertEquals(1, queued.size)
        runQueued()
        assertEquals(2, reads)
    }

    @Test fun `a domain filter keeps only that domain`() {
        answer = { listOf("light.porch" to "Porch", "switch.fan" to "Fan") }
        list.now(); runQueued()
        assertEquals(listOf("switch.fan" to "Fan"), list.inDomains(listOf("switch")))
        assertEquals(2, list.inDomains(emptyList())!!.size)
    }

    @Test fun `a failed read keeps what it had, and tries again sooner`() {
        list.now(); runQueued()
        val had = list.now()
        time = 60_000
        answer = { throw IOException("Home Assistant is restarting") }
        list.now(); runQueued()
        assertEquals("the last list stays", had, list.now())
        time = 69_999
        list.now()
        assertTrue(queued.isEmpty())
        time = 70_000
        answer = { null }
        list.now(); runQueued()
        assertEquals(had, list.now())
        assertFalse(list.reading)
        time = 80_000
        answer = { throw IllegalStateException("a bug in the read") }
        list.now(); runQueued()
        assertFalse("a read that throws anything ends, never stuck reading", list.reading)
    }

    @Test fun `an interrupted read keeps its interrupt`() {
        answer = { throw InterruptedException() }
        list.now()
        try {
            runQueued()
            assertTrue(Thread.interrupted())
        } finally {
            Thread.interrupted()
        }
    }

    @Test fun `another sign-in never sees the last one's list`() {
        list.now(); runQueued()
        assertTrue(list.now()!!.isNotEmpty())
        account = "http://homeassistant.local:8123" to 2L
        assertNull("dropped at once, before any read", list.now())
        assertEquals("and read again at once, though the last list wasn't old", 1, queued.size)
        answer = { listOf("light.other" to "Other account's") }
        runQueued()
        assertEquals(listOf("light.other" to "Other account's"), list.now())
    }

    @Test fun `a read that finishes after the sign-in changed is thrown away`() {
        list.now()
        account = null
        runQueued()
        assertNull(list.now())
        account = "http://homeassistant.local:8123" to 1L
        assertNull(list.now())
    }
}
