/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.auth.HaSocket
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaOversize
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.data.locked
import dev.glassworks.engine.vitro.model.DashboardConfig
import dev.glassworks.sendspin.WsClient
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * A Home Assistant answer over the dashboard socket's message limit (4 MiB, [HaOversize]): [FakeHaServer] behind a real
 * RFC 6455 server on loopback ([WsBridge]), so the client reads it through its real WebSocket
 * ([HaDashboardClient.connectLongLived]). Such an answer is read past and the connection carries on: an entity
 * subscription gives up on every entity or asks again in smaller parts, a request fails, and nothing reconnects.
 */
class HaOversizeTest {
    @get:Rule val lockOrder = LockOrderChecks()
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private val server = FakeHaServer()
    private val bridge = WsBridge(server)
    private val store = EntityStore()
    private val clients = CopyOnWriteArrayList<HaDashboardClient>()
    private val connected = CopyOnWriteArrayList<String>()
    private val disconnected = CopyOnWriteArrayList<String>()
    private val tooLarge = AtomicInteger(0)
    private val failedConfigs = CopyOnWriteArrayList<String>()
    private val configs = AtomicInteger(0)

    private val listener = object : HaDashboardClient.Listener {
        override fun onConnected(haVersion: String) { connected += haVersion }
        override fun onDisconnected(reason: String) { disconnected += reason }
        override fun onEveryEntityTooLarge() { tooLarge.incrementAndGet() }
        override fun onDashboardConfig(urlPath: String?, config: DashboardConfig) { configs.incrementAndGet() }
        override fun onDashboardConfigFailed(urlPath: String?, code: String) { failedConfigs += code }
    }

    @After
    fun tearDown() {
        clients.forEach { it.close() }
        bridge.close()
        server.shutdown()
        HaDisplay.reset()
    }

    private fun client(): HaDashboardClient = HaDashboardClient(
        haBase = FakeHaServer.BASE,
        tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
        store = store,
        connect = { bridge.connect() },
        listener = listener,
        configRetryMs = longArrayOf(50, 50, 50),
    ).also { clients += it }

    /** A home of [count] more entities with real-sized attributes, about 500 bytes each in HA's compressed form. */
    private fun bigHome(count: Int, attributeBytes: Int = 0): JSONObject {
        val all = JSONObject(FakeHaServer.ENTITIES_JSON)
        for (i in 0 until count) all.put("sensor.energy_price_$i", priceSensor(i, attributeBytes))
        return all
    }

    /** An energy-price sensor, with [extraBytes] more of attributes (a long forecast). */
    private fun priceSensor(i: Int, extraBytes: Int = 0): JSONObject = JSONObject()
        .put("s", "0.${i % 100}")
        .put("a", JSONObject()
            .put("friendly_name", "Energy price $i")
            .put("unit_of_measurement", "EUR/kWh")
            .put("device_class", "monetary")
            .put("state_class", "measurement")
            .put("today", org.json.JSONArray((0 until 24).map { h -> 0.1 + h / 1000.0 }))
            .apply { if (extraBytes > 0) put("raw", "x".repeat(extraBytes)) })
        .put("c", "01JDEADBEEF0000000000${i.toString().padStart(5, '0')}")
        .put("lc", 1_700_000_000.5)

    /** The size of the `subscribe_entities` snapshot of [entities] as Home Assistant sends it. */
    private fun snapshotBytes(entities: JSONObject): Int =
        WsBridge.haOrder(JSONObject().put("id", 99).put("type", "event").put("event", JSONObject().put("a", entities)).toString())
            .toByteArray(Charsets.UTF_8).size

    /** The client's `subscribe_entities` that asked for every entity (no `entity_ids`). */
    private fun followAllCommands() = server.commands("subscribe_entities").filter { !it.has("entity_ids") }

