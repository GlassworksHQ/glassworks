/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.auth.HaSocket
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaToken
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import java.lang.management.ManagementFactory
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.random.Random

/**
 * [HaDashboardClient]'s locks across its split from its WebSocket transport (`HaWsTransport`, whose KDoc has the lock
 * order before and after). The transport ends a connection under its queue lock alone and tells the client after,
 * which then resets its display counters under its registry lock: these tests hold that to the two promises the old
 * nesting (registry lock, then queue lock) made.
 *
 * - No deadlock: close(), connections dropped under the client (the end of a connection, `failOutstanding`), registry
 *   refetches, entity scope changes and requests from other threads, all at once, many times; every thread must finish
 *   in time, or the test fails with the JVM's deadlock report and the client's threads.
 * - No count left behind: a registry refetch racing the end of its connection can't leave `displayPending` raised
 *   for the next connection.
 * - Recovery: an entity scope change racing the end of a connection is what the next connection subscribes, and a
 *   client stressed but not closed still answers afterwards.
 */
class HaDashboardClientLockTest {
    /** The data layer's lock order, checked as the client runs ([LockOrderChecks]). */
    @get:Rule val lockOrder = LockOrderChecks()

    /** Its clients never go to the network for HA's frontend files ([NoHaFrontendFetch]). */
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private val servers = CopyOnWriteArrayList<FakeHaServer>()
    private val clients = CopyOnWriteArrayList<HaDashboardClient>()

    @After
    fun tearDown() {
        clients.forEach { it.close() }
        servers.forEach { it.shutdown() }
        HaDisplay.reset()
    }

    private class Connections : HaDashboardClient.Listener {
        val connected = AtomicInteger(0)
        override fun onConnected(haVersion: String) { connected.incrementAndGet() }
    }

    private fun client(
        server: FakeHaServer,
        listener: HaDashboardClient.Listener,
        clock: ManualClock,
        connect: (String) -> HaSocket = server::connect,
    ): HaDashboardClient = HaDashboardClient(
        haBase = FakeHaServer.BASE,
        tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
        store = EntityStore(),
        connect = connect,
        listener = listener,
        scheduler = clock::schedule,
    ).also { clients += it }

    /** The client's count of display requests still out (private: read for this test alone). */
    private fun displayPending(c: HaDashboardClient): Int =
        (c.javaClass.getDeclaredField("displayPending").apply { isAccessible = true }.get(c) as AtomicInteger).get()

    @Test
    fun aRegistryRefetchRacingADisconnectNeverLeavesDisplayPendingRaised() {
        val server = FakeHaServer().also { servers += it }
        val listener = Connections()
        val clock = ManualClock()
        lateinit var c: HaDashboardClient
        val connects = AtomicInteger(0)
        // Read as each reconnect starts: the last connection has ended (its requests failed, the client reset its
        // counts), and the new one has sent nothing yet. Whatever a refetch counted for the old one must be gone.
        val atReconnect = CopyOnWriteArrayList<Int>()
        c = client(server, listener, clock, connect = { url ->
            if (connects.incrementAndGet() > 1) atReconnect += displayPending(c)
            server.connect(url)
        })
        c.subscribeViewEntities(emptySet())
        c.start(null)
        repeat(ROUNDS) { round ->
            val n = round + 1
            server.awaitReconnect("connection $n with its registry events") {
                listener.connected.get() == n && server.sockets.size == n &&
                    server.eventSubscriptionId("device_registry_updated") != null
            }
            // A device registry change: its refetch (a display read, counted in displayPending) waits on the clock.
            val waiting = clock.waiting()
            server.pushEvent(
                server.eventSubscriptionId("device_registry_updated")!!,
                JSONObject().put("event_type", "device_registry_updated").put("data", JSONObject()),
            )
            awaitCondition("refetch $n due") { clock.waiting() > waiting }
            // The refetch and the end of its connection, at once.
            val start = CyclicBarrier(2)
            val refetch = Thread {
                start.await()
                clock.advance(HaDashboardClient.REGISTRY_DEBOUNCE_MS)
            }
            val drop = Thread {
                start.await()
                server.dropConnection()
                c.networkAvailable()
            }
            refetch.start()
            drop.start()
            refetch.join(TIMEOUT_MS)
            drop.join(TIMEOUT_MS)
            if (refetch.isAlive || drop.isAlive) fail("round $n hung:\n${threadReport()}")
        }
        server.awaitReconnect("the last connection") { listener.connected.get() == ROUNDS + 1 }
        assertEquals("displayPending when each reconnect starts", List(ROUNDS) { 0 }, atReconnect.toList())
        // And the counts of a live connection still settle: its startup display reads all answered.
        awaitCondition("the last connection's display reads settle") { displayPending(c) == 0 }
    }

