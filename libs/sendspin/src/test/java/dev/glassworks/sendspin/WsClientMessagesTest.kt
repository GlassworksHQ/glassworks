package dev.glassworks.sendspin

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** [WsClient.receive] against a server on loopback that writes the frames each test scripts. */
class WsClientMessagesTest {
    private val listen = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
    private val serverSide = CompletableFuture<Socket>()
    private var client: WsClient? = null

    init {
        Thread({
            runCatching {
                val s = listen.accept()
                var key = ""
                while (true) {
                    val line = readLine(s.getInputStream())
                    if (line.isEmpty()) break
                    if (line.startsWith("Sec-WebSocket-Key:", ignoreCase = true)) key = line.substringAfter(':').trim()
                }
                val accept = java.util.Base64.getEncoder().encodeToString(
                    MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray()),
                )
                s.getOutputStream().write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $accept\r\n\r\n".toByteArray())
                serverSide.complete(s)
            }.onFailure { serverSide.completeExceptionally(it) }
        }, "ws-test-server").apply { isDaemon = true; start() }
    }

    @After
    fun tearDown() {
        client?.abort()
        runCatching { serverSide.getNow(null)?.close() }
        listen.close()
    }

    /** A connected client with [max] and [skip] as its limits, and the server's end. */
    private fun open(max: Long, skip: Long = 0): Pair<WsClient, Socket> {
        val c = WsClient.connect("ws://127.0.0.1:${listen.localPort}/", 2_000, 5_000)
        c.maxMessageBytes = max
        c.skipOversizeUpTo = skip
        client = c
        return c to serverSide.get(5, TimeUnit.SECONDS)
    }

    /** One server frame: [opcode], [fin], [payload]; unmasked, as a server sends. */
    private fun frame(out: OutputStream, opcode: Int, payload: ByteArray, fin: Boolean = true) {
        out.write((if (fin) 0x80 else 0) or opcode)
        val n = payload.size
        when {
            n < 126 -> out.write(n)
            n < 65_536 -> { out.write(126); out.write(n ushr 8); out.write(n and 0xFF) }
            else -> { out.write(127); for (i in 7 downTo 0) out.write(((n.toLong() ushr (8 * i)) and 0xFF).toInt()) }
        }
        out.write(payload)
        out.flush()
    }

    private fun text(s: String) = s.toByteArray(Charsets.UTF_8)

    /** The next frame the client wrote (masked): its opcode and unmasked payload. */
    private fun clientFrame(input: InputStream): Pair<Int, ByteArray> {
        val b0 = input.read()
        val len = input.read() and 0x7F
        val mask = ByteArray(4).also { input.read(it) }
        val p = ByteArray(len)
        var off = 0
        while (off < len) off += input.read(p, off, len - off)
        for (i in p.indices) p[i] = (p[i].toInt() xor mask[i and 3].toInt()).toByte()
        return (b0 and 0x0F) to p
    }

    @Test
    fun aMessageInOneFrameOrInSeveralComesWhole() {
        val (c, s) = open(max = 1_000)
        frame(s.getOutputStream(), 0x1, text("""{"id":1}"""))
        assertEquals("""{"id":1}""", String(c.receive()!!.data, Charsets.UTF_8))
        // Three frames with a ping between them: answered, and the message comes whole.
        frame(s.getOutputStream(), 0x1, text("""{"id":"""), fin = false)
        frame(s.getOutputStream(), 0x9, text("hi"))
        frame(s.getOutputStream(), 0x0, text("2,"), fin = false)
        frame(s.getOutputStream(), 0x0, text(""""x":0}"""))
        val m = c.receive()!!
        assertTrue(m.text)
        assertEquals("""{"id":2,"x":0}""", String(m.data, Charsets.UTF_8))
        assertEquals(0xA to "hi", clientFrame(s.getInputStream()).let { it.first to String(it.second) })
    }

    @Test
    fun aMessageAtTheLimitComes() {
        val (c, s) = open(max = 1_000)
        val payload = ByteArray(1_000) { 'a'.code.toByte() }
        frame(s.getOutputStream(), 0x1, payload)
        assertArrayEquals(payload, c.receive()!!.data)
    }

    @Test
    fun byDefaultAMessageOverTheLimitEndsTheConnectionAtOnce() {
        val (c, s) = open(max = 1_000)
        frame(s.getOutputStream(), 0x1, ByteArray(1_001) { 'a'.code.toByte() })
        try {
            c.receive()
            fail()
        } catch (e: WsClient.MessageTooLargeException) {
            assertFalse(e.resumable)
            assertEquals(1_001L, e.size)
            assertEquals(1_000L, e.limit)
            assertEquals(0, e.prefix.size) // nothing of it read
        }
    }

    @Test
    fun aMessageOverTheLimitIsReadPastAndTheNextOneComes() {
        val (c, s) = open(max = 1_000, skip = 100_000)
        val big = """{"id":7,"type":"event","event":{"a":{""" + "x".repeat(50_000) + "}}}"
        frame(s.getOutputStream(), 0x1, text(big))
        frame(s.getOutputStream(), 0x1, text("""{"id":8}"""))
        try {
            c.receive()
            fail()
        } catch (e: WsClient.MessageTooLargeException) {
            assertTrue(e.resumable)
            assertEquals(big.length.toLong(), e.size)
            assertEquals(big.take(256), String(e.prefix, Charsets.UTF_8))
            assertEquals(big.takeLast(64), String(e.suffix, Charsets.UTF_8))
        }
        assertEquals("""{"id":8}""", String(c.receive()!!.data, Charsets.UTF_8))
    }

    @Test
    fun aFragmentedMessageOverTheLimitIsReadPastWithItsPingsAnswered() {
        val (c, s) = open(max = 1_000, skip = 100_000)
        val out = s.getOutputStream()
        frame(out, 0x1, text("""{"id":3,"type":"result",""" + "a".repeat(600)), fin = false)
        frame(out, 0x0, text("b".repeat(600)), fin = false) // over the limit here
        frame(out, 0x9, text("p"))
        frame(out, 0x0, text("c".repeat(600) + "}"))
        frame(out, 0x1, text("next"))
        try {
            c.receive()
            fail()
        } catch (e: WsClient.MessageTooLargeException) {
            assertTrue(e.resumable)
            assertEquals(24L + 600 + 600 + 601, e.size)
            assertEquals(256, e.prefix.size)
            assertTrue(String(e.prefix).startsWith("""{"id":3,"type":"result","""))
            assertEquals("c".repeat(63) + "}", String(e.suffix))
        }
        assertEquals("next", String(c.receive()!!.data, Charsets.UTF_8))
        assertEquals(0xA, clientFrame(s.getInputStream()).first)
    }

    @Test
    fun aMessageOverWhatMayBeReadPastEndsTheConnection() {
        val (c, s) = open(max = 1_000, skip = 10_000)
        frame(s.getOutputStream(), 0x1, ByteArray(20_000) { 'a'.code.toByte() })
        try {
            c.receive()
            fail()
        } catch (e: WsClient.MessageTooLargeException) {
            assertFalse(e.resumable)
        }
    }

    @Test
    fun pingsAreAnsweredWhateverTheMessageLimit() {
        // A control frame isn't a message: a two-byte ping passes a one-byte limit, and the message after it comes.
        val (c, s) = open(max = 1)
        frame(s.getOutputStream(), 0x9, text("hi"))
        frame(s.getOutputStream(), 0x1, text("x"))
        assertEquals("x", String(c.receive()!!.data, Charsets.UTF_8))
        assertEquals(0xA to "hi", clientFrame(s.getInputStream()).let { it.first to String(it.second) })
    }

    @Test
    fun aControlFrameOverItsProtocolBoundEndsTheConnection() {
        // RFC 6455 §5.5: at most 125 bytes, whatever the message limit.
        val (c, s) = open(max = 1_000)
        frame(s.getOutputStream(), 0x9, ByteArray(126))
        try {
            c.receive()
            fail()
        } catch (e: java.io.IOException) {
            assertFalse(e is WsClient.MessageTooLargeException)
        }
    }

    /** A frame header whose 64-bit length is [len], with no payload after it. */
    private fun header64(out: OutputStream, opcode: Int, len: Long, fin: Boolean = true) {
        out.write((if (fin) 0x80 else 0) or opcode)
        out.write(127)
        for (i in 7 downTo 0) out.write(((len ushr (8 * i)) and 0xFF).toInt())
        out.flush()
    }

    @Test
    fun aContinuationWhoseLengthOverflowsTheMessageSizeIsTooLarge() {
        // The message so far plus a continuation announcing Long.MAX_VALUE bytes passes Long.MAX_VALUE: it's over
        // the limit, not a negative size that slips past both limits into an array allocation.
        val (c, s) = open(max = 1_000, skip = 10_000)
        frame(s.getOutputStream(), 0x1, text("ab"), fin = false)
        header64(s.getOutputStream(), 0x0, Long.MAX_VALUE)
        try {
            c.receive()
            fail()
        } catch (e: WsClient.MessageTooLargeException) {
            assertFalse(e.resumable)
            assertEquals(Long.MAX_VALUE, e.size)
            assertEquals("ab", String(e.prefix))
        }
    }

    @Test
    fun aContinuationWhoseLengthOverflowsWhileReadingPastIsTooLarge() {
        // Already reading past a message over the limit, the next frame's length overflows the size the same way.
        val (c, s) = open(max = 4, skip = 10_000)
        frame(s.getOutputStream(), 0x1, text("abcdefgh"), fin = false)
        header64(s.getOutputStream(), 0x0, Long.MAX_VALUE)
        try {
            c.receive()
            fail()
        } catch (e: WsClient.MessageTooLargeException) {
            assertFalse(e.resumable)
            assertEquals(Long.MAX_VALUE, e.size)
        }
    }

    @Test
    fun anOverflowingLengthIsTooLargeWhateverMayBeReadPast() {
        // skipOversizeUpTo = Long.MAX_VALUE: a saturated size equals the limit, so the overflow itself must refuse the
        // message, at once, rather than wait for 2^63 bytes (Greptile on #1619).
        val (c, s) = open(max = 1_000, skip = Long.MAX_VALUE)
        frame(s.getOutputStream(), 0x1, text("ab"), fin = false)
        header64(s.getOutputStream(), 0x0, Long.MAX_VALUE)
        try {
            c.receive()
            fail()
        } catch (e: WsClient.MessageTooLargeException) {
            assertFalse(e.resumable)
            assertEquals(Long.MAX_VALUE, e.size)
            assertEquals("ab", String(e.prefix))
        }
    }

    @Test
    fun anOverflowingLengthWhileReadingPastIsTooLargeWhateverMayBeReadPast() {
        val (c, s) = open(max = 4, skip = Long.MAX_VALUE)
        frame(s.getOutputStream(), 0x1, text("abcdefgh"), fin = false)
        header64(s.getOutputStream(), 0x0, Long.MAX_VALUE)
        try {
            c.receive()
            fail()
        } catch (e: WsClient.MessageTooLargeException) {
            assertFalse(e.resumable)
            assertEquals(Long.MAX_VALUE, e.size)
            assertEquals("abcdefgh", String(e.prefix))
        }
    }

    @Test
    fun aLimitNoArrayHoldsIsRefused() {
        val (c, _) = open(max = 1_000)
        for (bad in listOf(Int.MAX_VALUE.toLong() + 1, Int.MAX_VALUE.toLong() - 7, -1L)) {
            try {
                c.maxMessageBytes = bad
                fail("maxMessageBytes = $bad")
            } catch (_: IllegalArgumentException) {
            }
        }
        assertEquals(1_000L, c.maxMessageBytes)
        c.maxMessageBytes = Int.MAX_VALUE - 8L
        assertEquals(Int.MAX_VALUE - 8L, c.maxMessageBytes)
        try {
            c.skipOversizeUpTo = -1
            fail("skipOversizeUpTo = -1")
        } catch (_: IllegalArgumentException) {
        }
        c.skipOversizeUpTo = Long.MAX_VALUE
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
}