    private fun ids(m: JSONObject): Set<String> =
        m.optJSONArray("entity_ids")?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }.orEmpty()

    /** Waits [ms] and checks the client still has its one connection, never dropped. */
    private fun staysConnected(ms: Long = 3_000) {
        // The backoff after a connection that authenticated is a second: a loop shows within this.
        Thread.sleep(ms)
        assertEquals("one connection, kept: drops $disconnected, ${server.describe()}", 1, server.connectUrls.size)
        assertTrue("no drop: $disconnected", disconnected.isEmpty())
    }

    @Test
    fun aFollowAllSnapshotOverTheMessageLimitDoesNotReconnectInALoop() {
        server.initialEntities = bigHome(12_000)
        assertTrue("the snapshot is over 4 MiB", snapshotBytes(server.initialEntities) > HaOversize.MAX_MESSAGE)
        val c = client()
        // A view that follows every entity (auto-entities, an area card's sensors, a shopping list with no entity).
        c.subscribeViewEntities(null)
        c.start(null)
        awaitCondition("every entity is too large", timeoutMs = 20_000) { tooLarge.get() == 1 }
        assertTrue(c.everyEntityTooLarge)
        staysConnected()
        // Asked once: the subscription ended (HA would send every change), and nothing else is followed.
        val all = followAllCommands().single()
        awaitCondition("the follow-all unsubscribed") {
            server.commands("unsubscribe_events").any { it.optInt("subscription") == all.getInt("id") }
        }
        assertEquals(1, server.commands("subscribe_entities").size)
        // Following every entity again sends nothing; a view's own entities still come, on the same connection.
        c.followEntities(null)
        c.followEntities(setOf("light.lounge_lamp", "sensor.kitchen_temp"))
        awaitCondition("the view's states") { store["light.lounge_lamp"] != null && store["sensor.kitchen_temp"] != null }
        assertEquals(1, followAllCommands().size)
        assertEquals(1, tooLarge.get())
        assertEquals(1, server.connectUrls.size)
    }

    @Test
    fun afterAFollowAllThatIsTooLargeTheDashboardsEntitiesAreFollowedAgain() {
        server.initialEntities = bigHome(12_000)
        val dashboard = setOf("light.lounge_lamp", "sensor.kitchen_temp", "binary_sensor.front_door")
        val c = client()
        c.followEntities(dashboard, first = setOf("light.lounge_lamp"))
        c.start(null)
        awaitCondition("the dashboard's states") { dashboard.all { store[it] != null } }
        // The user opens a view that follows every entity.
        c.followEntities(null)
        awaitCondition("every entity is too large", timeoutMs = 20_000) { tooLarge.get() == 1 }
        // Back to the dashboard's entities, asked for again: its other views stay live.
        awaitCondition("the dashboard's entities asked for again") {
            // Two before (the view's entity first, then the rest), two again after.
            server.commands("subscribe_entities").count { it.has("entity_ids") } == 4
        }
        awaitCondition("the dashboard's states") { dashboard.all { store[it] != null } }
        staysConnected()
    }

    @Test
    fun aDialogOpenWhenEveryEntityIsTooLargeHasItsEntityAskedFor() {
        server.initialEntities = bigHome(12_000)
        val c = client()
        c.followEntities(setOf("light.lounge_lamp"))
        c.start(null)
        awaitCondition("the dashboard's state") { store["light.lounge_lamp"] != null }
        c.followEntities(null)
        // Every entity is on its way, so nothing is asked for yet.
        c.followWhile(setOf("sensor.kitchen_temp"))
        awaitCondition("every entity is too large", timeoutMs = 20_000) { tooLarge.get() == 1 }
        awaitCondition("the dialog's state") { store["sensor.kitchen_temp"] != null }
        staysConnected()
    }

    @Test
    fun aViewsSnapshotOverTheLimitIsAskedForInSmallerParts() {
        // Forty sensors with long forecasts, 150 KB each: six MB in one snapshot, under the limit in parts.
        val heavy = JSONObject()
        for (i in 0 until 40) heavy.put("sensor.energy_price_$i", priceSensor(i, extraBytes = 150_000))
        server.initialEntities = heavy
        assertTrue(snapshotBytes(heavy) > HaOversize.MAX_MESSAGE)
        val c = client()
        val wanted = heavy.keys().asSequence().toSet()
        c.followEntities(wanted)
        c.start(null)
        awaitCondition("every state", timeoutMs = 20_000) { wanted.all { store[it] != null } }
        staysConnected()
        assertEquals(0, tooLarge.get())
        // The whole, then two halves of twenty.
        val asked = server.commands("subscribe_entities").map { ids(it).size }
        assertEquals(listOf(40, 20, 20), asked)
    }

    @Test
    fun januaryDoesNotCallAnUnreadableEntityMissingWhenTheRestLoad() {
        server.haVersion = "2027.1.0b1"
        server.initialEntities = JSONObject(FakeHaServer.ENTITIES_JSON).put("sensor.giant", priceSensor(0, extraBytes = 5 * 1024 * 1024))
        val c = client()
        c.followEntities(setOf("sensor.giant", "light.lounge_lamp", "sensor.absent"))
        c.start(null)
        awaitCondition("the parts settled", timeoutMs = 20_000) {
            store["light.lounge_lamp"] != null && store.isMissing("sensor.absent") && !c.hasPendingEntitySnapshots()
        }
        assertEquals(false, store.isMissing("sensor.giant"))
        assertEquals(false, store.isAnswered("sensor.giant"))
        assertTrue(store.isFailed("sensor.giant"))
    }

    @Test
    fun oneEntityOverTheLimitIsMissingAndTheRestLoad() {
        val home = JSONObject(FakeHaServer.ENTITIES_JSON).put("sensor.giant", priceSensor(0, extraBytes = 5 * 1024 * 1024))
        server.initialEntities = home
        val c = client()
        c.followEntities(setOf("sensor.giant", "light.lounge_lamp"))
        c.start(null)
        awaitCondition("the lamp", timeoutMs = 20_000) { store["light.lounge_lamp"] != null }
        awaitCondition("the giant is missing") { store.isMissing("sensor.giant") }
        staysConnected()
        assertEquals(listOf(2, 1, 1), server.commands("subscribe_entities").map { ids(it).size })
    }

    @Test
    fun aDashboardConfigOverTheLimitGoesToHasFrontendWithoutRetries() {
        val cards = org.json.JSONArray()
        // A picture card with an image inlined as a data URL, as some dashboards carry: 5 MB of config.
        cards.put(JSONObject().put("type", "picture").put("image", "data:image/png;base64," + "A".repeat(5 * 1024 * 1024)))
        server.dashboardConfig = JSONObject().put("views", org.json.JSONArray().put(JSONObject().put("cards", cards)))
        client().start(null)
        awaitCondition("the config failed", timeoutMs = 20_000) { failedConfigs.isNotEmpty() }
        assertEquals(listOf(HaOversize.CODE), failedConfigs.toList())
        // It won't be smaller a moment later: asked once.
        assertEquals(1, server.commands("lovelace/config").size)
        staysConnected()
    }

    @Test
    fun aStandInSaysWhoseMessageItWas() {
        // HA's JSON, written with single quotes.
        fun j(s: String) = s.replace('\'', '"')
        fun tooLarge(prefix: String, resumable: Boolean = true, suffix: String = "") =
            WsClient.MessageTooLargeException(9_000_000, HaOversize.MAX_MESSAGE, prefix.toByteArray(), resumable, suffix.toByteArray())
        val event = JSONObject(HaOversize.standIn(tooLarge(j("{'id':12,'type':'event','event':{'a':{'light.x':")))!!)
        assertEquals(12, event.getInt("id"))
        assertEquals("event", event.getString("type"))
        assertTrue(HaOversize.isStandIn(event.getJSONObject("event")))
        assertEquals(9_000_000L, event.getJSONObject("event").getLong(HaOversize.EVENT_KEY))
        val result = JSONObject(HaOversize.standIn(tooLarge(j("{'id':5,'type':'result','success':true,'result':{'views':[")))!!)
        assertEquals(5, result.getInt("id"))
        assertEquals(false, result.getBoolean("success"))
        assertEquals(HaOversize.CODE, result.getJSONObject("error").getString("code"))
        // A live event: `type` first, its id at the end.
        val live = JSONObject(HaOversize.standIn(tooLarge(j("{'type':'event','event':{'c':{'sensor.x':"), suffix = j("xxxx'}}}},'id':7}")))!!)
        assertEquals(7, live.getInt("id"))
        assertEquals("event", live.getString("type"))
        assertTrue(HaOversize.isStandIn(live.getJSONObject("event")))
        assertEquals(null, HaOversize.standIn(tooLarge(j("{'type':'event','event':{'c':{"), suffix = j("}}}"))))
        // A message whose first bytes say neither, or one the socket couldn't read past: the connection ends.
        assertEquals(null, HaOversize.standIn(tooLarge(j("{'event':{'a':{}},'id':3,'type':'event'}"))))
        assertEquals(null, HaOversize.standIn(tooLarge(j("[{'id':3,'type':'event'}]"))))
        assertEquals(null, HaOversize.standIn(tooLarge(j("{'id':3,'type':'event',"), resumable = false)))
        // A real entity event is never taken for one.
        assertEquals(false, HaOversize.isStandIn(JSONObject().put("a", JSONObject())))
    }

    /** A change to [entity] over the socket's limit: a 5 MB attribute, as Home Assistant sends a live diff. */
    private fun giantChange(entity: String): JSONObject = JSONObject().put("c", JSONObject().put(entity,
        JSONObject().put("+", JSONObject().put("s", "off").put("a", JSONObject().put("raw", "x".repeat(5 * 1024 * 1024))))))

    /** A dialog had the entity before the page followed it: its old answer can't vouch for a page read that failed. */
    @Test
    fun januaryASiblingsSnapshotDoesNotTurnAFailedReadIntoAMissingEntity() {
        server.haVersion = "2027.1.0"
        val home = JSONObject(FakeHaServer.ENTITIES_JSON).put("sensor.giant", priceSensor(0))
        server.initialEntities = home
        val c = client()
        c.followEntities(setOf("light.lounge_lamp"))
        c.start(null)
        awaitCondition("the page's own") { store["light.lounge_lamp"] != null && store.anyAnswered }
        val end = c.followWhile(setOf("sensor.giant"))
        awaitCondition("the dialog's") { store["sensor.giant"] != null }
        server.initialEntities = JSONObject(home.toString()).put("sensor.giant", priceSensor(0, extraBytes = 5 * 1024 * 1024))
        c.followEntities(setOf("light.lounge_lamp", "sensor.giant"), additive = true)
        awaitCondition("the page's read failed", timeoutMs = 20_000) { store.isFailed("sensor.giant") && store["sensor.giant"] == null }
        c.followEntities(setOf("light.lounge_lamp", "sensor.giant", "sensor.kitchen_temp"), additive = true)
        awaitCondition("a sibling's snapshot") { store["sensor.kitchen_temp"] != null && !c.hasPendingEntitySnapshots() }
        assertEquals(false, store.isMissing("sensor.giant"))
        assertTrue(store.isFailed("sensor.giant"))
        end()
    }

    /** An entity only a dialog follows, too large to read: a failed read since January, a missing one before. */
    @Test
    fun aDialogsUnreadableEntityIsOnlyMissingBeforeJanuary() {
        for (version in listOf("2026.12.0", "2027.1.0")) {
            server.haVersion = version
            server.initialEntities = JSONObject(FakeHaServer.ENTITIES_JSON).put("sensor.giant", priceSensor(0, extraBytes = 5 * 1024 * 1024))
            store.clear()
            val c = client()
            c.followEntities(setOf("light.lounge_lamp"))
            c.start(null)
            awaitCondition("the page's own") { store["light.lounge_lamp"] != null && store.anyAnswered }
            val end = c.followWhile(setOf("sensor.giant"))
            awaitCondition("$version: settled", timeoutMs = 20_000) { store.isSettled("sensor.giant") }
            assertEquals(version, version.startsWith("2026"), store.isMissing("sensor.giant"))
            end()
            c.close()
        }
    }

    @Test
    fun januaryAReplacementReadCanFailAfterTheSameSubscriptionDeliveredAState() {
        val id = "light.lounge_lamp"
        server.haVersion = "2027.1.0"
        val c = client()
        c.followEntities(setOf(id))
        c.start(null)
        awaitCondition("first reading") { store[id] != null && store.anyAnswered }
        val absent = AtomicInteger()
        val off = store.subscribe(id) { if (store.isMissing(id)) absent.incrementAndGet() }
        try {
            server.initialEntities = JSONObject().put(id, priceSensor(0, extraBytes = 5 * 1024 * 1024))
            server.pushEvent(server.lastId("subscribe_entities")!!, giantChange(id))
            awaitCondition("the stale state cleared", timeoutMs = 20_000) {
                store[id] == null && !c.hasPendingEntitySnapshots()
            }
            assertEquals(0, absent.get())
            assertTrue(store.isFailed(id))
            assertEquals(false, store.isMissing(id))
        } finally {
            off()
        }
    }

    @Test
    fun aLiveEventOverTheLimitAsksForItsEntitiesAgain() {
        val wanted = setOf("light.lounge_lamp", "sensor.kitchen_temp")
        val c = client()
        c.followEntities(wanted)
        c.start(null)
        awaitCondition("the states") { wanted.all { store[it] != null } }
        val sub = server.lastId("subscribe_entities")!!
        // Home Assistant writes a live event `type` first, its id last.
        bridge.liveEventsTypeFirst = true
        server.pushEvent(sub, giantChange("light.lounge_lamp"))
        // That subscription ends and the same entities are asked for again: the new snapshot puts the store right.
        awaitCondition("asked again") { server.commands("subscribe_entities").size == 2 }
        assertEquals(wanted, ids(server.commands("subscribe_entities")[1]))
        awaitCondition("unsubscribed") { server.commands("unsubscribe_events").any { it.optInt("subscription") == sub } }
        awaitCondition("the lamp as HA has it") { store["light.lounge_lamp"]?.state == "on" }
        staysConnected()
        assertEquals(0, tooLarge.get())
    }

    @Test
    fun aLiveEventOverTheLimitDoesNotGiveUpEveryEntity() {
        val c = client()
        c.subscribeViewEntities(null)
        c.start(null)
        awaitCondition("every state") { store.all().size == 4 }
        bridge.liveEventsTypeFirst = true
        server.pushEvent(server.lastId("subscribe_entities")!!, giantChange("light.lounge_lamp"))
        // The snapshot fit: a change too large is asked for again, every entity, not given up.
        awaitCondition("every entity asked again") { followAllCommands().size == 2 }
        staysConnected()
        assertEquals(0, tooLarge.get())
        assertEquals(false, c.everyEntityTooLarge)
    }

    @Test
    fun anEntityShownBeforeThatComesOverTheLimitIsMissingNotStale() {
        val home = JSONObject(FakeHaServer.ENTITIES_JSON).put("sensor.giant", priceSensor(0))
        server.initialEntities = home
        val c = client()
        c.followEntities(setOf("sensor.giant", "light.lounge_lamp"))
        c.start(null)
        awaitCondition("the giant, small for now") { store["sensor.giant"] != null }
        // It grows past what one message carries; the next snapshot asks for it on its own, and it can't come.
        server.initialEntities = JSONObject(home.toString()).put("sensor.giant", priceSensor(0, extraBytes = 5 * 1024 * 1024))
        c.followEntities(setOf("sensor.giant", "light.lounge_lamp", "sensor.kitchen_temp"))
        awaitCondition("the giant is missing, its old state gone", timeoutMs = 20_000) {
            store["sensor.giant"] == null && store.isMissing("sensor.giant")
        }
        awaitCondition("the rest") { store["sensor.kitchen_temp"] != null && store["light.lounge_lamp"] != null }
        staysConnected()
    }

    @Test
    fun closeWaitsOutASubscriptionChangeInProgress() {
        val c = client()
        // The entity subscriptions' lock, held as the reader holds it while it handles a snapshot over the limit.
        val sync = HaDashboardClient::class.java.getDeclaredField("entities").apply { isAccessible = true }.get(c)
        val lock = sync.javaClass.getDeclaredField("entitySubLock").apply { isAccessible = true }.get(sync)
            as dev.glassworks.engine.vitro.data.OrderedLock
        val held = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val reader = Thread { lock.locked { held.countDown(); release.await() } }.apply { isDaemon = true; start() }
        held.await()
        val closed = java.util.concurrent.CountDownLatch(1)
        Thread { c.close(); closed.countDown() }.apply { isDaemon = true; start() }
        // close() must not return while a change to the subscriptions can still land on the (shared) store.
        assertEquals(false, closed.await(500, java.util.concurrent.TimeUnit.MILLISECONDS))
        release.countDown()
        assertTrue("close() returns once it is done", closed.await(5, java.util.concurrent.TimeUnit.SECONDS))
        reader.join(1_000)
    }

    @Test
    fun snapshotsUnderTheLimitLoadAsBefore() {
        // About 3.6 MB of states, under the limit, in one message.
        val count = 3_600_000 / (snapshotBytes(bigHome(1_000)) / 1_000)
        server.initialEntities = bigHome(count)
        val bytes = snapshotBytes(server.initialEntities)
        assertTrue("$bytes", bytes in 3_000_000..HaOversize.MAX_MESSAGE.toInt())
        val c = client()
        c.subscribeViewEntities(null)
        c.start(null)
        awaitCondition("every state", timeoutMs = 20_000) { store.all().size == count + 4 }
        assertEquals("0.${(count - 1) % 100}", store["sensor.energy_price_${count - 1}"]?.state)
        // The dashboard's config comes as before (once HA has said who the user is, so maybe after the states).
        awaitCondition("the dashboard's config") { configs.get() == 1 }
        assertEquals(0, tooLarge.get())
        assertEquals(false, c.everyEntityTooLarge)
        assertEquals(1, followAllCommands().size)
        assertTrue(server.commands("unsubscribe_events").isEmpty())
        staysConnected(ms = 1_500)
    }
}

