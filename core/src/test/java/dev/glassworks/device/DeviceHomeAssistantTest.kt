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
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** The device's half of following Home Assistant, over a real socket: what a shard asked for before there was a server too. */
class DeviceHomeAssistantTest {
    private val identity = DeviceIdentity(
        name = "panel", friendlyName = "Panel", macAddress = "02:00:00:00:00:01", esphomeVersion = "2026.10.2",
        compilationTime = "test", manufacturer = "Example", model = "Test", voiceFeatures = 0,
    )

    /** Home Assistant, in plaintext. Every message here is under 128 bytes, so each length is one byte. */
    private class Client(port: Int) : AutoCloseable {
        private val socket = Socket().apply {
            connect(InetSocketAddress(InetAddress.getLoopbackAddress(), port), 10_000)
            soTimeout = 10_000
        }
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
        val link = DeviceHomeAssistant()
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
        link.bind(server)
        server.start()
        try {
            Client(server.localPort).use { ha ->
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
}
