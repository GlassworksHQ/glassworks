/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.auth.HaSocket
import dev.glassworks.engine.vitro.data.ClientRequests
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaBootstrapMetadata
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.data.HaWsTransport
import dev.glassworks.engine.vitro.data.OrderedLock
import dev.glassworks.engine.vitro.data.ServiceCallOutcome
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import java.io.IOException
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

    @Test fun anAreaTapCannotUseDecembersReleaseBeforeTheNewConnectionPublishesItsOwn() =
        roomTapAcrossReconnect(beforeTap = true)

    @Test fun anAreaTapApprovedInDecemberCannotQueueOnTheNextConnection() =
        roomTapAcrossReconnect(beforeTap = false)

    private fun roomTapAcrossReconnect(beforeTap: Boolean) {
        val server = FakeHaServer().also { servers += it }
        server.haVersion = "2026.12.2"
        val c = client(server, Connections(), ManualClock())
        c.start(null)
        awaitCondition("December authenticated") { c.haVersion == "2026.12.2" && server.lastId("get_config") != null }

        // Hold the socket in the gap between authenticated = true and onAuthenticated publishing the new version.
        // As in the registry race below, bump the generation under the queue lock without closing the fake socket.
        val field = { o: Any, name: String -> o.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(o) }
        val transport = field(c, "transport") as HaWsTransport
        val generation = field(transport, "connectionGen") as AtomicInteger
        val requests = ClientRequests({ c }, { "home" }, {}, { _, _ -> })
        val result = java.util.concurrent.CompletableFuture<ServiceCallOutcome>()
        val tap = Thread {
            requests.callService("light", "turn_off", null, JSONObject().put("area_id", "lounge")) { outcome, _ ->
                result.complete(outcome)
            }
        }
        synchronized(field(transport, "queueLock")) {
            if (!beforeTap) {
                tap.start()
                awaitCondition("area command waiting to queue") { tap.state == Thread.State.BLOCKED }
            }
            generation.incrementAndGet()
        }
        if (beforeTap) tap.start()
        val expected = if (beforeTap) ServiceCallOutcome.REFUSED else ServiceCallOutcome.UNKNOWN
        assertEquals(expected, result.get(TIMEOUT_MS, TimeUnit.MILLISECONDS))
        assertTrue(server.commands("call_service").isEmpty())
    }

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
        c.subscribeViewEntities(null)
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

    /**
     * A display read answered on another thread than the one that ends its connection (a failed send answers on the
     * writer thread), after its generation check passed: if its connection ends and the count is reset before it
     * settles, it must settle nothing. It left displayPending at -1 (CI on #1573, at random), and one landing after the
     * next connection's reset left that connection's reads a count short. Made certain here: the area read's answer
     * waits just after its generation check (it follows the floors under registryLock, which the test holds) while its
     * connection ends as the reader ends one (the generation bumped, then the count reset). The count is read when the
     * answer is done, before the failed send closes the socket and the reader resets it again.
     */
    @Test
    fun aDisplayReadAnsweredAfterItsConnectionEndedSettlesNothing() {
        val server = FakeHaServer().also { servers += it }
        // An area on a floor: an area read's answer then follows the floors, under registryLock.
        server.areaRegistry = JSONArray("""[{"area_id": "lounge", "name": "Lounge", "floor_id": "ground"}]""")
        val clock = ManualClock()
        val failAreas = AtomicReference<CountDownLatch?>(null)
        val sendHeld = CountDownLatch(1)
        val writer = AtomicReference<Thread>()
        val atAnswerDone = AtomicReference<Int>()
        lateinit var c: HaDashboardClient
        c = client(server, Connections(), clock, connect = { url ->
            val inner = server.connect(url)
            object : HaSocket {
                override fun send(text: String) {
                    val go = if ("config/area_registry/list" in text) failAreas.getAndSet(null) else null
                    if (go == null) return inner.send(text)
                    writer.set(Thread.currentThread())
                    sendHeld.countDown()
                    go.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    throw IOException("the socket is gone")
                }
                override fun receive(): String? = inner.receive()
                override fun close() {
                    // The writer closes the socket right after the failed send's answer has run.
                    if (Thread.currentThread() === writer.get()) atAnswerDone.compareAndSet(null, displayPending(c))
                    inner.close()
                }
            }
        })
        c.subscribeViewEntities(null)
        c.start(null)
        awaitCondition("connected, area events followed, the startup display reads settled") {
            server.eventSubscriptionId("area_registry_updated") != null && HaDisplay.areas.values.any { it.floorId != null } &&
                displayPending(c) == 0
        }
        val field = { o: Any, name: String -> o.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(o) }
        val metadata = field(c, "metadata") as HaBootstrapMetadata
        val transport = field(c, "transport") as HaWsTransport
        val registryLock = field(metadata, "registryLock") as OrderedLock
        // An area change: its refetch (a display read, counted) waits on the clock; sent, it fails on the writer thread.
        val go = CountDownLatch(1)
        failAreas.set(go)
        val waiting = clock.waiting()
        server.pushEvent(
            server.eventSubscriptionId("area_registry_updated")!!,
            JSONObject().put("event_type", "area_registry_updated").put("data", JSONObject()),
        )
        awaitCondition("the refetch is due") { clock.waiting() > waiting }
        clock.advance(HaDashboardClient.REGISTRY_DEBOUNCE_MS)
        assertTrue("the area read is being sent", sendHeld.await(TIMEOUT_MS, TimeUnit.MILLISECONDS))
        assertEquals("the area read is counted", 1, displayPending(c))
        synchronized(registryLock) {
            go.countDown()
            awaitCondition("its answer waits on registryLock, past its generation check") { writer.get().state == Thread.State.BLOCKED }
            // Its connection ends, as the reader ends one: the generation bumped, then the count reset.
            (field(transport, "connectionGen") as AtomicInteger).incrementAndGet()
            metadata.connectionEnded()
            assertEquals(0, displayPending(c))
        }
        awaitCondition("the answer has run") { atAnswerDone.get() != null }
        assertEquals("a read of a connection that ended settles nothing", 0, atAnswerDone.get())
    }

    /**
     * A display batch's requests count for the batch's own connection (CodeRabbit on #1595): a batch started on
     * connection G whose request ran after G ended took the transport's generation then, G+1, so it counted against the
     * next connection and was sent there (or, refused, settled that count, which a reset in between left at -1). Made
     * certain here: the batch holds just before its first request (reading the entity ids it was given) while G ends,
     * as the reader ends a connection; then it must take no request id and count nothing.
     */
    @Test
    fun aDisplayBatchWhoseConnectionEndedSendsAndCountsNothingOnTheNextOne() {
        val server = FakeHaServer().also { servers += it }
        val c = client(server, Connections(), ManualClock())
        c.subscribeViewEntities(null)
        c.start(null)
        awaitCondition("connected, the startup display reads settled") {
            server.commands("config/area_registry/list").isNotEmpty() && displayPending(c) == 0
        }
        val field = { o: Any, name: String -> o.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(o) }
        val metadata = field(c, "metadata") as HaBootstrapMetadata
        val transport = field(c, "transport") as HaWsTransport
        val reading = CountDownLatch(1)
        val go = CountDownLatch(1)
        // An entity of a domain whose icons and words aren't loaded: the batch asks for them once it has read the id.
        val ids = object : AbstractCollection<String>() {
            override val size = 1
            override fun iterator(): Iterator<String> {
                reading.countDown()
                go.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)
                return listOf("vacuum.hallway_robot").iterator()
            }
        }
        val nextId = field(transport, "nextId") as AtomicInteger
        val batch = Thread { metadata.loadDisplayFor(ids) }.apply { start() }
        assertTrue("the batch reads its ids", reading.await(TIMEOUT_MS, TimeUnit.MILLISECONDS))
        assertEquals("the batch is counted", 1, displayPending(c))
        val idsBefore = nextId.get()
        // Its connection ends meanwhile: the generation bumped, then the count reset.
        (field(transport, "connectionGen") as AtomicInteger).incrementAndGet()
        metadata.connectionEnded()
        go.countDown()
        batch.join(TIMEOUT_MS)
        assertEquals("no request of the ended connection's batch is sent on the next one", idsBefore, nextId.get())
        assertEquals("nor counted", 0, displayPending(c))
    }

    /**
     * A stale display batch reserves nothing for the next connection (CodeRabbit on #1595): a batch that picked its
     * domains after its connection ended marked them asked on the next connection's set, sent nothing, and that
     * connection then never asked for them, so their icons and state words stayed missing. The batch holds before it
     * reads its entity ids while its connection ends; the next connection's batch for the same entity must still ask.
     */
    @Test
    fun aStaleDisplayBatchLeavesTheNextConnectionFreeToAskForItsDomains() {
        val server = FakeHaServer().also { servers += it }
        val c = client(server, Connections(), ManualClock())
        c.subscribeViewEntities(null)
        c.start(null)
        awaitCondition("connected, the startup display reads settled") {
            server.commands("config/area_registry/list").isNotEmpty() && displayPending(c) == 0
        }
        val field = { o: Any, name: String -> o.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(o) }
        val metadata = field(c, "metadata") as HaBootstrapMetadata
        val transport = field(c, "transport") as HaWsTransport
        val reading = CountDownLatch(1)
        val go = CountDownLatch(1)
        val ids = object : AbstractCollection<String>() {
            override val size = 1
            override fun iterator(): Iterator<String> {
                reading.countDown()
                go.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)
                return listOf("vacuum.hallway_robot").iterator()
            }
        }
        val stale = Thread { metadata.loadDisplayFor(ids) }.apply { start() }
        assertTrue("the batch reads its ids", reading.await(TIMEOUT_MS, TimeUnit.MILLISECONDS))
        // Its connection ends meanwhile: the generation bumped, then the counts and the asked set reset.
        (field(transport, "connectionGen") as AtomicInteger).incrementAndGet()
        metadata.connectionEnded()
        go.countDown()
        stale.join(TIMEOUT_MS)
        val nextId = field(transport, "nextId") as AtomicInteger
        val idsBefore = nextId.get()
        metadata.loadDisplayFor(listOf("vacuum.hallway_robot"))
        assertTrue("the next connection asks for the vacuum domain's icons and words", nextId.get() > idsBefore)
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
