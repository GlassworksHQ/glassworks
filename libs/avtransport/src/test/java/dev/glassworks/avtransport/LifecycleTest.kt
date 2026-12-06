package dev.glassworks.avtransport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CyclicBarrier

/** Starting and stopping: one renderer runs at most once at a time, and stop leaves nothing behind. */
class LifecycleTest {
    private fun renderer(id: Int) = AvTransportRenderer("Life", "4a6f8a3e-0c5d-4b1e-9f00-00000000010$id", NoopListener()).apply { joinGroup = false }

    @Test fun concurrentStartsStartOneServer() {
        repeat(5) { round ->
            val r = renderer(round)
            val threads = 8
            val barrier = CyclicBarrier(threads)
            val ports = ConcurrentLinkedQueue<Int>()
            val refused = ConcurrentLinkedQueue<Throwable>()
            val workers = (1..threads).map {
                Thread {
                    barrier.await()
                    try { ports += r.start(Loopback.HOST, httpPort = 0, ssdpPort = 0) } catch (e: IllegalStateException) { refused += e }
                }.apply { start() }
            }
            workers.forEach { it.join(10_000) }
            assertEquals("round $round: one start wins", 1, ports.size)
            assertEquals(threads - 1, refused.size)
            val port = ports.single()
            assertNotNull(r.location)
            assertEquals(200, Loopback.http(port, "GET", "/description.xml").status)
            r.stop()
            assertNull(r.location)
            assertTrue("port $port still listening after stop", refuses(port))
        }
    }

    @Test fun startAfterStopWorksAndStopIsIdempotent() {
        val r = renderer(9)
        repeat(3) {
            val port = r.start(Loopback.HOST, httpPort = 0, ssdpPort = 0)
            assertEquals(200, Loopback.http(port, "GET", "/description.xml").status)
            r.stop()
            r.stop()
            assertTrue(refuses(port))
        }
    }

    @Test fun stopClosesConnectionsBeingServedAndQueued() {
        val r = renderer(8)
        val port = r.start(Loopback.HOST, httpPort = 0, ssdpPort = 0)
        // Half a request on every worker, and more waiting in the queue behind them.
        val sockets = (1..HttpServer.WORKERS + 3).map {
            Socket().apply {
                connect(InetSocketAddress(Loopback.HOST, port), 2_000)
                getOutputStream().apply { write("POST /AVTransport/control HTTP/1.1\r\nCONTENT-LENGTH: 500\r\n\r\n<s:Env".toByteArray()); flush() }
                soTimeout = 3_000
            }
        }
        Thread.sleep(300)
        val start = System.nanoTime()
        r.stop()
        for (s in sockets) {
            val end = try { s.getInputStream().read() } catch (_: java.net.SocketException) { -1 }
            assertEquals("a connection outlived stop()", -1, end)
            s.close()
        }
        assertTrue("took too long to close", (System.nanoTime() - start) / 1_000_000 < 2_500)
    }

    private fun refuses(port: Int): Boolean = try {
        Socket().use { it.connect(InetSocketAddress(Loopback.HOST, port), 1_000) }
        false
    } catch (_: ConnectException) {
        true
    }
}
