package dev.glassworks.raop

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.net.InetAddress
import java.net.Socket
import java.net.SocketException
import java.security.SecureRandom

/**
 * The receiver's AirPlay 2 groundwork over loopback, with a client written from the protocol: transient pair-setup,
 * then `GET /info` on the encrypted channel. Off by default, the receiver answers none of it, as before.
 * [PyatvInteropTest] runs the same exchange with pyatv's own client.
 */
class AirPlay2GroundworkTest {
    private val loopback = InetAddress.getByName("127.0.0.1")
    private val receiver = RaopReceiver("Test panel", byteArrayOf(0x02, 0x11, 0x22, 0x33, 0x44, 0x55), object : RaopReceiver.Output {
        override fun start(sampleRate: Int, channels: Int) {}
        override fun write(pcm: ShortArray, frames: Int, presentAtNanos: Long) {}
        override fun flush() {}
        override fun stop() {}
    })

    @After fun stop() = receiver.stop()

    @Test fun offByDefaultNothingChanges() {
        val port = receiver.start(0, loopback)
        Client(port).use { c ->
            assertEquals(501, c.request("POST", "/pair-setup", body = m1()).code)
            assertEquals(501, c.request("GET", "/info").code)
            assertEquals(200, c.request("OPTIONS", "*").code)
        }
        // An HTTP request line is malformed RTSP: the connection closes, as it always has.
        Client(port).use { c ->
            try { c.request("GET", "/info", protocol = "HTTP/1.1"); fail("answered HTTP") } catch (_: IOException) {}
        }
    }

    @Test fun pairsTransientlyThenAnswersInfoEncrypted() {
        receiver.airPlay2Groundwork = true
        val port = receiver.start(0, loopback)
        Client(port).use { c ->
            // As pyatv pairs: HTTP/1.1, no CSeq.
            val pinStart = c.request("POST", "/pair-pin-start", protocol = "HTTP/1.1")
            assertEquals(200, pinStart.code)
            // Empty, and saying so: without a length, an HTTP/1.1 body runs until the connection closes.
            assertEquals("0", pinStart.headers["Content-Length"])
            val keys = c.pair()!!
            c.encrypt(keys)
            val info = c.request("GET", "/info", mapOf("CSeq" to "7"))
            assertEquals(200, info.code)
            assertEquals("RTSP/1.0", info.protocol)
            assertEquals("7", info.headers["CSeq"])
            assertEquals("application/x-apple-binary-plist", info.headers["Content-Type"])
            val plist = BinaryPlist.decode(info.body) as Map<*, *>
            assertEquals("Test panel", plist["name"])
            assertEquals("02:11:22:33:44:55", plist["deviceID"])
            assertNull("no feature bits yet", plist["features"])
            // Pairing again on an encrypted connection isn't allowed.
            assertEquals(455, c.request("POST", "/pair-setup", body = m1()).code)
            assertEquals(404, c.request("POST", "/fp-setup").code)
        }
    }

    @Test fun answersInfoInTheClearBeforePairing() {
        receiver.airPlay2Groundwork = true
        val port = receiver.start(0, loopback)
        Client(port).use { c ->
            val info = c.request("GET", "/info", mapOf("CSeq" to "1"))
            assertEquals(200, info.code)
            assertEquals("Test panel", (BinaryPlist.decode(info.body) as Map<*, *>)["name"])
        }
    }

    @Test fun theWrongPinLeavesTheConnectionInTheClear() {
        receiver.airPlay2Groundwork = true
        val port = receiver.start(0, loopback)
        Client(port).use { c ->
            val m4 = c.pair(pin = "0000", expectKeys = false)
            assertNull(m4)
            assertEquals(200, c.request("OPTIONS", "*", mapOf("CSeq" to "2")).code)
        }
    }

    @Test fun aForgedFrameClosesTheConnection() {
        receiver.airPlay2Groundwork = true
        val port = receiver.start(0, loopback)
        Client(port).use { c ->
            c.encrypt(c.pair()!!)
            assertEquals(200, c.request("GET", "/info").code)
            c.raw.write(byteArrayOf(4, 0, 1, 2, 3, 4) + ByteArray(16))
            c.raw.flush()
            // The receiver closes it: end of stream, or a reset, depending on timing. A read timeout means it left the
            // connection open, so that fails: SocketTimeoutException isn't a SocketException, and isn't caught here.
            assertEquals(-1, try { c.rawIn.read() } catch (_: SocketException) { -1 })
        }
    }

