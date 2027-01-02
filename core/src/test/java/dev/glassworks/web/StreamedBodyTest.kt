/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.web

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicLong
import javax.net.SocketFactory
import kotlin.concurrent.thread

/** A body the server streams to its handler (a shard's upload, #940), and the multipart form a page with no scripts sends. */
class StreamedBodyTest {
    private fun request(path: String, body: ByteArray, contentType: String = "application/octet-stream") =
        "POST $path HTTP/1.1\r\nHost: panel\r\nContent-Type: $contentType\r\nContent-Length: ${body.size}\r\n\r\n".toByteArray(Charsets.ISO_8859_1) + body

    @Test fun aStreamedRequestReachesTheHandlerWithItsBodyUnread() {
        val body = ByteArray(40_000) { (it % 251).toByte() }
        val input = ByteArrayInputStream(request("/shards/upload", body) + "next".toByteArray())
        val req = HttpServer.read(input, maxBody = 16 * 1024, streamed = { it.path == "/shards/upload" })!!
        assertEquals(40_000L, req.bodyLength)
        assertEquals("the body is the handler's to read", 0, req.body.size)
        assertTrue("the server read only the head", input.available() > body.size)
        assertArrayEquals(body, req.bodyStream!!.readBytes())
        assertEquals("never past its length", "next", String(input.readBytes()))
    }

    @Test fun anyOtherRequestIsReadAndCappedAsBefore() {
        val small = HttpServer.read(ByteArrayInputStream(request("/settings", "a=1".toByteArray())), streamed = { it.path == "/shards/upload" })!!
        assertNull(small.bodyStream)
        assertEquals("a=1", String(small.body))
        try {
            HttpServer.read(ByteArrayInputStream(request("/settings", ByteArray(20_000))), maxBody = 16 * 1024, streamed = { it.path == "/shards/upload" })
            fail("a large body elsewhere is still refused")
        } catch (_: IOException) {
        }
    }

    /** Dropped for so long in all, however its bytes trickle in, and its answer is still there to read; a second limit gives no more time. */
    @Test fun aBodyIsDroppedForNoLongerThanItsTime() {
        val took = AtomicLong()
        val server = HttpServer(0, { req ->
            val from = System.nanoTime()
            req.bodyWithin(400)
            req.dropBody(10)
            assertTrue("a longer one isn't read", System.nanoTime() - from < 300_000_000)
            req.bodyWithin(60_000)
            req.dropBody(1_000_000)
            took.set((System.nanoTime() - from) / 1_000_000)
            HttpResponse.text(422, "no")
        }, bindAddress = InetAddress.getLoopbackAddress(), streamed = { true })
        server.start()
        try {
            SocketFactory.getDefault().createSocket("127.0.0.1", server.localPort).use { s ->
                s.soTimeout = 10_000
                val out = s.getOutputStream().apply { write("POST /u HTTP/1.1\r\nHost: x\r\nContent-Length: 1000\r\n\r\n".toByteArray()); flush() }
                val trickle = thread { try { repeat(100) { out.write(1); out.flush(); Thread.sleep(50) } } catch (_: IOException) { /* answered */ } }
                assertTrue(s.getInputStream().bufferedReader().readLine().startsWith("HTTP/1.1 422"))
                s.close()
                trickle.join()
            }
        } finally {
            server.stop()
        }
        assertTrue("${took.get()} ms", took.get() in 300..5_000)
    }

    private fun form(file: ByteArray, boundary: String, field: String = "package") =
        ("--$boundary\r\nContent-Disposition: form-data; name=\"$field\"; filename=\"a.gwp\"\r\nContent-Type: application/octet-stream\r\n\r\n").toByteArray() +
            file + "\r\n--$boundary--\r\n".toByteArray()

    @Test fun theFormsFileComesOutWholeAndNoMore() {
        val boundary = "----WebKitFormBoundary7MA4YWxkTrZu0gW"
        // Bytes that start like the boundary but aren't it, across the reader's buffer edges.
        val file = ByteArray(200_000) { (it % 97).toByte() }.also { f ->
            val near = "\r\n--$boundary".toByteArray()
            for (at in listOf(0, 65_530, 131_070)) near.copyInto(f, at, 0, near.size - 1)
        }
        assertEquals("multipart/form-data; boundary=$boundary".let(MultipartFile::boundary), boundary)
        val out = MultipartFile.open(ByteArrayInputStream(form(file, boundary)), boundary, "package").readBytes()
        assertArrayEquals(file, out)
    }

    @Test fun aFormCutShortOrAnotherFieldIsRefused() {
        val b = "gwX"
        val whole = form(ByteArray(10_000), b)
        try {
            MultipartFile.open(ByteArrayInputStream(whole.copyOf(5_000)), b, "package").readBytes()
            fail("cut short")
        } catch (_: IOException) {
        }
        try {
            MultipartFile.open(ByteArrayInputStream(form(ByteArray(10), b, field = "other")), b, "package")
            fail("another field")
        } catch (_: IOException) {
        }
        assertNull(MultipartFile.boundary("application/x-www-form-urlencoded"))
        assertNull(MultipartFile.boundary("multipart/form-data"))
    }
}