/**
 * A real WebSocket server on loopback in front of [FakeHaServer]: each accepted connection is one [FakeHaServer.connect],
 * the client's frames go to it and what it answers goes back as one unfragmented text frame each, written as Home
 * Assistant writes its messages (`id` and `type` first: org.json's own order is a hash's).
 */
class WsBridge(private val fake: FakeHaServer) {
    private val listen = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val open = CopyOnWriteArrayList<Socket>()
    private val serving = CopyOnWriteArrayList<Thread>()
    @Volatile private var closed = false

    /**
     * True: an `event` goes out as Home Assistant writes a live one (a state diff, a bus event), `type` first and `id`
     * last (`cached_event_message`). False, the default: `id` first, as its `subscribe_entities` snapshot.
     */
    @Volatile var liveEventsTypeFirst = false

    val url: String get() = "ws://127.0.0.1:${listen.localPort}/api/websocket"

    init {
        Thread({
            while (!closed) {
                val s = runCatching { listen.accept() }.getOrNull() ?: break
                open += s
                serving += Thread({ serve(s) }, "ws-bridge-conn").apply { isDaemon = true; start() }
            }
        }, "ws-bridge-accept").apply { isDaemon = true; start() }
    }

    /** What the client's `connect` returns: the real long-lived socket to this bridge. */
    fun connect(): HaSocket = HaDashboardClient.connectLongLived(url)