    @Test fun anEmptyHttpResponseSaysItsLengthAndRtspStaysAsItWas() {
        fun written(protocol: String) = java.io.ByteArrayOutputStream().also { Rtsp.write(it, "3", RtspResponse(), protocol) }.toString("UTF-8")
        assertEquals("HTTP/1.1 200 OK\r\nCSeq: 3\r\nServer: AirTunes/105.1\r\nContent-Length: 0\r\n\r\n", written("HTTP/1.1"))
        // AirPlay 1's RTSP answers are byte for byte what senders have always had: no length means no body there.
        assertEquals("RTSP/1.0 200 OK\r\nCSeq: 3\r\nServer: AirTunes/105.1\r\n\r\n", written("RTSP/1.0"))
    }

    private fun m1() = Tlv8.encode(Tlv8.METHOD to byteArrayOf(0), Tlv8.STATE to byteArrayOf(1), Tlv8.FLAGS to byteArrayOf(0x10))

    private class Response(val protocol: String, val code: Int, val headers: Map<String, String>, val body: ByteArray)

    private inner class Client(port: Int) : AutoCloseable {
        private val socket = Socket(loopback, port).apply { soTimeout = 10_000 }
        val raw: OutputStream = socket.getOutputStream()
        val rawIn: InputStream = BufferedInputStream(socket.getInputStream())
        private var input: InputStream = rawIn
        private var output: OutputStream = raw

        /** Transient pair-setup with [pin]; the channel's keys from the client's side, or null if M4 is an error. */
        fun pair(pin: String = "3939", expectKeys: Boolean = true): HapKeys? {
            val m2 = Tlv8.decode(request("POST", "/pair-setup", protocol = "HTTP/1.1", body = m1()).body)
            val client = SrpClient(SrpGroup.RFC5054_3072_SHA512, "Pair-Setup", pin, BigInteger(1, ByteArray(32).also { SecureRandom().nextBytes(it) }))
            val (proof, key) = client.respond(m2.getValue(Tlv8.SALT), m2.getValue(Tlv8.PUBLIC_KEY))
            val m3 = Tlv8.encode(Tlv8.STATE to byteArrayOf(3), Tlv8.PUBLIC_KEY to client.publicBytes, Tlv8.PROOF to proof)
            val m4 = Tlv8.decode(request("POST", "/pair-setup", protocol = "HTTP/1.1", body = m3).body)
            if (!expectKeys) { assertTrue(Tlv8.ERROR in m4); return null }
            assertArrayEquals(client.serverProof(proof, key), m4[Tlv8.PROOF])
            return HapKeys.control(key)
        }

        /** From here on, the client writes with the sender's key and reads with the receiver's. */
        fun encrypt(keys: HapKeys) {
            input = BufferedInputStream(HapInputStream(rawIn, keys.encryptKey))
            output = HapOutputStream(raw, keys.decryptKey)
        }

        fun request(
            method: String, uri: String, headers: Map<String, String> = emptyMap(), body: ByteArray = ByteArray(0),
            protocol: String = "RTSP/1.0",
        ): Response {
            val sb = StringBuilder("$method $uri $protocol\r\n")
            headers.forEach { (k, v) -> sb.append("$k: $v\r\n") }
            if (body.isNotEmpty()) sb.append("Content-Length: ${body.size}\r\n")
            sb.append("\r\n")
            output.write(sb.toString().toByteArray() + body)
            output.flush()
            val head = StringBuilder()
            while (!head.endsWith("\r\n\r\n")) {
                val b = input.read()
                if (b < 0) throw IOException("closed")
                head.append(b.toChar())
            }
            val lines = head.trim().split("\r\n")
            val status = lines[0].split(' ')
            val h = lines.drop(1).associate { it.substringBefore(':').trim() to it.substringAfter(':').trim() }
            val len = h["Content-Length"]?.toInt() ?: 0
            val b = ByteArray(len)
            var o = 0
            while (o < len) { val n = input.read(b, o, len - o); if (n < 0) throw IOException("closed"); o += n }
            return Response(status[0], status[1].toInt(), h, b)
        }

        override fun close() = socket.close()
    }
}
