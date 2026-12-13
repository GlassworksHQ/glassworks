package dev.glassworks.esphome

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.FilterOutputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Each connection's writer and queue (#213): a client that stops reading (a stuck Home Assistant, a
 * half-open connection) holds up only itself. Its socket is one whose writes the test stops, as if
 * every buffer on the way were full.
 */
class ConnectionWriterTest {
    private val identity = DeviceIdentity(
        name = "test-panel", friendlyName = "Test Panel", macAddress = "02:00:00:00:00:01",
        esphomeVersion = "2026.10.2", compilationTime = "test", manufacturer = "Test", model = "JVM",
        voiceFeatures = 0,
    )
    private val sockets = CopyOnWriteArrayList<StoppableSocket>()
    private val servers = ArrayList<ApiServer>()
    /** Runs server calls that blocked on a stuck socket before #213, so such a hang fails a read instead of the test. */
    private val driver = Executors.newSingleThreadExecutor { r -> Thread(r, "test-driver").apply { isDaemon = true } }

    @After fun stop() {
        sockets.forEach { it.resume() }
        servers.forEach { it.stop() }
        driver.shutdownNow()
    }

    private val level = AtomicInteger()
    private val sensor = SensorEntity("level", "Level") { level.get().toFloat() }
    private val start = 1_000_000L
    private val now = AtomicLong(start)

    private fun server(vararg entities: ApiEntity, unresponsiveMs: Long = 1_500, keys: NoiseKeys? = null) =
        ApiServer(0, { identity }, listOf(sensor) + entities, keys = keys, bindAddress = InetAddress.getLoopbackAddress()).apply {
            keepaliveMs = 600; this.unresponsiveMs = unresponsiveMs
            // The server's own timer sees a clock that never moves, so only the test's ticks ping.
            clock = { if (Thread.currentThread().name == "esphome-keepalive") start else now.get() }
            newServerSocket = {
                object : ServerSocket() {
                    override fun accept(): Socket = StoppableSocket().also { implAccept(it); sockets += it }
                }
            }
            start()
        }.also { servers += it }

    @Test fun firstUpdateStateReachesExistingSubscribersEvenIfAnotherClientSubscribesBeforePublish() {
        val state = AtomicReference<UpdateStateData?>()
        val s = server(UpdateEntity("frame_update", "Frame update", get = state::get, onCommand = {}))
        PlainClient(s.localPort).use { first ->
            first.send(Msg.SUBSCRIBE_STATES_REQUEST)
            assertFalse(first.roundTrip().any { it.type == Msg.UPDATE_STATE })
            state.set(UpdateStateData(false, false, false, 0f, "1.0.0", "1.0.1", "Frame", "", ""))
            PlainClient(s.localPort).use { second ->
                second.send(Msg.SUBSCRIBE_STATES_REQUEST)
                assertEquals("1.0.1", second.await(Msg.UPDATE_STATE).string(7))
                s.publishStates()
                assertEquals("1.0.1", first.await(Msg.UPDATE_STATE).string(7))
            }
        }
    }

    /** A subscribed client that has read its first states and then stops reading; returns its socket on the server. */
    /** [cameras]: the server has a camera, so the client first waits for its empty image (sent on subscribe). */
    private fun stuckClient(s: ApiServer, cameras: Boolean = false): Pair<PlainClient, StoppableSocket> {
        val c = PlainClient(s.localPort)
        c.send(Msg.SUBSCRIBE_STATES_REQUEST)
        if (cameras) check(c.image().isEmpty())
        c.roundTrip()
        val sock = sockets.last()
        sock.stop()
        return c to sock
    }

    private fun awaitBlocked(sock: StoppableSocket) =
        assertTrue("the stuck client's socket never blocked a write\n${serverThreads()}", sock.blocked.await(10, TimeUnit.SECONDS))