    /** Ends every connection, and returns once the [fake]'s side of each is closed too: before its [FakeHaServer.shutdown]. */
    fun close() {
        closed = true
        runCatching { listen.close() }
        open.forEach { runCatching { it.close() } }
        serving.forEach { it.join(5_000) }
    }

    private fun serve(s: Socket) {
        runCatching {
            val input = s.getInputStream().buffered()
            val out = s.getOutputStream().buffered(64 * 1024)
            var key = ""
            while (true) {
                val line = readLine(input)
                if (line.isEmpty()) break
                if (line.startsWith("Sec-WebSocket-Key:", ignoreCase = true)) key = line.substringAfter(':').trim()
            }
            val accept = java.util.Base64.getEncoder().encodeToString(
                java.security.MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray()),
            )
            out.write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $accept\r\n\r\n".toByteArray())
            out.flush()
            val ha = fake.connect(url)
            val writer = Thread({
                runCatching {
                    while (true) {
                        val msg = ha.receive() ?: break
                        writeText(out, haOrder(msg, typeFirst = liveEventsTypeFirst))
                    }
                }
                runCatching { s.close() }
            }, "ws-bridge-out").apply { isDaemon = true; start() }
            try {
                while (true) {
                    val text = readClientText(input) ?: break
                    ha.send(text)
                }
            } finally {
                ha.close()
                writer.join(2_000)
                runCatching { s.close() }
            }
        }
    }

    private fun readLine(input: InputStream): String {
        val sb = StringBuilder()
        while (true) {
            val c = input.read()
            if (c < 0 || c == '\n'.code) break
            if (c != '\r'.code) sb.append(c.toChar())
        }
        return sb.toString()
    }

    /** The next text message from the client (masked, unfragmented), or null when it closed. */
    private fun readClientText(input: InputStream): String? {
        while (true) {
            val b0 = input.read()
            if (b0 < 0) return null
            val b1 = input.read()
            var len = (b1 and 0x7F).toLong()
            if (len == 126L) len = ((input.read() shl 8) or input.read()).toLong()
            else if (len == 127L) { len = 0; repeat(8) { len = (len shl 8) or input.read().toLong() } }
            val mask = ByteArray(4).also { readFully(input, it) }
            val payload = ByteArray(len.toInt()).also { readFully(input, it) }
            for (i in payload.indices) payload[i] = (payload[i].toInt() xor mask[i and 3].toInt()).toByte()
            when (b0 and 0x0F) {
                0x8 -> return null
                0x1 -> return String(payload, Charsets.UTF_8)
            }
        }
    }

    private fun readFully(input: InputStream, b: ByteArray) {
        var off = 0
        while (off < b.size) {
            val r = input.read(b, off, b.size - off)
            if (r < 0) throw java.io.EOFException()
            off += r
        }
    }

    private fun writeText(out: OutputStream, text: String) {
        val data = text.toByteArray(Charsets.UTF_8)
        synchronized(out) {
            out.write(0x81)
            when {
                data.size < 126 -> out.write(data.size)
                data.size < 65_536 -> { out.write(126); out.write(data.size ushr 8); out.write(data.size and 0xFF) }
                else -> { out.write(127); for (i in 7 downTo 0) out.write(((data.size.toLong() ushr (8 * i)) and 0xFF).toInt()) }
            }
            out.write(data)
            out.flush()
        }
    }

    companion object {
        /**
         * [json] as Home Assistant writes a message: `id`, then `type`, then the rest; or, for an event with [typeFirst],
         * `type`, the rest, then `id`.
         */
        fun haOrder(json: String, typeFirst: Boolean = false): String {
            val o = JSONObject(json)
            if (!o.has("type")) return json
            val sb = StringBuilder("{")
            fun key(k: String) {
                if (sb.length > 1) sb.append(',')
                // The value as JSON: Android's org.json has no valueToString.
                val v = org.json.JSONArray().put(o.get(k)).toString()
                sb.append(JSONObject.quote(k)).append(':').append(v, 1, v.length - 1)
            }
            val last = typeFirst && o.optString("type") == "event"
            if (o.has("id") && !last) key("id")
            key("type")
            for (k in o.keys().asSequence().toList()) if (k != "id" && k != "type") key(k)
            if (o.has("id") && last) key("id")
            return sb.append('}').toString()
        }
    }
}
