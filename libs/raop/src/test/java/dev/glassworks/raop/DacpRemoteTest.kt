package dev.glassworks.raop

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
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
    class FakeDacp(
        val server: ServerSocket = ServerSocket(0, 50, InetAddress.getLoopbackAddress()),
        private val status: (path: String, activeRemote: String?) -> Int = { _, ar -> if (ar == "1986535575") 204 else 403 },
    ) {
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
        for (port in listOf(0, -1, 65536)) assertFalse("port $port: false, not an exception", remote.send(DacpRemote.Command.NEXT, port))
    }

    @Test fun aRemoteThatTricklesItsAnswerIsCutOffInTime() {
        // One byte of the status line every 100 ms, never a whole line: each read gets something long before a per-read
        // timeout, so only a deadline for the whole answer ends it.
        val trickle = ServerSocket(0, 1, loopback)
        Thread {
            val c = try { trickle.accept() } catch (_: Exception) { return@Thread }
            c.use { runCatching { while (true) { it.getOutputStream().apply { write('H'.code); flush() }; Thread.sleep(100) } } }
        }.apply { isDaemon = true; start() }
        try {
            val t = System.nanoTime()
            assertFalse(remote.send(DacpRemote.Command.NEXT, trickle.localPort, timeoutMs = 500))
            assertTrue("gave up within its time, not per read", System.nanoTime() - t < 2_000_000_000L)
        } finally { trickle.close() }
    }

    @Test fun aLinkLocalSenderIsAskedOnItsOwnInterface() {
        // fe80:: addresses mean something only with their interface: the request keeps the sender's scope.
        // An address this machine can reach itself on (loopback's first: fe80::1%lo0 on macOS), as the sender's.
        val (address, server) = NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp }
            .sortedByDescending { it.isLoopback }.flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet6Address>().filter { it.isLinkLocalAddress && it.scopeId != 0 }
            .firstNotNullOfOrNull { a -> reachableServer(a)?.let { a to it } }
            ?: (null to null)
        assumeTrue("no link-local IPv6 address to listen on", address != null && server != null)
        val fake = FakeDacp(server!!)
        try {
            assertTrue(DacpRemote("A1B2C3D4E5F60718", "1986535575", address!!).send(DacpRemote.Command.PAUSE, fake.port))
            assertEquals("GET /ctrl-int/1/pause HTTP/1.1", fake.next().first)
        } finally { fake.close() }
    }

    /** A server on [a] that a plain socket can connect to, or null. */
    private fun reachableServer(a: Inet6Address): ServerSocket? {
        val server = runCatching { ServerSocket().apply { bind(InetSocketAddress(a, 0)) } }.getOrNull() ?: return null
        val ok = runCatching { java.net.Socket().use { it.connect(InetSocketAddress(a, server.localPort), 500) } }.isSuccess &&
            runCatching { server.soTimeout = 500; server.accept().close() }.isSuccess
        if (!ok) server.close()
        return server.takeIf { ok }
    }

    @Test fun onlyTheSendersOwnAddressCountsAsItsRemote() {
        val sender = DacpRemote("A1B2", "1", InetAddress.getByName("192.0.2.7"))
        assertTrue(sender.isSender(InetAddress.getByName("192.0.2.7")))
        assertFalse("another host announces the sender's name", sender.isSender(InetAddress.getByName("192.0.2.66")))
        assertTrue("none given: send goes to the sender anyway", sender.isSender(null))
        assertTrue("the other family can't be compared", sender.isSender(InetAddress.getByName("2001:db8::7")))
        val linkLocal = { scope: Int -> Inet6Address.getByAddress(null, InetAddress.getByName("fe80::7").address, scope) }
        val v6 = DacpRemote("A1B2", "1", linkLocal(2))
        assertTrue(v6.isSender(linkLocal(2)))
        assertTrue("mDNS gave no scope", v6.isSender(linkLocal(0)))
        assertFalse("the same address on another interface is another host", v6.isSender(linkLocal(3)))
        assertFalse(v6.isSender(InetAddress.getByName("fe80::66")))
        assertTrue(v6.isSender(InetAddress.getByName("192.0.2.66")))
    }

    @Test fun aRemoteCantBeMadeWithValuesNoSenderSends() {
        assertThrows(IllegalArgumentException::class.java) { DacpRemote("14D3/../x", "1", loopback) }
        assertThrows(IllegalArgumentException::class.java) { DacpRemote("14D3", "1\r\nX: y", loopback) }
        assertThrows(IllegalArgumentException::class.java) { DacpRemote("", "1", loopback) }
        assertThrows(IllegalArgumentException::class.java) { DacpRemote("14D3", "", loopback) }
        assertEquals("14D3", DacpRemote("14D3", "42", loopback).dacpId)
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
