package dev.glassworks.sendspin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.Socket

/** [WsClient.connect] fails with an [IOException] only, whatever goes wrong before the upgrade. */
class WsClientConnectTest {
    @Test fun ipv6BracketsBelongOnlyInTheHostHeader() {
        val request = ByteArrayOutputStream()
        val socket = object : Socket() {
            override fun setTcpNoDelay(on: Boolean) {}
            override fun setSoTimeout(timeout: Int) {}
            override fun getInputStream() = "HTTP/1.1 400 Bad Request\r\n\r\n".byteInputStream()
            override fun getOutputStream() = request
        }
        val failure = assertThrows(IOException::class.java) {
            WsClient.connect("ws://[2001:db8::1]:8123/api/websocket", 1_000, 1_000) { host, port, _ ->
                assertEquals("2001:db8::1", host)
                assertEquals(8123, port)
                socket
            }
        }
        assertEquals("WebSocket upgrade refused: HTTP/1.1 400 Bad Request", failure.message)
        assertEquals("Host: [2001:db8::1]:8123", request.toString("US-ASCII").lineSequence().single { it.startsWith("Host:") })
    }

    @Test fun secureIpv6UsesThePlainAddressAndDefaultTlsPort() {
        val failure = assertThrows(IOException::class.java) {
            WsClient.connect("wss://[2001:db8::1]/api/websocket", 1_000, 1_000) { host, port, _ ->
                assertEquals("2001:db8::1", host)
                assertEquals(443, port)
                throw IOException("stop before TLS")
            }
        }
        assertEquals("stop before TLS", failure.message)
    }

    @Test fun aPortOutOfRangeIsAnIoException() {
        try { WsClient.connect("ws://127.0.0.1:65536/"); fail() } catch (_: IOException) {}
    }

    @Test fun anOpenerThatThrowsSomethingElseIsAnIoException() {
        val opener: (String, Int, Int) -> Socket = { _, _, _ -> throw IllegalStateException("no network") }
        try { WsClient.connect("ws://127.0.0.1:1/", 1_000, 1_000, opener); fail() } catch (_: IOException) {}
    }
}
