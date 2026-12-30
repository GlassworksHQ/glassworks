package dev.glassworks.esphome

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Home Assistant's states and actions through the server, with a plaintext client standing in for Home Assistant. */
class HomeAssistantStatesServerTest {
    private val identity = DeviceIdentity(
        name = "test-panel", friendlyName = "Test Panel", macAddress = "02:00:00:00:00:01",
        esphomeVersion = "2026.10.2", compilationTime = "test", manufacturer = "Test", model = "JVM",
        voiceFeatures = 0,
    )
    private var servers = ArrayList<ApiServer>()
    private fun server(keys: NoiseKeys? = null) =
        ApiServer(0, { identity }, emptyList(), keys, InetAddress.getLoopbackAddress()).apply { start(); servers += this }

    @After fun stop() = servers.forEach { it.stop() }

    private val state = HomeAssistantStateId("media_player.kitchen")
    private val title = HomeAssistantStateId("media_player.kitchen", "media_title")

    private fun List<Frame>.asked() = filter { it.type == Msg.SUBSCRIBE_HA_STATE_RESPONSE }.map {
        val m = ProtoMessage(it.data)
        Triple(m.string(1), m.string(2), m.bool(3))
    }

    private fun PlainClient.tell(id: HomeAssistantStateId, value: String) =
        send(Msg.HOME_ASSISTANT_STATE_RESPONSE, ProtoWriter().string(1, id.entityId).string(2, value).string(3, id.attribute.orEmpty()))

    @Test fun `each connection is asked for what the device follows, once, and only after it offers states`() {
        val server = server()
        server.followHomeAssistantStates(setOf(state))
        PlainClient(server.localPort).use { c ->
            assertEquals("it didn't offer yet", emptyList<Any>(), c.roundTrip().asked())
            c.send(Msg.SUBSCRIBE_HA_STATES_REQUEST)
            assertEquals(listOf(Triple("media_player.kitchen", "", false)), c.roundTrip().asked())
            server.followHomeAssistantStates(setOf(state, title))
            assertEquals("only the new one", listOf(Triple("media_player.kitchen", "media_title", false)), c.roundTrip().asked())
            server.followHomeAssistantStates(emptySet())
            server.followHomeAssistantStates(setOf(title))
            assertEquals("Home Assistant still follows it on this connection", emptyList<Any>(), c.roundTrip().asked())
        }
        PlainClient(server.localPort).use { c ->
            c.send(Msg.SUBSCRIBE_HA_STATES_REQUEST)
            assertEquals(listOf(Triple("media_player.kitchen", "media_title", false)), c.roundTrip().asked())
        }
    }

    @Test fun `values arrive in order, and one the device doesn't follow is dropped`() {
        val server = server()
        val got = LinkedBlockingQueue<Pair<String, String>>()
        server.onHomeAssistantState = { got += it.id.toString() to it.value }
        server.followHomeAssistantStates(setOf(state, title))
        PlainClient(server.localPort).use { c ->
            c.tell(state, "early")
            c.send(Msg.SUBSCRIBE_HA_STATES_REQUEST)
            c.tell(state, "playing")
            c.tell(HomeAssistantStateId("lock.front_door"), "unlocked")
            c.send(Msg.HOME_ASSISTANT_STATE_RESPONSE, ProtoWriter().string(1, "not an entity").string(2, "x"))
            c.tell(title, "A song")
            c.roundTrip()
        }
        assertEquals(listOf("media_player.kitchen" to "playing", "media_player.kitchen.media_title" to "A song"), got.toList())
    }

    @Test fun `asking again goes out as one-time requests, in order`() {
        val server = server()
        server.followHomeAssistantStates(setOf(state, title))
        assertFalse("nobody sends states", server.requestHomeAssistantStates(listOf(state)))
        PlainClient(server.localPort).use { c ->
            c.send(Msg.SUBSCRIBE_HA_STATES_REQUEST)
            c.roundTrip()
            assertTrue(server.requestHomeAssistantStates(listOf(title, state)))
            assertEquals(
                listOf(Triple("media_player.kitchen", "media_title", true), Triple("media_player.kitchen", "", true)),
                c.roundTrip().asked(),
            )
        }
    }