    /** The socket closes before the connection leaves the list, so a closed socket alone isn't enough. */
    private fun awaitNoConnections(s: ApiServer) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (s.connectionCount > 0) {
            assertTrue("still connected\n${serverThreads()}", System.nanoTime() < deadline)
            Thread.sleep(10)
        }
    }

    /** Waits until no thread named [name] runs: each one waits on a lock or has ended. */
    private fun awaitIdle(name: String) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (Thread.getAllStackTraces().keys.any { it.name == name && it.state in setOf(Thread.State.RUNNABLE, Thread.State.BLOCKED) }) {
            assertTrue("$name never stopped running\n${serverThreads()}", System.nanoTime() < deadline)
            Thread.yield()
        }
    }

    @Test
    fun aClientThatStopsReadingDelaysNothingForTheOthers() {
        val jpeg = ByteArray(5 * CameraEntity.CHUNK_BYTES) { it.toByte() }
        val cam = CameraEntity("cam", "Cam") { jpeg }
        val echo = ApiAction("echo", listOf(ActionArg("n", ActionArgType.INT)), ActionResponse.OPTIONAL) {
            """{"n":${it.int("n")}}"""
        }
        // The stuck client stays within the keepalive for the whole test (it is pinged, never dropped).
        val s = server(cam, echo, unresponsiveMs = Long.MAX_VALUE / 2)
        fun call(id: Int) = ProtoWriter().fixed32(1, echo.key, force = true)
            .message(2, ProtoWriter().uint32(5, id * 2)).uint32(3, id).bool(4, true) // sint32: zigzag

        val (stuck, stuckSock) = stuckClient(s, cameras = true)
        stuck.use {
            // Everything that wrote to it from a shared thread before: states, the camera, an action reply, a ping.
            stuck.send(Msg.CAMERA_IMAGE_REQUEST, ProtoWriter().bool(2, true))
            awaitBlocked(stuckSock)
            stuck.send(Msg.EXECUTE_SERVICE_REQUEST, call(1))

            PlainClient(s.localPort).use { c ->
                c.send(Msg.SUBSCRIBE_STATES_REQUEST)
                c.await(Msg.SENSOR_STATE)
                c.roundTrip()
                for (round in 1..20) {
                    level.set(round)
                    driver.execute { s.publishStates() }
                    assertEquals("state $round", round.toFloat(), c.await(Msg.SENSOR_STATE).float(2))

                    c.send(Msg.EXECUTE_SERVICE_REQUEST, call(100 + round))
                    val reply = c.await(Msg.EXECUTE_SERVICE_RESPONSE)
                    assertEquals(100 + round, reply.uint32(1))
                    assertEquals("""{"n":${100 + round}}""", reply.string(4))

                    now.addAndGet(601)
                    driver.execute { s.keepaliveTick() }
                    c.await(Msg.PING_REQUEST)
                    c.send(Msg.PING_RESPONSE)
                    c.roundTrip()
                }
                c.send(Msg.CAMERA_IMAGE_REQUEST, ProtoWriter().bool(1, true))
                assertArrayEquals(jpeg, c.image())
                assertEquals("the stuck client was dropped", 2, s.connectionCount)
            }
        }
    }

    @Test
    fun statesForAClientThatStopsReadingWaitAsTheNewestValue() {
        val s = server()
        val (stuck, stuckSock) = stuckClient(s)
        stuck.use {
            level.set(1); s.publishStates()
            awaitBlocked(stuckSock)
            val last = ApiServer.MAX_QUEUED_BYTES / 4
            for (v in 2..last) { level.set(v); s.publishStates() }
            assertEquals("dropped a client whose only waiting messages were states", 1, s.connectionCount)

            stuckSock.resume()
            val seen = ArrayList<Float>()
            while (seen.lastOrNull() != last.toFloat()) seen += stuck.await(Msg.SENSOR_STATE).float(2)
            assertEquals("states after the client stopped reading", listOf(1f, last.toFloat()), seen)
            assertTrue(stuck.roundTrip().isEmpty())
        }
    }

    @Test
    fun aClientThatStopsReadingIsDroppedOnceItsQueueIsFull() {
        val bell = EventEntity("bell", "Bell", eventTypes = listOf("press"))
        val s = server(bell)
        val (stuck, stuckSock) = stuckClient(s)
        stuck.use {
            s.sendEvent(bell, "press")
            awaitBlocked(stuckSock)
            // Each event is more than 16 bytes in the queue, so this many can't all fit.
            val limit = ApiServer.MAX_QUEUED_BYTES / 16
            var sent = 1
            while (sent < limit && s.connectionCount > 0) { s.sendEvent(bell, "press"); sent++ }
            assertEquals("still connected after $sent events nobody read", 0, s.connectionCount)
            assertTrue("dropped after $sent events: before the queue was full", sent > ApiServer.MAX_QUEUED_BYTES / 64)

            PlainClient(s.localPort).use { c ->
                c.send(Msg.SUBSCRIBE_STATES_REQUEST)
                c.await(Msg.SENSOR_STATE)
            }
        }
    }

    @Test
    fun aCameraWaitsForAClientThatStopsReadingInsteadOfQueueingItsImage() {
        val jpeg = ByteArray(2 * ApiServer.MAX_QUEUED_BYTES) { (it * 7).toByte() }
        val s = server(CameraEntity("cam", "Cam") { jpeg })
        val (stuck, stuckSock) = stuckClient(s, cameras = true)
        stuck.use {
            stuck.send(Msg.CAMERA_IMAGE_REQUEST, ProtoWriter().bool(1, true))
            awaitBlocked(stuckSock)
            awaitIdle("esphome-camera-${sockets.size}")
            assertEquals("dropped while the camera had an image for it", 1, s.connectionCount)
            stuckSock.resume()
            assertArrayEquals(jpeg, stuck.image())
        }
    }

    @Test
    fun aDisconnectRequestIsAnsweredBeforeTheSocketCloses() {
        val s = server()
        val (c, sock) = stuckClient(s)
        c.use {
            c.send(Msg.DISCONNECT_REQUEST)
            awaitBlocked(sock)
            awaitIdle("esphome-conn-${sockets.size}")
            sock.resume()
            assertEquals(Msg.DISCONNECT_RESPONSE, c.read()?.type)
            assertTrue("the socket is closed after the answer", c.closedByServer())
        }
    }

    /**
     * Activating a new key closes every connection and drops what still waits for it, so the answer to
     * the request that set the key must be written first. While its client doesn't read, the key waits.
     */
    @Test
    fun aLockedKeyLetsNobodyInUntilItReadsAgain() {
        var down = true
        val store = object : ReadableNoiseKeyStore {
            override fun load(): ByteArray? = if (down) null else ByteArray(32) { (it + 1).toByte() }
            override fun save(key: ByteArray?) = false
            override fun read(): StoredKey = if (down) StoredKey.Unreadable else StoredKey.Present(load()!!)
        }
        val activated = CountDownLatch(1)
        val s = server(keys = NoiseKeys(store)).apply { onKeyActivated = { activated.countDown() } }
        assertFalse("not provisionable", s.provisionable)
        assertFalse(s.encrypted)
        assertTrue("still advertised as keyed, so HA tries Noise", s.keyed)
        Socket(InetAddress.getLoopbackAddress(), s.localPort).use { c ->
            c.soTimeout = 10_000
            // A plaintext hello, as an unprovisioned device would take: closed without an answer.
            c.getOutputStream().write(byteArrayOf(0, 6, 1, 0x0a, 4, 't'.code.toByte(), 'e'.code.toByte(), 's'.code.toByte(), 't'.code.toByte()))
            // Closed with the hello unread: an end of stream or a reset, never an answer.
            val got = try { c.getInputStream().read() } catch (_: java.net.SocketException) { -1 }
            assertEquals("refused", -1, got)
        }
        down = false
        now.addAndGet(ApiServer.UNLOCK_RETRY_MS)
        s.keepaliveTick()
        assertTrue("the keepalive read it again", activated.await(5, TimeUnit.SECONDS))
        assertTrue("Noise with the stored key from now on", s.encrypted)
        assertFalse(s.provisionable)
    }

    @Test
    fun aKeyActivatesOnlyOnceItsAnswerIsWritten() {
        val activated = CountDownLatch(1)
        val s = server(keys = NoiseKeys(MemoryKeyStore())).apply { onKeyActivated = { activated.countDown() } }
        val (c, sock) = stuckClient(s)
        c.use {
            c.send(Msg.NOISE_ENCRYPTION_SET_KEY_REQUEST, ProtoWriter().string(1, java.util.Base64.getEncoder().encodeToString(ByteArray(32) { 1 })))
            awaitBlocked(sock)
            // Long enough for activation (100 ms) and the retired connection's close (500 ms) without the fix.
            assertFalse("the key activated while its answer was still waiting", activated.await(1_500, TimeUnit.MILLISECONDS))
            sock.resume()
            assertTrue("the key answer", c.await(Msg.NOISE_ENCRYPTION_SET_KEY_RESPONSE).bool(1))
            assertTrue("the key never activated\n${serverThreads()}", activated.await(10, TimeUnit.SECONDS))
        }
    }

    /**
     * The server asks a client to disconnect when a key changes (500 ms to answer) or the entities do
     * (2 s). That time starts once the request is written, so a client that is slow to read still gets
     * it before the socket closes (#223).
     */
    @Test
    fun aKeyChangeClosesOnlyAfterItsDisconnectRequestIsWritten() =
        disconnectWaitsForItsRequest(graceMs = 500, keys = NoiseKeys(MemoryKeyStore())) { replaceKey(ByteArray(32) { 1 }) }

    @Test
    fun anEntityChangeClosesOnlyAfterItsDisconnectRequestIsWritten() =
        disconnectWaitsForItsRequest(graceMs = 2_000) { setEntities(listOf(sensor)) }

    private fun disconnectWaitsForItsRequest(graceMs: Long, keys: NoiseKeys? = null, change: ApiServer.() -> Unit) {
        val s = server(keys = keys)
        val (c, sock) = stuckClient(s)
        c.use {
            s.change()
            awaitBlocked(sock)
            Thread.sleep(graceMs + 500)
            assertEquals("closed while the DisconnectRequest was still waiting", 1, s.connectionCount)
            sock.resume()
            c.await(Msg.DISCONNECT_REQUEST)
            assertTrue("closed once the client had time to answer", c.closedByServer())
        }
    }

    /** A client that never takes the request is still dropped, even if it keeps sending (#223). */
    @Test
    fun aDisconnectRequestNobodyReadsStillClosesTheConnection() {
        val s = server(keys = NoiseKeys(MemoryKeyStore())).apply { disconnectWriteMs = 1_000 }
        val (c, sock) = stuckClient(s)
        c.use {
            s.replaceKey(ByteArray(32) { 1 })
            awaitBlocked(sock)
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (s.connectionCount > 0 && System.nanoTime() < deadline) {
                try { c.send(Msg.PING_REQUEST) } catch (_: java.io.IOException) { break }
                Thread.sleep(100)
            }
            awaitNoConnections(s)
        }
    }

    /** Many entity changes while a client doesn't read: one waiting thread and one request, not one per change. */
    @Test
    fun repeatedEntityChangesSendOneDisconnectRequest() {
        val s = server()
        val (c, sock) = stuckClient(s)
        c.use {
            fun discThreads() = Thread.getAllStackTraces().keys.count { it.isAlive && it.name.startsWith("esphome-disc-") }
            val before = discThreads()
            repeat(200) { s.setEntities(listOf(sensor)) }
            awaitBlocked(sock)
            assertTrue("disconnect threads: ${discThreads()}, ${before + 1} at most", discThreads() <= before + 1)
            sock.resume()
            var requests = 0
            while (true) {
                val f = try { c.read() } catch (_: Exception) { null } ?: break
                if (f.type == Msg.DISCONNECT_REQUEST) requests++
            }
            assertEquals("DisconnectRequests", 1, requests)
        }
    }

    /** An Error on the writer closes the connection, so a caller waiting for a write isn't left hanging (#223). */
    @Test
    fun anErrorOnTheWriterClosesTheConnection() = writerFailureClosesTheConnection()

    /** The same with a log sink that fails too: the close can't depend on the log line before it. */
    @Test
    fun anErrorOnTheWriterClosesTheConnectionWhenTheLogFails() {
        val sink = EspHomeLog.sink
        EspHomeLog.sink = EspHomeLog.Sink { level, tag, msg, t ->
            if (level == EspHomeLog.Level.WARN) throw IllegalStateException("test: the log sink fails")
            sink.log(level, tag, msg, t)
        }
        try { writerFailureClosesTheConnection() } finally { EspHomeLog.sink = sink }
    }

    private fun writerFailureClosesTheConnection() {
        val s = server()
        PlainClient(s.localPort).use { c ->
            c.roundTrip()
            sockets.last().fail = object : Error("test: the writer fails") {}
            // The reader waits for this answer to be written before it closes.
            c.send(Msg.DISCONNECT_REQUEST)
            assertTrue("the connection stayed open\n${serverThreads()}", c.closedByServer())
            awaitNoConnections(s)
        }
    }

    /** Writes go through until [stop]; after it they block until [resume]. Once [fail] is set, writes throw it. */
    private class StoppableSocket : Socket() {
        @Volatile private var stopped = false
        @Volatile var fail: Throwable? = null
        private val resumed = CountDownLatch(1)
        val blocked = CountDownLatch(1)

        fun stop() { stopped = true }
        fun resume() { stopped = false; resumed.countDown() }

        private val out by lazy {
            object : FilterOutputStream(super.getOutputStream()) {
                override fun write(b: ByteArray, off: Int, len: Int) {
                    fail?.let { throw it }
                    if (stopped) { blocked.countDown(); resumed.await() }
                    out.write(b, off, len)
                }
            }
        }
        override fun getOutputStream(): OutputStream = out
    }
}
