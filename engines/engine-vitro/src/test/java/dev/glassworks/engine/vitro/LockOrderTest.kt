/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.data.LockOrder
import dev.glassworks.engine.vitro.data.OrderedLock
import dev.glassworks.engine.vitro.data.locked
import dev.glassworks.testing.RepoFiles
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
    fun readingSignInGenerationIsLockFreeAndWorksUnderClientLocks() {
        val homeLock = dev.glassworks.auth.HaAuth::class.java.getDeclaredField("homeLock").apply { isAccessible = true }.get(dev.glassworks.auth.HaAuth)!!
        val holding = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val holder = Thread {
            synchronized(homeLock) {
                holding.countDown()
                release.await(5, java.util.concurrent.TimeUnit.SECONDS)
            }
        }.apply { start() }
        try {
            assertTrue(holding.await(5, java.util.concurrent.TimeUnit.SECONDS))
            // Bridge, island server and warm start read signInGeneration without acquiring homeLock or violating OrderedLock ranks.
            val readDone = java.util.concurrent.CountDownLatch(1)
            val reader = Thread {
                path.locked {
                    queue.locked {
                        dev.glassworks.auth.HaAuth.signInGeneration
                    }
                }
                send.locked { dev.glassworks.auth.HaAuth.signInGeneration }
                readDone.countDown()
            }.apply { start() }
            assertTrue("reading signInGeneration must not block on homeLock", readDone.await(2, java.util.concurrent.TimeUnit.SECONDS))
            reader.join(2_000)
            assertEquals(emptyList<String>(), LockOrder.violations.toList())
        } finally {
            release.countDown()
            holder.join(2_000)
        }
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
            tokenProvider = { _, done -> done(HaToken.SignedOut("not signed in")) },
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

    /**
     * Every [OrderedLock] is taken with `locked {}`, never with a plain `synchronized`, which compiles (an OrderedLock is a
     * monitor) but skips the check. Per file: a name declared there as an OrderedLock (`val x = OrderedLock(…)` or
     * `x: OrderedLock`) must not be `synchronized(x)` or `synchronized(….x)`.
     */
    @Test
    fun everyOrderedLockIsTakenWithLocked() {
        val engine = RepoFiles.modules.single { RepoFiles.rel(it) == "engines/engine-vitro" }
        val code = RepoFiles.code(atLeast = 200, inModules = listOf(engine)).associate { RepoFiles.rel(it) to KotlinComments.code(it.readText()) }
        val found = plainSynchronized(code)
        assertTrue("OrderedLocks taken with synchronized(…) instead of locked {}:\n${found.joinToString("\n")}", found.isEmpty())
        assertTrue("the scan sees the data layer's locks", code.values.count { ORDERED_DECL.containsMatchIn(it) } >= 6)
    }

    @Test
    fun aPlainSynchronizedOnAnOrderedLockIsCaught() {
        val fake = mapOf(
            "a.kt" to KotlinComments.code("private val orderLock = OrderedLock(3, \"x\", leaf = true)\nfun f() = synchronized(orderLock) { 1 }"),
            "b.kt" to KotlinComments.code("class S { val monitor = OrderedLock(3, \"s\") }\nfun g(st: S) = synchronized(st.monitor) {}"),
            "c.kt" to KotlinComments.code("private val storeWriteLock: OrderedLock = o\nfun h() = storeWriteLock.locked { synchronized(other) {} }"),
            "d.kt" to KotlinComments.code("val lock = Any()\nfun i() = synchronized(lock) {}\n// synchronized(orderLock)"),
        )
        assertEquals(listOf("a.kt: synchronized(orderLock)", "b.kt: synchronized(st.monitor)"), plainSynchronized(fake))
    }

    private fun plainSynchronized(code: Map<String, String>): List<String> = code.flatMap { (file, src) ->
        val names = ORDERED_DECL.findAll(src).map { it.groupValues[1] }.toSet()
        SYNCHRONIZED.findAll(src).map { it.groupValues[1] }.filter { it.substringAfterLast('.') in names }.map { "$file: synchronized($it)" }.toList()
    }.sorted()

    private companion object {
        val ORDERED_DECL = Regex("""\b(?:val|var)\s+(\w+)\s*(?::\s*OrderedLock\b|=\s*OrderedLock\s*\()""")
        val SYNCHRONIZED = Regex("""\bsynchronized\s*\(\s*([\w.]+)\s*\)""")
    }

    private fun field(o: Any, name: String): Any = o.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(o)!!
}