    @Test
    fun anEntityScopeChangeRacingADisconnectIsWhatTheNextConnectionSubscribes() {
        val server = FakeHaServer().also { servers += it }
        val listener = Connections()
        val clock = ManualClock()
        // Each reconnect waits for the round's race to be over: the new connection then subscribes the scope as the
        // race left it, which is the last one asked for.
        val gate = AtomicReference(CountDownLatch(0))
        val connects = AtomicInteger(0)
        val c = client(server, listener, clock, connect = { url ->
            if (connects.incrementAndGet() > 1) gate.get().await(TIMEOUT_MS, TimeUnit.MILLISECONDS)
            server.connect(url)
        })
        val ids = listOf("light.lounge_lamp", "sensor.kitchen_temp", "binary_sensor.front_door", "sensor.unreferenced_power")
        c.subscribeViewEntities(setOf(ids[0]))
        c.start(null)
        val random = Random(7)
        repeat(ROUNDS) { round ->
            val n = round + 1
            server.awaitReconnect("connection $n subscribed") {
                listener.connected.get() == n && server.sockets.size == n &&
                    server.sockets.last().received.any { it.optString("type") == "subscribe_entities" }
            }
            val scope = ids.filter { random.nextBoolean() }.ifEmpty { listOf(ids[n % ids.size]) }.toSet()
            val additive = random.nextBoolean()
            val roundGate = CountDownLatch(1).also(gate::set)
            val start = CyclicBarrier(2)
            val follow = Thread {
                start.await()
                c.followEntities(scope, additive = additive)
            }
            val drop = Thread {
                start.await()
                server.dropConnection()
                c.networkAvailable()
            }
            follow.start()
            drop.start()
            follow.join(TIMEOUT_MS)
            drop.join(TIMEOUT_MS)
            if (follow.isAlive || drop.isAlive) fail("round $n hung:\n${threadReport()}")
            roundGate.countDown()
            // The next connection asks for exactly the scope the page follows now, in one subscribe_entities.
            server.awaitReconnect("connection ${n + 1} subscribes $scope") {
                listener.connected.get() == n + 1 && server.sockets.size == n + 1 &&
                    server.sockets.last().received.any { it.optString("type") == "subscribe_entities" }
            }
            val subscribed = server.sockets.last().received.filter { it.optString("type") == "subscribe_entities" }.map { m ->
                m.getJSONArray("entity_ids").let { a -> (0 until a.length()).map(a::getString).toSet() }
            }
            assertEquals("round $n (additive $additive): connection ${n + 1}'s subscribe_entities", listOf(scope), subscribed)
        }
    }

