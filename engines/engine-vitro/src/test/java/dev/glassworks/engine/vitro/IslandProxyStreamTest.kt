/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.island.IslandProxyStream
import dev.glassworks.engine.vitro.device.openTestPath
import dev.glassworks.engine.vitro.island.VitroIslandServer
import dev.glassworks.web.HttpResponse
import dev.glassworks.web.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

private const val MJPEG = "multipart/x-mixed-replace; boundary=b"

/**
 * An upstream whose silence needs no clock: each read gives the next of [feed], where null is a read that timed out,
 * and after those every read times out. A short timeout on a real socket would also cut off the wait for the headers.
 */
private class ScriptedUpstream(feed: List<Int?> = emptyList()) : HttpURLConnection(URL("http://homeassistant.local")) {
    private val left = ArrayDeque(feed)
    var timeouts = 0
        private set
    @Volatile var closed = false
        private set

    override fun connect() = Unit
    override fun usingProxy() = false
    override fun disconnect() { closed = true }
    override fun getInputStream() = object : InputStream() {
        override fun read(): Int = throw UnsupportedOperationException()
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val next = if (left.isEmpty()) null else left.removeFirst()
            if (next == null) {
                check(++timeouts <= 1_000) { "the proxy never gives up" }
                throw SocketTimeoutException()
            }
            b[off] = next.toByte()
            return 1
        }
    }
}

/** A real upstream that sends one byte, then only what [send] gives it, until the proxy hangs up. */
internal class SilentMedia(private val beforeHeaders: () -> Unit = {}) : Closeable {
    private val closed = CountDownLatch(1)
    private val ha = HttpServer(0, {
        beforeHeaders()
        val headers = mapOf("Connection" to "close", "Content-Type" to MJPEG)
        HttpResponse(200, headers, ByteArray(0), HttpResponse.Upgrade(0) { input, out ->
            try {
                feed = out
                send(42)
                while (input.read() >= 0) {}
            } finally {
                closed.countDown()
            }
        })
    }, bindAddress = InetAddress.getByName("127.0.0.1")).also { it.start() }
    val origin = "http://127.0.0.1:${ha.localPort}"
    private var client: HttpURLConnection? = null
    @Volatile private var feed: OutputStream? = null

    fun send(byte: Int) = feed!!.run { write(byte); flush() }

    fun open(proxy: VitroIslandServer): HttpURLConnection = proxy.openTestPath("/api/media/live").also { client = it }

    fun start(proxy: VitroIslandServer): InputStream {
        val c = open(proxy)
        assertEquals(200, c.responseCode)
        assertEquals(42, c.inputStream.read())
        return c.inputStream
    }

    fun assertClosed() = assertTrue("upstream still open", closed.await(3, TimeUnit.SECONDS))

    override fun close() {
        ha.stop()
        client?.disconnect()
    }
}

class IslandProxyStreamTest {
    /** Relays [upstream] to a client that stays, and returns what the client got before the proxy ended the stream. */
    private fun relay(
        upstream: ScriptedUpstream,
        type: String,
        streams: IslandProxyStream = IslandProxyStream(),
        sessionValid: () -> Boolean = { true },
    ): List<Int> {
        val answer = streams.request().stream(upstream, 200, mutableMapOf("Content-Type" to type), sessionValid)
        assertEquals(200, answer.status)
        val clientLeaves = CountDownLatch(1)
        val client = object : InputStream() {
            override fun read(): Int { clientLeaves.await(); return -1 }
        }
        val got = ByteArrayOutputStream()
        try { answer.upgrade!!.run(client, got) } finally { clientLeaves.countDown() }
        assertTrue("upstream still open", upstream.closed)
        return got.toByteArray().map { it.toInt() }
    }

    @Test fun unchangedSessionClosesWithoutWaitingForReadTimeout() = SilentMedia().use { media ->
        val proxy = VitroIslandServer(haBase = { media.origin }, accessToken = { null })
        try {
            media.start(proxy)
            proxy.closeStreams()
            media.assertClosed()
        } finally { proxy.stop() }
    }

    @Test fun changingOnlyTheSessionStopsTheNextFrame() = SilentMedia().use { media ->
        val session = AtomicLong(1)
        val proxy = VitroIslandServer(session = { media.origin to null },
            sessionId = { Triple(media.origin, null, session.get()) })
        try {
            val page = media.start(proxy)
            session.incrementAndGet()
            media.send(43)
            assertEquals("the frame of the old session", -1, page.read())
            media.assertClosed()
        } finally { proxy.stop() }
    }