    @Test fun `it says when states start coming and when the last connection is gone`() {
        val server = server()
        val said = LinkedBlockingQueue<Boolean>()
        server.onHomeAssistantStates = { said += it }
        PlainClient(server.localPort).use { a ->
            a.send(Msg.SUBSCRIBE_HA_STATES_REQUEST); a.roundTrip()
            PlainClient(server.localPort).use { b -> b.send(Msg.SUBSCRIBE_HA_STATES_REQUEST); b.roundTrip() }
            assertEquals(true, said.poll(5, TimeUnit.SECONDS))
            assertEquals(true, said.poll(5, TimeUnit.SECONDS))
            assertNull("one is left", said.poll(200, TimeUnit.MILLISECONDS))
        }
        assertEquals(false, said.poll(5, TimeUnit.SECONDS))
    }

    @Test fun `the end of an old connection, told slowly, isn't heard after the new one`() {
        val server = server()
        val said = LinkedBlockingQueue<Boolean>()
        val ending = CountDownLatch(1)
        val goOn = CountDownLatch(1)
        server.onHomeAssistantStates = {
            if (!it) { ending.countDown(); goOn.await(5, TimeUnit.SECONDS) }
            said += it
        }
        PlainClient(server.localPort).use { a -> a.send(Msg.SUBSCRIBE_HA_STATES_REQUEST); a.roundTrip() }
        assertTrue(ending.await(5, TimeUnit.SECONDS))
        PlainClient(server.localPort).use { b ->
            b.send(Msg.SUBSCRIBE_HA_STATES_REQUEST)
            b.roundTrip() // the new connection doesn't wait for the slow listener either
            goOn.countDown()
            assertEquals(listOf(true, false, true), List(3) { said.poll(5, TimeUnit.SECONDS) })
        }
        assertEquals(false, said.poll(5, TimeUnit.SECONDS))
    }

    /** More to ask for than a connection's queue holds, so it closes. */
    private val tooMuch = (0 until 10_000).mapTo(LinkedHashSet()) { HomeAssistantStateId("media_player." + "x".repeat(80) + it) }

    @Test fun `a connection that closes while it's asked is gone, and never the last word`() {
        val server = server()
        val said = LinkedBlockingQueue<Boolean>()
        server.onHomeAssistantStates = { said += it }
        server.followHomeAssistantStates(tooMuch)
        PlainClient(server.localPort).use { c ->
            c.send(Msg.SUBSCRIBE_HA_STATES_REQUEST)
            assertEquals(listOf(true, false), List(2) { said.poll(5, TimeUnit.SECONDS) })
            assertNull(said.poll(200, TimeUnit.MILLISECONDS))
            assertFalse(server.requestHomeAssistantStates(listOf(state)))
        }
    }

    @Test fun `a listener may wait for another thread that uses the server`() {
        val server = server()
        val free = LinkedBlockingQueue<Boolean>()
        server.onHomeAssistantStates = { available ->
            if (!available) {
                val other = Thread { server.followHomeAssistantStates(setOf(state)); server.requestHomeAssistantStates(listOf(state)) }
                other.isDaemon = true
                other.start()
                other.join(3_000)
                free += !other.isAlive
            }
        }
        PlainClient(server.localPort).use { c ->
            c.send(Msg.SUBSCRIBE_HA_STATES_REQUEST)
            c.roundTrip()
            server.followHomeAssistantStates(tooMuch)
            assertEquals("no lock is held while it's told", true, free.poll(5, TimeUnit.SECONDS))
        }
    }

    @Test fun `several connections that go at once are one end`() {
        val server = server()
        val said = LinkedBlockingQueue<Boolean>()
        repeat(10) {
            server.onHomeAssistantStates = null
            val clients = List(4) { PlainClient(server.localPort).apply { send(Msg.SUBSCRIBE_HA_STATES_REQUEST); roundTrip() } }
            server.onHomeAssistantStates = { said += it }
            clients.map { c -> Thread { c.close() }.apply { start() } }.forEach { it.join() }
            assertEquals(false, said.poll(5, TimeUnit.SECONDS))
            assertNull(said.poll(100, TimeUnit.MILLISECONDS))
        }
    }