    @Test
    fun closeDropsRefetchesAndRequestsTogetherNeverDeadlock() {
        repeat(STRESS_ROUNDS) { round ->
            val server = FakeHaServer().also { servers += it }
            val listener = Connections()
            val clock = ManualClock()
            val c = client(server, listener, clock)
            c.subscribeViewEntities(setOf("light.lounge_lamp"))
            val readersBefore = readers()
            c.start(null)
            val reader = (readers() - readersBefore).single()
            server.awaitReconnect("round $round connected") {
                listener.connected.get() == 1 && server.eventSubscriptionId("area_registry_updated") != null
            }
            val errors = CopyOnWriteArrayList<Throwable>()
            val start = CyclicBarrier(5)
            // Most rounds keep the client live through it all, close it only once the rest is done, and check it still
            // answers; every fifth closes it in the middle instead.
            val closeEarly = round % 5 == 0
            val othersDone = CountDownLatch(4)
            fun worker(name: String, body: () -> Unit) = Thread({
                try {
                    start.await()
                    body()
                } catch (t: Throwable) {
                    errors += t
                } finally {
                    if (name != "close") othersDone.countDown()
                }
            }, "lock-test-$name").apply { isDaemon = true }
            val workers = listOf(
                // Requests and one-off subscriptions, as cards and islands send them from the UI thread.
                worker("requests") {
                    repeat(150) {
                        c.callWs(JSONObject().put("type", "ping")) { _, _, _ -> }
                        c.callService("light", "toggle", target = JSONObject().put("entity_id", "light.lounge_lamp"))
                        val stop = c.subscribeWs(JSONObject().put("type", "render_template").put("template", "{{ 1 }}"), {}, {}, resubscribe = false)
                        stop()
                    }
                },
                // The connection dropped under the client, again and again: each ends in failOutstanding.
                worker("drops") {
                    repeat(15) {
                        server.sockets.lastOrNull()?.close()
                        c.networkAvailable()
                        Thread.sleep(3)
                    }
                },
                // Registry changes, their refetches (run by the clock on this thread), and the islands' feed started
                // and stopped: all under the registry lock, sending under the queue lock.
                worker("registries") {
                    repeat(60) { i ->
                        val stop = c.watchRegistries {}
                        for (event in REGISTRY_EVENTS) {
                            server.eventSubscriptionId(event)?.let { id ->
                                runCatching { server.pushEvent(id, JSONObject().put("event_type", event).put("data", JSONObject())) }
                            }
                        }
                        clock.advance(HaDashboardClient.REGISTRY_DEBOUNCE_MS)
                        if (i % 2 == 0) stop()
                    }
                },
                // The view's entities changing: the entity lock, sending under the queue lock.
                worker("entities") {
                    val random = Random(round)
                    val ids = listOf("light.lounge_lamp", "sensor.kitchen_temp", "binary_sensor.front_door", "sensor.unreferenced_power")
                    repeat(150) {
                        c.followEntities(ids.filter { random.nextBoolean() }.toSet(), additive = random.nextBoolean())
                    }
                },
                // close() lands somewhere in the middle of it all, or once it's over, after the client has shown it recovered.
                worker("close") {
                    if (closeEarly) {
                        Thread.sleep(Random(round).nextLong(0, 40))
                    } else {
                        othersDone.await()
                        // A request on the connection the drops left: the client reconnected and still answers.
                        awaitCondition("round $round: the client answers again", timeoutMs = TIMEOUT_MS) {
                            val answered = CountDownLatch(1)
                            c.callWs(JSONObject().put("type", "ping")) { ok, _, _ -> if (ok) answered.countDown() }
                            answered.await(200, TimeUnit.MILLISECONDS)
                        }
                    }
                    c.close()
                },
            )
            workers.forEach { it.start() }
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TIMEOUT_MS)
            for (w in workers) w.join(maxOf(1, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())))
            if (workers.any { it.isAlive }) fail("round $round: ${workers.filter { it.isAlive }.map { it.name }} still running after $TIMEOUT_MS ms:\n${threadReport()}")
            if (errors.isNotEmpty()) throw AssertionError("round $round: a worker threw", errors.first())
            // The client's own threads end too: its reader leaves its loop once closed, whatever it was in.
            awaitCondition("round $round: the reader ends", timeoutMs = TIMEOUT_MS) { !reader.isAlive }
            server.shutdown()
        }
    }

    /** Every client's reader thread alive now. */
    private fun readers(): Set<Thread> = Thread.getAllStackTraces().keys.filterTo(HashSet()) { it.name == "vitro-ha-ws" }

    /** The JVM's deadlock report (threads blocked on each other's monitors) and every client thread's stack. */
    private fun threadReport(): String {
        val mx = ManagementFactory.getThreadMXBean()
        val deadlocked = mx.findDeadlockedThreads()?.let { ids -> mx.getThreadInfo(ids, true, true).joinToString("\n") } ?: "no deadlock found"
        val workers = Thread.getAllStackTraces().entries.filter { it.key.name.startsWith("lock-test-") }
            .joinToString("\n") { (t, stack) -> "${t.name} ${t.state}\n    " + stack.take(25).joinToString("\n    ") }
        return "deadlocked: $deadlocked\nworkers:\n$workers\nclient threads:\n${haClientThreads()}"
    }

    private companion object {
        const val ROUNDS = 40
        const val STRESS_ROUNDS = 30
        const val TIMEOUT_MS = 15_000L
        val REGISTRY_EVENTS = listOf("entity_registry_updated", "device_registry_updated", "area_registry_updated", "floor_registry_updated")
    }
}