    @Test fun changingOnlyTheSessionClosesASilentCamera() {
        val upstream = ScriptedUpstream(listOf(42))
        // The session changes while the proxy waits for the next frame.
        val got = relay(upstream, MJPEG) { upstream.timeouts == 0 }
        assertEquals(listOf(42), got)
        assertEquals("closed at the first silent read", 1, upstream.timeouts)
    }

    @Test fun stalledRangeFreesItsSlot() {
        val streams = IslandProxyStream()
        // One more than the slots there are.
        repeat(9) {
            val upstream = ScriptedUpstream(listOf(42))
            assertEquals(listOf(42), relay(upstream, "video/mp4", streams))
            assertEquals(2, upstream.timeouts)
        }
    }

    @Test fun evenASilentCameraEventuallyCloses() {
        val upstream = ScriptedUpstream(listOf(42))
        assertEquals(listOf(42), relay(upstream, MJPEG))
        assertEquals(20, upstream.timeouts)
    }

    @Test fun aSlowCameraStaysOpen() {
        val silence = List<Int?>(19) { null }
        val upstream = ScriptedUpstream(listOf(1) + silence + 2 + silence + 3)
        assertEquals("a frame starts the count again", listOf(1, 2, 3), relay(upstream, MJPEG))
        assertEquals(19 + 19 + 20, upstream.timeouts)
    }

    /** The silence above is scripted; this is the real socket's timeout, on headers that can't come first. */
    @Test fun theReadTimeoutReachesTheRealConnection() {
        val answered = CountDownLatch(1)
        SilentMedia { answered.await() }.use { media ->
            val proxy = VitroIslandServer(session = { media.origin to null }, proxyReadTimeoutMs = 50)
            try {
                assertEquals(502, media.open(proxy).responseCode)
            } finally {
                answered.countDown()
                proxy.stop()
            }
        }
    }

    @Test fun closeWhileWaitingForHeadersRefusesTheLateStream() {
        lateinit var proxy: VitroIslandServer
        SilentMedia { proxy.closeStreams() }.use { media ->
            proxy = VitroIslandServer(haBase = { media.origin }, accessToken = { null })
            try {
                assertEquals(401, media.open(proxy).responseCode)
                media.assertClosed()
            } finally { proxy.stop() }
        }
    }

    @Test fun abandonedUpgradeClosesUpstreamAndReturnsItsSlot() {
        val streams = IslandProxyStream()
        repeat(9) {
            val conn = ScriptedUpstream()
            val answer = streams.request().stream(conn, 200, mutableMapOf()) { true }
            assertEquals(200, answer.status)
            answer.upgrade!!.abandoned!!.invoke()
            assertTrue(conn.closed)
        }
    }

    @Test fun testClientOnlyAcceptsPathsAndDoesNotFollowRedirects() {
        val ha = HttpServer(0, { req ->
            if (req.path == "/redirect") HttpResponse.seeOther("/target") else HttpResponse.text(200, "target")
        }, bindAddress = InetAddress.getByName("127.0.0.1"))
        ha.start()
        try {
            org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { ha.openTestPath("//homeassistant.local/") }
            val c = ha.openTestPath("/redirect")
            try {
                assertEquals("127.0.0.1", c.url.host)
                assertEquals(ha.localPort, c.url.port)
                assertEquals(303, c.responseCode)
            } finally { c.disconnect() }
        } finally { ha.stop() }
    }

    @Test fun incompleteScriptFailsBeforeSendingAnyOfIt() {
        val ha = HttpServer(0, {
            HttpResponse(200, mapOf("Connection" to "close", "Content-Type" to "application/javascript",
                "Content-Length" to "100"), ByteArray(0), HttpResponse.Upgrade(0) { _, out -> out.write(42) })
        }, bindAddress = InetAddress.getByName("127.0.0.1"))
        ha.start()
        val proxy = VitroIslandServer(haBase = { "http://127.0.0.1:${ha.localPort}" }, accessToken = { null })
        try {
            val c = proxy.openTestPath("/hacsfiles/test.js")
            try {
                assertEquals(502, c.responseCode)
            } finally { c.disconnect() }
        } finally {
            proxy.stop()
            ha.stop()
        }
    }
}