    @Test fun `an action goes to one connection and its answer comes back once`() {
        val server = server()
        val results = LinkedBlockingQueue<HomeAssistantActionResult>()
        val pause = HomeAssistantAction("media_player.media_pause", mapOf("entity_id" to "media_player.kitchen"))
        assertFalse("nobody takes actions", server.callHomeAssistant(pause) { results += it })
        PlainClient(server.localPort).use { a ->
            PlainClient(server.localPort).use { b ->
                a.send(Msg.SUBSCRIBE_HA_SERVICES_REQUEST); a.roundTrip()
                b.send(Msg.SUBSCRIBE_HA_SERVICES_REQUEST); b.roundTrip()
                assertTrue(server.callHomeAssistant(pause) { results += it })
                val m = b.await(Msg.HOMEASSISTANT_ACTION_REQUEST)
                assertEquals("media_player.media_pause", m.string(1))
                assertFalse("not an event", m.bool(5))
                assertEquals(mapOf("entity_id" to "media_player.kitchen"), m.messages(2).associate { it.string(1) to it.string(2) })
                assertTrue("a skip twice would skip two songs", a.roundTrip().none { it.type == Msg.HOMEASSISTANT_ACTION_REQUEST })
                val answer = ProtoWriter().uint32(1, m.uint32(6)).bool(2, false).string(3, "not found")
                b.send(Msg.HOMEASSISTANT_ACTION_RESPONSE, answer)
                b.send(Msg.HOMEASSISTANT_ACTION_RESPONSE, answer)
                b.roundTrip()
            }
        }
        val result = results.single()
        assertFalse(result.success)
        assertEquals("not found", result.error)
    }

    @Test fun `an action can ask for a response, and gets it as Home Assistant wrote it`() {
        val server = server()
        val results = LinkedBlockingQueue<HomeAssistantActionResult>()
        PlainClient(server.localPort).use { c ->
            c.send(Msg.SUBSCRIBE_HA_SERVICES_REQUEST); c.roundTrip()
            assertTrue(server.callHomeAssistant(HomeAssistantAction("recorder.get_statistics", emptyMap(), "{{ 1 + 1 }}")) { results += it })
            val asked = c.await(Msg.HOMEASSISTANT_ACTION_REQUEST)
            assertTrue(asked.bool(7))
            assertEquals("{{ 1 + 1 }}", asked.string(8))
            c.send(Msg.HOMEASSISTANT_ACTION_RESPONSE, ProtoWriter().uint32(1, asked.uint32(6)).bool(2, true).bytes(4, """{"response":2}""".toByteArray()))
            assertTrue(server.callHomeAssistant(HomeAssistantAction("media_player.media_pause")) { results += it })
            val plain = c.await(Msg.HOMEASSISTANT_ACTION_REQUEST)
            assertFalse("Home Assistant refuses a response from an action that has none", plain.bool(7))
            c.send(Msg.HOMEASSISTANT_ACTION_RESPONSE, ProtoWriter().uint32(1, plain.uint32(6)).bool(2, true))
            c.roundTrip()
        }
        assertEquals(listOf("""{"response":2}""", ""), results.map { it.response })
        assertTrue(results.all { it.success })
    }

    @Test fun `on a device with a key, a client without it hears nothing and runs nothing`() {
        val server = server(NoiseKeys(MemoryKeyStore()))
        val said = LinkedBlockingQueue<Any>()
        server.onHomeAssistantStates = { said += it }
        server.onHomeAssistantState = { said += it }
        server.followHomeAssistantStates(setOf(state))
        PlainClient(server.localPort).use { c ->
            c.send(Msg.SUBSCRIBE_HA_STATES_REQUEST)
            c.send(Msg.SUBSCRIBE_HA_SERVICES_REQUEST)
            c.tell(state, "playing")
            assertEquals(emptyList<Any>(), c.roundTrip().asked())
            assertFalse(server.requestHomeAssistantStates(listOf(state)))
            assertFalse(server.callHomeAssistant(HomeAssistantAction("media_player.media_pause")) { said += it })
        }
        assertEquals(emptyList<Any>(), said.toList())
    }

    @Test fun `ids and actions are checked, and logs never carry a value`() {
        assertThrows(IllegalArgumentException::class.java) { HomeAssistantStateId("kitchen") }
        assertThrows(IllegalArgumentException::class.java) { HomeAssistantStateId("light.kitchen", "") }
        assertThrows(IllegalArgumentException::class.java) { HomeAssistantAction("Media.Pause") }
        assertEquals("HomeAssistantState(media_player.kitchen.media_title)", HomeAssistantState(title, "A song").toString())
        assertFalse(HomeAssistantAction("a.b", mapOf("code" to "1234")).toString().contains("1234"))
    }
}
