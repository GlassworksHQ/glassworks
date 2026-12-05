package dev.glassworks.raop

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * The sender's remote control against a fake one: a DACP server answers as iOS does (204 No Content to a request with
 * the session's Active-Remote, 403 otherwise, as shairport-sync's notes describe). The addresses are loopback only.
 */
class DacpRemoteTest {
    private val loopback = InetAddress.getLoopbackAddress()

    /** One request per connection: its request line and headers; answers [status]. */
    class FakeDacp(private val status: (path: String, activeRemote: String?) -> Int = { _, ar -> if (ar == "1986535575") 204 else 403 }) {
        val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val requests = LinkedBlockingQueue<Pair<String, Map<String, String>>>()
        val port: Int get() = server.localPort

        init {
            Thread {
                while (!server.isClosed) {
                    val s = try { server.accept() } catch (_: Exception) { return@Thread }
                    s.use {
                        val r = it.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                        val line = r.readLine() ?: return@use
                        val headers = HashMap<String, String>()
                        while (true) {
                            val h = r.readLine() ?: break
                            if (h.isEmpty()) break
                            headers[h.substringBefore(':').trim().lowercase()] = h.substringAfter(':').trim()
                        }
                        requests.put(line to headers)
                        val path = line.split(' ').getOrElse(1) { "" }
                        val code = status(path, headers["active-remote"])
                        it.getOutputStream().write("HTTP/1.1 $code X\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                        it.getOutputStream().flush()
                    }
                }
            }.apply { isDaemon = true; start() }
        }

        fun next(): Pair<String, Map<String, String>> = requests.poll(5, TimeUnit.SECONDS) ?: throw AssertionError("no request")
        fun close() = server.close()
    }

    private val fake = FakeDacp()
    @After fun stop() = fake.close()

    private val remote = DacpRemote("A1B2C3D4E5F60718", "1986535575", loopback)

    @Test fun eachCommandIsAGetWithTheActiveRemote() {
        for (c in DacpRemote.Command.entries) {
            assertTrue("$c", remote.send(c, fake.port))
            val (line, headers) = fake.next()
            assertEquals("GET /ctrl-int/1/${c.path} HTTP/1.1", line)
            assertEquals("1986535575", headers["active-remote"])
        }
        assertEquals(listOf("playpause", "play", "pause", "nextitem", "previtem"), DacpRemote.Command.entries.map { it.path })
    }

    @Test fun aRefusalOrNoAnswerIsFalse() {
        assertFalse("another session's token", DacpRemote("A1B2C3D4E5F60718", "42", loopback).send(DacpRemote.Command.NEXT, fake.port))
        val closed = ServerSocket(0, 1, loopback).let { s -> s.localPort.also { s.close() } }
        assertFalse("nothing listens", remote.send(DacpRemote.Command.NEXT, closed, timeoutMs = 1_000))
        val silent = ServerSocket(0, 1, loopback) // accepts, never answers
        try {
            val t = System.nanoTime()
            assertFalse(remote.send(DacpRemote.Command.NEXT, silent.localPort, timeoutMs = 300))
            assertTrue("gave up in time", System.nanoTime() - t < 3_000_000_000L)
        } finally { silent.close() }
    }

    @Test fun theHeadersNameTheRemote() {
        val r = DacpRemote.of("14D3D7A1E3D4B1E2", "3482910331", loopback)!!
        assertEquals("iTunes_Ctrl_14D3D7A1E3D4B1E2", r.serviceName)
        assertEquals("_dacp._tcp", DacpRemote.SERVICE_TYPE)
        assertEquals(loopback, r.sender)
        assertEquals("pyatv's id isn't padded", "iTunes_Ctrl_3F2A", DacpRemote.of("3F2A", "7", loopback)!!.serviceName)
        assertNull("no id", DacpRemote.of(null, "3482910331", loopback))
        assertNull("no token", DacpRemote.of("14D3D7A1E3D4B1E2", null, loopback))
        assertNull("not hex: it would reach an mDNS name", DacpRemote.of("14D3/../x", "1", loopback))
        assertNull("not a number: it would reach a header", DacpRemote.of("14D3", "1\r\nX: y", loopback))
        assertFalse("the token stays out of logs", r.toString().contains("3482910331"))
    }
}
