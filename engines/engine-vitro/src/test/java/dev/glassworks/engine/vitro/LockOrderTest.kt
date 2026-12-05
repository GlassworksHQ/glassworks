/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.LockOrder
import dev.glassworks.engine.vitro.data.OrderedLock
import dev.glassworks.engine.vitro.data.locked
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/**
 * [OrderedLock] and [LockOrder], the data layer's lock order as code: each check fails on the acquisition it is for, and
 * the client's locks carry the ranks [dev.glassworks.engine.vitro.data.HaBootstrapMetadata]'s KDoc gives them.
 * HaDashboardClientTest, HaDashboardClientLockTest and DashboardSubscriptionTest run with the check on
 * ([LockOrderChecks]).
 */
class LockOrderTest {
    private val path = OrderedLock(OrderedLock.CLIENT, "pathLock")
    private val registry = OrderedLock(OrderedLock.CLIENT, "registryLock")
    private val access = OrderedLock(OrderedLock.CLIENT, "accessLock", leaf = true)
    private val queue = OrderedLock(OrderedLock.QUEUE, "queueLock", leaf = true)
    private val send = OrderedLock(OrderedLock.LEAF, "sendLock", leaf = true)

    @Before
    fun on() {
        LockOrder.reset()
        OrderedLock.checking = true
    }

    @After
    fun off() {
        OrderedLock.checking = false
        LockOrder.reset()
    }

    private fun refused(what: String, block: () -> Unit) {
        val before = LockOrder.violations.size
        try {
            block()
            fail("$what was allowed")
        } catch (e: IllegalStateException) {
            assertTrue(e.message, e.message!!.startsWith("Lock order: "))
        }
        assertEquals("$what is recorded", before + 1, LockOrder.violations.size)
    }

    @Test
    fun theDocumentedOrderPasses() {
        path.locked { queue.locked {} }
        registry.locked { send.locked {} }
        // Re-entering a held lock orders nothing, even under a later one.
        path.locked { queue.locked { } ; path.locked { queue.locked {} } }
        assertEquals(emptyList<String>(), LockOrder.violations.toList())
    }

    @Test
    fun anInvertedAcquisitionFails() = refused("pathLock inside queueLock") { queue.locked { path.locked {} } }

    @Test
    fun twoClientLocksNeverNest() = refused("registryLock inside pathLock") { path.locked { registry.locked {} } }

    @Test
    fun nothingIsTakenInsideALeaf() {
        refused("sendLock inside queueLock") { queue.locked { send.locked {} } }
        refused("queueLock inside accessLock") { access.locked { queue.locked {} } }
    }

    @Test
    fun aLockIsReleasedOnReturnAndThrow() {
        fun early(): Int = queue.locked { return 1 }
        early()
        runCatching { queue.locked { throw IllegalArgumentException() } }
        path.locked {}
        assertEquals(emptyList<String>(), LockOrder.violations.toList())
    }

    @Test
    fun aCallbackUnderATransportLockFails() {
        LockOrder.assertNotHeld("a callback", listOf(queue, send))
        refused("a callback under queueLock") { queue.locked { LockOrder.assertNotHeld("a callback", listOf(queue, send)) } }
        // A client's lock is no transport lock: its callbacks may run under it.
        path.locked { LockOrder.assertNotHeld("a callback", listOf(queue, send)) }
    }

    @Test
    fun aViolationOnAnotherThreadIsKeptForTheTest() {
        val t = Thread { runCatching { queue.locked { registry.locked {} } } }
        t.start()
        t.join()
        assertEquals(1, LockOrder.violations.size)
        assertTrue(LockOrder.violations.single(), "registryLock" in LockOrder.violations.single())
    }

    @Test
    fun offChecksNothing() {
        OrderedLock.checking = false
        queue.locked { path.locked {} }
        LockOrder.assertNotHeld("a callback", listOf(queue))
        assertEquals(emptyList<String>(), LockOrder.violations.toList())
    }

    /** The real locks, read from a client: the ranks HaBootstrapMetadata's and HaWsTransport's KDocs give them. */
    @Test
    fun theClientsLocksHaveTheDocumentedRanks() {
        val c = HaDashboardClient(
            haBase = "http://192.0.2.10:8123",
            tokenProvider = { _, done -> done(null) },
            store = EntityStore(),
            listener = object : HaDashboardClient.Listener {},
        )
        try {
            val metadata = field(c, "metadata")
            val entities = field(c, "entities")
            val transport = field(c, "transport")
            fun lock(o: Any, name: String) = field(o, name) as OrderedLock
            val client = listOf(lock(c, "storeWriteLock"), lock(metadata, "pathLock"), lock(metadata, "registryLock"), lock(entities, "entitySubLock"))
            for (l in client) {
                assertEquals("$l", OrderedLock.CLIENT, l.rank)
                assertFalse("$l: queueLock is taken inside it", l.leaf)
            }
            lock(metadata, "accessLock").let { assertTrue("$it", it.rank == OrderedLock.CLIENT && it.leaf) }
            lock(transport, "queueLock").let { assertTrue("$it", it.rank == OrderedLock.QUEUE && it.leaf) }
            for (name in listOf("sendLock", "backoffLock", "timerLock")) {
                lock(transport, name).let { assertTrue("$it", it.rank == OrderedLock.LEAF && it.leaf) }
            }
            assertTrue(OrderedLock.CLIENT < OrderedLock.QUEUE && OrderedLock.QUEUE < OrderedLock.LEAF)
        } finally {
            c.close()
        }
    }

    private fun field(o: Any, name: String): Any = o.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(o)!!
}
