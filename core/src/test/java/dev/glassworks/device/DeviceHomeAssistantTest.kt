/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.device

import dev.glassworks.esphome.ApiServer
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.esphome.HomeAssistantAction
import dev.glassworks.esphome.HomeAssistantState
import dev.glassworks.esphome.HomeAssistantStateId
import dev.glassworks.esphome.Msg
import dev.glassworks.esphome.ProtoMessage
import dev.glassworks.esphome.ProtoWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.channels.SocketChannel
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** The device's half of following Home Assistant, over a real socket: what a shard asked for before there was a server too. */
class DeviceHomeAssistantTest {
    private val identity = DeviceIdentity(
        name = "panel", friendlyName = "Panel", macAddress = "02:00:00:00:00:01", esphomeVersion = "2026.10.2",
        compilationTime = "test", manufacturer = "Example", model = "Test", voiceFeatures = 0,
    )

    /** Home Assistant, in plaintext. Every message here is under 128 bytes, so each length is one byte. */
    private class Client(server: ApiServer) : AutoCloseable {
        private val socket = SocketChannel.open(InetSocketAddress(InetAddress.getLoopbackAddress(), server.localPort)).socket().apply { soTimeout = 10_000 }
        private val input = DataInputStream(socket.getInputStream())

        fun send(type: Int, w: ProtoWriter = ProtoWriter()) {
            val p = w.toByteArray()
            socket.getOutputStream().apply { write(byteArrayOf(0, p.size.toByte(), type.toByte()) + p); flush() }
        }

        fun await(type: Int): ProtoMessage {
            while (true) {
                check(input.readUnsignedByte() == 0)
                val length = input.readUnsignedByte()
                val got = input.readUnsignedByte()
                val data = ByteArray(length).also(input::readFully)
                if (got == type) return ProtoMessage(data)
            }
        }

        override fun close() = socket.close()
    }

    @Test fun `what was followed before the server started reaches Home Assistant, and its answers reach the listener`() {
        val device = DeviceHomeAssistant()
        val link = device.reader()
        val kitchen = HomeAssistantStateId("media_player.kitchen")
        val heard = LinkedBlockingQueue<String>()
        link.listener = object : HomeAssistantLink.Listener {
            override fun state(state: HomeAssistantState) { heard += "${state.id}=${state.value}" }
            override fun available(available: Boolean) { heard += "available=$available" }
        }
        link.follow(setOf(kitchen))
        assertFalse("no server yet", link.request(listOf(kitchen)))
        assertFalse(link.call(HomeAssistantAction("media_player.media_pause")) {})
        val server = ApiServer(0, { identity }, emptyList(), keys = null, bindAddress = InetAddress.getLoopbackAddress())
        device.bind(server)
        server.start()
        try {
            Client(server).use { ha ->
                ha.send(Msg.HELLO_REQUEST, ProtoWriter().string(1, "Home Assistant test").uint32(2, 1).uint32(3, 10))
                ha.await(Msg.HELLO_RESPONSE)
                ha.send(Msg.SUBSCRIBE_HA_STATES_REQUEST)
                assertEquals("media_player.kitchen", ha.await(Msg.SUBSCRIBE_HA_STATE_RESPONSE).string(1))
                assertEquals("available=true", heard.poll(5, TimeUnit.SECONDS))
                ha.send(Msg.HOME_ASSISTANT_STATE_RESPONSE, ProtoWriter().string(1, "media_player.kitchen").string(2, "playing"))
                assertEquals("media_player.kitchen=playing", heard.poll(5, TimeUnit.SECONDS))
                assertTrue(link.request(listOf(kitchen)))
                assertTrue("once", ha.await(Msg.SUBSCRIBE_HA_STATE_RESPONSE).bool(3))
            }
            assertEquals("available=false", heard.poll(5, TimeUnit.SECONDS))
        } finally {
            server.stop()
        }
    }

    @Test fun `each reader hears what it follows, also when another one stops following it or fails`() {
        val device = DeviceHomeAssistant()
        val heard = LinkedBlockingQueue<String>()
        fun reader(name: String, onState: () -> Unit = {}) = device.reader().apply {
            listener = object : HomeAssistantLink.Listener {
                override fun state(state: HomeAssistantState) { heard += "$name ${state.id}"; onState() }
                override fun available(available: Boolean) {}
            }
        }
        val kitchen = HomeAssistantStateId("media_player.kitchen")
        val hall = HomeAssistantStateId("media_player.hall")
        val shards = reader("shards") { error("a shard's fault") }
        val assist = reader("assist")
        shards.follow(setOf(kitchen))
        assist.follow(setOf(kitchen))
        val server = ApiServer(0, { identity }, emptyList(), keys = null, bindAddress = InetAddress.getLoopbackAddress())
        device.bind(server)
        server.start()
        try {
            Client(server).use { ha ->
                fun tell(id: HomeAssistantStateId) = ha.send(Msg.HOME_ASSISTANT_STATE_RESPONSE, ProtoWriter().string(1, id.entityId).string(2, "playing"))
                fun next() = heard.poll(5, TimeUnit.SECONDS)
                ha.send(Msg.HELLO_REQUEST, ProtoWriter().string(1, "Home Assistant test").uint32(2, 1).uint32(3, 10))
                ha.await(Msg.HELLO_RESPONSE)
                ha.send(Msg.SUBSCRIBE_HA_STATES_REQUEST)
                assertEquals(kitchen.entityId, ha.await(Msg.SUBSCRIBE_HA_STATE_RESPONSE).string(1))
                tell(kitchen)
                assertEquals("shards media_player.kitchen", next())
                assertEquals("assist media_player.kitchen", next())
                shards.follow(setOf(hall))
                assertEquals("only the new one is asked for", hall.entityId, ha.await(Msg.SUBSCRIBE_HA_STATE_RESPONSE).string(1))
                tell(kitchen)
                assertEquals("assist media_player.kitchen", next())
                tell(hall)
                assertEquals("shards media_player.hall", next())
                assertTrue(heard.isEmpty())
            }
        } finally {
            server.stop()
        }
    }
}
