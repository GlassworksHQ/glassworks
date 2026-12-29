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
import java.io.Closeable
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** A real upstream that sends one byte, then waits for the proxy to hang up. */
internal class SilentMedia(private val beforeHeaders: () -> Unit = {}) : Closeable {
    private val closed = CountDownLatch(1)
    private val ha = HttpServer(0, { req ->
        beforeHeaders()
        val range = req.headers["range"] != null
        val headers = mutableMapOf("Connection" to "close")
        headers["Content-Type"] = if (range) "video/mp4" else "multipart/x-mixed-replace; boundary=b"
        if (range) headers["Content-Range"] = "bytes 0-1/2"
        HttpResponse(if (range) 206 else 200, headers, ByteArray(0), HttpResponse.Upgrade(0) { input, out ->
            try {
                out.write(42)
                out.flush()
                while (input.read() >= 0) {}
            } finally {
                closed.countDown()
            }
        })
    }, bindAddress = InetAddress.getByName("127.0.0.1")).also { it.start() }
    val origin = "http://127.0.0.1:${ha.localPort}"
    private var client: HttpURLConnection? = null

    fun open(proxy: VitroIslandServer, range: Boolean = false): HttpURLConnection {
        return proxy.openTestPath("/api/media/live").apply {
            client = this
            if (range) setRequestProperty("Range", "bytes=0-")
        }
    }

    fun start(proxy: VitroIslandServer, range: Boolean = false) {
        val c = open(proxy, range)
        assertEquals(if (range) 206 else 200, c.responseCode)
        assertEquals(42, c.inputStream.read())
    }

    fun assertClosed() = assertTrue("upstream still open", closed.await(3, TimeUnit.SECONDS))

    override fun close() {
        ha.stop()
        client?.disconnect()
    }
}

class IslandProxyStreamTest {
    private fun withProxy(timeout: Int = 15_000, check: (SilentMedia, VitroIslandServer, AtomicLong) -> Unit) {
        SilentMedia().use { media ->
            val session = AtomicLong(1)
            val proxy = VitroIslandServer(session = { media.origin to null },
                sessionId = { Triple(media.origin, null, session.get()) }, proxyReadTimeoutMs = timeout)
            try { check(media, proxy, session) } finally { proxy.stop() }
        }
    }

    @Test fun unchangedSessionClosesWithoutWaitingForReadTimeout() = withProxy { media, proxy, _ ->
        media.start(proxy)
        proxy.closeStreams()
        media.assertClosed()
    }

    @Test fun changingOnlyTheSessionClosesASilentCamera() = withProxy(400) { media, proxy, session ->
        media.start(proxy)
        session.incrementAndGet()
        media.assertClosed()
    }

    @Test fun stalledRangeFreesItsSlot() = withProxy(150) { media, proxy, _ ->
        media.start(proxy, range = true)
        media.assertClosed()
    }

    @Test fun evenASilentCameraEventuallyCloses() = withProxy(50) { media, proxy, _ ->
        media.start(proxy)
        media.assertClosed()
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
            val conn = object : HttpURLConnection(URL("http://homeassistant.local")) {
                var closed = false
                override fun connect() = Unit
                override fun usingProxy() = false
                override fun disconnect() { closed = true }
            }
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
